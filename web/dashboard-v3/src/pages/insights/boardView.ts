// Pure helpers for the DeskInsights board pass (F2 task 5). No React, no CSS, so tsx can test them.
import type { WireOpsCache, WirePerformanceDashboard } from '../../api/wire.gen';
import { quietStretch } from './boardTabs';
import type { DailyChartSpec, InsightsViewModel } from './view';

export type InsightsTabId = 'overview' | 'incidents' | 'load' | 'schedule' | 'world' | 'configs' | 'digest';

export const DAY_PLOT = 150;
const WEEKDAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'] as const;

/** One decimal at most, no trailing zero: 47, 46.8. */
export function trim1(n: number): string {
  const r = Math.round(n * 10) / 10;
  return String(r);
}

/** Calendar weekday of a YYYY-MM-DD date, read in UTC so the browser zone cannot move it. */
export function weekdayLabel(date: string): string {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(date);
  if (!m) return date;
  const dow = new Date(Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3]))).getUTCDay();
  return WEEKDAYS[dow] ?? date;
}

export function dayBarHeight(value: number, floor: number, max: number, plot = DAY_PLOT): number {
  if (!(max > floor)) return 2;
  return Math.max(2, Math.round(((value - floor) / (max - floor)) * plot));
}

const BASE_MAX: Record<DailyChartSpec['id'], number> = { mspt_p95: 70, tps_avg: 20, heap_avg: 16, cpu_avg: 100 };

/** The board's fixed axis, grown only when a value or the limit line would not fit under it. */
export function chartMax(id: DailyChartSpec['id'], values: number[], line?: number): number {
  const base = BASE_MAX[id];
  if (id === 'tps_avg') return base;
  const need = Math.max(0, ...values, line ?? 0);
  if (need * 1.1 <= base) return base;
  const step = need > 100 ? 50 : 10;
  return Math.ceil((need * 1.15) / step) * step;
}

export type DayBar = {
  key: string;
  label: string;
  value: number;
  text: string;
  height: number;
  bad: boolean;
  showValue: boolean;
  showLabel: boolean;
};

export type DayBoardChart = {
  id: DailyChartSpec['id'];
  title: string;
  caption: string;
  aria: string;
  tone: 'ink' | 'faint' | 'mute';
  line?: { bottom: number; label: string };
  floorNote?: string;
  bars: DayBar[];
};

const TITLE: Record<DailyChartSpec['id'], string> = {
  mspt_p95: 'Tick time p95 by day',
  tps_avg: 'Average TPS by day',
  heap_avg: 'Average heap by day',
  cpu_avg: 'Average CPU by day',
};
const TONE: Record<DailyChartSpec['id'], DayBoardChart['tone']> = {
  mspt_p95: 'ink',
  tps_avg: 'ink',
  heap_avg: 'faint',
  cpu_avg: 'mute',
};

function valueText(id: DailyChartSpec['id'], v: number): string {
  if (id === 'tps_avg' || id === 'heap_avg') return v.toFixed(1);
  if (id === 'cpu_avg') return String(Math.round(v));
  return trim1(v);
}

