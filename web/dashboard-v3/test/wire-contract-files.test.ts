/**
 * The shared wire-contract files that web/dashboard-v3 reads: contracts/wire/preview-allow.json, fixture-gaps.json,
 * requests.json, writes.json. Ported from the archived Desk's contract.test.ts and wire-shape.test.ts (stage 9 part B
 * review I1), so the gate still checks those files now that the archive is out of the gate.
 *
 * What runs here: the wire-shape unit tests, the entry rules for both lists, sprint expiry over every entry
 * (the private tracker; skipped when absent), the empty gap list, the RC pin list, exact gap matching
 * the keys v3 posts against writes.json, and that every non-preview allow entry still covers a line the v3 mock
 * sends (the stale-entry check, maintainer decision 4.10, 13 Dec).
 */
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, it } from 'node:test';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { createMockHandler } from '../scripts/mock-api';
import { checkAgainstShape } from '../src/api/shape-check';
import { loadShape, shapeProblems } from '../src/api/wire-shape';
import { loadAllow, allowCovers, expiryProblem, sprintStatusFromTracker, type AllowEntry } from '../src/api/wire-allow';

const here = path.dirname(fileURLToPath(import.meta.url));
const DESK = path.join(here, '..');
const REPO = path.join(DESK, '..', '..');
const WIRE = path.join(REPO, 'contracts', 'wire');
const TRACKER = path.join(REPO, 'docs', 'superpowers', 'specs', 'sprint-tracker.html');

function readJson<T>(p: string): T {
  return JSON.parse(fs.readFileSync(p, 'utf8')) as T;
}

function loadGaps(): AllowEntry[] {
  const p = path.join(WIRE, 'fixture-gaps.json');
  if (!fs.existsSync(p)) return [];
  return readJson<{ entries: AllowEntry[] }>(p).entries;
}

/** Preview-only routes that never reach the jar: named, with a reason, and no `until` (D6, D12). */
function isPreviewOnlyRouteEntry(e: AllowEntry): boolean {
  return typeof e.route === 'string' && e.route.startsWith('/api/preview/') && e.field === '*';
}

function allowEntryProblems(e: AllowEntry): string[] {
  const out: string[] = [];
  const name = `${e.route ?? '?'} ${e.field ?? '?'}`;
  if (!e.route || !e.route.startsWith('/api/')) out.push(`${name}: route must be an /api/ path`);
  if (!e.field) out.push(`${name}: field is required ("*" for the whole route)`);
  if (typeof e.reason !== 'string' || e.reason.trim().length < 10) out.push(`${name}: needs a reason`);
  if (isPreviewOnlyRouteEntry(e)) {
    if (e.until !== undefined) out.push(`${name}: a preview-only route has no until`);
    if (e.permanent !== undefined) out.push(`${name}: a preview-only route needs no permanent ruling`);
  } else if (e.permanent !== undefined) {
    if (!/^D\d+$/.test(e.permanent)) out.push(`${name}: permanent must name a ruling (D<number>)`);
    if (e.until !== undefined) out.push(`${name}: a permanent entry has no until`);
    if (e.field === '*') out.push(`${name}: a permanent entry names a field, never a whole route`);
    if (typeof e.reason !== 'string' || !/Writer: \S+\.java:\d+/.test(e.reason)) out.push(`${name}: a permanent entry cites its writer (Writer: File.java:N)`);
  } else if (typeof e.until !== 'string' || !/^(R\d+[a-z]?|RC)$/.test(e.until)) {
    out.push(`${name}: needs an until sprint id (R<number>, or RC for the release checkpoint)`);
  }
  return out;
}

/** A gap names one absent field by its full path; it covers that field only, never what sits under it. */
function gapCovers(e: AllowEntry, route: string, field: string): boolean {
  return e.route === route && e.field === field;
}

// ---------------------------------------------------------------- wire-shape unit tests

