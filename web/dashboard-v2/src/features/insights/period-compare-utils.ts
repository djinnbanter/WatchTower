export function formatCompareLabel(key: string): string {
  const labels: Record<string, string> = {
    mspt_avg: 'MSPT avg',
    low_tps_minutes: 'Low-TPS minutes',
    players_peak: 'Peak players',
    outlier_count: 'Outlier minutes',
    sticky_episode_count: 'Sticky episodes',
    tps_avg: 'TPS avg',
  };
  return labels[key] ?? key.replace(/_/g, ' ');
}

/** Lower is better for most ops metrics; peaks are higher-is-better. */
export function invertDeltaKey(key: string): boolean {
  return key !== 'players_peak' && key !== 'tps_avg';
}

export function formatCompareValue(key: string, value: number): string {
  if (key.includes('minutes') || key.includes('count') || key === 'players_peak') {
    return value.toFixed(0);
  }
  return value.toFixed(1);
}

export function compareValueUnit(key: string): string | undefined {
  if (key === 'mspt_avg') return 'ms';
  if (key === 'low_tps_minutes' || key === 'outlier_count') return 'min';
  return undefined;
}

export type PeriodCompareWindow = '7d' | '30d';

export function periodCompareWindowCopy(window: PeriodCompareWindow) {
  if (window === '30d') {
    return {
      section: 'Past 4 Weeks',
      hint: 'This 4 weeks vs prior 4 weeks',
      prior: 'Prior 4w',
      now: 'This 4w',
    };
  }
  return {
    section: 'Past 7 Days',
    hint: 'This week vs last week',
    prior: 'Last week',
    now: 'This week',
  };
}

export type PeriodCompareDailyRow = {
  date: string;
  mspt?: number;
  lowTps?: number;
  playersPeak?: number;
};

export type WeekBucket = {
  label: string;
  start: string;
  msptAvg?: number;
  lowTpsMinutes?: number;
  playersPeak?: number;
};

function mean(values: number[]): number | undefined {
  if (!values.length) return undefined;
  return values.reduce((sum, n) => sum + n, 0) / values.length;
}

function formatWeekTick(start: string): string {
  const d = new Date(`${start}T00:00:00`);
  if (Number.isNaN(d.getTime())) return start;
  return d.toLocaleDateString('en-US', { month: 'short', day: 'numeric' });
}

/** Last four complete weeks from daily rows (oldest → newest). */
export function bucketDailyIntoWeeks(rows: PeriodCompareDailyRow[], weekCount = 4): WeekBucket[] {
  const sorted = [...rows]
    .filter((row) => row.date)
    .sort((a, b) => a.date.localeCompare(b.date));
  if (!sorted.length) return [];
  const slice = sorted.slice(-(weekCount * 7));
  const weeks: WeekBucket[] = [];
  for (let i = 0; i < slice.length; i += 7) {
    const chunk = slice.slice(i, i + 7);
    if (!chunk.length) break;
    const msptVals = chunk.flatMap((row) => (typeof row.mspt === 'number' ? [row.mspt] : []));
    const lowTpsVals = chunk.flatMap((row) => (typeof row.lowTps === 'number' ? [row.lowTps] : []));
    const peaks = chunk.flatMap((row) => (typeof row.playersPeak === 'number' ? [row.playersPeak] : []));
    weeks.push({
      label: formatWeekTick(chunk[0].date),
      start: chunk[0].date,
      msptAvg: mean(msptVals),
      lowTpsMinutes: lowTpsVals.length ? lowTpsVals.reduce((sum, n) => sum + n, 0) : undefined,
      playersPeak: peaks.length ? Math.max(...peaks) : undefined,
    });
  }
  return weeks;
}

export function weekSeriesForKey(key: string, weeks: WeekBucket[]): number[] | null {
  if (!weeks.length) return null;
  if (key === 'mspt_avg') return weeks.map((week) => week.msptAvg ?? 0);
  if (key === 'low_tps_minutes') return weeks.map((week) => week.lowTpsMinutes ?? 0);
  if (key === 'players_peak') return weeks.map((week) => week.playersPeak ?? 0);
  return null;
}
