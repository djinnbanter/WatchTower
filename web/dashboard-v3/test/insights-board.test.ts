import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireOpsCache, WirePerformanceDashboard } from '../src/api/wire.gen';
import {
  answerFor,
  baselineBoard,
  boardKpis,
  buildDayBoardCharts,
  chartMax,
  crashEventsIn,
  dayBarHeight,
  isStillGoing,
  loadAnswer,
  scheduleAnswer,
  weekdayLabel,
} from '../src/pages/insights/boardView';
import { buildInsightsView } from '../src/pages/insights/view';

function loadMock<T>(file: string): T {
  return JSON.parse(readFileSync(new URL(`../mock/routes/${file}`, import.meta.url), 'utf8')) as T;
}

const dash = loadMock<WirePerformanceDashboard>('performance-dashboard.json');
const ops = loadMock<WireOpsCache>('ops-cache.json');

function model(over: Partial<Parameters<typeof buildInsightsView>[0]> = {}) {
  return buildInsightsView(
    { dash, ops, windowRange: '7d', omitHeapFlags: false, configFilter: 'all', configQuery: '', worldQuery: '', ...over },
    'UTC',
  );
}

test('weekdayLabel reads the calendar day, not the browser zone', () => {
  assert.equal(weekdayLabel('2026-10-31'), 'Sat');
  assert.equal(weekdayLabel('2026-10-25'), 'Sun');
  assert.equal(weekdayLabel('nonsense'), 'nonsense');
});

test('dayBarHeight honours the floor and keeps a 2 px minimum', () => {
  assert.equal(dayBarHeight(10, 0, 20, 150), 75);
  assert.equal(dayBarHeight(19, 18, 20, 150), 75);
  assert.equal(dayBarHeight(0, 0, 70, 150), 2);
  assert.equal(dayBarHeight(17, 18, 20, 150), 2);
});

test('chartMax keeps the board scale and grows only when a value would not fit', () => {
  assert.equal(chartMax('mspt_p95', [39, 58], 50), 70);
  assert.equal(chartMax('tps_avg', [19.8], 20), 20);
  assert.equal(chartMax('heap_avg', [11, 12.6], 14), 16);
  assert.equal(chartMax('cpu_avg', [38, 52]), 100);
  assert.ok(chartMax('mspt_p95', [120], 50) >= 120);
  assert.ok(chartMax('heap_avg', [20], 14) >= 20);
});

test('day charts: four, board titles, line at the true height, calm bad colour', () => {
  const m = model();
  const charts = buildDayBoardCharts(m.overview.dailyCharts, { windowRange: '7d' });
  assert.deepEqual(
    charts.map((c) => c.title),
    ['Tick time p95 by day', 'Average TPS by day', 'Average heap by day', 'Average CPU by day'],
  );
  const p95 = charts[0]!;
  assert.equal(p95.bars.length, 7);
  assert.equal(p95.bars[0]!.label, 'Sun');
  assert.equal(p95.bars[6]!.label, 'Sat');
  assert.equal(p95.line?.label, '50 ms budget');
  assert.equal(p95.line?.bottom, dayBarHeight(50, 0, 70, 150));
  assert.equal(p95.bars[6]!.bad, true);
  assert.equal(p95.bars[0]!.bad, false);
  const tps = charts[1]!;
  assert.equal(tps.line?.label, '20 TPS is perfect');
  assert.equal(tps.floorNote, 'Axis starts at 18 TPS');
  assert.ok(charts[3]!.line === undefined);
  assert.match(p95.aria, /^Tick time p95 by day, last 7 days, in ms: Sun 39, /);
  assert.match(p95.aria, /Line: 50 ms budget\.$/);
});

