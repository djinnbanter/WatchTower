import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { createMockHandler } from '../scripts/mock-api';
import { failNextDiscovery, setStage8Clock } from '../scripts/mock-stage8';
import { BOARD_HOURLY, ONLINE_NAMES, buildPlayers, buildWeek } from '../scripts/mock-stage8-data';
import { checkAgainstShape } from '../src/api/shape-check';

const here = path.dirname(fileURLToPath(import.meta.url));
const wireDir = path.join(here, '..', '..', '..', 'contracts', 'wire');
const mockDir = path.join(here, '..', 'mock', 'routes');
const maps = fs
  .readFileSync(path.join(wireDir, 'maps.txt'), 'utf8')
  .split(/\r?\n/)
  .map((l) => l.trim())
  .filter((l) => l && !l.startsWith('#'));
const shapeOf = (name: string) => JSON.parse(fs.readFileSync(path.join(wireDir, `${name}.shape.json`), 'utf8'));

type Out = { status: number; body: any; text: string };
type Handler = ReturnType<typeof createMockHandler>;
const seen: string[] = [];

async function call(h: Handler, method: string, url: string, body?: unknown, as = 'ella'): Promise<Out> {
  const out: Out = { status: 0, body: null, text: '' };
  const res = {
    statusCode: 0,
    setHeader() {},
    end(b?: string) {
      out.status = res.statusCode;
      out.text = b ?? '';
    },
  };
  const raw = body === undefined ? [] : [Buffer.from(typeof body === 'string' ? body : JSON.stringify(body))];
  const req = {
    method,
    url,
    headers: { referer: `http://127.0.0.1:5174/?as=${as}` },
    [Symbol.asyncIterator]: async function* () {
      yield* raw;
    },
  };
  await h(req as unknown as IncomingMessage, res as unknown as ServerResponse, () => {});
  seen.push(out.text);
  try {
    out.body = JSON.parse(out.text);
  } catch {
    out.body = null;
  }
  return out;
}

const W = '/api/onboarding/wizard';
const START = '/api/onboarding/discovery/start';
const STATUS = '/api/onboarding/discovery/status';

test('onboarding wizard: only the owner reads or writes it', async () => {
  const h = createMockHandler();
  assert.equal((await call(h, 'GET', W, undefined, 'ella')).status, 200);
  for (const who of ['sam_ops', 'marlowe']) {
    const g = await call(h, 'GET', W, undefined, who);
    assert.equal(g.status, 403, `GET ${who}`);
    const p = await call(h, 'POST', W, { state: { stepId: 'look' } }, who);
    assert.ok(p.status === 403, `POST ${who}`);
  }
});

test('onboarding wizard: the default is a finished record from 31 Oct', async () => {
  const h = createMockHandler();
  const r = await call(h, 'GET', W);
  assert.equal(r.body.saved, true);
  assert.equal(r.body.state.completed, true);
  assert.equal(r.body.state.completedAt, Date.parse('2026-10-31T08:14:00Z'));
  assert.equal(r.body.state.stepId, 'review');
  assert.equal(r.body.state.discovery, 'ok');
  assert.equal(r.body.state.baselineDays, 7);
  assert.deepEqual(checkAgainstShape(r.body, shapeOf('onboarding-wizard'), maps).filter((l) => !l.startsWith('unrecorded')), []);
});

test('onboarding wizard: a record round trips, completedAt is kept, null clears it', async () => {
  const h = createMockHandler();
  const rec = { completed: false, stepId: 'history', completedAt: 1234567, extra: { kept: true } };
  const post = await call(h, 'POST', W, { state: rec });
  assert.deepEqual([post.status, post.body], [200, { ok: true }]);
  const back = await call(h, 'GET', W);
  assert.deepEqual(back.body, { saved: true, state: rec });
  assert.equal(back.body.state.completedAt, 1234567);
  const clear = await call(h, 'POST', W, { state: null });
  assert.deepEqual(clear.body, { ok: true });
  assert.deepEqual((await call(h, 'GET', W)).body, { saved: false });
});

test('onboarding wizard: a record over 16 KB is refused with bad_request', async () => {
  const h = createMockHandler();
  const big = { state: { note: 'x'.repeat(16400) } };
  const r = await call(h, 'POST', W, big);
  assert.equal(r.status, 400);
  assert.equal(r.body.error, 'bad_request');
  assert.ok(String(r.body.message).includes(' '), 'a plain sentence rides along, as ErrorBody sends');
  assert.equal((await call(h, 'GET', W)).body.state.stepId, 'review', 'the old record stays');
});

