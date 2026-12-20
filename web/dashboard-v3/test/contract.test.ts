import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { createMockHandler } from '../scripts/mock-api';
import { checkAgainstShape, problemLine, unmatchedMapNames } from '../src/api/shape-check';
import { loadShape, shapeProblems } from '../src/api/wire-shape';
import { loadAllow, allowCovers, expiryProblem, sprintStatusFromTracker, type AllowEntry, type SprintStatus } from '../src/api/wire-allow';

const here = path.dirname(fileURLToPath(import.meta.url));
const mockDir = path.join(here, '..', 'mock', 'routes');
const wireDir = path.join(here, '..', '..', '..', 'contracts', 'wire');
const maps = fs
  .readFileSync(path.join(wireDir, 'maps.txt'), 'utf8')
  .split(/\r?\n/)
  .map((l) => l.trim())
  .filter((l) => l && !l.startsWith('#'));

const shape = {
  fields: {
    backup_mode: ['string'],
    age_hours: { types: ['number'], optional: true },
  } as Record<string, unknown>,
};

test('reports a missing required field', () => {
  assert.deepEqual(checkAgainstShape({}, shape, []), ['missing: backup_mode']);
});

test('reports a field the shape does not have', () => {
  const problems = checkAgainstShape({ backup_mode: 'x', grade: 'A' }, shape, []);
  assert.deepEqual(problems, ['unknown: grade']);
});

test('reports a wrong type', () => {
  const problems = checkAgainstShape({ backup_mode: 'x', age_hours: 'soon' }, shape, []);
  assert.deepEqual(problems, ['type: age_hours is string, shape says number']);
});

test('accepts a missing optional field', () => {
  assert.deepEqual(checkAgainstShape({ backup_mode: 'x' }, shape, []), []);
});

test('accepts any keys under a map path', () => {
  const s = { fields: { files: ['object'], 'files.{*}': ['number'] } };
  assert.deepEqual(checkAgainstShape({ files: { 'a.txt': 1, 'b/c.log': 2 } }, s, ['files']), []);
  const bad = checkAgainstShape({ files: { 'a.txt': 'big' } }, s, ['files']);
  assert.deepEqual(bad, ['type: files.{*} is string, shape says number']);
});

test('checks array items and a root array', () => {
  const s = { root: 'array' as const, fields: { '[].id': ['string'] } };
  assert.deepEqual(checkAgainstShape([{ id: 'a' }, { id: 'b' }], s, []), []);
  assert.deepEqual(checkAgainstShape([{ id: 'a' }, {}], s, []), ['missing: [].id']);
  assert.deepEqual(checkAgainstShape({}, s, []), ['type: (root) is object, shape says array']);
});

// R65 T13: v2's check also reports a list or object the jar sample recorded empty ('unrecorded'). v2 tolerates those
// through contracts/wire/preview-allow.json; v3 reads the same list through the same loader and drops only the
// 'unrecorded:' lines an entry covers for that route. Every other line stays.
// The jar sample never recorded an ack, so the shape cannot check the entries. preview-allow.json is the wire contract (not edited here); this one entry covers the mock's seeded acks.
const V3_ALLOW: AllowEntry[] = [{ route: '/api/issues/acks', field: 'acknowledged_issues', reason: 'Jar samples hold no acks, so the entries are not recorded. Writer: IssueRoutes ack handler.', permanent: 'mock seeds acks the samples lack' }];
const allowList = [...loadAllow(), ...V3_ALLOW];
const TRACKER = path.join(here, '..', '..', '..', 'docs', 'superpowers', 'specs', 'sprint-tracker.html');
// The tracker is private (gitignored); without it the expiry half is skipped, as in v2.
const trackerSprints: SprintStatus | null = fs.existsSync(TRACKER) ? sprintStatusFromTracker(fs.readFileSync(TRACKER, 'utf8')) : null;
function known(route: string, lines: string[], allow: AllowEntry[] = allowList, sprints: SprintStatus | null = trackerSprints): string[] {
  return lines.filter((l) => {
    // Any line kind consults the list ('kind: field ...'); an expired covering entry throws for all of them, as in v2.
    // Only an 'unrecorded:' line is dropped when covered.
    const m = /^([a-z]+): (\S+)/.exec(l);
    const hit = m ? allow.find((e) => allowCovers(e, route, m[2]!)) : undefined;
    if (hit && sprints) {
      const expired = expiryProblem(hit, sprints);
      if (expired) throw new Error('an expired allow entry still covers a line: ' + expired);
    }
    return !(hit && m![1] === 'unrecorded');
  });
}

