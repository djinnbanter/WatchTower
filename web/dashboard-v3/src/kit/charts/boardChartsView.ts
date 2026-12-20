// Pure maths and spoken labels for the board charts (SegmentBar, TickBars, DayColumns, AreaLine).
// No React and no CSS here, so tsx --test can import it.

/** A token name without the leading dashes: the bar paints background: var(--<tone>). */
export type BarTone =
  | 'ink'
  | 'faint'
  | `ch-${'tps' | 'players' | 'heap' | 'cpu' | 'disk' | 'sand'}`
  | `${'needs' | 'serious' | 'good'}-fill`
  | 'wash-disk-other'
  | `ph-${1 | 2 | 3 | 4 | 5}`
  | `act-${'crash' | 'problem' | 'change' | 'server' | 'player' | 'command' | 'backup'}`;

export const toneVar = (t: BarTone | undefined) => `var(--${t ?? 'ink'})`;

/** One decimal at most, thousands separated, no trailing zero. */
export function fmtNum(n: number): string {
  if (!Number.isFinite(n)) return '0';
  return (Math.round(n * 10) / 10).toLocaleString('en-US', { maximumFractionDigits: 1 });
}

const clean = (v: number) => (Number.isFinite(v) && v > 0 ? v : 0);

/**
 * Percent width of each segment. With trackPx, every non zero segment gets at least minPx
 * (the boards use 3 px) and the others give way so the total stays 100.
 */
export function segmentWidths(values: number[], opts: { trackPx?: number; gapPx?: number; minPx?: number } = {}): number[] {
  const v = values.map(clean);
  const total = v.reduce((a, b) => a + b, 0);
  if (total === 0) return v.map(() => 0);
  const pct = v.map((x) => (x / total) * 100);
  const { trackPx, gapPx = 3, minPx = 3 } = opts;
  if (!trackPx) return pct;
  const live = v.filter((x) => x > 0).length;
  const avail = trackPx - gapPx * Math.max(0, live - 1);
  if (avail <= 0) return pct;
  const floor = (minPx / avail) * 100;
  if (floor * live >= 100) return v.map((x) => (x > 0 ? 100 / live : 0));
  const pinned = new Set<number>();
  for (let pass = 0; pass < live; pass++) {
    const free = pct.map((_, i) => i).filter((i) => v[i] > 0 && !pinned.has(i));
    const room = 100 - pinned.size * floor;
    const freeTotal = free.reduce((a, i) => a + v[i], 0);
    let grew = false;
    for (const i of free) {
      if ((v[i] / freeTotal) * room < floor) {
        pinned.add(i);
        grew = true;
      }
    }
    if (!grew) {
      const out = v.map(() => 0);
      for (const i of pinned) out[i] = floor;
      for (const i of free) out[i] = (v[i] / freeTotal) * room;
      return out;
    }
  }
  return pct;
}

/** Value axis top: 20 percent headroom over the data and the budget, rounded up to a clean step. */
export function tickScale(values: number[], budget?: number): { max: number } {
  const top = Math.max(0, budget ?? 0, ...values.filter((x) => Number.isFinite(x))) * 1.2;
  if (top <= 0) return { max: 1 };
  const step = Math.pow(10, Math.floor(Math.log10(top))) / 2;
  return { max: Math.round(Math.ceil(top / step - 1e-9) * step * 1e6) / 1e6 };
}

/** Pixel height of a bar inside a plot of the given height. */
export function barHeight(value: number, max: number, height: number): number {
  if (!Number.isFinite(value) || value <= 0 || max <= 0) return 0;
  return Math.min(height, (value / max) * height);
}

/** Distance of the budget line from the bottom of the plot, at its true value. */
export function budgetY(budget: number, max: number, height: number): number {
  return barHeight(budget, max, height);
}

export type TickPoint = { label: string; value: number; flag?: string };

/** "Average tick time per day in ms: Sun 28, Mon 30. The budget is 50 ms. Crash on Friday." */
export function ariaTickBars(label: string, points: TickPoint[], budget?: { value: number; unit: string }, ): string {
  let out = `${label}: ${points.map((p) => `${p.label} ${fmtNum(p.value)}`).join(', ')}.`;
  if (budget) out += ` The budget is ${fmtNum(budget.value)} ${budget.unit}.`;
  for (const p of points) if (p.flag) out += ` ${p.flag.replace(/\.+$/, '')}.`;
  return out;
}

export type Segment = { id?: string; label: string; value: number; tone?: BarTone };

const lowerFirst = (s: string) => (s ? s[0].toLowerCase() + s.slice(1) : s);

/** "Start took 142 seconds: mod construct 41.6, registry freeze 27.3". Lead is written by the caller. */
export function ariaSegments(lead: string, segments: Segment[]): string {
  if (segments.length === 0) return lead;
  return `${lead}: ${segments.map((s) => `${lowerFirst(s.label)} ${fmtNum(s.value)}`).join(', ')}`;
}

/** Height of a day column as a percent of the busiest day. A quiet day is drawn as a baseline, not a column. */
export function dayColumnPct(total: number, max: number): number {
  if (!Number.isFinite(total) || total <= 0 || max <= 0) return 0;
  return Math.min(100, Math.round((total / max) * 100));
}

/** Gap between day columns: wide for a week, tight for a month (DeskActivity). */
export function dayGap(days: number): number {
  return days > 10 ? 3 : 10;
}

export function ariaDayColumns(label: string, days: { label: string; total: number }[]): string {
  return `${label}: ${days.map((d) => `${d.label} ${fmtNum(d.total)}`).join(', ')}.`;
}

const r2 = (n: number) => Math.round(n * 100) / 100;

/** Points for an SVG polyline and a closed area path, in a width by height box with y up. */
export function areaPoints(
  values: number[],
  box: { max: number; width: number; height: number },
): { line: string; area: string; budget: (v: number) => number } {
  const { max, width, height } = box;
  const y = (v: number) => (max > 0 ? r2(height - Math.min(Math.max(v, 0), max) / max * height) : height);
  const n = values.length;
  let pts: [number, number][] = [];
  values.forEach((v, i) => {
    if (Number.isFinite(v)) pts.push([r2(n > 1 ? (i / (n - 1)) * width : 0), y(v)]);
  });
  if (pts.length === 1) pts = [[0, pts[0][1]], [width, pts[0][1]]];
  const line = pts.map(([px, py]) => `${px},${py}`).join(' ');
  const area = pts.length
    ? `M${pts.map(([px, py]) => `${px},${py}`).join(' L')} L${pts[pts.length - 1][0]},${height} L${pts[0][0]},${height} Z`
    : '';
  return { line, area, budget: y };
}

/** Y axis labels top to bottom: the top, the middle, zero. */
export function areaAxis(max: number): string[] {
  return [fmtNum(max), fmtNum(max / 2), '0'];
}