test('discovery: any signed-in role may start it, a second start is 409 while it runs', async () => {
  let t = 1_000_000;
  setStage8Clock(() => t);
  try {
    const h = createMockHandler();
    const first = await call(h, 'POST', START, {}, 'marlowe');
    assert.equal(first.status, 202);
    assert.equal(first.body.status, 'started');
    assert.equal(first.body.running, true);
    assert.equal(typeof first.body.message, 'string');
    const again = await call(h, 'POST', START, {}, 'sam_ops');
    assert.equal(again.status, 409);
    assert.deepEqual(again.body, { status: 'already_running', running: true });
    t += 6500;
    assert.equal((await call(h, 'GET', STATUS)).body.running, false);
    assert.equal((await call(h, 'POST', START, {}, 'ella')).status, 202, 'a finished run can start again');
  } finally {
    setStage8Clock(null);
  }
});

test('discovery: status walks the seven stages and ends with the counts', async () => {
  let t = 5_000_000;
  setStage8Clock(() => t);
  try {
    const h = createMockHandler();
    const idle = await call(h, 'GET', STATUS);
    assert.equal(idle.body.running, false);
    assert.deepEqual(checkAgainstShape(idle.body, shapeOf('onboarding-discovery-status'), maps), []);
    await call(h, 'POST', START, {});
    const stages: string[] = [];
    for (let i = 0; i < 14; i++) {
      const s = await call(h, 'GET', STATUS);
      assert.deepEqual(checkAgainstShape(s.body, shapeOf('onboarding-discovery-status'), maps), []);
      if (s.body.running) {
        assert.equal(typeof s.body.stage_label, 'string');
        assert.equal(s.body.elapsed_ms, t - 5_000_000);
      }
      if (stages[stages.length - 1] !== s.body.stage) stages.push(s.body.stage);
      t += 500;
    }
    assert.deepEqual(stages, ['window', 'collect', 'analyze', 'enrich', 'write', 'finalize', 'done']);
    const end = await call(h, 'GET', STATUS);
    assert.equal(end.body.running, false);
    assert.equal(end.body.success, true);
    assert.deepEqual(end.body.counts, { logs: 1284, crashes: 3, jars: 146, active_issues: 3 });
    assert.equal(typeof end.body.last_run.duration_ms, 'number');
  } finally {
    setStage8Clock(null);
  }
});

test('discovery: the failure hook stops the next run at analyze with a plain message', async () => {
  let t = 9_000_000;
  setStage8Clock(() => t);
  try {
    const h = createMockHandler();
    failNextDiscovery();
    await call(h, 'POST', START, {});
    t += 8000;
    const s = await call(h, 'GET', STATUS);
    assert.equal(s.body.running, false);
    assert.equal(s.body.success, false);
    assert.equal(s.body.stage, 'analyze');
    assert.match(s.body.message, /^[A-Z][^–—]+\.$/);
    assert.equal(s.body.counts, undefined);
    assert.deepEqual(checkAgainstShape(s.body, shapeOf('onboarding-discovery-status'), maps), []);
    await call(h, 'POST', START, {});
    t += 8000;
    assert.equal((await call(h, 'GET', STATUS)).body.success, true, 'the hook fires once');
  } finally {
    setStage8Clock(null);
  }
});

test('rulebook: the update words are the ones Java sends (ok, skipped, failed)', async () => {
  const h = createMockHandler();
  const get = await call(h, 'GET', '/api/rulebook');
  assert.equal(get.body.update.last_result, 'ok');
  await call(h, 'POST', '/api/settings', { internetUse: { RULEBOOK_UPDATES: true } });
  const check = await call(h, 'POST', '/api/rulebook/update', { action: 'check' });
  assert.equal(check.body.result, 'ok');
  const back = await call(h, 'POST', '/api/rulebook/update', { action: 'rollback' });
  assert.equal(back.body.result, 'ok');
  assert.ok(back.body.last_reason.length > 0, 'the reason is kept');
  for (const bad of ['current', 'rolled_back']) assert.ok(!JSON.stringify([get.body, check.body, back.body]).includes(`"${bad}"`));
});

