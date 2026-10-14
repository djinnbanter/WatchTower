import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { compositionPieSegments, type SparkTimelinePoint } from './model.ts';
import { pieSlicesForDesk, timelineChartForDesk, timelineChartsForDesk } from './desk-charts.ts';

function window(overrides: Partial<SparkTimelinePoint>): SparkTimelinePoint {
  return {
    at: '',
    endAt: '',
    tps: 0,
    mspt: 0,
    msptMax: 0,
    players: 0,
    entities: 0,
    chunks: 0,
    cpu: 0,
    ...overrides,
  };
}

describe('desk-charts', () => {
  it('maps empty pie segments to no slices', () => {
    assert.deepEqual(pieSlicesForDesk([]), []);
  });

  it('maps compositionPieSegments label/color onto DeskPieChart name/fill', () => {
    const segments = compositionPieSegments({
      top_entities: [
        { id: 'minecraft:zombie', count: 10 },
        { id: 'minecraft:pig', count: 5 },
      ],
      entity_composition: { total_entities: 15 },
    });
    const slices = pieSlicesForDesk(segments);
    assert.equal(slices.length, segments.length);
    assert.equal(slices[0].name, segments[0].label);
    assert.equal(slices[0].value, segments[0].value);
    assert.equal(slices[0].fill, segments[0].color);
  });

  it('maps empty timeline to null', () => {
    assert.equal(timelineChartForDesk([]), null);
  });

  it('keeps three windows as three samples and scales to each metric max', () => {
    const chart = timelineChartForDesk([
      window({ tps: 20, mspt: 10, msptMax: 12 }),
      window({ tps: 18, mspt: 20, msptMax: 40 }),
      window({ tps: 16, mspt: 15, msptMax: 18 }),
    ]);
    assert.ok(chart);
    assert.equal(chart.points, 3);
    assert.equal(chart.xLabels.length, 3);
    const tps = chart.tracks.find((t) => t.id === 'tps');
    const mspt = chart.tracks.find((t) => t.id === 'mspt');
    const peak = chart.tracks.find((t) => t.id === 'msptMax');
    assert.ok(tps && mspt && peak);
    assert.equal(tps.series.length, 3);
    assert.equal(chart.valueAtFullByTrack.tps, 20);
    assert.equal(chart.valueAtFullByTrack.mspt, 20);
    assert.equal(chart.valueAtFullByTrack.msptMax, 40);
    assert.equal(tps.series[0], 1);
    assert.equal(mspt.series[1], 1);
    assert.equal(peak.series[1], 1);
    assert.equal(chart.tracks.some((t) => t.id === 'cpu'), false);
  });

  it('omits a timeline track whose max is 0', () => {
    const chart = timelineChartForDesk([
      window({ tps: 20, mspt: 0, msptMax: 0, cpu: 0 }),
      window({ tps: 10, mspt: 0, msptMax: 0, cpu: 0 }),
    ]);
    assert.ok(chart);
    assert.deepEqual(chart.tracks.map((t) => t.id), ['tps']);
  });

  it('returns null when every timeline metric max is zero', () => {
    assert.equal(
      timelineChartForDesk([
        window({ tps: 0, mspt: 0, msptMax: 0, cpu: 0 }),
        window({ tps: 0, mspt: 0, msptMax: 0, cpu: 0 }),
      ]),
      null,
    );
  });

  it('splits TPS, milliseconds, and CPU onto separate charts and domains', () => {
    const charts = timelineChartsForDesk([
      window({ tps: 20, mspt: 10, msptMax: 12, cpu: 40 }),
      window({ tps: 10, mspt: 20, msptMax: 40, cpu: 80 }),
    ]);
    assert.ok(charts);
    assert.equal(charts.points, 2);
    assert.ok(charts.tps && charts.ms && charts.cpu);
    assert.deepEqual(charts.tps.tracks.map((t) => t.id), ['tps']);
    assert.ok(charts.ms.tracks.some((t) => t.id === 'mspt'));
    assert.ok(charts.ms.tracks.some((t) => t.id === 'msptMax'));
    assert.deepEqual(charts.cpu.tracks.map((t) => t.id), ['cpu']);
    assert.equal(charts.tps.valueAtFullByTrack.tps, 20);
    assert.equal(charts.ms.valueAtFullByTrack.msptMax, 40);
    assert.equal(charts.cpu.valueAtFullByTrack.cpu, 80);
    assert.notEqual(charts.tps.valueAtFullByTrack.tps, charts.ms.valueAtFullByTrack.msptMax);
  });

  it('maps empty timeline groups to null', () => {
    assert.equal(timelineChartsForDesk([]), null);
  });
});