test('day charts on 30 days hide value labels and thin out the day labels', () => {
  const rows = Array.from({ length: 30 }, (_, i) => ({
    date: `2026-10-${String(i + 1).padStart(2, '0')}`,
    day: `${i + 1} Oct`,
    value: 40 + (i % 5),
  }));
  const spec = { ...model().overview.dailyCharts[0]!, rows };
  const c = buildDayBoardCharts([spec], { windowRange: '30d' })[0]!;
  assert.equal(c.bars.length, 30);
  assert.equal(c.bars.every((b) => !b.showValue), true);
  assert.equal(c.bars.filter((b) => b.showLabel).length < 10, true);
  assert.equal(c.bars[0]!.label, '1 Oct');
});

test('board KPIs: six tiles, was-notes from the prior period, crashes counted from activity', () => {
  const k = boardKpis(dash, { budget: 50, crashes: 1, lastCrash: 'Fri 07:44' });
  assert.deepEqual(
    k.map((x) => x.label),
    ['Avg TPS', 'Tick time p95', 'Low-TPS minutes', 'Peak heap', 'Crashes', 'Peak players'],
  );
  assert.equal(k[0]!.value, '19.7');
  assert.equal(k[0]!.note, 'of 20');
  assert.equal(k[1]!.value, '46 ms');
  assert.equal(k[1]!.note, 'was 52 ms');
  assert.equal(k[1]!.tone, 'better');
  assert.equal(k[2]!.value, '48');
  assert.equal(k[2]!.note, 'was 120');
  assert.equal(k[3]!.value, '12.6 GB');
  assert.equal(k[4]!.value, '1');
  assert.equal(k[4]!.note, 'Fri 07:44');
  assert.equal(k[5]!.note, 'was 30');
});

test('board KPIs without a prior period fall back to a plain note', () => {
  const bare = { ...dash, period_compare: undefined } as unknown as WirePerformanceDashboard;
  const k = boardKpis(bare, { budget: 50, crashes: 0 });
  assert.equal(k[1]!.note, 'budget 50');
  assert.equal(k[4]!.note, 'none in this window');
});

test('crashEventsIn keeps only crash reports inside the window', () => {
  const evs = crashEventsIn(ops, '2026-10-31T21:46:00Z', 7);
  assert.equal(evs.length, 1);
  assert.equal(evs[0]!.time, '2026-10-30T07:44:12Z');
  assert.equal(crashEventsIn(ops, '2026-12-31T21:46:00Z', 7).length, 0);
  assert.equal(crashEventsIn(undefined, '2026-10-31T21:46:00Z', 7).length, 0);
});

test('baseline board: flag tick comes from the server threshold, words from the values', () => {
  const b = baselineBoard(dash.baseline_regression);
  assert.equal(b.rows.length, 3);
  const tick = b.rows[0]!;
  assert.equal(tick.label, 'Tick time p95');
  assert.equal(tick.cur, '46.0 ms');
  assert.equal(tick.base, '43.0 ms');
  assert.equal(tick.word, '+7% worse');
  assert.equal(tick.over, false);
  assert.match(tick.aria, /Flagged at over 49\.4\.$/);
  assert.ok(tick.flagPct > 0 && tick.flagPct < 100);
  const tps = b.rows[1]!;
  assert.equal(tps.label, 'TPS, median');
  assert.equal(tps.over, false);
  assert.equal(b.legendFlag, 'Flagged past here, 15% worse');
  assert.equal(b.tag, 'Within 15%');
  assert.match(b.note, /^Saved on its own on /);
});

test('baseline board with no baseline gives no rows and a plain tag', () => {
  const b = baselineBoard({ ...dash.baseline_regression, has_baseline: false, active: false, baseline_metrics: undefined });
  assert.equal(b.rows.length, 0);
  assert.equal(b.tag, 'No baseline');
});

test('isStillGoing is true only when the stretch ended at the newest sample', () => {
  assert.equal(isStillGoing('2026-10-31T21:46:00Z', '2026-10-31T21:46:00Z'), true);
  assert.equal(isStillGoing('2026-10-30T19:56:00Z', '2026-10-31T21:46:00Z'), false);
  assert.equal(isStillGoing('bad', 'worse'), false);
});

