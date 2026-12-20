import { formatStorageGb, squarifyLayout, type StorageNode } from '../insights/storageTree';

/**
 * Pure model for the Storage space map: grouping, layout with gaps, colour by kind and the keyboard rules.
 * Nothing here touches the DOM, so every rule is tested without a browser.
 */

export type StorageKind = 'world' | 'mods' | 'logs' | 'backups' | 'watchtower' | 'other';

export const KIND_ORDER: readonly StorageKind[] = ['world', 'mods', 'logs', 'backups', 'watchtower', 'other'];

export const KIND_LABEL: Record<StorageKind, string> = {
  world: 'World',
  mods: 'Mods',
  logs: 'Logs',
  backups: 'Backups',
  watchtower: 'WatchTower',
  other: 'Other',
};

/** The existing chart tokens (tokens.css), one per kind. */
export const KIND_TOKEN: Record<StorageKind, string> = {
  world: '--ch-disk',
  mods: '--ch-cpu',
  logs: '--ch-players',
  backups: '--ch-heap',
  watchtower: '--ch-tps',
  other: '--ch-sand',
};

/** Anything under this share of the view rolls into one "N smaller folders" tile. */
export const SMALL_SHARE = 0.015;
export const MAP_MIN_HEIGHT = 320;
export const MAP_MAX_HEIGHT = 560;
export const TILE_GAP = 2;
/** A rolled-up "N smaller folders" tile is drawn at least this share of the map, so it stays big enough to read and click. */
export const GROUP_MIN_SHARE = 0.05;

/** Which kind a node belongs to. The wire gives world, mods, logs, backups and other; WatchTower's own folder is found by name. */
export function kindOf(node: Pick<StorageNode, 'id' | 'label' | 'path' | 'tone'>): StorageKind {
  const id = node.id.toLowerCase();
  const path = node.path.toLowerCase();
  const label = node.label.toLowerCase();
  if (id === 'watchtower' || path === 'watchtower' || path.startsWith('watchtower/') || /^watchtower\b/.test(label)) {
    return 'watchtower';
  }
  return node.tone;
}

function sumKnown(nodes: StorageNode[]): number | undefined {
  let total = 0;
  for (const n of nodes) {
    if (n.fileCount === undefined) return undefined;
    total += n.fileCount;
  }
  return total;
}

/**
 * The tiles shown for one folder. Children under `minShare` of the folder's total roll into a single group node,
 * but only when at least two are that small (one small folder keeps its own tile). The group opens like a folder.
 */
export function groupSmall(parent: StorageNode, minShare = SMALL_SHARE): StorageNode[] {
  const kids = parent.children ?? [];
  if (parent.isGroup || kids.length < 3) return kids;
  const total = kids.reduce((s, k) => s + k.gb, 0);
  if (total <= 0) return kids;
  const small = kids.filter((k) => k.gb / total < minShare);
  if (small.length < 2 || small.length === kids.length) return kids;
  const kept = kids.filter((k) => k.gb / total >= minShare);
  const kinds = new Set(small.map((k) => kindOf(k)));
  const only = kinds.size === 1 ? [...kinds][0]! : undefined;
  const group: StorageNode = {
    id: `small:${parent.id}`,
    label: `${small.length} smaller folders`,
    path: '-',
    gb: small.reduce((s, k) => s + k.gb, 0),
    tone: only === 'world' || only === 'mods' || only === 'logs' || only === 'backups' ? only : 'other',
    fileCount: sumKnown(small),
    isGroup: true,
    children: [...small].sort((a, b) => b.gb - a.gb),
  };
  return [...kept, group].sort((a, b) => b.gb - a.gb);
}

/** The node at the end of a path of ids, walking through the grouped tiles. Falls back to the deepest node that exists. */
export function resolvePath(root: StorageNode | null, ids: string[]): StorageNode | null {
  return crumbChain(root, ids).at(-1) ?? null;
}

