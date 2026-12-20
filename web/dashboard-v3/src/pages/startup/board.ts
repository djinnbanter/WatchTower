// Pure helpers for the DeskStartup board: chart axes, the change wording, the trend sentence and spoken labels.
// No React and no CSS, so tsx --test can import it. Wording matches DeskStartup.dc.html.
import { NOT_REPORTED } from '../../kit/vitalFormat';

const round1 = (n: number) => Math.round(n * 10) / 10;
const fix1 = (n: number) => round1(n).toFixed(1);

/** Top of the history axis: the tallest start rounded up to a 50 s mark (the board draws 150 s for a 142 s start). */
export function axisTop(maxTotal: number): number {
  if (!Number.isFinite(maxTotal) || maxTotal <= 0) return 50;
  return Math.max(50, Math.ceil(maxTotal / 50) * 50);
}

/** Top of the one part chart: even marks (0, half, top), never under 20 s. */
export function miniAxisTop(maxSec: number): number {
  if (!Number.isFinite(maxSec) || maxSec <= 0) return 20;
  return Math.max(20, Math.ceil(maxSec / 20) * 20);
}

/** "+12.3 s", "−4.1 s" (a real minus sign) or "about the same" under a second. */
export function changeText(delta: number | null): string {
  if (delta === null || !Number.isFinite(delta)) return NOT_REPORTED;
  if (Math.abs(delta) < 1) return 'about the same';
  return `${delta > 0 ? '+' : '−'}${fix1(Math.abs(delta))} s`;
}

/** One decimal at most, no trailing zero: 142 and 129.5. */
export function rn(x: number): string {
  return String(round1(x));
}

/** A part named inside a sentence. The datapack part reads as an activity. */
export function sayPart(id: string, label: string): string {
  return id === 'datapack_load' ? 'datapack and loot loading' : label.toLowerCase();
}

function medianOf(values: number[]): number {
  const v = [...values].sort((a, b) => a - b);
  const mid = Math.floor(v.length / 2);
  return v.length % 2 ? v[mid]! : (v[mid - 1]! + v[mid]!) / 2;
}

const WIDE = 3;

/**
 * One sentence about how a part has moved across the starts, for the picked start.
 * values and labels are oldest first; a start with no figure for the part is null.
 * "grew again" is only said for the latest start, and only when it is longer than the start before it.
 */
export function trendText(input: { values: Array<number | null>; labels: string[]; active: number; usual: number | null }): string {
  const { values, labels, active, usual } = input;
  const cur = values[active];
  if (typeof cur !== 'number') return '';
  const known = values.filter((v): v is number => typeof v === 'number');
  const med = medianOf(known);
  if (cur > med + WIDE) {
    let from = active;
    while (from > 0) {
      const prev = values[from - 1];
      if (typeof prev === 'number' && prev > med + WIDE) from--;
      else break;
    }
    let out = `Above its usual since ${labels[from] ?? 'an earlier start'}.`;
    const prev = active > 0 ? values[active - 1] : null;
    if (active === values.length - 1 && from < active && typeof prev === 'number' && cur > prev) {
      out += ' It grew again on this start.';
    }
    return out;
  }
  const normal = known.filter((v) => Math.abs(v - med) <= WIDE);
  const range = `${fix1(Math.min(...normal))} to ${fix1(Math.max(...normal))} s`;
  const longer = values
    .map((v, i) => (i !== active && typeof v === 'number' && v > med + WIDE ? (labels[i] ?? '') : ''))
    .filter(Boolean);
  const note = longer.length ? ` It ran longer on ${longer.join(' and ')}.` : '';
  const d = usual === null ? cur - med : cur - usual;
  if (Math.abs(d) < 1) return `About usual on this start. Its normal range is ${range}.${note}`;
  return `${d > 0 ? 'A little slower' : 'A little faster'} than usual on this start, inside its normal range of ${range}.${note}`;
}

/** Spoken name of one history column. */
export function columnAria(c: {
  label: string;
  doneClock: string;
  total: number;
  status: string;
  partLabel: string | null;
  partSec: number | null;
}): string {
  const s = c.status.trim().toLowerCase();
  const ending = s === 'warnings' || s === 'warning' ? ', with warnings' : s === 'failed' || s === 'error' ? ', failed' : s === 'ok' || s === 'healthy' ? ', clean' : '';
  const done = c.doneClock ? `, done at ${c.doneClock}` : '';
  const part = c.partLabel !== null && c.partSec !== null ? ` ${c.partLabel} ${fix1(c.partSec)} s.` : '';
  return `${c.label}${done}, ${fix1(c.total)} seconds${ending}.${part}`;
}

const starts = (n: number) => `${n} ${n === 1 ? 'start' : 'starts'}`;

/** Spoken label of the history chart. */
export function historyAria(rows: Array<{ label: string; total: number }>, highlighted: string | null): string {
  const list = rows.map((r) => `${r.label} ${fix1(r.total)}`).join(', ');
  const tail = highlighted ? ` ${highlighted} is highlighted.` : '';
  return `Start times for the last ${starts(rows.length)}, in seconds: ${list}.${tail}`;
}

/** Spoken label of the one part chart. */
export function miniChartAria(partLabel: string, rows: Array<{ label: string; sec: number }>, usual: number | null): string {
  const list = rows.map((r) => `${r.label} ${fix1(r.sec)}`).join(', ');
  const tail = usual !== null ? ` Usual ${fix1(usual)} s.` : '';
  return `${partLabel} over the last ${starts(rows.length)}, in seconds: ${list}.${tail}`;
}