describe('wire shape: absent fields', () => {
  it('requiredFieldMissingFromBodyIsAbsent', () => {
    const shape = loadShape({ route: '/api/x', fields: { a: ['number'], b: ['string'] } });
    const out = shapeProblems(shape, { a: 1 });
    assert.deepEqual(out.map((p) => `${p.kind} ${p.field}`), ['absent b']);
  });

  it('optionalFieldMissingIsFine', () => {
    const shape = loadShape({ route: '/api/x', fields: { b: { types: ['string'], optional: true } } });
    assert.deepEqual(shapeProblems(shape, {}), []);
  });

  it('extraBodyFieldIsStillMissing', () => {
    const shape = loadShape({ route: '/api/x', fields: { a: ['number'] } });
    assert.deepEqual(shapeProblems(shape, { a: 1, c: 2 }).map((p) => `${p.kind} ${p.field}`), ['missing c']);
  });

  it('arrayItemsAreCheckedTheSameWay', () => {
    const shape = loadShape({ route: '/api/x', fields: { 'rows[]': ['object'], 'rows[].id': ['string'], 'rows[].n': ['number'] } });
    assert.deepEqual(shapeProblems(shape, { rows: [{ id: 'a', n: 1 }, { id: 'b' }] }).map((p) => `${p.kind} ${p.field}`), ['absent rows[].n']);
  });

  it('nestedObjectChecksItsOwnChildren', () => {
    const shape = loadShape({ route: '/api/x', fields: { o: ['object'], 'o.p': ['string'], 'o.q': ['string'] } });
    assert.deepEqual(shapeProblems(shape, { o: { p: 'x' } }).map((p) => `${p.kind} ${p.field}`), ['absent o.q']);
  });

  it('mapNodesHaveNoRequiredKeys', () => {
    const shape = loadShape({ route: '/api/x', fields: { 'per.{*}': ['number'] } });
    assert.deepEqual(shapeProblems(shape, { per: {} }), []);
  });

  it('missingOptionalPasses', () => {
    const shape = loadShape({
      route: '/api/example',
      fields: {
        a: ['string'],
        b: { types: ['number', 'null'], optional: true },
        'rows[]': ['object'],
        'rows[].id': ['string'],
        'rows[].note': { types: ['string'], optional: true },
        'per_mod.{*}': ['number'],
      },
    });
    assert.deepEqual(shapeProblems(shape, { a: 'x', rows: [{ id: '1' }], per_mod: { create: 2 } }), []);
    assert.deepEqual(shapeProblems(shape, { a: 'x' }), []);
    assert.deepEqual(
      shapeProblems(shape, { a: 'x', health_grade: 'B', b: 'nine', rows: [{ id: '1', max_players: 20 }] }).map((p) => `${p.kind} ${p.field}`),
      ['missing health_grade', 'type b', 'missing rows[].max_players'],
    );
    assert.deepEqual(shapeProblems(loadShape({ route: '/api/x', root: 'array', fields: { '[]': ['string'] } }), { a: 1 }).map((p) => p.kind), ['root']);
  });
});

// ---------------------------------------------------------------- allow and gap files