/** Every node along the path, root first. Stops at the first id that is not a tile of its parent. */
export function crumbChain(root: StorageNode | null, ids: string[]): StorageNode[] {
  if (!root) return [];
  const out: StorageNode[] = [root];
  if (ids.length === 0 || ids[0] !== root.id) return out;
  let cur = root;
  for (let i = 1; i < ids.length; i++) {
    const next = groupSmall(cur).find((c) => c.id === ids[i]);
    if (!next) break;
    out.push(next);
    cur = next;
  }
  return out;
}

export function parentPath(ids: string[]): string[] {
  return ids.length > 1 ? ids.slice(0, -1) : ids;
}

/** Height follows the width at about 16:9, never under 320 px and never taller than 560 px. */
export function mapHeight(width: number): number {
  if (!Number.isFinite(width) || width <= 0) return MAP_MIN_HEIGHT;
  return Math.min(MAP_MAX_HEIGHT, Math.max(MAP_MIN_HEIGHT, Math.round((width * 9) / 16)));
}

/** Shade within a kind: the biggest tile of the kind is strongest, small ones fade towards the surface. Returns percent of the kind colour. */
export const SHADE_MIN = 26;
export const SHADE_MAX = 68;
export function shadePct(gb: number, maxGbInKind: number): number {
  if (!(maxGbInKind > 0) || !(gb > 0)) return SHADE_MIN;
  const t = Math.sqrt(Math.min(1, gb / maxGbInKind));
  return Math.round(SHADE_MIN + (SHADE_MAX - SHADE_MIN) * t);
}

/** CSS colour for a tile: the kind's chart token mixed into the panel surface at the shade. */
export function tileColor(kind: StorageKind, pct: number): string {
  return `color-mix(in srgb, var(${KIND_TOKEN[kind]}) ${pct}%, var(--s1))`;
}

export type LabelMode = 'full' | 'name' | 'none';

/** What fits inside a tile: name and size, the name alone, or nothing (the tooltip and details still name it). */
export function labelMode(w: number, h: number): LabelMode {
  if (w >= 96 && h >= 52) return 'full';
  if (w >= 52 && h >= 24) return 'name';
  return 'none';
}

export type MapTile = {
  id: string;
  node: StorageNode;
  kind: StorageKind;
  x: number;
  y: number;
  w: number;
  h: number;
  sharePct: number;
  shade: number;
  label: LabelMode;
  canEnter: boolean;
};

/** Squarified layout, each tile pulled in by half the gap on every side so neighbours are `gap` apart. */
export function layoutMap(nodes: StorageNode[], width: number, height: number, gap = TILE_GAP): MapTile[] {
  const total = nodes.reduce((s, n) => s + (n.gb > 0 ? n.gb : 0), 0);
  const floor = total * GROUP_MIN_SHARE;
  const laid = squarifyLayout(nodes.map((n) => ({ id: n.id, value: n.isGroup ? Math.max(n.gb, floor) : n.gb })), width, height);
  const byId = new Map(nodes.map((n) => [n.id, n]));
  const maxByKind = new Map<StorageKind, number>();
  for (const n of nodes) {
    const k = kindOf(n);
    maxByKind.set(k, Math.max(maxByKind.get(k) ?? 0, n.gb));
  }
  const half = gap / 2;
  const out: MapTile[] = [];
  for (const t of laid) {
    const node = byId.get(t.id);
    if (!node) continue;
    const kind = kindOf(node);
    const w = Math.max(1, t.w - gap);
    const h = Math.max(1, t.h - gap);
    out.push({
      id: node.id,
      node,
      kind,
      x: t.x + half,
      y: t.y + half,
      w,
      h,
      sharePct: total > 0 ? Math.round((node.gb / total) * 1000) / 10 : 0,
      shade: shadePct(node.gb, maxByKind.get(kind) ?? node.gb),
      label: labelMode(w, h),
      canEnter: Boolean(node.children?.length),
    });
  }
  return out;
}

/** The kinds present in a set of tiles, in legend order. */
export function kindsIn(tiles: MapTile[]): StorageKind[] {
  const seen = new Set(tiles.map((t) => t.kind));
  return KIND_ORDER.filter((k) => seen.has(k));
}

