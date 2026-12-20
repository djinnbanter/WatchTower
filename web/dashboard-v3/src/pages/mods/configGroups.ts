import type { ModsConfigListFile } from './modsTypes';
import { configPathMatchesMod } from './tomlForm';

export const RECENT_EDIT_SECONDS = 7 * 24 * 3600;

export type ConfigModRef = {
  id: string;
  displayName: string;
  modrinthSlug?: string;
  modrinthIconUrl?: string;
};

export type ConfigSide = 'client' | 'server' | 'both' | 'unknown';

export const OTHER_GROUP_TITLE = 'Not matched to a mod';

/** Which side a file is for, from the -client / -server / -common ending. */
export function configSide(path: string): ConfigSide {
  const p = norm(path);
  if (/-client\.[a-z0-9]+$/.test(p)) return 'client';
  if (/-server\.[a-z0-9]+$/.test(p)) return 'server';
  if (/-common\.[a-z0-9]+$/.test(p)) return 'both';
  return 'unknown';
}

export type ConfigGroup = {
  mod: ConfigModRef;
  files: ModsConfigListFile[];
  /** Side of the whole group: both when it has a common file or files for both sides. */
  side: ConfigSide;
  /** True when any file changed in the last 7 days. */
  edited: boolean;
};

export type GroupedConfigs = {
  groups: ConfigGroup[];
  /** Files that match no installed mod. */
  other: ModsConfigListFile[];
  otherEdited: boolean;
};

function norm(s: string): string {
  return s.trim().toLowerCase().replace(/\\/g, '/');
}

/** Higher is a closer match. 0 means no match. Longer ids and a name that starts the path win. */
function matchScore(path: string, mod: ConfigModRef, owner?: string | null): number {
  if (owner) return norm(owner) === norm(mod.id) ? 5000 : 0;
  if (!configPathMatchesMod(path, { id: mod.id, modrinth_slug: mod.modrinthSlug })) return 0;
  const rest = norm(path).replace(/^config\//, '');
  const names = [mod.id, mod.modrinthSlug].filter(Boolean).map((n) => norm(n as string));
  let best = 1;
  for (const n of names) {
    if (rest === n || /^[/_.-]/.test(rest.slice(n.length)) && rest.startsWith(n)) {
      best = Math.max(best, 1000 + n.length);
    } else {
      best = Math.max(best, n.length);
    }
  }
  return best;
}

export function isRecentlyEdited(file: ModsConfigListFile, nowSec: number): boolean {
  return Number.isFinite(file.mtime) && file.mtime > 0 && nowSec - file.mtime <= RECENT_EDIT_SECONDS;
}

/** Puts each config file under the one installed mod it belongs to. */
export function groupConfigsByMod(
  files: ModsConfigListFile[],
  mods: ConfigModRef[],
  nowSec: number,
): GroupedConfigs {
  const byMod = new Map<string, ConfigGroup>();
  const other: ModsConfigListFile[] = [];
  for (const file of files) {
    // The server's owner first. If that mod is not installed, fall back to the exact file name.
    const pick = (owner?: string | null): ConfigModRef | null => {
      let best: ConfigModRef | null = null;
      let bestScore = 0;
      for (const mod of mods) {
        const score = matchScore(file.path, mod, owner);
        if (score > bestScore) {
          bestScore = score;
          best = mod;
        }
      }
      return best;
    };
    const bestMod = pick(file.owner_mod_id) ?? (file.owner_mod_id ? pick(null) : null);
    if (!bestMod) {
      other.push(file);
      continue;
    }
    const group = byMod.get(bestMod.id) ?? { mod: bestMod, files: [], side: 'unknown' as ConfigSide, edited: false };
    group.files.push(file);
    if (isRecentlyEdited(file, nowSec)) group.edited = true;
    byMod.set(bestMod.id, group);
  }
  const groups = [...byMod.values()].sort(
    (a, b) =>
      Number(b.edited) - Number(a.edited) ||
      a.mod.displayName.localeCompare(b.mod.displayName, undefined, { sensitivity: 'base' }),
  );
  for (const g of groups) {
    g.files.sort((a, b) => a.path.localeCompare(b.path));
    g.side = groupSide(g.files);
  }
  other.sort((a, b) => a.path.localeCompare(b.path));
  return { groups, other, otherEdited: other.some((f) => isRecentlyEdited(f, nowSec)) };
}

function groupSide(files: ModsConfigListFile[]): ConfigSide {
  const sides = new Set(files.map((f) => configSide(f.path)));
  if (sides.has('both') || (sides.has('client') && sides.has('server'))) return 'both';
  if (sides.has('client') && sides.size === 1) return 'client';
  if (sides.has('server')) return 'server';
  return sides.has('client') ? 'both' : 'unknown';
}

/** The group for a mod id given in the address, or null. */
export function pickModGroup(grouped: GroupedConfigs, modId: string | null | undefined): string | null {
  if (!modId) return null;
  const id = modId.trim().toLowerCase();
  return grouped.groups.find((g) => g.mod.id.toLowerCase() === id)?.mod.id ?? null;
}

/** Case-insensitive match on a mod's name or id, or any of its file paths. */
export function filterConfigGroups(groups: ConfigGroup[], query: string): ConfigGroup[] {
  const q = query.trim().toLowerCase();
  if (!q) return groups;
  return groups.filter(
    (g) =>
      g.mod.displayName.toLowerCase().includes(q) ||
      g.mod.id.toLowerCase().includes(q) ||
      g.files.some((f) => f.path.toLowerCase().includes(q)),
  );
}

/** File name without the config/ prefix, for the card title. */
export function configFileLabel(path: string): string {
  return path.replace(/^config\//, '');
}

/** Short word for the kind of editor the file gets. */
export function configKindLabel(path: string): string {
  const m = /\.([a-z0-9]+)$/i.exec(path);
  return m ? m[1]!.toUpperCase() : 'Text';
}