export function buildDayBoardCharts(
  specs: DailyChartSpec[],
  opts: { windowRange: '7d' | '30d' },
): DayBoardChart[] {
  const span = opts.windowRange === '30d' ? 'last 30 days' : 'last 7 days';
  return specs.map((spec) => {
    const n = spec.rows.length;
    const values = spec.rows.map((r) => r.value);
    let line: { value: number; label: string } | undefined;
    if (spec.id === 'mspt_p95' && spec.budget) line = { value: spec.budget.value, label: spec.budget.label };
    if (spec.id === 'tps_avg') line = { value: 20, label: '20 TPS is perfect' };
    if (spec.id === 'heap_avg' && spec.budget) line = { value: spec.budget.value, label: `heap limit ${spec.budget.value} GB` };
    const floor = spec.id === 'tps_avg' ? (spec.floor ?? 0) : 0;
    const max = chartMax(spec.id, values, line?.value);
    const step = Math.max(1, Math.ceil(n / 6));
    const bars: DayBar[] = spec.rows.map((r, i) => {
      const bad =
        spec.id === 'heap_avg' ? Boolean(line) && r.value > (line?.value ?? 0) * 0.95 : spec.isOverBudget(r.value);
      return {
        key: r.date,
        label: n <= 7 ? weekdayLabel(r.date) : r.day,
        value: r.value,
        text: valueText(spec.id, r.value),
        height: dayBarHeight(r.value, floor, max),
        bad,
        showValue: n <= 10,
        showLabel: n <= 10 || i % step === 0,
      };
    });
    const unit = spec.unit;
    const aria =
      `${TITLE[spec.id]}, ${span}, in ${unit}: ` +
      bars.map((b) => `${b.label} ${b.text}`).join(', ') +
      '.' +
      (line ? ` Line: ${line.label}.` : '') +
      (floor ? ` The axis starts at ${floor}.` : '');
    const caption =
      spec.id === 'mspt_p95'
        ? `Worst 5% of ticks, in ms. Under ${line?.value ?? 50} ms keeps 20 TPS.`
        : spec.id === 'tps_avg'
          ? `Ticks per second. Anything above ${spec.budget?.value ?? 18} feels normal to players.`
          : spec.id === 'heap_avg'
            ? line
              ? `Daily average heap use, in GB. The limit is ${line.value} GB.`
              : 'Daily average heap use, in GB.'
            : 'Share of the host’s CPU used by the server process, in %.';
    return {
      id: spec.id,
      title: TITLE[spec.id],
      caption,
      aria,
      tone: TONE[spec.id],
      line: line ? { bottom: dayBarHeight(line.value, floor, max), label: line.label } : undefined,
      floorNote: floor ? `Axis starts at ${floor} ${unit}` : undefined,
      bars,
    };
  });
}

/** Rows of the "Show as table" fold: one line per day, all four numbers. */
export function dayTableRows(
  specs: DailyChartSpec[],
): Array<{ day: string; p95: string; tps: string; heap: string; cpu: string }> {
  const by = (id: DailyChartSpec['id']) => specs.find((s) => s.id === id);
  const p95 = by('mspt_p95');
  const base = p95 ?? specs[0];
  if (!base) return [];
  return base.rows.map((r, i) => {
    const get = (id: DailyChartSpec['id'], digits: number) => {
      const v = by(id)?.rows[i]?.value;
      return v === undefined ? '-' : digits < 0 ? String(Math.round(v)) : id === 'mspt_p95' ? trim1(v) : v.toFixed(digits);
    };
    return {
      day: base.rows.length <= 7 ? `${weekdayLabel(r.date)} ${r.day}` : r.day,
      p95: get('mspt_p95', 1),
      tps: get('tps_avg', 1),
      heap: get('heap_avg', 1),
      cpu: get('cpu_avg', -1),
    };
  });
}

export type KpiWord = 'better' | 'worse' | 'same';
export type BoardKpi = { label: string; value: string; note: string; tone: KpiWord };

function movement(cur: number | undefined, prior: number | undefined, lowerIsBetter: boolean): KpiWord {
  if (cur === undefined || prior === undefined || cur === prior) return 'same';
  return (cur < prior) === lowerIsBetter ? 'better' : 'worse';
}

/** The six tiles under the answer line. Prior numbers come from `period_compare.prior`. */
export function boardKpis(
  dash: WirePerformanceDashboard | undefined,
  ctx: { budget: number; crashes: number; lastCrash?: string; xmx?: number; tpsWarn?: number },
): BoardKpi[] {
  const e = dash?.summary_extended;
  const p = dash?.period_compare?.prior;
  const tps = e?.tps_avg;
  const p95 = e?.mspt_p95;
  const low = e?.low_tps_minutes;
  const heap = e?.heap_used_gb_peak;
  const players = e?.players_peak;
  return [
    { label: 'Avg TPS', value: tps === undefined ? '-' : tps.toFixed(1), note: 'of 20', tone: 'same' },
    {
      label: 'Tick time p95',
      value: p95 === undefined ? '-' : `${trim1(p95)} ms`,
      note: p?.mspt_p95 !== undefined ? `was ${trim1(p.mspt_p95)} ms` : `budget ${ctx.budget}`,
      tone: movement(p95, p?.mspt_p95, true),
    },
    {
      label: 'Low-TPS minutes',
      value: low === undefined ? '-' : String(Math.round(low)),
      note: p?.low_tps_minutes !== undefined ? `was ${Math.round(p.low_tps_minutes)}` : `minutes under ${ctx.tpsWarn ?? 18} TPS`,
      tone: movement(low, p?.low_tps_minutes, true),
    },
    {
      label: 'Peak heap',
      value: heap === undefined ? '-' : `${trim1(heap)} GB`,
      note:
        p?.heap_used_gb_peak !== undefined
          ? `was ${trim1(p.heap_used_gb_peak)} GB`
          : ctx.xmx !== undefined
            ? `of ${ctx.xmx} GB`
            : 'highest heap use',
      tone: 'same',
    },
    {
      label: 'Crashes',
      value: String(ctx.crashes),
      note: ctx.crashes > 0 && ctx.lastCrash ? ctx.lastCrash : 'none in this window',
      tone: 'same',
    },
    {
      label: 'Peak players',
      value: players === undefined ? '-' : String(Math.round(players)),
      note: p?.players_peak !== undefined ? `was ${Math.round(p.players_peak)}` : 'online at once',
      tone: 'same',
    },
  ];
}

