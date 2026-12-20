// Pure helpers for the Live charts' time axis. Points sit where their timestamp says, not where their index says.

/** Longest the chart's right edge may run ahead of the newest reading, so a stalled poll shows a gap, not a drift. */
export const AXIS_LEAD_MS = 12_000;

export type Domain = [number, number];

/** A bucketed point from the server: `avg` is the line, `max` the faint peak. Raw points carry only `v`. */
export type WirePoint = { t?: unknown; v?: unknown; avg?: unknown; max?: unknown };

export type ReadPoint = { ms: number; value: number; max?: number };

/** Reads one history point. The line uses `avg` when the server bucketed, else the raw `v`. `max` is kept only when it rises above the line. */
export function readPoint(pt: unknown): ReadPoint | null {
  if (!pt || typeof pt !== 'object') return null;
  const p = pt as WirePoint;
  if (typeof p.t !== 'string') return null;
  const ms = Date.parse(p.t);
  if (Number.isNaN(ms)) return null;
  const value = typeof p.avg === 'number' && Number.isFinite(p.avg) ? p.avg : typeof p.v === 'number' && Number.isFinite(p.v) ? p.v : null;
  if (value === null) return null;
  const max = typeof p.max === 'number' && Number.isFinite(p.max) && p.max > value ? p.max : undefined;
  return max === undefined ? { ms, value } : { ms, value, max };
}

/** How often the chart edge moves while live. About a pixel of travel, never faster than 2 s or slower than 30 s. */
export function axisStepMs(spanMs: number): number {
  return Math.min(30_000, Math.max(2_000, Math.round(spanMs / 500 / 1000) * 1000));
}

/** The clock reading rounded down to a step, so the chart redraws once per step and not once per second. */
export function quantiseNow(nowMs: number, stepMs: number): number {
  return stepMs > 0 ? Math.floor(nowMs / stepMs) * stepMs : nowMs;
}

export type TimeAxis = {
  spanMs: number;
  /** True when the right edge follows the clock. */
  live: boolean;
  /** Edge for a fixed window (history or custom range). Null while live. */
  fixed: Domain | null;
  /** Newest reading, the anchor for a live window and the right edge for a history window. */
  dataEndMs: number | null;
};

/** The x domain to draw. Live: [edge - span, edge], edge following the clock but never more than the lead past the newest reading. */
export function domainFor(axis: TimeAxis, quantisedNowMs: number): Domain {
  if (axis.fixed) return axis.fixed;
  const anchor = axis.dataEndMs ?? quantisedNowMs;
  const edge = axis.live ? Math.min(Math.max(quantisedNowMs, anchor), anchor + AXIS_LEAD_MS) : anchor;
  return [edge - axis.spanMs, edge];
}

const STEPS_MS = [
  60_000, 120_000, 300_000, 600_000, 900_000, 1_800_000, 3_600_000, 7_200_000, 10_800_000, 21_600_000, 43_200_000, 86_400_000,
  2 * 86_400_000, 7 * 86_400_000,
];

/** Round-number ticks inside the domain, about `want` of them. They sit on multiples of the step, so they slide with the data. */
export function timeTicks(domain: Domain, want = 5): number[] {
  const [lo, hi] = domain;
  if (!(hi > lo)) return [];
  const raw = (hi - lo) / want;
  const step = STEPS_MS.find((s) => s >= raw) ?? STEPS_MS[STEPS_MS.length - 1]!;
  const out: number[] = [];
  for (let t = Math.ceil(lo / step) * step; t <= hi; t += step) out.push(t);
  return out;
}

/** X position in a 0..width box for a time inside the domain. */
export function xAt(ms: number, domain: Domain, width: number): number {
  const span = domain[1] - domain[0];
  return span > 0 ? Math.round(((ms - domain[0]) / span) * width * 100) / 100 : 0;
}

export type TimedRow = Record<string, string | number>;

/** SVG points for a line of one key, placed by time. Rows without that key are skipped. Points outside the domain are clipped by the svg. */
export function timeLine(
  rows: readonly TimedRow[],
  key: string,
  domain: Domain,
  box: { lo: number; hi: number; width: number; height: number },
): { line: string; area: string; lastX: number | null } {
  const { lo, hi, width, height } = box;
  const span = hi - lo;
  const y = (v: number) => (span > 0 ? Math.round((height - (Math.min(Math.max(v, lo), hi) - lo) / span * height) * 100) / 100 : height);
  const pts: Array<[number, number]> = [];
  for (const r of rows) {
    const v = r[key];
    const ms = r.ms;
    if (typeof v === 'number' && Number.isFinite(v) && typeof ms === 'number') pts.push([xAt(ms, domain, width), y(v)]);
  }
  if (pts.length === 0) return { line: '', area: '', lastX: null };
  const lone = pts.length === 1 ? ([[pts[0]![0], pts[0]![1]], [Math.min(width, pts[0]![0] + 1), pts[0]![1]]] as Array<[number, number]>) : pts;
  const line = lone.map(([px, py]) => `${px},${py}`).join(' ');
  const last = lone[lone.length - 1]!;
  const area = `M${lone.map(([px, py]) => `${px},${py}`).join(' L')} L${last[0]},${height} L${lone[0]![0]},${height} Z`;
  return { line, area, lastX: last[0] };
}

/** A closed path between a line and its peak line, for the faint max band. Empty when no row has a peak. */
export function bandPath(
  rows: readonly TimedRow[],
  key: string,
  domain: Domain,
  box: { lo: number; hi: number; width: number; height: number },
): string {
  const { lo, hi, width, height } = box;
  const span = hi - lo;
  if (!(span > 0)) return '';
  const y = (v: number) => Math.round((height - (Math.min(Math.max(v, lo), hi) - lo) / span * height) * 100) / 100;
  const top: string[] = [];
  const bottom: string[] = [];
  for (const r of rows) {
    const v = r[key];
    const m = r[`${key}_max`];
    const ms = r.ms;
    if (typeof v !== 'number' || typeof ms !== 'number') continue;
    const x = xAt(ms, domain, width);
    top.push(`${x},${y(typeof m === 'number' ? m : v)}`);
    bottom.push(`${x},${y(v)}`);
  }
  if (!rows.some((r) => typeof r[`${key}_max`] === 'number')) return '';
  return `M${top.join(' L')} L${bottom.reverse().join(' L')} Z`;
}

/** Index of the row nearest to a time, by binary search over rows sorted by `ms`. -1 when there are no rows. */
export function nearestRow(rows: readonly TimedRow[], ms: number): number {
  if (rows.length === 0) return -1;
  let lo = 0;
  let hi = rows.length - 1;
  while (lo < hi) {
    const mid = (lo + hi) >> 1;
    if ((rows[mid]!.ms as number) < ms) lo = mid + 1;
    else hi = mid;
  }
  if (lo > 0 && Math.abs((rows[lo - 1]!.ms as number) - ms) <= Math.abs((rows[lo]!.ms as number) - ms)) return lo - 1;
  return lo;
}

/** Keeps the last result while the arguments are identical (compared with ===). For memoising chart data outside React. */
export function memoLast<A extends readonly unknown[], R>(fn: (...args: A) => R): (...args: A) => R {
  let prev: A | null = null;
  let out: R;
  return (...args: A): R => {
    if (prev && prev.length === args.length && prev.every((v, i) => v === args[i])) return out;
    prev = args;
    out = fn(...args);
    return out;
  };
}