const SIGNED_OUT = 'auth-session.signed-out.json';
const SIGNED_OUT_KEYS = ['auth_required', 'authenticated', 'bind_exposed', 'dashboard_bind_host', 'security_update'];

test('the signed-out session passes with only the five signed-out keys required', () => {
  const sh = JSON.parse(fs.readFileSync(path.join(wireDir, 'auth-session.shape.json'), 'utf8')) as { fields: Record<string, unknown> };
  const fields: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(sh.fields)) {
    const types = Array.isArray(v) ? v : (v as { types: string[] }).types;
    fields[k] = SIGNED_OUT_KEYS.includes(k) ? types : { types, optional: true };
  }
  const body = JSON.parse(fs.readFileSync(path.join(mockDir, SIGNED_OUT), 'utf8'));
  assert.deepEqual(Object.keys(body).sort(), SIGNED_OUT_KEYS);
  assert.deepEqual(checkAgainstShape(body, { ...sh, fields }, maps), []);
});

async function serve(handler: ReturnType<typeof createMockHandler>, method: string, url: string, referer?: string): Promise<unknown> {
  let body = '';
  const res = { statusCode: 0, setHeader() {}, end(b?: string) { body = b ?? ''; } };
  const req = { method, url, headers: referer ? { referer } : {}, [Symbol.asyncIterator]: async function* () {} };
  await handler(req as unknown as IncomingMessage, res as unknown as ServerResponse, () => {});
  return JSON.parse(body);
}

function shapeOf(name: string) {
  return JSON.parse(fs.readFileSync(path.join(wireDir, `${name}.shape.json`), 'utf8'));
}

test('the live session passes the auth-session shape for every user and when signed out', async () => {
  const signedIn = shapeOf('auth-session');
  for (const as of ['ella', 'sam_ops', 'marlowe', 'watchtower']) {
    const h = createMockHandler();
    const body = await serve(h, 'GET', '/api/auth/session', `http://127.0.0.1:5174/?as=${as}`);
    assert.deepEqual(known('/api/auth/session', checkAgainstShape(body, signedIn, maps)), [], as);
  }
  const out = await serve(createMockHandler(), 'GET', '/api/auth/session');
  assert.deepEqual(Object.keys(out as object).sort(), SIGNED_OUT_KEYS);
});

test('the ?storage= variants pass the live and storage shapes except the known live wire gaps', async () => {
  for (const mode of ['damaged', 'stopped']) {
    const ref = `http://127.0.0.1:5174/?storage=${mode}`;
    const live = await serve(createMockHandler(), 'GET', '/api/live', ref);
    assert.deepEqual(known('/api/live', checkAgainstShape(live, shapeOf('live'), maps)).sort(), ['unknown: storage.cause', 'unknown: storage.since', 'unknown: storage.state'], mode);
    const doc = await serve(createMockHandler(), 'GET', '/api/storage', ref);
    assert.deepEqual(known('/api/storage', checkAgainstShape(doc, shapeOf('storage'), maps)), [], mode);
  }
  assert.deepEqual(known('/api/live', checkAgainstShape(await serve(createMockHandler(), 'GET', '/api/live'), shapeOf('live'), maps)), []);
});