describe('wire contract files: allow list and gap list', () => {
  it('allowEntryNeedsReason', () => {
    assert.deepEqual(allowEntryProblems({ route: '/api/overview/meta', field: 'health_grade', reason: 'Overview grade tile, R21 moves it', until: 'R21' }), []);
    assert.deepEqual(allowEntryProblems({ route: '/api/overview/meta', field: 'health_grade', reason: 'Sample gap, recorded in the RC sample batch', until: 'RC' }), []);
    assert.equal(allowEntryProblems({ route: '/api/overview/meta', field: 'health_grade', reason: 'Sample gap, recorded in the RC sample batch', until: 'RX' }).length, 1);
    assert.equal(allowEntryProblems({ route: '/api/overview/meta', field: 'health_grade', until: 'R21' }).length, 1);
    assert.equal(allowEntryProblems({ route: '/api/overview/meta', field: 'health_grade', reason: ' ', until: 'R21' }).length, 1);
    assert.equal(allowEntryProblems({ route: '/api/overview/meta', field: 'health_grade', reason: 'Overview grade tile, R21 moves it' }).length, 1);
    assert.deepEqual(allowEntryProblems({ route: '/api/preview/server', field: '*', reason: 'preview-only server switcher, never on the jar' }), []);
    assert.equal(allowEntryProblems({ route: '/api/preview/server', field: '*', reason: 'preview-only server switcher', until: 'R48' }).length, 1);
    const tree: AllowEntry = { route: '/api/spark/tree', field: 'tree.threads[].children[]', reason: 'Recursive tree, deeper levels not checkable. Writer: SparkCallTrees.java:106.', permanent: 'D26' };
    assert.deepEqual(allowEntryProblems(tree), []);
    assert.equal(allowEntryProblems({ ...tree, until: 'R45' }).length, 1);
    assert.equal(allowEntryProblems({ ...tree, permanent: 'soon' }).length, 1);
    assert.equal(allowEntryProblems({ ...tree, reason: 'Recursive tree, deeper levels not checkable.' }).length, 1);
    assert.equal(allowEntryProblems({ ...tree, field: '*' }).length, 1);
    assert.equal(allowEntryProblems({ route: '/api/preview/server', field: '*', reason: 'preview-only server switcher', permanent: 'D26' }).length, 1);
    assert.deepEqual(loadAllow().flatMap(allowEntryProblems), []);
  });

  it('fixtureGapsFileIsValid', () => {
    const p = path.join(WIRE, 'fixture-gaps.json');
    assert.ok(fs.existsSync(p), 'contracts/wire/fixture-gaps.json is missing');
    const entries = loadGaps();
    assert.deepEqual(entries.flatMap(allowEntryProblems), []);
    assert.deepEqual(entries.filter((e) => e.until !== 'R65').map((e) => `${e.route} ${e.field}`), []);
  });

  it('gapListIsEmpty', () => {
    assert.deepEqual(loadGaps().map((e) => `${e.route} ${e.field}`), []);
  });

  it('gapMatchIsExact', () => {
    const parent: AllowEntry = { route: '/api/x', field: 'a', reason: 'parent gap, nothing more', until: 'R65' };
    assert.equal(gapCovers(parent, '/api/x', 'a'), true);
    assert.equal(gapCovers(parent, '/api/x', 'a.b'), false);
    assert.equal(gapCovers(parent, '/api/x', 'a[].b'), false);
    assert.equal(gapCovers(parent, '/api/y', 'a'), false);
  });

  it('expiredAllowFails', () => {
    const sprints = sprintStatusFromTracker(
      '{ id: "R1", track: "Rulebook", status: "done", note: "x" },\n{ id: "R21", track: "Screen pass", status: "open" },',
    );
    assert.equal(sprints.get('R1'), 'done');
    const expired: AllowEntry = { route: '/api/live', field: 'latest.max_players', reason: 'kept for the gauge until R1', until: 'R1' };
    assert.match(expiryProblem(expired, sprints) ?? '', /until R1, which is done/);
    assert.equal(expiryProblem({ ...expired, until: 'R21' }, sprints), null);
    assert.match(expiryProblem({ ...expired, until: 'R999' }, sprints) ?? '', /not a sprint/);
    // RC is the release checkpoint row: an entry tagged RC is a skip that ends before release, never a forever skip.
    const rcOpen = sprintStatusFromTracker('{ id: "RC", track: "Release", status: "open" },');
    assert.equal(expiryProblem({ ...expired, until: 'RC' }, rcOpen), null);
    const rcDone = sprintStatusFromTracker('{ id: "RC", track: "Release", status: "done" },');
    assert.match(expiryProblem({ ...expired, until: 'RC' }, rcDone) ?? '', /until RC, which is done/);
    const gap: AllowEntry = { route: '/api/x', field: 'a', reason: 'preview lacks a, T14 fills it', until: 'R65' };
    assert.match(expiryProblem(gap, sprintStatusFromTracker('{ id: "R65", track: "Routes", status: "done", note: "x" },')) ?? '', /until R65, which is done/);
  });

  it('everyAllowAndGapEntryIsInDateAgainstTheTracker', { skip: fs.existsSync(TRACKER) ? false : 'the sprint tracker is private and absent here' }, () => {
    const real = sprintStatusFromTracker(fs.readFileSync(TRACKER, 'utf8'));
    const problems = [...loadAllow(), ...loadGaps()].map((e) => expiryProblem(e, real)).filter((p): p is string => p != null);
    assert.deepEqual(problems, []);
  });

  it('noR65AllowEntryIsLeftAndNoR65CloseRetagRemains', () => {
    // The 23 until R65 entries were settled at R65 close. The two jar sample gaps that were kept until RC
    // (/api/live storage.delta_mb_24h, /api/ops-cache join_clinic.entries[].wrong_version) matched nothing in the v3 mock
    // and were deleted with the other stale entries (maintainer decision 4.10, 13 Dec), so they are no longer pinned.
    const R65_CLOSE = 'R65 close (24 Nov)';
    const all = loadAllow();
    assert.deepEqual(all.filter((e) => e.until === 'R65').map((e) => `${e.route} ${e.field}`), [], 'an until R65 allow entry is left');
    assert.deepEqual(all.filter((e) => (e.reason ?? '').includes(R65_CLOSE)).map((e) => `${e.route} ${e.field}`), [], 'an R65 close retag is left');
  });
});

