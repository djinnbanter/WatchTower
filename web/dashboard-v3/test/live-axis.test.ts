import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { replaceEqualDeep } from '@tanstack/react-query';
import { createMockHandler } from '../scripts/mock-api';
import type { WireLive, WireOpsCache, WireRulebookLimits, WireSamples } from '../src/api/wire.gen';
import { shapeTickPlayersRows } from '../src/pages/live/tickPlayers';
import {
  axisStepMs,
  bandPath,
  domainFor,
  memoLast,
  nearestRow,
  quantiseNow,
  readPoint,
  timeLine,
  timeTicks,
  xAt,
  type TimeAxis,
} from '../src/pages/live/timeAxis';
import { buildLiveView } from '../src/pages/live/view';

const here = path.dirname(fileURLToPath(import.meta.url));
const read = (p: string) => JSON.parse(readFileSync(path.join(here, '..', 'mock', p), 'utf8'));
const live = read('routes/live.json') as WireLive;
const samples = read('routes/samples.json') as WireSamples;
const ops = read('routes/ops-cache.json') as WireOpsCache;
const limits = read('routes/rulebook-limits.json') as WireRulebookLimits;
const amp = read('fixtures/amp-live-history.json') as { _end: string; series: Record<string, Array<{ t: string; v: number; avg: number; max: number }>> };

const NOW = Date.parse('2026-10-31T21:45:30Z');
const base = { windowId: '1h' as const, customRange: null };

// ---- the adapter: avg for the line, max as a band, raw points as before ----

test('readPoint uses avg when the server bucketed, v when it did not, and keeps max only above the line', () => {
  assert.deepEqual(readPoint({ t: '2026-12-14T10:00:00Z', avg: 5, max: 9, v: 4 }), { ms: Date.parse('2026-12-14T10:00:00Z'), value: 5, max: 9 });
  assert.deepEqual(readPoint({ t: '2026-12-14T10:00:00Z', v: 4 }), { ms: Date.parse('2026-12-14T10:00:00Z'), value: 4 });
  assert.deepEqual(readPoint({ t: '2026-12-14T10:00:00Z', avg: 5, max: 5 }), { ms: Date.parse('2026-12-14T10:00:00Z'), value: 5 });
  assert.equal(readPoint({ t: 'nope', v: 1 }), null);
  assert.equal(readPoint({ t: '2026-12-14T10:00:00Z' }), null);
  assert.equal(readPoint(null), null);
});

test('raw points still draw: no peaks, rows carry the time', () => {
  const v = buildLiveView({ live, samples, ops, limits, ...base, clockMs: NOW }, 'UTC');
  const tps = v.serverCards.find((c) => c.id === 'tps')!;
  assert.ok(tps.rows.length > 20);
  assert.ok(tps.rows.every((r) => typeof r.ms === 'number'));
  assert.ok(v.serverCards.every((c) => !c.hasPeaks));
  assert.ok(v.mainRows.every((r) => !('mspt_max' in r)));
});

test('bucketed points: avg is the line, max rides along and the card says it has peaks', () => {
  const end = Date.parse(amp._end);
  const bucketed = Object.fromEntries(Object.entries(amp.series).map(([k, list]) => [k, list])) as unknown as WireSamples;
  const v = buildLiveView({ samples: bucketed, ...base }, 'UTC');
  // No clock was given and the view still anchors on the newest bucket.
  assert.equal(v.dataMaxMs, Math.max(...amp.series.mspt!.map((p) => Date.parse(p.t))));
  assert.ok(v.dataMaxMs! <= end);
  const last = amp.series.mspt!.at(-1)!;
  assert.equal(v.mainRows.at(-1)!.mspt, last.avg);
  const peakRow = v.mainRows.find((r) => typeof r.mspt_max === 'number');
  assert.ok(peakRow, 'some bucket has a peak above its average');
  assert.ok((peakRow!.mspt_max as number) > (peakRow!.mspt as number));
  const cpu = v.serverCards.find((c) => c.id === 'cpu')!;
  assert.equal(cpu.hasPeaks, true);
  const shaped = shapeTickPlayersRows(v.mainRows).find((p) => p.msptBand !== null)!;
  assert.ok(shaped.msptBand![1] > shaped.msptBand![0]);
});

// ---- time axis ----

const liveAxis: TimeAxis = { spanMs: 3_600_000, live: true, fixed: null, dataEndMs: 1_000_000_000_000 };