// ---- the players story --------------------------------------------------------------------------------------

type Sess = { join: string; leave?: string; minutes: number; end_reason?: string };
type WeekP = { name: string; online: boolean; last_seen?: string; total_minutes: number; sessions: Sess[] };
type Dir = {
  known_count: number;
  online_count: number;
  players: Array<{ name: string; online: boolean; ping?: number; dimension?: string; last_seen?: string; playtime_ticks?: number; playtime_hours?: number }>;
  window_stats: { peak_concurrent: number; peak_at: string; player_hours: number; unique_players: number; sessions: Array<{ player: string; join: string; leave?: string; minutes: number; end_reason?: string }> };
};
const r1 = (n: number) => Math.round(n * 10) / 10;

async function story() {
  const h = createMockHandler();
  const dir = (await call(h, 'GET', '/api/players')).body.player_directory as Dir;
  const wk = (await call(h, 'GET', '/api/players/week')).body as { week: any; players: WeekP[]; generated_at: string; days: number };
  return { h, dir, wk };
}

test('players story: 40 known, 27 online of 40, pings and dimensions on the online ones only', async () => {
  const { h, dir } = await story();
  assert.equal(dir.known_count, 40);
  assert.equal(dir.players.length, 40);
  assert.equal(dir.online_count, 27);
  const on = dir.players.filter((p) => p.online);
  assert.deepEqual(on.map((p) => p.name).sort(), [...ONLINE_NAMES].sort());
  assert.equal((await call(h, 'GET', '/api/live')).body.latest.players_online, 27);
  assert.equal((await call(h, 'GET', '/api/live')).body.latest.max_players, 40);
  for (const p of on) {
    assert.ok(p.ping! >= 22 && p.ping! <= 186, p.name);
    assert.match(p.dimension!, /^minecraft:/);
    assert.equal(p.last_seen, undefined, p.name);
  }
  assert.equal(on.filter((p) => p.ping! > 120).length, 2);
  for (const p of dir.players.filter((x) => !x.online)) {
    assert.equal(p.ping, undefined);
    assert.equal(p.dimension, undefined);
    assert.ok(p.last_seen, `${p.name} has a last seen`);
  }
  assert.equal(dir.players.filter((p) => !p.online).length, 13);
  for (const n of ['FridayGuest', 'Halcyon_', 'pinecone']) assert.ok(dir.players.some((p) => p.name === n && !p.online), n);
  for (const p of dir.players) {
    assert.equal(p.playtime_ticks, p.playtime_hours! * 72000, p.name);
  }
  assert.deepEqual(checkAgainstShape({ player_directory: dir }, shapeOf('players'), maps).filter((l) => !l.startsWith('unrecorded')), []);
});

test('players story: the week file has the same 27 open sessions and the tiles recompute from the rows', async () => {
  const { dir, wk } = await story();
  assert.equal(wk.days, 7);
  assert.equal(wk.players.length, 40);
  const online = wk.players.filter((p) => p.online).map((p) => p.name).sort();
  assert.deepEqual(online, dir.players.filter((p) => p.online).map((p) => p.name).sort());
  for (const p of wk.players) {
    const open = p.sessions.filter((s) => s.leave === undefined);
    assert.equal(open.length, p.online ? 1 : 0, p.name);
    for (const s of open) assert.equal(s.end_reason, undefined);
  }
  const real = (p: WeekP) => p.sessions.filter((s) => s.end_reason !== 'turned_away');
  assert.equal(wk.week.unique_players, wk.players.filter((p) => real(p).length > 0).length);
  assert.equal(wk.week.unique_players, 40);
  const minutes = wk.players.reduce((n, p) => n + real(p).reduce((m, s) => m + s.minutes, 0), 0);
  assert.equal(wk.week.total_hours, r1(minutes / 60));
  const ended: Record<string, number> = { left: 0, timed_out: 0, kicked: 0, turned_away: 0 };
  for (const p of wk.players) for (const s of p.sessions) if (s.end_reason) ended[s.end_reason]! += 1;
  assert.deepEqual(wk.week.ended, ended);
  assert.ok(ended.kicked! >= 1 && ended.timed_out! >= 1);
  assert.equal(ended.turned_away, 3);
  for (const p of wk.players) assert.equal(p.total_minutes, r1(real(p).reduce((m, s) => m + s.minutes, 0)), p.name);
  const sorted = [...wk.players].sort((a, b) => b.total_minutes - a.total_minutes || a.name.localeCompare(b.name));
  assert.deepEqual(wk.players.map((p) => p.name), sorted.map((p) => p.name));
  // busiest day: the UTC date with the most distinct players, turned away rows left out
  const perDay = new Map<string, Set<string>>();
  for (const p of wk.players) for (const s of real(p)) for (const d of new Set([s.join.slice(0, 10), (s.leave ?? wk.generated_at).slice(0, 10)])) {
    if (!perDay.has(d)) perDay.set(d, new Set());
    perDay.get(d)!.add(p.name);
  }
  const best = [...perDay.entries()].sort((a, b) => b[1].size - a[1].size || (a[0] < b[0] ? 1 : -1))[0]!;
  assert.equal(wk.week.busiest_day, best[0]);
  for (const p of wk.players.filter((x) => !x.online)) assert.ok(p.last_seen, p.name);
});