// ---------------------------------------------------------------- write bodies

type WriteRow = { path: string; method: string; fields: string[] };
type DeskWrite = { file: string; method: string; path: string; keys: string[] | null };

function closeOf(src: string, open: number): number {
  let depth = 0;
  let quote = '';
  for (let i = open; i < src.length; i++) {
    const c = src[i]!;
    if (quote) {
      if (c === '\\') i++;
      else if (c === quote) quote = '';
      continue;
    }
    if (c === "'" || c === '"' || c === '`') quote = c;
    else if (c === '(' || c === '{' || c === '[') depth++;
    else if (c === ')' || c === '}' || c === ']') {
      depth--;
      if (depth === 0) return i;
    }
  }
  return -1;
}

function topLevelSplit(text: string): string[] {
  const parts: string[] = [];
  let depth = 0;
  let quote = '';
  let start = 0;
  for (let i = 0; i < text.length; i++) {
    const c = text[i]!;
    if (quote) {
      if (c === '\\') i++;
      else if (c === quote) quote = '';
      continue;
    }
    if (c === "'" || c === '"' || c === '`') quote = c;
    else if (c === '(' || c === '{' || c === '[') depth++;
    else if (c === ')' || c === '}' || c === ']') depth--;
    else if (c === ',' && depth === 0) {
      parts.push(text.slice(start, i));
      start = i + 1;
    }
  }
  parts.push(text.slice(start));
  return parts.map((p) => p.trim()).filter(Boolean);
}

/** The keys of the object literal that is the whole argument; null when the argument is a variable or a call. */
function literalKeys(arg: string): string[] | null {
  const t = arg.trim();
  if (!t.startsWith('{') || closeOf(t, 0) !== t.length - 1) return null;
  const keys: string[] = [];
  for (const entry of topLevelSplit(t.slice(1, -1))) {
    if (entry.startsWith('...')) continue;
    const m = /^(?:'([^']+)'|"([^"]+)"|(\w+))\s*(?::|$)/.exec(entry);
    if (m) keys.push((m[1] ?? m[2] ?? m[3])!);
  }
  return keys;
}

/** Every postJson or putJson call with a quoted path. `keys` is null when the body is not an object literal. */
function deskWrites(src: string, file: string): DeskWrite[] {
  const out: DeskWrite[] = [];
  const re = /\b(postJson|putJson)(?:<[^()]*?>)?\(\s*(?:'([^']+)'|"([^"]+)")\s*(,|\))/g;
  let m: RegExpExecArray | null;
  while ((m = re.exec(src))) {
    const method = m[1] === 'postJson' ? 'POST' : 'PUT';
    const p = (m[2] ?? m[3])!;
    if (m[4] === ')') {
      out.push({ file, method, path: p, keys: [] });
      continue;
    }
    const open = src.indexOf('(', m.index + m[1]!.length);
    const end = closeOf(src, open);
    const args = topLevelSplit(src.slice(open + 1, end));
    out.push({ file, method, path: p, keys: args[1] === undefined ? [] : literalKeys(args[1]) });
  }
  return out;
}

function walk(dir: string, acc: string[] = []): string[] {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) walk(p, acc);
    else if (/\.tsx?$/.test(e.name) && !/\.test\./.test(e.name)) acc.push(p);
  }
  return acc;
}

function writeKeyProblems(calls: DeskWrite[], rows: WriteRow[]): string[] {
  const problems: string[] = [];
  for (const call of calls) {
    if (!call.keys || call.keys.length === 0) continue;
    const id = `${call.method} ${call.path}`;
    const row = rows.find((r) => r.path === call.path && r.method === call.method);
    if (!row) {
      problems.push(`${call.file}: ${id} sends ${call.keys.join(', ')} but writes.json has no row`);
      continue;
    }
    if (row.fields.includes('*')) continue;
    for (const key of call.keys) {
      if (!row.fields.includes(key)) problems.push(`${call.file}: ${id} sends "${key}" and no handler reads it`);
    }
  }
  return problems;
}