test('live domain slides with the clock and never runs more than the lead past the newest reading', () => {
  const end = liveAxis.dataEndMs!;
  assert.deepEqual(domainFor(liveAxis, end - 20_000), [end - 3_600_000, end]);
  assert.deepEqual(domainFor(liveAxis, end + 5_000), [end + 5_000 - 3_600_000, end + 5_000]);
  assert.deepEqual(domainFor(liveAxis, end + 600_000), [end + 12_000 - 3_600_000, end + 12_000]);
});

test('a paused or history window stays on its newest reading, a custom range stays on its range', () => {
  const end = liveAxis.dataEndMs!;
  assert.deepEqual(domainFor({ ...liveAxis, live: false }, end + 600_000), [end - 3_600_000, end]);
  assert.deepEqual(domainFor({ spanMs: 1, live: false, fixed: [10, 20], dataEndMs: 99 }, 5_000), [10, 20]);
});

test('the view hands the charts an axis and no clock', () => {
  const v = buildLiveView({ live, samples, ops, limits, ...base }, 'UTC');
  assert.equal(v.timeAxis.live, true);
  assert.equal(v.timeAxis.spanMs, 3_600_000);
  assert.equal(v.timeAxis.fixed, null);
  const custom = buildLiveView({ live, samples, ops, limits, windowId: '1h', customRange: { startMs: 1000, endMs: 5000 } }, 'UTC');
  assert.deepEqual(custom.timeAxis.fixed, [1000, 5000]);
  assert.equal(custom.timeAxis.live, false);
  const day = buildLiveView({ live, samples, ops, limits, windowId: '24h', customRange: null }, 'UTC');
  assert.equal(day.timeAxis.live, false);
});

test('a minute of 1 s clock ticks moves a 1 h chart a handful of times, not sixty', () => {
  const step = axisStepMs(3_600_000);
  assert.ok(step >= 5_000);
  const seen = new Set<number>();
  const t0 = 1_700_000_000_000;
  for (let s = 0; s < 60; s++) seen.add(quantiseNow(t0 + s * 1000, step));
  assert.ok(seen.size <= Math.ceil(60_000 / step) + 1, `saw ${seen.size} distinct edges`);
  assert.ok(seen.size < 60);
  assert.equal(axisStepMs(60_000), 2_000);
  assert.equal(axisStepMs(86_400_000 * 30), 30_000);
});

test('adding a reading moves no other point', () => {
  const domain: [number, number] = [0, 600_000];
  const box = { lo: 0, hi: 100, width: 600, height: 140 };
  const rows = Array.from({ length: 10 }, (_, i) => ({ t: String(i), ms: i * 50_000, v: 10 + i }));
  const before = timeLine(rows, 'v', domain, box).line.split(' ');
  const after = timeLine([...rows, { t: 'x', ms: 500_000 + 1000, v: 50 }], 'v', domain, box).line.split(' ');
  assert.deepEqual(after.slice(0, before.length), before);
  assert.equal(xAt(300_000, domain, 600), 300);
});

test('ticks sit on round times and the same ones survive a small slide', () => {
  const lo = Date.parse('2026-10-31T20:46:00Z');
  const a = timeTicks([lo, lo + 3_600_000], 5);
  const b = timeTicks([lo + 7_000, lo + 3_607_000], 5);
  assert.ok(a.length >= 3 && a.length <= 8);
  assert.ok(a.every((t) => t % 60_000 === 0));
  const shared = a.filter((t) => b.includes(t));
  assert.ok(shared.length >= a.length - 1);
});

test('nearestRow finds the closest reading by time', () => {
  const rows = [{ t: 'a', ms: 0 }, { t: 'b', ms: 100 }, { t: 'c', ms: 400 }];
  assert.equal(nearestRow(rows, 90), 1);
  assert.equal(nearestRow(rows, 300), 2);
  assert.equal(nearestRow(rows, -50), 0);
  assert.equal(nearestRow([], 5), -1);
});

test('bandPath is empty without peaks and a closed shape with them', () => {
  const domain: [number, number] = [0, 100];
  const box = { lo: 0, hi: 50, width: 100, height: 50 };
  assert.equal(bandPath([{ t: 'a', ms: 0, v: 5 }], 'v', domain, box), '');
  const d = bandPath([{ t: 'a', ms: 0, v: 5, v_max: 9 }, { t: 'b', ms: 50, v: 6, v_max: 6 }], 'v', domain, box);
  assert.ok(d.startsWith('M') && d.endsWith('Z'));
});

