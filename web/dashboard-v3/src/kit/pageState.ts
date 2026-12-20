/** Which of the four looks a page shows, and the numbers and words DeskLoading, DeskErrors and the list boards draw. */

export type PageStateKind = 'loading' | 'error' | 'empty' | 'ready';

export type PageStateInput = {
  /** The first fetch has not settled yet. */
  pending: boolean;
  /** The fetch failed. */
  failed: boolean;
  /** Something is already on screen to show. */
  hasData: boolean;
  /** The data is there but holds nothing to list. */
  empty?: boolean;
};

/** Data on screen always wins, so a failed refresh never wipes a page that was working. */
export function pageState(q: PageStateInput): PageStateKind {
  if (q.hasData) return q.empty ? 'empty' : 'ready';
  if (q.failed) return 'error';
  if (q.pending) return 'loading';
  return 'empty';
}

export type SkeletonShape = 'overview' | 'live' | 'insights' | 'triage' | 'list' | 'panels';

export type StatePage =
  | 'overview' | 'live' | 'insights' | 'startup' | 'spark' | 'issues' | 'crashes' | 'logs' | 'activity' | 'mods' | 'mod';

/** DeskLoading draws seven screens. Startup, Spark and Mod detail have none of their own, so they borrow the panel one. */
export const SKELETON_SHAPE: Record<StatePage, SkeletonShape> = {
  overview: 'overview',
  live: 'live',
  insights: 'insights',
  startup: 'panels',
  spark: 'panels',
  issues: 'triage',
  crashes: 'triage',
  logs: 'list',
  activity: 'list',
  mods: 'list',
  mod: 'panels',
};

/** Row title widths in percent. The same run repeats down every list in the board. */
export const LIST_ROWS = { widths: [40, 57, 74, 56, 73, 55, 72, 48, 66], height: 64 } as const;

export const TRIAGE_BLOCKS: ReadonlyArray<{ title: string; widths: readonly number[]; height: number }> = [
  { title: 'Needs you', widths: [40, 57, 74], height: 76 },
  { title: 'Worth knowing', widths: [40, 57], height: 64 },
  { title: 'History', widths: [40, 57], height: 64 },
];

export const INSIGHTS_TAB_WIDTHS = [64, 77, 90, 73, 86, 69, 82] as const;
export const LIVE_TAB_WIDTHS = [64, 77] as const;

/** What the page asked for, as the "Couldn't load" panel finishes its sentence. Only Backups is drawn on the board. */
export const ERROR_COPY: Record<StatePage, { what: string; asked: string }> = {
  overview: { what: 'Overview', asked: 'the server status' },
  live: { what: 'Live', asked: 'the live numbers' },
  insights: { what: 'Insights', asked: 'the performance numbers' },
  startup: { what: 'Startup', asked: 'the startup timing' },
  spark: { what: 'Spark', asked: 'the Spark profiles' },
  issues: { what: 'Issues', asked: 'the issue list' },
  crashes: { what: 'Crashes', asked: 'the crash list' },
  logs: { what: 'Logs', asked: 'the log files' },
  activity: { what: 'Activity', asked: 'the activity feed' },
  mods: { what: 'Mods', asked: 'the mod list' },
  mod: { what: 'This mod', asked: 'the mod details' },
};

function clock(d: Date, seconds: boolean): string {
  const two = (n: number) => String(n).padStart(2, '0');
  return `${two(d.getHours())}:${two(d.getMinutes())}${seconds ? `:${two(d.getSeconds())}` : ''}`;
}

/** The status line under a fresh error. */
export function failedLine(at: Date): string {
  return `Failed at ${clock(at, false)}.`;
}

/** The status line after Try again found nothing new. */
export function triedAgainLine(at: Date): string {
  return `Tried again at ${clock(at, true)}. Still no answer. If it keeps failing, make a support pack or check the server log.`;
}

export const HISTORY_EMPTY = {
  issue: { singular: 'issue', plural: 'issues' },
  crash: { singular: 'crash', plural: 'crashes' },
} as const;

export function emptyHistoryText(
  kind: keyof typeof HISTORY_EMPTY,
  o: { range: number; filtered: boolean; checkedAt?: string | null },
): string {
  const w = HISTORY_EMPTY[kind];
  if (o.filtered) return `No ${w.singular} matches these filters.`;
  return `No ${w.plural} in the last ${o.range} days${o.checkedAt ? `, checked at ${o.checkedAt}` : ''}.`;
}

function editDistance(a: string, b: string): number {
  const prev = Array.from({ length: b.length + 1 }, (_, i) => i);
  for (let i = 1; i <= a.length; i++) {
    let diag = prev[0]!;
    prev[0] = i;
    for (let j = 1; j <= b.length; j++) {
      const up = prev[j]!;
      prev[j] = Math.min(up + 1, prev[j - 1]! + 1, diag + (a[i - 1] === b[j - 1] ? 0 : 1));
      diag = up;
    }
  }
  return prev[b.length]!;
}

/** DeskErrors "Mod not found". The typo line only shows when an installed id is one or two letters away. */
export function modNotFoundText(id: string, installed: readonly string[]): { headline: string; sub: string } {
  const lower = id.toLowerCase();
  const near = lower.length >= 4 && installed.some((k) => {
    const d = editDistance(lower, k.toLowerCase());
    return d >= 1 && d <= 2;
  });
  return {
    headline: `No mod called “${id}” is installed.${near ? ' That looks like a typo, so check the spelling.' : ''}`,
    sub: 'It may have been removed or renamed since this link was made. Activity lists every mod that was added, removed or updated.',
  };
}
