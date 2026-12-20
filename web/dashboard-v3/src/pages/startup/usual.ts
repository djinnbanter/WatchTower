// The "usual start" number Overview and Startup both show: the middle value of the other starts.
// Pure, so tsx --test can import it.

const round1 = (n: number) => Math.round(n * 10) / 10;

/** Middle value of the finite numbers, rounded to 0.1. Null when there are none. */
export function median(values: number[]): number | null {
  const finite = values.filter((v) => Number.isFinite(v)).sort((a, b) => a - b);
  if (finite.length === 0) return null;
  const mid = Math.floor(finite.length / 2);
  const raw = finite.length % 2 === 1 ? finite[mid]! : (finite[mid - 1]! + finite[mid]!) / 2;
  return round1(raw);
}

/** Starts needed before "usual" means anything: the latest one plus at least two others. */
export const USUAL_MIN_STARTS = 3;

/** Start totals, oldest first, latest last. The usual start is the median of every start but the latest. */
export function usualStartSec(totalsOldestFirst: number[]): number | null {
  const finite = totalsOldestFirst.filter((v) => Number.isFinite(v));
  if (finite.length < USUAL_MIN_STARTS) return null;
  return median(finite.slice(0, -1));
}
