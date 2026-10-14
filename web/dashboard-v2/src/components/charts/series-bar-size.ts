const FIVE_MIN_MS = 5 * 60_000;
const FIFTEEN_MIN_MS = 15 * 60_000;

/** Bar thickness by sample count so short series don’t look like toothpicks. */
export function barMaxSizeForPoints(points: number, trackCount = 1, windowMs?: number): number {
  if (trackCount > 1) return 6;
  if (points <= 2) return 64;
  if (points <= 4) return 40;
  if (points <= 16 || (windowMs != null && windowMs <= FIVE_MIN_MS)) return 28;
  if (points <= 32 || (windowMs != null && windowMs <= FIFTEEN_MIN_MS)) return 16;
  return 10;
}

export function barCategoryGapForPoints(points: number, windowMs?: number): string {
  if (points <= 2) return '24%';
  if (points <= 4) return '18%';
  if (points <= 16 || (windowMs != null && windowMs <= FIVE_MIN_MS)) return '12%';
  if (points <= 32 || (windowMs != null && windowMs <= FIFTEEN_MIN_MS)) return '10%';
  return '8%';
}