test('answers: overview names the days over budget, other tabs read the model', () => {
  const m = model();
  const a = answerFor('overview', m, { crashes: 1 });
  assert.match(a.head, /^Tick time went over the 50 ms budget on /);
  assert.match(a.sub, /worst was/i);
  const inc = answerFor('incidents', m, { crashes: 1 });
  assert.equal(inc.head, '2 lag stretches and 1 crash in this window.');
  const load = answerFor('load', m, { crashes: 0 });
  assert.match(load.head, /^Lag starts once|^Tick time stays under/);
  const cfg = answerFor('configs', m, { crashes: 0 });
  assert.match(cfg.head, /settings? (is|are) worth a look|Nothing in your settings/);
  const dg = answerFor('digest', m, { crashes: 0 });
  assert.ok(dg.head.length > 0);
  for (const v of ['overview', 'incidents', 'load', 'schedule', 'world', 'configs', 'digest'] as const) {
    const t = answerFor(v, m, { crashes: 0 });
    assert.equal(/[–—]/.test(t.head + t.sub), false, v);
  }
});

test('answers with no data do not invent numbers', () => {
  const m = buildInsightsView(
    { windowRange: '7d', omitHeapFlags: false, configFilter: 'all', configQuery: '', worldQuery: '' },
    'UTC',
  );
  const a = answerFor('overview', m, { crashes: 0 });
  assert.equal(a.head, m.overview.headline);
});

// ---- P9: Load and Schedule are two tabs, each with its own answer line ----
type Vm = ReturnType<typeof model>;
function withBins(m: Vm, bins: Array<{ band: string; bandLabel: string; overBudget: boolean; minutes?: number; shareText?: string }>): Vm {
  return {
    ...m,
    load: {
      ...m.load,
      playerBins: bins.map((b) => ({ minutes: 10, timeText: '', sharePct: 0, shareText: '10%', msptText: '', tpsText: '', ...b })),
    },
  } as Vm;
}

test('Load answer names the player count the server carries inside its tick budget', () => {
  const m = model();
  assert.equal(loadAnswer(m).head, 'Tick time stays under budget up to 31 players.');
  const slow = withBins(m, [
    { band: '0', bandLabel: 'Nobody on', overBudget: false },
    { band: '1-12', bandLabel: '1-12 players', overBudget: false },
    { band: '13-20', bandLabel: '13-20 players', overBudget: true },
  ]);
  const a = loadAnswer(slow);
  assert.equal(a.head, 'Tick time stays under budget up to 12 players.');
  assert.match(a.sub, /goes over the 50 ms budget in the 13-20 players band/);
});

test('Load answer is honest when the first busy band is already slow, and when there is no data', () => {
  const m = model();
  const early = withBins(m, [
    { band: '0', bandLabel: 'Nobody on', overBudget: false },
    { band: '1-10', bandLabel: '1-10 players', overBudget: true },
  ]);
  assert.equal(loadAnswer(early).head, 'Tick time goes over budget as soon as players join.');
  const none = withBins(m, []);
  assert.equal(loadAnswer(none).head, 'Waiting for player load data.');
  assert.equal(answerFor('load', none, { crashes: 0 }).head, 'Waiting for player load data.');
});

test('Schedule answer reads the quiet middle and the busy stretch from the typical day', () => {
  const a = scheduleAnswer(model());
  assert.equal(a.head, 'Quietest around 04:00, busiest 18:00 to 23:00.');
  assert.match(a.sub, /last 7 days/);
  assert.equal(answerFor('schedule', model(), { crashes: 0 }).head, a.head);
});

test('Schedule answer has honest fallbacks for thin and empty data', () => {
  const m = model();
  const empty = { ...m, load: { ...m.load, typicalDay: [], heatmap: { ...m.load.heatmap, hasData: false } } } as Vm;
  assert.equal(scheduleAnswer(empty).head, 'Waiting for hourly data.');
  const flat = {
    ...m,
    load: { ...m.load, typicalDay: m.load.typicalDay.map((d) => ({ ...d, avgPlayers: 0 })) },
  } as Vm;
  assert.equal(scheduleAnswer(flat).head, 'Nobody was on in this window.');
});