test('every mock route file has a shape and matches it', () => {
  const files = fs.readdirSync(mockDir).filter((f) => f.endsWith('.json'));
  assert.ok(files.length >= 3);
  for (const f of files) {
    if (f === SIGNED_OUT) continue;
    const shapePath = path.join(wireDir, f.replace(/\.json$/, '.shape.json'));
    assert.ok(fs.existsSync(shapePath), `no shape for ${f}`);
    const sh = JSON.parse(fs.readFileSync(shapePath, 'utf8'));
    const body = JSON.parse(fs.readFileSync(path.join(mockDir, f), 'utf8'));
    assert.deepEqual(known(sh.route, checkAgainstShape(body, sh, mapsFor(sh))), [], f);
  }
});

test('usesTheLocalCheck: shape-check delegates to the local wire-shape shapeProblems and has no walk of its own', () => {
  const src = fs.readFileSync(path.join(here, '..', 'src', 'api', 'shape-check.ts'), 'utf8');
  assert.match(src, /import\s*\{[^}]*\bshapeProblems\b[^}]*\}\s*from\s*'\.\/wire-shape'/);
  assert.match(src, /\bloadShape\b/);
  assert.ok(!/function\s+(visit|walk)\b/.test(src) && !/function\s+kindOf\b/.test(src), 'v3 still has its own walk');
});

test('sameVerdictAsV2: for every mock route the v3 list is empty exactly when shapeProblems is', () => {
  const files = fs.readdirSync(mockDir).filter((f) => f.endsWith('.json') && f !== SIGNED_OUT);
  assert.ok(files.length >= 3);
  for (const f of files) {
    const sh = JSON.parse(fs.readFileSync(path.join(wireDir, f.replace(/\.json$/, '.shape.json')), 'utf8'));
    const body = JSON.parse(fs.readFileSync(path.join(mockDir, f), 'utf8'));
    const v2 = shapeProblems(loadShape(sh), body);
    assert.equal(checkAgainstShape(body, sh, mapsFor(sh)).length === 0, v2.length === 0, f);
  }
});

test('a body field the jar always sends but the body lacks is reported as missing (absent in v2)', () => {
  const s = { fields: { a: ['string'], 'o': ['object'], 'o.b': ['number'] } };
  assert.deepEqual(checkAgainstShape({ a: 'x', o: {} }, s, []).sort(), ['missing: o.b']);
});

test('a map name that is a shape path without a {*} node throws', () => {
  const s = { fields: { files: ['object'], 'files.name': ['number'] } };
  assert.throws(() => checkAgainstShape({ files: {} }, s, ['files']), /files/);
});

test('a map name that matches no path in the shape is skipped', () => {
  const s = { fields: { files: ['object'], 'files.name': ['number'] } };
  assert.deepEqual(checkAgainstShape({ files: { name: 1 } }, s, ['other.map']), []);
});

test('a map name that matches two paths needs a {*} node at both', () => {
  const s = { fields: { a: ['object'], 'a.files': ['object'], 'a.files.{*}': ['number'], b: ['object'], 'b.files': ['object'], 'b.files.x': ['number'] } };
  assert.throws(() => checkAgainstShape({}, s, ['files']), /b.files/);
});

test('every maps.txt line matches a path in at least one shape', () => {
  const shapes = fs.readdirSync(wireDir).filter((f) => f.endsWith('.shape.json')).map((f) => shapeOf(f.replace(/.shape.json$/, '')));
  // These two name paths below spark_profile.context, which the jar sample recorded as an empty object, so no shape holds them yet.
  // They are real map names for a richer sample; a new unmatched line (a typo) fails here.
  const NOT_RECORDED_YET = ['spark_profile.context.gamerules', 'spark_profile.context.gamerules.{*}.world_values'];
  assert.deepEqual(unmatchedMapNames(maps, shapes), NOT_RECORDED_YET);
  assert.deepEqual(unmatchedMapNames(['filez'], [{ fields: { files: ['object'], 'files.{*}': ['number'] } }]), ['filez']);
});

