import { str } from '@/lib/utils';

const SQUARE_MIN = 0.8;
const SQUARE_MAX = 1.25;

type IconMod = Record<string, unknown> | null | undefined;

export function jarIconUrl(id: string): string {
  return `/api/mods/icon?id=${encodeURIComponent(id)}`;
}

function logoRatio(mod: Record<string, unknown>): number | null {
  const w = Number(mod.logo_w);
  const h = Number(mod.logo_h);
  if (!str(mod.logo_path) || !(w > 0) || !(h > 0)) return null;
  return w / h;
}

/** Icon URLs to try in order: square jar logo, then Modrinth. Empty means use the letter tile. */
export function modIconSources(mod: IconMod): string[] {
  if (!mod) return [];
  const out: string[] = [];
  const id = str(mod.id);
  const ratio = logoRatio(mod);
  if (id && ratio != null && ratio >= SQUARE_MIN && ratio <= SQUARE_MAX) out.push(jarIconUrl(id));
  const remote = str(mod.modrinth_icon_url) || str(mod.icon_url);
  if (remote) out.push(remote);
  return out;
}

/** Wide jar logos (banners) are only shown large, in the inspector. */
export function modBannerUrl(mod: IconMod): string | undefined {
  if (!mod) return undefined;
  const id = str(mod.id);
  const ratio = logoRatio(mod);
  return id && ratio != null && ratio > SQUARE_MAX ? jarIconUrl(id) : undefined;
}

export function modLetter(name: string): string {
  return (name || '?').trim().charAt(0).toUpperCase() || '?';
}