// ---- memo stability: an unrelated refetch redraws nothing ----

test('memoLast returns the same result for the same inputs and a new one when an input changes', () => {
  let calls = 0;
  const f = memoLast((a: number[], n: number) => {
    calls += 1;
    return a.map((x) => x * n);
  });
  const arr = [1, 2];
  const r1 = f(arr, 2);
  assert.equal(f(arr, 2), r1);
  assert.equal(calls, 1);
  assert.notEqual(f(arr, 3), r1);
  assert.equal(calls, 2);
});

test('rebuilding the view after an unrelated refetch keeps every chart row array and axis as the same object', () => {
  const first = buildLiveView({ live, samples, ops, limits, ...base }, 'UTC');
  const nextOps = { ...ops, generated_at: 'changed' } as WireOpsCache;
  const second = buildLiveView({ live, samples, ops: nextOps, limits, ...base }, 'UTC');
  const shared = replaceEqualDeep(first, second);
  assert.equal(shared.mainRows, first.mainRows);
  assert.equal(shared.timeAxis, first.timeAxis);
  shared.serverCards.forEach((c, i) => assert.equal(c, first.serverCards[i]));
  shared.hostCards.forEach((c, i) => assert.equal(c, first.hostCards[i]));
});

test('the same inputs a second apart build the same view, because the view reads no clock', () => {
  const a = buildLiveView({ live, samples, ops, limits, ...base }, 'UTC');
  const b = buildLiveView({ live, samples, ops, limits, ...base }, 'UTC');
  assert.deepEqual(a, b);
});

// ---- the Disk slot (A4) ----

const noActivity = (() => {
  const l = JSON.parse(JSON.stringify(live)) as WireLive & { disk_write_latency_ms?: number };
  delete l.disk_io;
  l.latest = { ...l.latest, disk_use_pct: 12, disk_free_gb: 149.9, disk_total_gb: 176.6 };
  l.disk_write_latency_ms = 4.2;
  return l;
})();
const noActivitySamples = (() => {
  const s = JSON.parse(JSON.stringify(samples)) as Record<string, unknown>;
  delete s.disk_read_mb_s;
  delete s.disk_write_mb_s;
  s.disk_use_pct = (s.disk_use_pct as Array<{ t: string; v: number }>).map((p) => ({ ...p, v: 12 }));
  return s as unknown as WireSamples;
})();

test('no disk activity: the Disk slot shows space, free GB and write latency', () => {
  const v = buildLiveView({ live: noActivity, samples: noActivitySamples, ops, limits, ...base }, 'UTC');
  const ids = v.hostCards.map((c) => c.id);
  assert.deepEqual(ids, ['disk_space', 'network', 'temperature']);
  const disk = v.hostCards[0]!;
  assert.equal(disk.label, 'Disk space');
  assert.equal(disk.nowText, '12% used');
  assert.equal(disk.unavailableReason, undefined);
  assert.match(disk.keyNote ?? '', /149\.9 GB free of 176\.6 GB/);
  assert.match(disk.keyNote ?? '', /writes take 4\.2 ms/);
  assert.equal(disk.budget?.label, '85% limit');
  assert.equal(disk.warn, false);
  assert.equal(disk.axis.hi, 100);
});

test('disk space over the warning line flags the card', () => {
  const full = JSON.parse(JSON.stringify(noActivity)) as WireLive;
  full.latest = { ...full.latest, disk_use_pct: 91, disk_free_gb: 15.9 };
  const v = buildLiveView({ live: full, samples: noActivitySamples, ops, limits, ...base }, 'UTC');
  const disk = v.hostCards[0]!;
  assert.equal(disk.warn, true);
  assert.equal(disk.flag, 'Almost full');
});

test('disk activity present: the Disk slot stays activity, space stays in its own card, latency is a small fact', () => {
  const v = buildLiveView({ live, samples, ops, limits, ...base }, 'UTC');
  assert.deepEqual(v.hostCards.map((c) => c.id), ['disk_io', 'network', 'temperature', 'disk_free']);
  assert.match(v.hostCards[0]!.keyNote ?? '', /writes take 1\.8 ms/); // from disk_io.write_await_ms in the mock
});