type ActivityEvent = NonNullable<WireOpsCache['activity']>['events'][number];

/** Crash reports from the activity list inside the window, newest first. Writer: CrashReportScanner.java:135. */
export function crashEventsIn(ops: WireOpsCache | undefined, refIso: string, days: number): ActivityEvent[] {
  const ref = Date.parse(refIso);
  const events = ops?.activity?.events ?? [];
  if (!Number.isFinite(ref)) return [];
  const from = ref - days * 86_400_000;
  return events
    .filter((e) => {
      if (e.type !== 'crash_report') return false;
      const t = Date.parse(e.time);
      return Number.isFinite(t) && t >= from && t <= ref + 3_600_000;
    })
    .sort((a, b) => Date.parse(b.time) - Date.parse(a.time));
}

/** The server sends no open flag for a lag stretch: it is going when it ended at the newest sample. */
export function isStillGoing(endedAt: string, generatedAt: string): boolean {
  const end = Date.parse(endedAt);
  const now = Date.parse(generatedAt);
  if (!Number.isFinite(end) || !Number.isFinite(now)) return false;
  return now - end <= 120_000;
}

export type BaselineBoardRow = {
  label: string;
  cur: string;
  base: string;
  word: string;
  over: boolean;
  curPct: number;
  basePct: number;
  flagPct: number;
  aria: string;
};

export type BaselineBoard = {
  tag: string;
  tagTone: 'good' | 'needs' | 'neutral';
  note: string;
  legendFlag: string;
  rows: BaselineBoardRow[];
};

type Regression = WirePerformanceDashboard['baseline_regression'];

export function baselineBoard(reg: Regression | undefined, capturedLabel = 'an earlier day'): BaselineBoard {
  const t = reg?.threshold_pct ?? 15;
  const has = Boolean(reg?.has_baseline);
  const bm = reg?.baseline_metrics;
  const cm = reg?.current_metrics;
  const defs = [
    { label: 'Tick time p95', b: bm?.mspt_p95, c: cm?.mspt_p95, unit: ' ms', digits: 1, higherBetter: false, pct: false },
    { label: 'TPS, median', b: bm?.tps_p50, c: cm?.tps_p50, unit: '', digits: 1, higherBetter: true, pct: false },
    { label: 'Heap use p95', b: bm?.heap_pressure_pct_p95, c: cm?.heap_pressure_pct_p95, unit: '%', digits: 0, higherBetter: false, pct: true },
  ];
  const rows: BaselineBoardRow[] = [];
  if (has) {
    for (const d of defs) {
      if (d.b === undefined || d.c === undefined) continue;
      const flag = d.higherBetter ? d.b * (1 - t / 100) : d.b * (1 + t / 100);
      const max = d.higherBetter ? 20 : d.pct ? 100 : Math.max(d.b, d.c, flag) * 1.15;
      const pct = (v: number) => Math.max(1, Math.min(100, (v / max) * 100));
      const change = d.b > 0 ? ((d.c - d.b) / d.b) * 100 : 0;
      const worseBy = d.higherBetter ? -change : change;
      const word =
        Math.abs(change) < 1 ? 'same' : worseBy > 0 ? `+${Math.round(worseBy)}% worse` : `${Math.round(-worseBy)}% better`;
      const fmt = (v: number) => `${v.toFixed(d.digits)}${d.unit}`;
      rows.push({
        label: d.label,
        cur: fmt(d.c),
        base: fmt(d.b),
        word,
        over: worseBy >= t,
        curPct: pct(d.c),
        basePct: pct(d.b),
        flagPct: pct(flag),
        aria: `${d.label}: now ${fmt(d.c)}, baseline ${fmt(d.b)}, ${word}. Flagged at ${d.higherBetter ? 'under' : 'over'} ${trim1(flag)}.`,
      });
    }
  }
  return {
    tag: !has ? 'No baseline' : reg?.active ? 'Slower than baseline' : `Within ${t}%`,
    tagTone: !has ? 'neutral' : reg?.active ? 'needs' : 'good',
    note: has
      ? `${reg?.baseline_source === 'manual' ? 'Saved by hand' : 'Saved on its own'} on ${capturedLabel}. WatchTower flags it when a week runs ${t}% slower.`
      : 'Save a baseline on a calm day to spot slow regressions later.',
    legendFlag: `Flagged past here, ${t}% worse`,
    rows,
  };
}

