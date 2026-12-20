import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireIssuesPeek, WireLive, WireOpsCache, WireRulebookLimits, WireSamples } from '../src/api/wire.gen';
import { buildLiveView, cardAxis, pickThree, readingsFor } from '../src/pages/live/view';

const read = (p: string) => JSON.parse(readFileSync(new URL(`../mock/routes/${p}`, import.meta.url), 'utf8'));
const live = read('live.json') as WireLive;
const samples = read('samples.json') as WireSamples;
const ops = read('ops-cache.json') as WireOpsCache;
const limits = read('rulebook-limits.json') as WireRulebookLimits;
const peek = read('issues-peek.json') as WireIssuesPeek;
const NOW = Date.parse('2026-10-31T21:45:30Z');

const build = (over: Record<string, unknown> = {}) =>
  buildLiveView({ live, samples, ops, limits, peek, windowId: '1h', customRange: null, clockMs: NOW, ...over } as never, 'UTC');

test('climbing time comes from the lag incident (issues peek time), not from the series', () => {
  const v = build();
  assert.equal(v.headline.climbingSince, '20:58');
  assert.match(v.headline.subtitle, /^It started climbing at 20:58\. TPS is 18\.8, with 27 of 40 players on\.$/);
});

test('a resolved lag incident does not supply the time', () => {
  const resolved = { ...peek, lag_issues: peek.lag_issues.map((l) => ({ ...l, resolved: true })) };
  const v = build({ peek: resolved });
  assert.notEqual(v.headline.climbingSince, '20:58');
});

test('no peek and no crossing in the samples: no climbing sentence', () => {
  const calm = { ...live, latest: { ...live.latest, mspt: 30, tps: 20 } } as WireLive;
  const v = build({ live: calm, peek: undefined });
  assert.equal(v.headline.climbingSince, undefined);
  assert.equal(v.headline.title, 'Tick time is 30 ms, within the 50 ms budget.');
  assert.ok(!/climbing/.test(v.headline.subtitle));
});

test('answer line: calm, near budget, over budget', () => {
  const at = (mspt: number, tps: number) =>
    build({ live: { ...live, latest: { ...live.latest, mspt, tps } }, peek: undefined }).headline;
  assert.equal(at(30, 20).title, 'Tick time is 30 ms, within the 50 ms budget.');
  assert.equal(at(44, 20).title, 'Tick time is 44 ms, near the 50 ms budget.');
  assert.equal(at(52, 18.8).title, 'Tick time is 52 ms, over the 50 ms budget.');
});

test('pregen aria strings match the board', () => {
  const [a, b] = build().worldJobs;
  assert.equal(`${a!.name} ${a!.pct.toFixed(1)}% done, ${a!.etaText}`, 'Chunky 43.5% done, About 7 days 8 hours left');
  assert.equal(`${b!.name} ${b!.pct.toFixed(1)}% done, ${b!.etaText}`, 'Distant Horizons 21.8% done, About 5 hours 12 minutes left');
});

test('main chart axes: tick time pinned at 60 or the next ten, players at max players', () => {
  const v = build();
  assert.equal(v.tickMax, 60);
  assert.equal(v.playersMax, 40);
  const hot = { ...samples, mspt: samples.mspt!.map((p, i, a) => (i === a.length - 1 ? { ...p, v: 95, avg: 95, max: 95 } : p)) } as WireSamples;
  const spike = build({ samples: hot });
  assert.ok(spike.tickMax >= 95 && spike.tickMax % 10 === 0);
});

test('cardAxis: tps 15 to 21, percent 0 to 100, limit line sets the top, free space steps by ten', () => {
  assert.deepEqual(cardAxis('tps', [19, 20, 18.8]), { lo: 15, hi: 21 });
  assert.deepEqual(cardAxis('tps', [12, 20]), { lo: 12, hi: 21 });
  assert.deepEqual(cardAxis('percent', [10, 44]), { lo: 0, hi: 100 });
  assert.deepEqual(cardAxis('zero', [6, 10.4], 14), { lo: 0, hi: 14 });
  assert.deepEqual(cardAxis('zero', [6, 16], 14), { lo: 0, hi: 20 });
  assert.deepEqual(cardAxis('zero', [0.2, 1.2]), { lo: 0, hi: 2 });
  assert.deepEqual(cardAxis('free', [387, 401]), { lo: 380, hi: 410 });
  assert.deepEqual(cardAxis('zero', []), { lo: 0, hi: 1 });
});

test('pickThree gives first, middle, last and tolerates short lists', () => {
  assert.deepEqual(pickThree(['a', 'b', 'c', 'd', 'e']), ['a', 'c', 'e']);
  assert.deepEqual(pickThree(['a', 'b']), ['a', '', 'b']);
  assert.deepEqual(pickThree([]), ['', '', '']);
});

test('readingsFor returns seven evenly spaced readings with the last one as now', () => {
  const rows = Array.from({ length: 61 }, (_, i) => ({ t: `t${i}`, mspt: i, players: i % 5 }));
  const r = readingsFor(rows);
  assert.equal(r.length, 7);
  assert.equal(r[0]!.t, 't0');
  assert.equal(r[6]!.t, 'now');
  assert.equal(r[6]!.tick, '60 ms');
  assert.equal(readingsFor(rows.slice(0, 3)).length, 3);
});

test('cards carry axis and three x labels, no NaN', () => {
  const v = build();
  for (const c of [...v.serverCards, ...v.hostCards]) {
    assert.ok(Number.isFinite(c.axis.lo) && Number.isFinite(c.axis.hi) && c.axis.hi > c.axis.lo, c.id);
    assert.equal(c.xLabels.length, 3, c.id);
  }
  assert.deepEqual(v.serverCards[0]!.axis, { lo: 15, hi: 21 });
});
