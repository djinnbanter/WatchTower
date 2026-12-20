export const CHANNEL = {
  tps: 'var(--ch-tps)',
  players: 'var(--ch-players)',
  heap: 'var(--ch-heap)',
  cpu: 'var(--ch-cpu)',
  disk: 'var(--ch-disk)',
} as const;

export type Channel = keyof typeof CHANNEL;

export const AXIS = {
  tick: { fill: 'var(--mute)', fontSize: 12, fontFamily: 'var(--font-mono)' },
  grid: 'var(--hair)',
  baseline: 'var(--line)',
  budget: 'var(--mute)',
} as const;

/** Tooltip surface: DeskLive and DeskInsights popovers sit on --s2 with a --line border. */
export const TOOLTIP = {
  background: 'var(--s2)',
  border: '1px solid var(--line)',
  borderRadius: 'var(--radius-ctl)',
  fontSize: 12,
  fontFamily: 'var(--font-mono)',
  color: 'var(--ink)',
} as const;

/** Hover cursors. Recharts defaults to a hex grey, which reads wrong on dark and on light. */
export const CURSOR = {
  line: { stroke: 'var(--line)' },
  bar: { fill: 'rgb(var(--ink-rgb) / 0.05)' },
} as const;

/** Floor for a value axis. Returns 0 unless the values sit in a tight band far from zero. */
export function axisFloor(values: number[], opts: { minSpan?: number } = {}): number {
  const finite = values.filter((v) => Number.isFinite(v));
  if (finite.length === 0) return 0;
  const min = Math.min(...finite);
  const max = Math.max(...finite);
  if (min <= 0) return 0;
  const span = max - min;
  if (span >= min * 0.25) return 0;
  return Math.max(0, Math.floor(min - Math.max(opts.minSpan ?? 1, span)));
}

export function axisCaption(floor: number, unit: string): string | null {
  return floor > 0 ? `Axis starts at ${floor} ${unit}` : null;
}

export function prefersReducedMotion(): boolean {
  return typeof window !== 'undefined' && typeof window.matchMedia === 'function'
    ? window.matchMedia('(prefers-reduced-motion: reduce)').matches
    : false;
}

/** Lower bound of a value axis. A pinned floor wins, any negative value goes auto, otherwise the data floor. */
export function domainLow(values: number[], pinned?: number): number | 'auto' {
  if (pinned !== undefined) return pinned;
  if (values.some((v) => v < 0)) return 'auto';
  return axisFloor(values);
}

/** Animate on the first non-empty draw only. firstData is the array of that draw, null until one happens. */
export function shouldAnimate(s: {
  reducedMotion: boolean;
  firstData: unknown;
  data: unknown;
  ended: boolean;
}): boolean {
  if (s.reducedMotion || s.ended) return false;
  return s.firstData === null || s.firstData === s.data;
}

/** Spoken label plus budget label, one full stop between and at the end. */
export function budgetAria(base: string, budget?: { label: string }): string {
  if (!budget) return base;
  const strip = (t: string) => t.replace(/\.+\s*$/, '');
  return `${strip(base)}. ${strip(budget.label)}.`;
}