test('known() refuses an expired allow entry', () => {
  const entry: AllowEntry = { route: '/api/x', field: 'a', reason: 'r', until: 'R1' };
  assert.deepEqual(known('/api/x', ['unrecorded: a'], [entry], new Map([['R1', 'open']])), []);
  assert.throws(() => known('/api/x', ['unrecorded: a'], [entry], new Map([['R1', 'done']])), /until R1/);
  // Any line kind: an expired entry that covers the field throws, as in v2. A line no entry covers stays as it is.
  for (const line of ['unknown: a', 'missing: a', 'absent: a', 'type: a is string, shape says number']) {
    assert.throws(() => known('/api/x', [line], [entry], new Map([['R1', 'done']])), /until R1/, line);
  }
  assert.deepEqual(known('/api/x', ['unknown: b'], [entry], new Map([['R1', 'done']])), ['unknown: b']);
  assert.deepEqual(known('/api/y', ['unknown: a'], [entry], new Map([['R1', 'done']])), ['unknown: a']);
  assert.deepEqual(known('/api/x', ['unknown: a'], [entry], new Map([['R1', 'open']])), ['unknown: a']);
});

test('a v2 problem whose detail the mapping cannot read fails loudly', () => {
  const nodes = new Map([['a', { types: new Set(['string']), optional: false, recorded: true }]]);
  assert.equal(problemLine({ field: 'a', kind: 'type', detail: 'fixture number, jar [string]' }, nodes), 'type: a is number, shape says string');
  assert.throws(() => problemLine({ field: 'a', kind: 'type', detail: 'reworded' }, nodes), /detail/);
  assert.throws(() => problemLine({ field: '(root)', kind: 'root', detail: 'reworded' }, nodes), /detail/);
});

// reports-latest records optional.crash_summaries as a list, while maps.txt names it a map for another route, so only the maps this shape can honour apply.
function mapsFor(sh: { fields: Record<string, unknown> }): string[] {
  const paths = Object.keys(sh.fields);
  return maps.filter((m) => {
    const at = paths.filter((p) => p === m || p.endsWith('.' + m));
    return at.every((p) => paths.includes(p + '.{*}'));
  });
}

test('the five Stage 3 mock files exist and pass their shapes, as files and as served', async () => {
  const names = ['ops-cache', 'issues-peek', 'issues-acks', 'weekly-digest', 'reports-latest'];
  const routes: Record<string, string> = {
    'ops-cache': '/api/ops-cache',
    'issues-peek': '/api/issues/peek',
    'issues-acks': '/api/issues/acks',
    'weekly-digest': '/api/weekly-digest',
    'reports-latest': '/api/reports/latest',
  };
  const handler = createMockHandler(undefined, { serveLegacyReport: true });
  for (const n of names) {
    const file = path.join(mockDir, `${n}.json`);
    assert.ok(fs.existsSync(file), `missing ${n}.json`);
    const sh = shapeOf(n);
    assert.deepEqual(known(sh.route, checkAgainstShape(JSON.parse(fs.readFileSync(file, 'utf8')), sh, mapsFor(sh))), [], n);
    const served = await serve(handler, 'GET', routes[n], 'http://127.0.0.1:5174/?as=sam_ops');
    assert.deepEqual(known(sh.route, checkAgainstShape(served, sh, mapsFor(sh))), [], `${n} served`);
  }
});

test('the eight Stage 4 and rulebook-limits mock files exist and pass their shapes, as files and as served', async () => {
  const routes: Array<[string, string]> = [
    ['rulebook-limits', '/api/rulebook/limits'],
    ['crashes', '/api/crashes'],
    ['crashes-acks', '/api/crashes/acks'],
    ['crashes-context', '/api/crashes/context?file=crash-2026-10-30_07.44.12-server.txt'],
    ['crashes-report', '/api/crashes/report?file=crash-2026-10-30_07.44.12-server.txt'],
    ['logs-list', '/api/logs/list'],
    ['logs-content', '/api/logs/content?file=latest.log&tail=500'],
    ['activity', '/api/activity?hours=720'],
  ];
  const handler = createMockHandler(undefined, { serveLegacyReport: true });
  for (const [name, url] of routes) {
    const file = path.join(mockDir, `${name}.json`);
    assert.ok(fs.existsSync(file), `missing ${name}.json`);
    const sh = shapeOf(name);
    assert.deepEqual(known(sh.route, checkAgainstShape(JSON.parse(fs.readFileSync(file, 'utf8')), sh, mapsFor(sh))), [], name);
    const served = await serve(handler, 'GET', url, 'http://127.0.0.1:5174/?as=sam_ops');
    assert.deepEqual(known(sh.route, checkAgainstShape(served, sh, mapsFor(sh))), [], `${name} served`);
  }
});