test('players story: peak is 31 at 20:40 in both files and the 24 hour window agrees with the week', async () => {
  const { dir, wk } = await story();
  assert.equal(wk.week.peak.count, 31);
  assert.equal(wk.week.peak.at.slice(11, 16), '20:40');
  assert.equal(dir.window_stats.peak_concurrent, 31);
  assert.equal(dir.window_stats.peak_at, wk.week.peak.at);
  const since = Date.parse(wk.generated_at) - 24 * 3600_000;
  const inWindow = wk.players.flatMap((p) => p.sessions.filter((s) => s.end_reason !== 'turned_away' && Date.parse(s.leave ?? wk.generated_at) >= since).map((s) => ({ p: p.name, s })));
  assert.equal(dir.window_stats.unique_players, new Set(inWindow.map((x) => x.p)).size);
  const hours = inWindow.reduce((n, x) => n + (Date.parse(x.s.leave ?? wk.generated_at) - Math.max(since, Date.parse(x.s.join))) / 3600_000, 0);
  assert.ok(Math.abs(dir.window_stats.player_hours - hours) <= 0.1, `${dir.window_stats.player_hours} vs ${hours}`);
  const ws = dir.window_stats.sessions;
  assert.equal(ws.length, 20);
  for (let i = 1; i < ws.length; i++) assert.ok(ws[i - 1]!.join >= ws[i]!.join, 'newest first');
  const events = ws.filter((x) => x.join.startsWith('2026-10-31T21'));
  assert.ok(events.some((e) => e.player === 'FridayGuest' && e.end_reason === 'turned_away' && e.minutes === 0));
});

test('players story: FridayGuest was turned away three times today and visited on Wed 28 Oct', async () => {
  const { wk, h } = await story();
  const fg = wk.players.find((p) => p.name === 'FridayGuest')!;
  const away = fg.sessions.filter((s) => s.end_reason === 'turned_away');
  assert.deepEqual(away.map((s) => s.join.slice(0, 16)), ['2026-10-31T21:06', '2026-10-31T21:09', '2026-10-31T21:12']);
  for (const s of away) assert.deepEqual([s.leave, s.minutes], [s.join, 0]);
  const visit = fg.sessions.filter((s) => s.end_reason !== 'turned_away');
  assert.equal(visit.length, 1);
  assert.deepEqual([visit[0]!.join.slice(0, 16), visit[0]!.leave!.slice(0, 16)], ['2026-10-28T19:40', '2026-10-28T22:40']);
  assert.equal(fg.last_seen, '2026-10-31T21:12:00Z');
  const ops = (await call(h, 'GET', '/api/ops-cache')).body;
  const e = ops.join_clinic.entries[0];
  assert.equal(e.player, 'FridayGuest');
  assert.match(e.reason, /turned away 3 times today/i);
  assert.deepEqual(e.wrong_version, [
    { mod_id: 'supplementaries', server_version: '3.1.10', client_version: '3.0.4' },
    { mod_id: 'moonlight', server_version: '2.13.4', client_version: '2.11.0' },
  ]);
  assert.deepEqual([e.missing, e.extra], [[], []]);
});