const plural = (n: number, one: string, many: string) => (n === 1 ? one : many);
const lead = (band: string) => /^(\d+)/.exec(band)?.[1];

/** The biggest player count a band label covers: "11-20" gives 20, "21+" gives 21, "0" gives 0. */
function bandTop(band: string): number | undefined {
  const nums = band.match(/\d+/g);
  if (!nums) return undefined;
  return Number(nums[nums.length - 1]);
}

/** Load tab: how many players the server carries inside its tick budget, from the bands it already shows. */
export function loadAnswer(vm: InsightsViewModel): { head: string; sub: string } {
  const bins = vm.load.playerBins;
  if (bins.length === 0) return { head: 'Waiting for player load data.', sub: 'Bands appear once enough minutes are recorded.' };
  const budget = vm.msptBudget;
  const slowAt = bins.findIndex((b) => b.overBudget);
  const common = bins.reduce((a, b) => (b.minutes > a.minutes ? b : a));
  let head: string;
  if (slowAt < 0) {
    const top = bandTop(bins[bins.length - 1]!.band);
    head = top !== undefined && top > 0 ? `Tick time stays under budget up to ${top} players.` : 'Tick time stays under budget at every player count.';
  } else {
    const before = slowAt > 0 ? bins[slowAt - 1]! : undefined;
    const top = before ? bandTop(before.band) : undefined;
    head =
      before && top !== undefined && top > 0
        ? `Tick time stays under budget up to ${top} players.`
        : 'Tick time goes over budget as soon as players join.';
  }
  const slow = slowAt >= 0 ? bins[slowAt] : undefined;
  const crowd =
    common.band === '0'
      ? `Most of the time nobody is on, ${common.shareText} of the recorded time.`
      : `Most of the time ${common.band} players are on, ${common.shareText} of the recorded time.`;
  const sub = slow ? `It goes over the ${budget} ms budget in the ${slow.bandLabel} band. ${crowd}` : crowd;
  return { head, sub };
}

const hh = (h: number) => `${String(h).padStart(2, '0')}:00`;

/** Schedule tab: the quietest hour and the busy stretch of a typical day, from the hours the tab already draws. */
export function scheduleAnswer(vm: InsightsViewModel): { head: string; sub: string } {
  const day = vm.load.typicalDay;
  const peak = day.reduce((m, d) => Math.max(m, d.avgPlayers), 0);
  if (day.length === 0 || !vm.load.heatmap.hasData) {
    return { head: 'Waiting for hourly data.', sub: 'The schedule fills in after a few days of samples.' };
  }
  if (!(peak > 0)) {
    return { head: 'Nobody was on in this window.', sub: 'Quiet and busy hours show once players have joined.' };
  }
  const stretch = quietStretch(day.map((d) => d.avgPlayers));
  const quietHour = stretch
    ? Math.floor((stretch.from + stretch.to - 1) / 2)
    : day.reduce((a, b) => (b.avgPlayers < a.avgPlayers ? b : a)).hour;
  const top = day.reduce((a, b) => (b.avgPlayers > a.avgPlayers ? b : a));
  const limit = peak * 0.75;
  let from = top.hour;
  let to = top.hour;
  while (from > 0 && (day.find((d) => d.hour === from - 1)?.avgPlayers ?? 0) >= limit) from -= 1;
  while (to < 23 && (day.find((d) => d.hour === to + 1)?.avgPlayers ?? 0) >= limit) to += 1;
  const busy = from === to ? `busiest around ${hh(top.hour)}` : `busiest ${hh(from)} to ${hh(to + 1 > 23 ? 0 : to + 1)}`;
  const span = vm.windowRange === '30d' ? 'last 30 days' : 'last 7 days';
  return {
    head: `Quietest around ${hh(quietHour)}, ${busy}.`,
    sub: `Each hour averaged over the ${span}. Times are in ${vm.timeZone}.`,
  };
}

