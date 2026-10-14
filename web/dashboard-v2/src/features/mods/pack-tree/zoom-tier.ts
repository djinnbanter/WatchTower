export type ZoomTier = 'far' | 'middle' | 'near';

export const ZOOM_FAR_MAX = 0.45;
export const ZOOM_NEAR_MIN = 1;

const LABEL_SHORT = 11;
const LABEL_LONG = 14;

export function zoomTier(k: number): ZoomTier {
  if (k < ZOOM_FAR_MAX) return 'far';
  return k < ZOOM_NEAR_MIN ? 'middle' : 'near';
}

/** Tile text for this zoom; null means icon only. Emphasised = selected, hovered or a neighbour. */
export function tileLabel(name: string, tier: ZoomTier, emphasized: boolean): string | null {
  if (tier === 'far' && !emphasized) return null;
  const max = tier === 'near' || emphasized ? LABEL_LONG : LABEL_SHORT;
  const t = name.trim();
  return t.length <= max ? t : `${t.slice(0, max - 1)}…`;
}

export function showLibraryBadges(tier: ZoomTier): boolean {
  return tier === 'near';
}
