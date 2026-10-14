import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  LIVE_CHART_MAX_POINTS,
  LIVE_LONG_IDS,
  LIVE_PRESET_MS,
  LIVE_PRESETS,
  LIVE_SLIDE_IDS,
  LIVE_SLIDE_LEAD_MS,
  canSlideLive,
  downsampleTimeBuckets,
  liveChartMaxPoints,
  mapChannel,
  mapGaugeField,
  mapOpsSignals,
  resolveChartWindow,
  sliceAndBucket,
  sliceDatedRows,
} from './live-buckets.ts';

describe('presets', () => {
  it('lists seven chips with shipping spans', () => {
    assert.equal(LIVE_CHART_MAX_POINTS, 420);
    assert.equal(LIVE_SLIDE_LEAD_MS, 12_000);
    assert.deepEqual(
      LIVE_PRESETS.map((p) => p.id),
      ['5m', '15m', '1h', '6h', '24h', '7d', '30d'],
    );
    assert.equal(LIVE_PRESET_MS['5m'], 5 * 60_000);
    assert.equal(LIVE_PRESET_MS['15m'], 15 * 60_000);
    assert.equal(LIVE_PRESET_MS['1h'], 60 * 60_000);
    assert.equal(LIVE_PRESET_MS['6h'], 6 * 60 * 60_000);
    assert.equal(LIVE_PRESET_MS['24h'], 24 * 60 * 60_000);
    assert.equal(LIVE_PRESET_MS['7d'], 7 * 24 * 60 * 60_000);
    assert.equal(LIVE_PRESET_MS['30d'], 30 * 24 * 60 * 60_000);
    assert.deepEqual([...LIVE_SLIDE_IDS], ['5m', '15m', '1h']);
    assert.ok(!LIVE_LONG_IDS.includes('1h'));
    assert.ok(LIVE_LONG_IDS.includes('6h'));
  });
});

describe('canSlideLive', () => {
  it('allows slide only for 5m/15m/1h when live is on', () => {
    assert.equal(canSlideLive('5m', true), true);
    assert.equal(canSlideLive('15m', true), true);
    assert.equal(canSlideLive('1h', true), true);
    assert.equal(canSlideLive('5m', false), false);
    assert.equal(canSlideLive('6h', true), false);
    assert.equal(canSlideLive('24h', true), false);
    assert.equal(canSlideLive('7d', true), false);
    assert.equal(canSlideLive('30d', true), false);
    assert.equal(canSlideLive('custom', true), false);
    assert.equal(canSlideLive('custom', false), false);
  });
});

function denseRows(count: number, startMs: number, stepMs: number) {
  return Array.from({ length: count }, (_, i) => ({
    date: new Date(startMs + i * stepMs),
    i,
  }));
}

function medianGap(rows: { date: Date }[]): number {
  const gaps: number[] = [];
  for (let i = 1; i < rows.length; i++) {
    gaps.push(rows[i]!.date.getTime() - rows[i - 1]!.date.getTime());
  }
  gaps.sort((a, b) => a - b);
  return gaps[Math.floor(gaps.length / 2)] ?? 0;
}

describe('downsampleTimeBuckets', () => {
  it('passes through when at or under the cap', () => {
    const rows = denseRows(10, 0, 1000);
    const out = downsampleTimeBuckets(rows, 420, 0, 10_000);
    assert.equal(out.length, 10);
  });

  it('caps 5000 points over 30d at 420', () => {
    const start = Date.parse('2026-07-01T00:00:00Z');
    const step = (30 * 24 * 60 * 60 * 1000) / 4999;
    const rows = denseRows(5000, start, step);
    const end = rows[rows.length - 1]!.date.getTime();
    const out = downsampleTimeBuckets(rows, LIVE_CHART_MAX_POINTS, start, end);
    assert.ok(out.length <= LIVE_CHART_MAX_POINTS);
    assert.ok(out.length > 100);
    assert.equal(out[0]!.date.getTime(), start);
    assert.equal(out[out.length - 1]!.date.getTime(), end);
  });

  it('keeps 5m finer than 30d on the same dense series', () => {
    const end = Date.parse('2026-08-01T00:00:00Z');
    const start30 = end - 30 * 24 * 60 * 60 * 1000;
    const step = 60_000;
    const count = Math.floor((end - start30) / step) + 1;
    const rows = denseRows(count, start30, step);
    const fiveStart = end - 5 * 60_000;
    const sampled5 = downsampleTimeBuckets(rows, LIVE_CHART_MAX_POINTS, fiveStart, end);
    const sampled30 = downsampleTimeBuckets(rows, LIVE_CHART_MAX_POINTS, start30, end);
    assert.ok(sampled5.length > 1 && sampled30.length > 1);
    assert.ok(
      medianGap(sampled5) < medianGap(sampled30),
      `5m gap ${medianGap(sampled5)} should be < 30d gap ${medianGap(sampled30)}`,
    );
  });
});