test('the seven Stage 5 mock files plus enriched live, ops-cache and weekly-digest pass their shapes', async () => {
  const routes: Array<[string, string]> = [
    ['live', '/api/live'],
    ['ops-cache', '/api/ops-cache'],
    ['weekly-digest', '/api/weekly-digest'],
    ['samples', '/api/samples?minutes=60&max_points=420'],
    ['performance-dashboard', '/api/performance/dashboard?window=7d'],
    ['performance-rollups', '/api/performance/rollups?hours=336'],
    ['config-audit', '/api/config-audit'],
    ['spark-profiles', '/api/spark/profiles'],
    ['spark-profile', '/api/spark/profile?path=watchtower%2Fspark-upload%2Fspark-homestead-latest.json'],
    ['spark-tree', '/api/spark/tree?path=watchtower%2Fspark-upload%2Fspark-homestead-latest.json&max_nodes=250000'],
  ];
  const handler = createMockHandler(undefined, { serveLegacyReport: true });
  for (const [name, url] of routes) {
    const file = path.join(mockDir, `${name}.json`);
    assert.ok(fs.existsSync(file), `missing ${name}.json`);
    const sh = shapeOf(name);
    assert.deepEqual(known(sh.route, checkAgainstShape(JSON.parse(fs.readFileSync(file, 'utf8')), sh, mapsFor(sh))), [], name);
    const served = await serve(handler, 'GET', url, 'http://127.0.0.1:5174/?as=sam_ops');
    assert.deepEqual(known(sh.route, checkAgainstShape(served, sh, mapsFor(sh))), [], `${name} served`);
  }
});

test('Stage 6 modrinth-status, mods-mutate-backups, and enriched ops-cache, reports-latest, issues-peek pass their shapes', async () => {
  const routes: Array<[string, string]> = [
    ['modrinth-status', '/api/modrinth/status'],
    ['mods-mutate-backups', '/api/mods/mutate/backups'],
    ['ops-cache', '/api/ops-cache'],
    ['reports-latest', '/api/reports/latest'],
    ['issues-peek', '/api/issues/peek'],
  ];
  const handler = createMockHandler(undefined, { serveLegacyReport: true });
  for (const [name, url] of routes) {
    const file = path.join(mockDir, `${name}.json`);
    assert.ok(fs.existsSync(file), `missing ${name}.json`);
    const sh = shapeOf(name);
    assert.deepEqual(known(sh.route, checkAgainstShape(JSON.parse(fs.readFileSync(file, 'utf8')), sh, mapsFor(sh))), [], name);
    const served = await serve(handler, 'GET', url, 'http://127.0.0.1:5174/?as=sam_ops');
    assert.deepEqual(known(sh.route, checkAgainstShape(served, sh, mapsFor(sh))), [], `${name} served`);
  }
});

test('preview returns 404 on /api/reports/latest by default, and mods/history + settings/data-kept match shapes', async () => {
  const handler = createMockHandler();
  const reportRes = await new Promise<{ status: number; body: string }>((resolve) => {
    const chunks: Buffer[] = [];
    const req = { url: '/api/reports/latest?as=sam_ops', method: 'GET', headers: { host: '127.0.0.1:5174', referer: 'http://127.0.0.1:5174/?as=sam_ops' } } as never;
    const resObj = {
      statusCode: 200,
      setHeader() {},
      end(chunk?: unknown) {
        if (chunk) chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk)));
        resolve({ status: resObj.statusCode, body: Buffer.concat(chunks).toString('utf8') });
      },
    };
    void handler(req, resObj as never, () => {});
  });
  assert.equal(reportRes.status, 404);
  assert.deepEqual(JSON.parse(reportRes.body), { error: 'no_report' });

  for (const [name, url] of [['mods-history', '/api/mods/history'], ['settings-data-kept', '/api/settings/data-kept']] as const) {
    const sh = shapeOf(name);
    const served = await serve(handler, 'GET', url, 'http://127.0.0.1:5174/?as=sam_ops');
    assert.deepEqual(known(sh.route, checkAgainstShape(served, sh, mapsFor(sh))), [], `${name} served`);
  }
});