/** The words for a tile's tooltip and its accessible name. File count only when the server reported one. */
export function tileFacts(tile: MapTile): { name: string; size: string; share: string; files?: string; hint?: string } {
  const files = tile.node.fileCount;
  return {
    name: tile.node.label,
    size: formatStorageGb(tile.node.gb),
    share: `${tile.sharePct.toFixed(1)}% of this view`,
    files: files !== undefined ? `${files.toLocaleString('en-US')} ${files === 1 ? 'file' : 'files'}` : undefined,
    hint: tile.canEnter ? 'Double click to go in' : undefined,
  };
}

export function tileAria(tile: MapTile): string {
  const f = tileFacts(tile);
  return [f.name, f.size, f.share, f.files, tile.canEnter ? 'has folders inside' : undefined].filter(Boolean).join(', ');
}

/** Where the tooltip goes: centred on the tile, below it when there is room, above it otherwise, kept inside the map. */
export function tooltipPos(
  tile: Pick<MapTile, 'x' | 'y' | 'w' | 'h'>,
  width: number,
  height: number,
  box = { w: 220, h: 84 },
): { left: number; top: number } {
  const cx = tile.x + tile.w / 2;
  const left = Math.max(box.w / 2 + 4, Math.min(width - box.w / 2 - 4, cx));
  const below = tile.y + tile.h + 6;
  const top = below + box.h <= height ? below : Math.max(4, tile.y - box.h - 6);
  return { left, top };
}

export type MoveKey = 'ArrowLeft' | 'ArrowRight' | 'ArrowUp' | 'ArrowDown' | 'Home' | 'End';

function readingOrder(tiles: MapTile[]): MapTile[] {
  return [...tiles].sort((a, b) => a.y - b.y || a.x - b.x);
}

/** Arrow keys move to the nearest tile in that direction; Home and End go to the first and last in reading order. */
export function moveTile(tiles: MapTile[], currentId: string | null, key: MoveKey): string | null {
  if (tiles.length === 0) return null;
  const order = readingOrder(tiles);
  const cur = tiles.find((t) => t.id === currentId);
  if (!cur) return order[0]!.id;
  if (key === 'Home') return order[0]!.id;
  if (key === 'End') return order[order.length - 1]!.id;
  const cx = cur.x + cur.w / 2;
  const cy = cur.y + cur.h / 2;
  let best: { id: string; score: number } | null = null;
  for (const t of tiles) {
    if (t.id === cur.id) continue;
    const dx = t.x + t.w / 2 - cx;
    const dy = t.y + t.h / 2 - cy;
    const along = key === 'ArrowRight' ? dx : key === 'ArrowLeft' ? -dx : key === 'ArrowDown' ? dy : -dy;
    if (along <= 0) continue;
    const across = key === 'ArrowLeft' || key === 'ArrowRight' ? Math.abs(dy) : Math.abs(dx);
    // Overlapping the current tile on the cross axis counts as straight ahead.
    const overlap =
      key === 'ArrowLeft' || key === 'ArrowRight'
        ? t.y < cur.y + cur.h && t.y + t.h > cur.y
        : t.x < cur.x + cur.w && t.x + t.w > cur.x;
    const score = along + across * (overlap ? 0.25 : 3);
    if (!best || score < best.score) best = { id: t.id, score };
  }
  return best ? best.id : cur.id;
}

export type KeyAction =
  | { kind: 'move'; key: MoveKey }
  | { kind: 'into' }
  | { kind: 'up' }
  | { kind: 'select' };

/** What a key does on the map. Enter goes in (only where there is something inside), Escape goes up one level. */
export function keyAction(key: string, ctx: { canEnter: boolean; depth: number }): KeyAction | null {
  switch (key) {
    case 'ArrowLeft':
    case 'ArrowRight':
    case 'ArrowUp':
    case 'ArrowDown':
    case 'Home':
    case 'End':
      return { kind: 'move', key };
    case 'Enter':
      return ctx.canEnter ? { kind: 'into' } : { kind: 'select' };
    case ' ':
      return { kind: 'select' };
    case 'Escape':
      return ctx.depth > 0 ? { kind: 'up' } : null;
    default:
      return null;
  }
}
