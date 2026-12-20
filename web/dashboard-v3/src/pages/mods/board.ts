import type { Tone } from '../../kit/Tag';

/** Fields of a catalog row that the board words read. Keeps this file free of view.ts. */
export type BoardMod = {
  id: string;
  displayName: string;
  disabled: boolean;
  hasProblem: boolean;
  problemLabel?: string;
  isOnModrinth: boolean;
  hasUpdate: boolean;
  sideBucket: 'server' | 'client' | 'both' | 'unknown';
};

export type BoardEdge = {
  modId: string;
  displayName: string;
  version?: string;
  mandatory: boolean;
  installed: boolean;
};

const MID = '·';

/** DeskMods pack line: NeoForge, Minecraft, then the side split. Both-sides is the rest. */
export function packLineBoard(p: {
  neoforge?: string;
  minecraft?: string;
  total: number;
  server: number;
  client: number;
  /** Mods with no side yet; counted on their own so the four numbers add up to the total. */
  unknown?: number;
}): string {
  const parts: string[] = [];
  if (p.neoforge) parts.push(`NeoForge ${p.neoforge}`);
  if (p.minecraft) parts.push(`Minecraft ${p.minecraft}`);
  const unknown = p.unknown ?? 0;
  const both = Math.max(0, p.total - p.server - p.client - unknown);
  const unknownPart = unknown > 0 ? `, ${unknown} side unknown` : '';
  parts.push(`${p.total} ${p.total === 1 ? 'mod' : 'mods'}: ${both} for both sides, ${p.server} server only, ${p.client} client only${unknownPart}`);
  return parts.join(` ${MID} `);
}

export function sideWord(bucket: BoardMod['sideBucket']): string {
  return bucket === 'both' ? 'Both' : bucket === 'server' ? 'Server' : bucket === 'client' ? 'Client' : 'Unknown';
}

/**
 * The About "Side" fact. A mod on the keep-on-the-server list says so, and is never "players don't need it" unless
 * its side really is server only.
 */
export function sideFact(bucket: BoardMod['sideBucket'], keepOnServer = false): string {
  if (keepOnServer && bucket !== 'server') {
    return `${bucket === 'unknown' ? 'Side unknown' : sideWord(bucket)}, keep it on the server`;
  }
  if (bucket === 'both') return 'Both, players need it too';
  if (bucket === 'client') return 'Client, the server ignores it';
  if (bucket === 'server') return 'Server, players don’t need it';
  return 'Unknown';
}

/** One tag beside the mod name: its problem, else a note that Modrinth does not know the jar. */
export function rowFlag(m: BoardMod): { text: string; tone: Tone } | null {
  if (m.hasProblem) return { text: m.problemLabel || 'Problem', tone: 'needs' };
  if (!m.isOnModrinth) return { text: 'Not on Modrinth', tone: 'neutral' };
  return null;
}

export type Ticks = Record<string, boolean>;

export function allShownChecked(checked: Ticks, shownIds: readonly string[]): boolean {
  return shownIds.length > 0 && shownIds.every((id) => checked[id] === true);
}

/** Tick or untick every shown row. Ticks on rows hidden by the filter are kept. */
export function toggleAllShown(checked: Ticks, shownIds: readonly string[], on: boolean): Ticks {
  const next: Ticks = { ...checked };
  for (const id of shownIds) {
    if (on) next[id] = true;
    else delete next[id];
  }
  return next;
}

export function selectedLabel(n: number): string {
  return `${n} selected`;
}

export function checkLabel(name: string): string {
  return `Select ${name}`;
}

/**
 * The server has one batch route, for updates. Turn on, Turn off and Quarantine
 * take one jar at a time (ModMutateModal), so the bar does not draw them.
 */
export function bulkActions(selected: readonly BoardMod[]): Array<{ id: 'update'; label: string }> {
  const n = selected.filter((m) => m.hasUpdate).length;
  return n > 0 ? [{ id: 'update', label: `Update ${n}` }] : [];
}

export function footerText(shown: number, total: number): string {
  return `Showing ${shown} of ${total}.`;
}

export function detailChips(m: BoardMod, version: string): { version: string; side: string; on: string } {
  return {
    version: `Version ${version}`,
    side: m.sideBucket === 'both' ? 'Client and server' : m.sideBucket === 'server' ? 'Server only' : m.sideBucket === 'client' ? 'Client only' : 'Side unknown',
    on: m.disabled ? 'Turned off' : 'Turned on',
  };
}

const PACK_IDS = new Set(['neoforge', 'minecraft']);

/** The pack box above the tree already names NeoForge and Minecraft. */
export function needsForTree<T extends { modId: string }>(edges: readonly T[]): T[] {
  return edges.filter((e) => !PACK_IDS.has(e.modId));
}

export function nodeNote(e: BoardEdge, bundledIds: readonly string[]): string {
  if (bundledIds.includes(e.modId)) return 'bundled inside the jar';
  if (!e.installed) return 'Not installed';
  return e.version || 'Installed';
}