test('board data S2: server-facts and the session display prefs pass their shapes, as files and as served', async () => {
  const handler = createMockHandler();
  const facts = shapeOf('server-facts');
  const served = (await serve(handler, 'GET', '/api/server-facts', 'http://127.0.0.1:5174/?as=sam_ops')) as Record<string, unknown>;
  assert.deepEqual(known(facts.route, checkAgainstShape(served, facts, mapsFor(facts))), []);
  assert.equal(served.minecraft, '1.21.1');
  assert.equal(served.loader, 'NeoForge');
  assert.equal(served.loader_version, '21.1.233');
  assert.equal(served.java, '21.0.5');
  assert.deepEqual(served.spark, { loaded: true, version: '1.10.119' });
  const session = (await serve(handler, 'GET', '/api/auth/session', 'http://127.0.0.1:5174/?as=sam_ops')) as Record<string, unknown>;
  assert.equal(session.ui_density, 'comfortable');
  assert.equal(session.ui_scanlines, false);
  assert.equal(session.ui_clock, '24h');
});

test('board data S3: disk mount, backup folder facts and the check and restore steps pass their shapes', async () => {
  const handler = createMockHandler();
  const ref = 'http://127.0.0.1:5174/?as=sam_ops';
  const live = (await serve(handler, 'GET', '/api/live', ref)) as { latest: Record<string, unknown>; storage: Record<string, unknown> };
  assert.equal(live.latest.disk_mount, '/srv');
  assert.equal(live.storage.backups_inside_server_dir, false);
  assert.equal(live.storage.backups_gb, 158.9);
  const ops = (await serve(handler, 'GET', '/api/ops-cache', ref)) as { backups_live: { inventory_summary: { total_gb: number }; inventory: Array<{ verify: Record<string, unknown> }> } };
  assert.equal(ops.backups_live.inventory_summary.total_gb, live.storage.backups_gb, 'the disk split and the backup list agree');
  assert.equal(ops.backups_live.inventory.filter((r) => r.verify.by === 'ella').length, 1);
  assert.ok(ops.backups_live.inventory.every((r) => typeof r.verify.checked_at === 'string'));
  const sh = shapeOf('backups-test-restore-status');
  assert.deepEqual(known(sh.route, checkAgainstShape({ ok: true, job: { id: 'tr-1', status: 'running', progress_pct: 40, step: 'unpacking', needed_bytes: 19757268992, free_bytes: 415585296384, by: 'ella', sandbox: 'restore-verify/tr-1' } }, sh, mapsFor(sh))), []);
  for (const name of ['live', 'ops-cache']) {
    const s = shapeOf(name);
    assert.deepEqual(known(s.route, checkAgainstShape(JSON.parse(fs.readFileSync(path.join(mockDir, `${name}.json`), 'utf8')), s, mapsFor(s))), [], name);
  }
});