describe('wire contract files: write bodies against the handlers', () => {
  const rows = readJson<{ writes: WriteRow[] }>(path.join(WIRE, 'writes.json')).writes;
  const calls = walk(path.join(DESK, 'src')).flatMap((f) => deskWrites(fs.readFileSync(f, 'utf8'), path.relative(DESK, f).replace(/\\/g, '/')));

  it('v3WriteKeysAreRead', () => {
    assert.ok(calls.length >= 40, `the scan saw only ${calls.length} write calls in src`);
    assert.deepEqual(writeKeyProblems(calls, rows), []);
  });

  it('aKeyNoHandlerReadsIsFound', () => {
    const r: WriteRow[] = [{ path: '/api/x', method: 'POST', fields: ['a'] }];
    const sent = deskWrites("postJson('/api/x', { a: 1, b: 2 })", 'f.ts');
    assert.deepEqual(sent, [{ file: 'f.ts', method: 'POST', path: '/api/x', keys: ['a', 'b'] }]);
    assert.equal(writeKeyProblems(sent, r).length, 1);
    assert.equal(writeKeyProblems(sent, [{ ...r[0]!, fields: ['*'] }]).length, 0);
    assert.equal(writeKeyProblems(sent, []).length, 1);
    assert.deepEqual(deskWrites("putJson<Foo>('/api/y', body)", 'f.ts')[0]!.keys, null);
  });

  it('everyWriteRowIsARoute', () => {
    const routes = new Set(
      readJson<{ routes: Array<{ path: string; methods: string[] }> }>(path.join(WIRE, 'routes.json')).routes.flatMap((r) => r.methods.map((m) => `${m} ${r.path}`)),
    );
    for (const row of rows) assert.ok(routes.has(`${row.method} ${row.path}`), `${row.method} ${row.path} is not a route`);
  });
});

// ---------------------------------------------------------------- stale allow entries

const MOCK_DIR = path.join(DESK, 'mock', 'routes');

async function serveMock(handler: ReturnType<typeof createMockHandler>, url: string, referer?: string): Promise<unknown | null> {
  let body = '';
  const res = { statusCode: 0, setHeader() {}, end(b?: string) { body = b ?? ''; } };
  const req = { method: 'GET', url, headers: referer ? { referer } : {}, [Symbol.asyncIterator]: async function* () {} };
  await handler(req as unknown as IncomingMessage, res as unknown as ServerResponse, () => {});
  try {
    return JSON.parse(body);
  } catch {
    return null;
  }
}

function mapsOf(sh: { fields: Record<string, unknown> }, maps: string[]): string[] {
  const paths = Object.keys(sh.fields);
  return maps.filter((m) => paths.filter((p) => p === m || p.endsWith('.' + m)).every((p) => paths.includes(p + '.{*}')));
}

/** Every check line (as contract.test.ts produces them) that the v3 mock files and the served mock answers give, per route. */
async function mockLinesByRoute(): Promise<Map<string, string[]>> {
  const maps = fs.readFileSync(path.join(WIRE, 'maps.txt'), 'utf8').split(/\r?\n/).map((l) => l.trim()).filter((l) => l && !l.startsWith('#'));
  const out = new Map<string, string[]>();
  const add = (route: string, lines: string[]) => out.set(route, [...(out.get(route) ?? []), ...lines]);
  const refs = ['sam_ops', 'ella', 'marlowe', 'watchtower'].map((as) => `http://127.0.0.1:5174/?as=${as}`).concat(['damaged', 'stopped'].map((m) => `http://127.0.0.1:5174/?storage=${m}`));
  for (const f of fs.readdirSync(WIRE).filter((n) => n.endsWith('.shape.json'))) {
    const sh = readJson<{ route: string; fields: Record<string, unknown> }>(path.join(WIRE, f));
    const m = mapsOf(sh, maps);
    const file = path.join(MOCK_DIR, f.replace(/\.shape\.json$/, '.json'));
    if (fs.existsSync(file)) add(sh.route, checkAgainstShape(readJson(file), sh as never, m));
    for (const ref of refs) {
      const served = await serveMock(createMockHandler(), sh.route, ref);
      if (served !== null && typeof served === 'object') add(sh.route, checkAgainstShape(served, sh as never, m));
    }
  }
  return out;
}

describe('wire contract files: stale allow entries', () => {
  it('everyAllowEntryStillCoversALineTheMockSends', async () => {
    const lines = await mockLinesByRoute();
    const stale = loadAllow()
      .filter((e) => !(e.route ?? '').startsWith('/api/preview/'))
      .filter((e) => {
        const fields = (lines.get(e.route ?? '') ?? []).map((l) => /^[a-z]+: (\S+)/.exec(l)?.[1]).filter((f): f is string => f !== undefined);
        return !fields.some((f) => allowCovers(e, e.route!, f));
      })
      .map((e) => `${e.route} ${e.field}`);
    assert.deepEqual(stale, []);
  });
});
