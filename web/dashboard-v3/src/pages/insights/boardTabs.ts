// Pure helpers for the Incidents and Load and schedule tabs (F2 task 5b). No React, no CSS, so tsx can test them.
import { isStillGoing } from './boardView';
import type { KpiItem, PlayerBinView, StickyLagView, TypicalHourView } from './view';

export type LagTag = { text: string; tone: 'needs' | 'neutral' };

/** The server sends no open flag for a lag stretch (PerformanceInsightEngine.java sticky_lag), so it is going when it ended at the newest sample. */
export function lagTag(endedAt: string, generatedAt: string): LagTag {
  return isStillGoing(endedAt, generatedAt)
    ? { text: 'Still going', tone: 'needs' }
    : { text: 'Cleared on its own', tone: 'neutral' };
}

export type CrashLine = { whenLabel: string; detail: string };

function minutesText(n: number): string {
  return n >= 60 ? `${Math.floor(n / 60)} h ${n % 60 ? `${n % 60} min` : ''}`.trim() : `${n} min`;
}

/** Board band: Lag stretches, Longest, Crashes. */
export function incidentBand(stretches: StickyLagView[], generatedAt: string, crashes: CrashLine[]): KpiItem[] {
  const going = stretches.filter((s) => isStillGoing(s.endedAt, generatedAt)).length;
  let longest: StickyLagView | undefined;
  for (const s of stretches) {
    if ((s.durationMin ?? 0) > (longest?.durationMin ?? -1)) longest = s;
  }
  const crash = crashes[0];
  return [
    {
      label: 'Lag stretches',
      value: String(stretches.length),
      note: stretches.length === 0 ? 'None in this window' : going > 0 ? `${going} still going` : 'All cleared on their own',
      tone: going > 0 ? 'needs' : undefined,
    },
    {
      label: 'Longest',
      value: longest?.durationMin !== undefined ? minutesText(longest.durationMin) : 'None',
      note: longest ? `${longest.whenLabel.split(' to ')[0]}${isStillGoing(longest.endedAt, generatedAt) ? ', still going' : ''}` : 'No stretch to report',
    },
    {
      label: 'Crashes',
      value: String(crashes.length),
      note: crash ? `${crash.whenLabel}${crash.detail ? `, ${crash.detail}` : ''}` : 'None in this window',
    },
  ];
}

export type LagBandRow = {
  band: string;
  label: string;
  avgPct: number;
  avgText: string;
  shareText: string;
  over: boolean;
  aria: string;
};

type BinIn = Pick<PlayerBinView, 'band' | 'bandLabel' | 'msptAvg' | 'shareText' | 'overBudget'>;

/** Tick time per band on one axis; the board draws 0 to 60 ms with the budget line at 50. */
export function lagBandRows(bins: BinIn[], budget: number): { rows: LagBandRow[]; axisMax: number; budgetPct: number } {
  const top = Math.max(budget * 1.2, ...bins.map((b) => (b.msptAvg ?? 0) * 1.05));
  const axisMax = Math.ceil(top / 10) * 10;
  const pct = (v: number) => Math.round((v / axisMax) * 10000) / 100;
  return {
    axisMax,
    budgetPct: pct(budget),
    rows: bins.map((b) => {
      const v = b.msptAvg ?? 0;
      const text = b.msptAvg === undefined ? 'no data' : `${Math.round(v * 10) / 10} ms`;
      return {
        band: b.bandLabel,
        label: b.bandLabel,
        avgPct: b.msptAvg === undefined ? 0 : Math.round(pct(v) * 100) / 100,
        avgText: text,
        shareText: b.shareText,
        over: b.overBudget,
        aria: `${b.bandLabel} players: average tick time ${text}${b.overBudget ? ', over the budget' : ''}, ${b.shareText} of the time.`,
      };
    }),
  };
}

/** The longest run of hours with very few players: at most a quarter of the busiest hour, two hours or more. */
export function quietStretch(avgPlayers: number[]): { from: number; to: number } | undefined {
  const peak = Math.max(0, ...avgPlayers);
  if (peak <= 0) return undefined;
  const limit = peak * 0.25;
  let best: { from: number; to: number } | undefined;
  let start = -1;
  for (let h = 0; h <= avgPlayers.length; h++) {
    const low = h < avgPlayers.length && (avgPlayers[h] ?? 0) <= limit;
    if (low && start < 0) start = h;
    if (!low && start >= 0) {
      if (h - start >= 2 && (!best || h - start > best.to - best.from)) best = { from: start, to: h };
      start = -1;
    }
  }
  return best;
}

export type TypicalBar = {
  hour: number;
  label: string;
  playersPct: number;
  msptPct: number;
  players: number;
  mspt: number;
  over: boolean;
  quiet: boolean;
};

/** 24 columns for the typical-day plot. Players share one scale, tick time scales to 60 ms or the budget plus a margin. */
export function typicalDayBars(
  day: TypicalHourView[],
  budget: number,
): { bars: TypicalBar[]; playersMax: number; msptAxis: number; quiet?: { from: number; to: number } } {
  const peak = Math.max(1, ...day.map((d) => d.avgPlayers));
  const playersMax = Math.max(4, Math.ceil(peak / 4) * 4);
  const msptAxis = Math.ceil(Math.max(budget * 1.2, ...day.map((d) => d.avgMspt * 1.05)) / 10) * 10;
  const quiet = quietStretch(day.map((d) => d.avgPlayers));
  return {
    playersMax,
    msptAxis,
    quiet,
    bars: day.map((d) => ({
      hour: d.hour,
      label: d.hour % 3 === 0 ? String(d.hour).padStart(2, '0') : '',
      playersPct: Math.min(100, Math.max(2, Math.round((d.avgPlayers / playersMax) * 1000) / 10)),
      msptPct: Math.min(100, Math.max(2, Math.round((d.avgMspt / msptAxis) * 1000) / 10)),
      players: d.avgPlayers,
      mspt: d.avgMspt,
      over: d.avgMspt > budget,
      quiet: quiet ? d.hour >= quiet.from && d.hour < quiet.to : false,
    })),
  };
}

/** One line for a collapsed earlier digest: the first three tiles, "Label value". Written from the tiles the server sent. */
export function digestNums(kpis: KpiItem[]): string {
  return kpis
    .slice(0, 3)
    .map((k) => `${k.label} ${k.value}`)
    .join(' · ');
}

/** Where a digest came from, in words. WeeklyDigestBuilder writes trigger: schedule or a request. */
export function digestMade(generatedAt: string, trigger: string): string {
  return trigger === 'schedule' ? `Made on schedule, ${generatedAt}` : `Made on request, ${generatedAt}`;
}