test('board data S1: the player week and last seen pass their shapes and the week adds up', async () => {
  const handler = createMockHandler();
  const ref = 'http://127.0.0.1:5174/?as=sam_ops';
  const week = shapeOf('players-week');
  const served = (await serve(handler, 'GET', '/api/players/week', ref)) as {
    week: { unique_players: number; total_hours: number; peak: { count: number; at: string }; busiest_day: string; ended: Record<string, number> };
    players: Array<{ name: string; online: boolean; last_seen?: string; total_minutes: number; sessions: Array<{ join: string; leave?: string; minutes: number; end_reason?: string }> }>;
    days: number;
  };
  assert.deepEqual(known(week.route, checkAgainstShape(served, week, mapsFor(week))), []);
  assert.equal(served.days, 7);
  const joined = served.players.filter((p) => p.sessions.some((s) => s.end_reason !== 'turned_away'));
  assert.equal(served.week.unique_players, joined.length);
  const minutes = served.players.reduce((n, p) => n + p.sessions.filter((s) => s.end_reason !== 'turned_away').reduce((m, s) => m + s.minutes, 0), 0);
  assert.equal(served.week.total_hours, Math.round((minutes / 60) * 10) / 10);
  const ended: Record<string, number> = { left: 0, timed_out: 0, kicked: 0, turned_away: 0 };
  for (const p of served.players) for (const s of p.sessions) if (s.end_reason) ended[s.end_reason] += 1;
  assert.deepEqual(served.week.ended, ended);
  assert.ok(served.week.ended.timed_out > 0 && served.week.ended.kicked > 0 && served.week.ended.turned_away > 0);
  for (const p of served.players) {
    const open = p.sessions.filter((s) => s.leave === undefined);
    assert.equal(open.length > 0, p.online, `${p.name}: an open session means online`);
    if (p.online) assert.equal(p.last_seen, undefined, `${p.name}: online players have no last seen`);
    for (const s of p.sessions) if (s.leave !== undefined) assert.ok(s.leave >= s.join, `${p.name}: leave is not before join`);
  }
  const players = (await serve(handler, 'GET', '/api/players', ref)) as { player_directory: { players: Array<{ name: string; online: boolean; last_seen?: string }> } };
  const shape = shapeOf('players');
  assert.deepEqual(known(shape.route, checkAgainstShape(players, shape, mapsFor(shape))), []);
  for (const row of players.player_directory.players) {
    const wk = served.players.find((p) => p.name === row.name);
    if (!row.online && row.last_seen) assert.equal(row.last_seen, wk?.last_seen, `${row.name}: both routes agree on last seen`);
  }
});

test('board data S7: worst 5% bins, the day-by-day digest and backup growth pass their shapes and add up', async () => {
  const readMock = (name: string) => JSON.parse(fs.readFileSync(path.join(mockDir, `${name}.json`), 'utf8'));
  for (const name of ['performance-dashboard', 'weekly-digest', 'ops-cache']) {
    const s = shapeOf(name);
    assert.deepEqual(known(s.route, checkAgainstShape(readMock(name), s, mapsFor(s))), [], name);
  }
  type Day = { date: string; mspt_avg: number | null; low_tps_minutes: number; crashes: number; peak_players: number; world_growth_gb: number | null; notes: string[] };
  const digest = readMock('weekly-digest') as { history: Array<{ crashes: { count: number }; performance: { low_tps_minutes: number; mspt_avg: number }; mods: { changed: number }; days: Day[] }> };
  for (const entry of digest.history) {
    assert.equal(entry.days.length, 7);
    assert.deepEqual(entry.days.map((x) => x.date), [...entry.days.map((x) => x.date)].sort(), 'oldest first, newest last');
    assert.equal(entry.days.reduce((n, x) => n + x.low_tps_minutes, 0), entry.performance.low_tps_minutes);
    assert.equal(entry.days.reduce((n, x) => n + x.crashes, 0), entry.crashes.count);
    const mean = entry.days.reduce((n, x) => n + (x.mspt_avg ?? 0), 0) / 7;
    assert.ok(Math.abs(mean - entry.performance.mspt_avg) < 0.05, `average tick ${mean} agrees with ${entry.performance.mspt_avg}`);
  }
  const week = digest.history[0].days;
  const crashes = readMock('crashes') as { groups: Array<{ last_at: string }> };
  const crashDay = week.find((x) => x.crashes > 0)!;
  assert.ok(crashes.groups.some((g) => g.last_at.startsWith(crashDay.date)), 'the crash day is the Create crash day');
  assert.equal(crashDay.date, '2026-10-30');
  assert.equal(week.flatMap((x) => x.notes).filter((n) => n.startsWith('Mod updated')).length, digest.history[0].mods.changed);
  assert.ok(!JSON.stringify(week).includes('\u2013') && !JSON.stringify(week).includes('\u2014'));
  const perf = readMock('performance-dashboard') as { player_bins: Array<{ minutes: number; mspt_avg: number; mspt_p95: number | null; heap_avg_gb: number | null; cpu_avg_pct: number | null; low_tps_minutes: number }> };
  assert.equal(perf.player_bins.reduce((n, b) => n + b.low_tps_minutes, 0), digest.history[0].performance.low_tps_minutes, 'bins and digest count the same slow minutes');
  assert.ok(perf.player_bins.every((b) => b.mspt_p95 !== null && b.mspt_p95 >= b.mspt_avg), 'the worst 5% is never below the average');
  const ops = readMock('ops-cache') as { backups_live: { growth_gb_per_day: number }; disk_projection: { fill_rate_gb_per_day: number } };
  assert.ok(ops.backups_live.growth_gb_per_day < ops.disk_projection.fill_rate_gb_per_day, 'backup growth is part of the disk growth, never more than all of it');
});

