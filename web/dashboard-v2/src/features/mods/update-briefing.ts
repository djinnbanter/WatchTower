export type UpdateBand = 'safe' | 'caution' | 'breaking' | 'unknown';

export const BRIEFING_BAND_ORDER: UpdateBand[] = ['breaking', 'caution', 'unknown', 'safe'];

export type BriefingCounts = {
  total: number;
  safe: number;
  caution: number;
  breaking: number;
  unknown: number;
};

export function briefingCounts(
  updates: Array<{ band: UpdateBand }>,
): BriefingCounts {
  const out: BriefingCounts = {
    total: updates.length,
    safe: 0,
    caution: 0,
    breaking: 0,
    unknown: 0,
  };
  for (const u of updates) {
    if (u.band === 'safe') out.safe += 1;
    else if (u.band === 'caution') out.caution += 1;
    else if (u.band === 'breaking') out.breaking += 1;
    else out.unknown += 1;
  }
  return out;
}

export function briefingLead(counts: BriefingCounts): string {
  const { total, caution, breaking, unknown } = counts;
  if (total === 0) return 'No updates in this pack.';
  const jars = total === 1 ? '1 newer jar' : `${total} newer jars`;
  if (breaking > 0) {
    const n = breaking === 1 ? '1 would break this pack' : `${breaking} would break this pack`;
    return `${jars}. ${n} — start there.`;
  }
  if (caution > 0) {
    const n = caution === 1 ? '1 still needs a closer look' : `${caution} still need a closer look`;
    return `${jars}. Nothing looks like a hard break; ${n}.`;
  }
  if (unknown > 0) {
    const n = unknown === 1 ? '1 of them' : `${unknown} of them`;
    return `${jars}. WatchTower could not judge pack impact for ${n}.`;
  }
  return `${jars}. WatchTower did not find pack blockers.`;
}

export function briefingSectionTitle(band: UpdateBand, count: number): string {
  if (band === 'breaking') return `Don't touch yet (${count})`;
  if (band === 'caution') return `Look before you swap (${count})`;
  if (band === 'unknown') return `No pack-impact data (${count})`;
  return `No pack blockers (${count})`;
}

export function bandBadgeLabel(band: UpdateBand): string {
  if (band === 'breaking') return 'Break';
  if (band === 'caution') return 'Caution';
  if (band === 'safe') return 'Safe';
  return 'Unknown';
}

export function collapseSafeByDefault(counts: BriefingCounts): boolean {
  return counts.safe > 8 && (counts.breaking > 0 || counts.caution > 0);
}