const t0 = Date.parse('2026-08-01T12:00:00Z');
const rows1h = denseRows(61, t0, 60_000); // 12:00 .. 13:00

describe('resolveChartWindow', () => {
  it('returns null for empty rows', () => {
    assert.equal(
      resolveChartWindow({
        rows: [],
        windowId: '1h',
        customRange: null,
        liveOn: false,
        clockMs: t0,
      }),
      null,
    );
  });

  it('pins 1h to last sample without 60s snap', () => {
    const tip = t0 + 60 * 60_000;
    const w = resolveChartWindow({
      rows: rows1h,
      windowId: '1h',
      customRange: null,
      liveOn: false,
      clockMs: tip + 30_000,
    });
    assert.ok(w);
    assert.equal(w!.end.getTime(), tip);
    assert.equal(w!.start.getTime(), tip - LIVE_PRESET_MS['1h']);
  });

  it('quantizes 24h pin to 60s without clipping the tip', () => {
    const start = Date.parse('2026-07-31T12:00:05Z');
    const end = Date.parse('2026-08-01T12:00:05Z');
    const rows = [{ date: new Date(start) }, { date: new Date(end) }];
    const w = resolveChartWindow({
      rows,
      windowId: '24h',
      customRange: null,
      liveOn: false,
      clockMs: end,
    });
    assert.ok(w);
    assert.ok(w!.end.getTime() >= end);
    assert.equal(w!.end.getTime() % 60_000, 0);
  });

  it('slides 5m with a 12s lead cap', () => {
    const start = Date.parse('2026-08-01T12:55:00Z');
    const tip = Date.parse('2026-08-01T13:00:00Z');
    const rows = [{ date: new Date(start) }, { date: new Date(tip) }];
    const w = resolveChartWindow({
      rows,
      windowId: '5m',
      customRange: null,
      liveOn: true,
      clockMs: tip + 60_000,
    });
    assert.ok(w);
    assert.equal(w!.end.getTime(), tip + 12_000);
    assert.equal(w!.start.getTime(), w!.end.getTime() - LIVE_PRESET_MS['5m']);
  });

  it('ignores liveOn for 24h and for custom', () => {
    const tip = t0 + 60 * 60_000;
    const pinned = resolveChartWindow({
      rows: rows1h,
      windowId: '24h',
      customRange: null,
      liveOn: true,
      clockMs: tip + 60_000,
    });
    assert.ok(pinned);
    assert.ok(pinned!.end.getTime() <= tip + 60_000);
    assert.ok(pinned!.end.getTime() >= tip);

    const custom = resolveChartWindow({
      rows: rows1h,
      windowId: 'custom',
      customRange: {
        start: new Date(t0 + 10 * 60_000),
        end: new Date(t0 + 20 * 60_000),
      },
      liveOn: true,
      clockMs: tip + 60_000,
    });
    assert.ok(custom);
    assert.equal(custom!.start.getTime(), t0 + 10 * 60_000);
    assert.equal(custom!.end.getTime(), t0 + 20 * 60_000);
  });
});