/** The 22 px answer line and its sub line for every tab, from the same model the tab draws. */
export function answerFor(
  view: InsightsTabId,
  vm: InsightsViewModel,
  ctx: { crashes: number },
): { head: string; sub: string } {
  const budget = vm.msptBudget;
  if (view === 'overview') {
    const rows = vm.overview.dailyCharts.find((c) => c.id === 'mspt_p95')?.rows ?? [];
    if (rows.length === 0) return { head: vm.overview.headline, sub: vm.overview.subline };
    const over = rows.filter((r) => r.value > budget);
    const worst = rows.reduce((a, b) => (b.value > a.value ? b : a));
    const when = rows.length <= 31 ? `${weekdayLabel(worst.date)} ${worst.day}` : worst.day;
    const avg = vm.overview.kpis.find((k) => k.label === 'Average tick time')?.value;
    const span = vm.windowRange === '30d' ? '30 days' : '7 days';
    const head =
      over.length === 0
        ? `Tick time stayed under the ${budget} ms budget every day.`
        : over.length === 1
          ? `Tick time went over the ${budget} ms budget on ${weekdayLabel(over[0]!.date)} ${over[0]!.day}.`
          : `Tick time went over the ${budget} ms budget on ${over.length} of ${rows.length} days.`;
    const sub = `The worst was ${when} at ${trim1(worst.value)} ms.${avg && avg !== '-' ? ` Average tick time was ${avg} over the last ${span}.` : ''}`;
    return { head, sub };
  }
  if (view === 'incidents') {
    const n = vm.incidents.stickyLag.length;
    const c = ctx.crashes;
    const head =
      n === 0 && c === 0
        ? 'No lag stretches or crashes in this window.'
        : `${n} lag ${plural(n, 'stretch', 'stretches')} and ${c} ${plural(c, 'crash', 'crashes')} in this window.`;
    const sub = vm.incidents.stickyLag[0]?.narrative ?? 'Nothing stayed over budget for long.';
    return { head, sub };
  }
  if (view === 'load') return loadAnswer(vm);
  if (view === 'schedule') return scheduleAnswer(vm);
  if (view === 'world') {
    const flagged = vm.world.classifiers.length;
    const d = vm.world.selectedDim;
    if (flagged > 0) {
      return {
        head: `${flagged} ${flagged === 1 ? 'thing stands' : 'things stand'} out in the world.`,
        sub: d
          ? `${(d.entities ?? 0).toLocaleString('en-US')} entities in the ${d.label}, ${(d.items ?? 0).toLocaleString('en-US')} of them dropped items.`
          : 'The flagged item is explained below.',
      };
    }
    return {
      head: 'Nothing unusual in the world right now.',
      sub: d
        ? `${(d.entities ?? 0).toLocaleString('en-US')} entities and ${(d.loadedChunks ?? 0).toLocaleString('en-US')} loaded chunks in the ${d.label}.`
        : 'World counts appear once the first scan finishes.',
    };
  }
  if (view === 'configs') {
    const n = vm.configs.counts.consider;
    const j = vm.configs.javaFlags;
    const head =
      n > 0 ? `${n} ${plural(n, 'setting is', 'settings are')} worth a look.` : 'Nothing in your settings needs a change.';
    const sub = j.hasData && j.expected > 0 ? `${j.matched} of ${j.expected} recommended Java flags are set.` : '';
    return { head, sub };
  }
  const latest = vm.digest.latest;
  return latest
    ? {
        head: `The digest for the ${latest.periodLabel.charAt(0).toLowerCase()}${latest.periodLabel.slice(1)}.`,
        // The card below says the headline and the action once. Saying either here would be the third time.
        sub: '',
      }
    : { head: 'No digest yet.', sub: 'Make one from this page when you want a look back.' };
}
