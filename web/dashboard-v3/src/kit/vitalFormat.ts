export type VitalKind = 'tps' | 'mspt' | 'players' | 'heap' | 'percent';

export const NOT_REPORTED = 'Not reported';

/** How each kind is printed: decimal places and the text after the number. Heap values are in GB. */
export const VITAL_SPEC: Record<VitalKind, { digits: number; suffix: string }> = {
  tps: { digits: 1, suffix: '' },
  mspt: { digits: 0, suffix: ' ms' },
  players: { digits: 0, suffix: '' },
  heap: { digits: 1, suffix: ' GB' },
  percent: { digits: 0, suffix: '%' },
};

/** Rounds to the kind's places; a value that rounds to zero prints as 0, never -0. */
export function roundVital(kind: VitalKind, value: number): number {
  const f = 10 ** VITAL_SPEC[kind].digits;
  const r = Math.round(value * f) / f;
  return r === 0 ? 0 : r;
}

export function formatVital(kind: VitalKind, value: number | null | undefined): string {
  if (typeof value !== 'number' || !Number.isFinite(value)) return NOT_REPORTED;
  const { digits, suffix } = VITAL_SPEC[kind];
  return `${roundVital(kind, value).toFixed(digits)}${suffix}`;
}

export function meterPercent(value: number | null | undefined, max: number | null | undefined): number | null {
  if (typeof value !== 'number' || typeof max !== 'number') return null;
  if (!Number.isFinite(value) || !Number.isFinite(max) || max <= 0) return null;
  return Math.min(100, Math.max(0, (value / max) * 100));
}

/** The mono axis row under an age bar, as DeskBackups draws it: "03:00 made", "now 21:46", "late 03:00". */
export function meterAxisLabels(made?: string | null, now?: string | null, late?: string | null): string[] {
  const out: string[] = [];
  if (made) out.push(`${made} made`);
  if (now) out.push(`now ${now}`);
  if (late) out.push(`late ${late}`);
  return out;
}