test('players story: Halcyon_, Bramblewick and pinecone match the evening list', async () => {
  const { wk } = await story();
  const by = (n: string) => wk.players.find((p) => p.name === n)!;
  const hal = by('Halcyon_').sessions.at(-1)!;
  assert.deepEqual([hal.join.slice(11, 16), hal.leave!.slice(11, 16), hal.minutes], ['19:13', '21:44', 151]);
  const bw = by('Bramblewick').sessions.slice(-2);
  assert.deepEqual([bw[0]!.end_reason, bw[0]!.leave!.slice(11, 16), bw[0]!.minutes], ['timed_out', '21:39', 101]);
  assert.equal(bw[1]!.join.slice(11, 16), '21:42');
  assert.equal(bw[1]!.leave, undefined);
  const pc = by('pinecone').sessions.at(-1)!;
  assert.deepEqual([pc.join.slice(11, 16), pc.leave!.slice(11, 16)], ['20:36', '20:58']);
  assert.equal(by('Pellucid').sessions.at(-1)!.join.slice(11, 16), '21:32');
});

test('players story: the samples serve the board hourly player counts', async () => {
  const { h } = await story();
  const day = (await call(h, 'GET', '/api/samples?hours=24&max_points=2000')).body;
  const pts = day.players as Array<{ t: string; v: number }>;
  assert.equal(pts.length, 22, 'hours 22 and 23 have no points yet');
  assert.deepEqual(pts.map((p) => p.v), BOARD_HOURLY.slice(0, 22));
  assert.equal(BOARD_HOURLY.length, 24);
  assert.deepEqual(BOARD_HOURLY.slice(22), [0, 0]);
  pts.forEach((p, i) => assert.equal(Number(p.t.slice(11, 13)), i));
  assert.equal(pts.at(-1)!.v, 27);
  assert.equal(Math.max(...pts.map((p) => p.v)), 31);
  const hour = (await call(h, 'GET', '/api/samples?minutes=60&max_points=2000')).body;
  assert.equal(hour.players.length, 60, 'the one hour read keeps its minute points');
  assert.equal(hour.players.at(-1).v, 27);
});

test('mock files match the builders and carry no em or en dashes', async () => {
  const read = (n: string) => JSON.parse(fs.readFileSync(path.join(mockDir, n), 'utf8'));
  assert.deepEqual(read('players.json'), buildPlayers());
  assert.deepEqual(read('players-week.json'), buildWeek());
  const bad = /[–—]/;
  for (const t of seen) assert.ok(!bad.test(t), t.slice(0, 80));
  for (const f of ['players.json', 'players-week.json', 'samples.json', 'ops-cache.json']) {
    assert.ok(!bad.test(fs.readFileSync(path.join(mockDir, f), 'utf8')), f);
  }
  for (const f of ['mock-stage8.ts', 'mock-stage8-data.ts']) assert.ok(!bad.test(fs.readFileSync(path.join(here, '..', 'scripts', f), 'utf8')), f);
});

test('players story: a sweep of the real visits peaks at exactly 31 at 20:40 and never goes above it', async () => {
  const { wk, dir } = await story();
  const ev: Array<[number, number]> = [];
  for (const p of wk.players) {
    for (const s of p.sessions) {
      if (s.end_reason === 'turned_away') continue;
      ev.push([Date.parse(s.join), 1]);
      if (s.leave !== undefined) ev.push([Date.parse(s.leave), -1]);
    }
  }
  ev.sort((a, b) => a[0] - b[0] || a[1] - b[1]);
  let now = 0;
  let best = 0;
  let bestAt = 0;
  for (const [t, d] of ev) {
    now += d;
    if (now > best) [best, bestAt] = [now, t];
  }
  assert.equal(best, 31);
  assert.equal(new Date(bestAt).toISOString().slice(0, 16), '2026-10-31T20:40');
  assert.equal(now, 27, 'the sweep ends on the 27 who are on now');
  assert.equal(wk.week.peak.count, best);
  assert.equal(dir.window_stats.peak_concurrent, best);
  assert.equal(Date.parse(wk.week.peak.at), bestAt);
  assert.equal(Date.parse(dir.window_stats.peak_at), bestAt);
});

test('avatar: player heads are off in the story, so every head is 403 turned_off as Java sends it', async () => {
  const h = createMockHandler();
  const r = await call(h, 'GET', '/api/avatar/951cbcc4-f724-455e-a529-b9278e842f6a');
  assert.equal(r.status, 403);
  assert.equal(r.body.error, 'turned_off');
});