describe('sliceAndBucket', () => {
  it('slices custom range and does not invent extra length', () => {
    const rows = denseRows(100, 0, 60_000);
    const out = sliceAndBucket(rows, { start: new Date(10 * 60_000), end: new Date(20 * 60_000) }, 420);
    assert.equal(out.length, 11);
    assert.equal(out[0]!.date.getTime(), 10 * 60_000);
    assert.equal(out[out.length - 1]!.date.getTime(), 20 * 60_000);
  });

  it('downsamples a 30d custom-span slice to ≤420', () => {
    const start = 0;
    const end = 30 * 24 * 60 * 60 * 1000;
    const rows = denseRows(5000, start, end / 4999);
    const out = sliceAndBucket(rows, { start: new Date(start), end: new Date(end) }, 420);
    assert.ok(out.length <= 420);
  });

  it('binary-search slice matches a linear filter on sorted rows', () => {
    const rows = denseRows(500, 0, 60_000);
    const startMs = 10 * 60_000;
    const endMs = 80 * 60_000;
    const sliced = sliceDatedRows(rows, startMs, endMs);
    const filtered = rows.filter((row) => {
      const t = row.date.getTime();
      return t >= startMs && t <= endMs;
    });
    assert.equal(sliced.length, filtered.length);
    assert.equal(sliced[0]!.date.getTime(), filtered[0]!.date.getTime());
    assert.equal(sliced[sliced.length - 1]!.date.getTime(), filtered[filtered.length - 1]!.date.getTime());
  });

  it('returns empty when the window misses the series', () => {
    const rows = denseRows(10, 0, 1000);
    assert.deepEqual(sliceDatedRows(rows, 1_000_000, 2_000_000), []);
  });
});

describe('liveChartMaxPoints', () => {
  it('keeps 5m–1h at the dense cap and thins 6h–30d', () => {
    assert.equal(liveChartMaxPoints(LIVE_PRESET_MS['5m']), LIVE_CHART_MAX_POINTS);
    assert.equal(liveChartMaxPoints(LIVE_PRESET_MS['15m']), LIVE_CHART_MAX_POINTS);
    assert.equal(liveChartMaxPoints(LIVE_PRESET_MS['1h']), LIVE_CHART_MAX_POINTS);
    assert.ok(liveChartMaxPoints(LIVE_PRESET_MS['6h']) < LIVE_CHART_MAX_POINTS);
    assert.ok(liveChartMaxPoints(LIVE_PRESET_MS['24h']) <= liveChartMaxPoints(LIVE_PRESET_MS['6h']));
    assert.ok(liveChartMaxPoints(LIVE_PRESET_MS['30d']) <= liveChartMaxPoints(LIVE_PRESET_MS['24h']));
    assert.equal(liveChartMaxPoints(LIVE_PRESET_MS['30d']), 160);
  });
});

describe('mapGaugeField', () => {
  it('reads nested finite numbers and fails closed', () => {
    assert.deepEqual(mapGaugeField({ tps: 19.4 }, 'tps'), { ok: true, value: 19.4 });
    assert.deepEqual(mapGaugeField({ heap_mb: { used: 1024 } }, 'heap_mb.used'), {
      ok: true,
      value: 1024,
    });
    assert.deepEqual(mapGaugeField({}, 'tps'), { ok: false });
    assert.deepEqual(mapGaugeField({ tps: 'nope' }, 'tps'), { ok: false });
    assert.deepEqual(mapGaugeField(null, 'tps'), { ok: false });
  });
});

describe('mapChannel', () => {
  it('returns ok false when every value is missing', () => {
    const rows = denseRows(5, 0, 1000);
    assert.deepEqual(mapChannel(rows, 'tps'), { ok: false });
  });

  it('keeps holes as null and does not throw', () => {
    const rows = [
      { date: new Date(0), tps: 20 },
      { date: new Date(1000) },
      { date: new Date(2000), tps: 19 },
    ];
    const mapped = mapChannel(rows, 'tps');
    assert.equal(mapped.ok, true);
    if (!mapped.ok) return;
    assert.deepEqual(mapped.values, [20, null, 19]);
  });
});

describe('mapOpsSignals', () => {
  it('returns empty when missing and maps a real array', () => {
    assert.deepEqual(mapOpsSignals({}), []);
    assert.deepEqual(mapOpsSignals(null), []);
    const mapped = mapOpsSignals({
      right_now: {
        signals: [
          { label: 'Tick warm', detail: 'MSPT 48', severity: 'warning' },
          { title: 'Disk', detail: '90%', severity: 'critical' },
        ],
      },
    });
    assert.equal(mapped.length, 2);
    assert.equal(mapped[0]!.title, 'Tick warm');
    assert.equal(mapped[0]!.tone, 'warn');
    assert.equal(mapped[1]!.title, 'Disk');
    assert.equal(mapped[1]!.tone, 'danger');
  });
});
