// A local copy of the last account appearance, used only to paint the first frame.
// The account value always wins; this never becomes the source of truth.
import {
  normalizeAccent,
  normalizeDensity,
  normalizeFont,
  normalizeMotion,
  normalizeSpacing,
  normalizeTheme,
  type AccentChoice,
  type DensityChoice,
  type FontChoice,
  type MotionChoice,
  type SpacingChoice,
  type ThemeChoice,
} from './appearance';

export const APPEARANCE_CACHE_KEY = 'wt.appearance';

export type StorageLike = Pick<Storage, 'getItem' | 'setItem'>;
export type CachedAppearance = {
  theme?: ThemeChoice;
  accent?: AccentChoice;
  font?: FontChoice;
  spacing?: SpacingChoice;
  motion?: MotionChoice;
  density?: DensityChoice;
};

export function readAppearance(storage: StorageLike | undefined): CachedAppearance | undefined {
  let raw: string | null;
  try {
    raw = storage?.getItem(APPEARANCE_CACHE_KEY) ?? null;
  } catch {
    return undefined;
  }
  if (!raw) return undefined;
  let data: unknown;
  try {
    data = JSON.parse(raw);
  } catch {
    return undefined;
  }
  if (!data || typeof data !== 'object' || Array.isArray(data)) return undefined;
  const theme = normalizeTheme((data as Record<string, unknown>).theme);
  const accent = normalizeAccent((data as Record<string, unknown>).accent);
  const font = normalizeFont((data as Record<string, unknown>).font);
  const raw3 = data as Record<string, unknown>;
  const display = {
    ...(raw3.spacing !== undefined ? { spacing: normalizeSpacing(raw3.spacing) } : {}),
    ...(raw3.motion !== undefined ? { motion: normalizeMotion(raw3.motion) } : {}),
    ...(raw3.density !== undefined ? { density: normalizeDensity(raw3.density) } : {}),
  };
  if (!theme && !accent && !font && Object.keys(display).length === 0) return undefined;
  return { theme, accent, ...(font ? { font } : {}), ...display };
}

export function writeAppearance(storage: StorageLike | undefined, value: CachedAppearance): void {
  const out: CachedAppearance = {};
  const theme = normalizeTheme(value.theme);
  const accent = normalizeAccent(value.accent);
  if (theme) out.theme = theme;
  if (accent) out.accent = accent;
  const font = normalizeFont(value.font);
  if (font) out.font = font;
  if (value.spacing !== undefined) out.spacing = normalizeSpacing(value.spacing);
  if (value.motion !== undefined) out.motion = normalizeMotion(value.motion);
  if (value.density !== undefined) out.density = normalizeDensity(value.density);
  try {
    storage?.setItem(APPEARANCE_CACHE_KEY, JSON.stringify(out));
  } catch {
    // Private mode or a full quota: the cache is only a nicety.
  }
}