test('write latency from the new top-level field wins over the old disk_io one', () => {
  const l = { ...live, disk_write_latency_ms: 7.5 } as WireLive;
  const v = buildLiveView({ live: l, samples, ops, limits, ...base }, 'UTC');
  assert.match(v.hostCards[0]!.keyNote ?? '', /writes take 7\.5 ms/);
});

test('latency alone, with no device and no space numbers, is still shown', () => {
  const l = { disk_write_latency_ms: 3.1 } as unknown as WireLive;
  const v = buildLiveView({ live: l, samples: noActivitySamples, ops, limits, ...base }, 'UTC');
  assert.match(v.hostCards[0]!.keyNote ?? '', /writes take 3\.1 ms/);
});

// ---- the mock states ----

function call(url: string, referer: string) {
  const out = { status: 0, body: '' };
  const res = {
    statusCode: 0,
    setHeader() {},
    end(b?: string) {
      out.status = res.statusCode;
      out.body = b ?? '';
    },
  };
  const req = { method: 'GET', url, headers: { referer }, [Symbol.asyncIterator]: async function* () {} };
  const handler = createMockHandler(path.join(here, '..', 'mock', 'routes'));
  return (async () => {
    await handler(req as unknown as IncomingMessage, res as unknown as ServerResponse, () => {});
    for (let i = 0; i < 50 && out.status === 0; i++) await new Promise((r) => setTimeout(r, 2));
    return { status: out.status, json: JSON.parse(out.body) };
  })();
}

test('?disk=space serves the AMP host: no activity, 12% of 176.6 GB used, write latency only', async () => {
  const ref = 'http://127.0.0.1:5175/?as=sam_ops&disk=space';
  const l = (await call('/api/live', ref)).json;
  assert.equal(l.disk_io, undefined);
  assert.equal(l.latest.disk_use_pct, 12);
  assert.equal(l.latest.disk_free_gb, 149.9);
  assert.equal(l.latest.disk_total_gb, 176.6);
  assert.equal(l.disk_write_latency_ms, 4.2);
  const s = (await call('/api/samples?minutes=60&max_points=420', ref)).json;
  assert.equal(s.disk_read_mb_s, undefined);
  assert.ok(s.disk_use_pct.every((p: { v: number }) => p.v === 12));
  const v = buildLiveView({ live: l, samples: s, ops, limits, ...base }, 'UTC');
  assert.equal(v.hostCards[0]!.id, 'disk_space');
  // And ?disk=activity switches back.
  const back = (await call('/api/live', 'http://127.0.0.1:5175/?as=sam_ops&disk=activity')).json;
  assert.ok(back.disk_io);
});

test('?history=amp serves 10 s and 30 s buckets with avg and max, ending now', async () => {
  const ref = 'http://127.0.0.1:5175/?as=sam_ops&history=amp';
  const s = (await call('/api/samples?minutes=60&max_points=420', ref)).json;
  const last = s.mspt.at(-1);
  assert.ok(Math.abs(Date.parse(last.t) - Date.now()) < 15_000);
  assert.ok('avg' in last && 'max' in last && last.v === last.avg);
  assert.equal(Date.parse(s.mspt[1].t) - Date.parse(s.mspt[0].t), 10_000);
  assert.equal(Date.parse(s.mem_used_gb[1].t) - Date.parse(s.mem_used_gb[0].t), 30_000);
  assert.equal(s.disk_read_mb_s, undefined);
  assert.equal(s.bucket_sec, 10);
});

// ---- the card chart draws from time, not from position (server render, no browser needed) ----

test('CardChart draws a line, a faint band and round-time labels from bucketed history', async () => {
  const { createElement } = await import('react');
  const { renderToString } = await import('react-dom/server');
  const { CardChart } = await import('../src/pages/live/CardChart');
  const bucketed = amp.series as unknown as WireSamples;
  const v = buildLiveView({ samples: bucketed, ...base }, 'UTC');
  const cpu = v.serverCards.find((c) => c.id === 'cpu')!;
  const html = renderToString(createElement(CardChart, { card: cpu, axis: v.timeAxis, timeZone: 'UTC' }));
  assert.match(html, /<polyline[^>]*lv-plot-line/);
  assert.match(html, /lv-plot-band/);
  assert.match(html, /lv-xaxis-card/);
  assert.match(html, /\d\d:\d\d/);
});