test('board data 9a: the cloud backup source file passes its shape and holds no key', () => {
  const sh = shapeOf('backups-sources');
  const doc = JSON.parse(fs.readFileSync(path.join(mockDir, 'backups-sources.json'), 'utf8')) as { sources: Array<Record<string, unknown>> };
  assert.deepEqual(known(sh.route, checkAgainstShape(doc, sh, mapsFor(sh))), []);
  assert.equal(doc.sources[0]!.has_secret, true);
  assert.equal((doc.sources[0]!.last as { state: string }).state, 'ok');
  assert.ok(!/access_key|secret_key/.test(JSON.stringify(doc)), 'the file names no key field');
  const out = JSON.parse(fs.readFileSync(path.join(mockDir, 'outbound.json'), 'utf8')) as { calls: Array<{ name: string; conf_key: string }> };
  assert.ok(out.calls.some((c) => c.name === 'backup-s3' && c.conf_key === 'BACKUP_CLOUD_CHECK_ENABLED'));
});

test("the mock data-kept preview lists file names for saved reports and database backups only", async () => {
  const handler = createMockHandler();
  const body = JSON.stringify({ reportRetentionCount: 1, storagePreMigrateBackupsKeep: 1, issueMaxRows: 50 });
  let out = "";
  const res = { statusCode: 0, setHeader() {}, end(b?: string) { out = b ?? ""; } };
  const req = {
    method: "POST", url: "/api/settings/data-kept/preview", headers: { referer: "http://127.0.0.1:5174/?as=sam_ops", "content-type": "application/json" },
    [Symbol.asyncIterator]: async function* () { yield Buffer.from(body); },
  };
  await handler(req as unknown as IncomingMessage, res as unknown as ServerResponse, () => {});
  const doc = JSON.parse(out) as { items: Array<{ id: string; remove_count: number; names?: string[]; names_more?: number }> };
  const byId = new Map(doc.items.map((i) => [i.id, i]));
  const reports = byId.get("saved_reports")!;
  assert.ok(reports, "saved reports listed");
  assert.equal(reports.names!.length, Math.min(20, reports.remove_count));
  assert.equal(reports.names_more, Math.max(0, reports.remove_count - 20));
  assert.match(reports.names![0]!, /^watchtower-facts-.*\.json$/);
  const backups = byId.get("db_backups")!;
  assert.ok(backups, "database backups listed");
  assert.equal(backups.names!.length, Math.min(20, backups.remove_count));
  assert.match(backups.names![0]!, /^pre-migrate-\d+-\d+-\d{8}-\d{6}\.db$/);
  for (const i of doc.items) {
    if (i.id !== "saved_reports" && i.id !== "db_backups") assert.equal(i.names, undefined, i.id);
  }
});
