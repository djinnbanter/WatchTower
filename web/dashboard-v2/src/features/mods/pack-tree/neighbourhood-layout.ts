import type { PackClassification, PackGroup } from './roles.ts';

export const TILE = { w: 132, h: 40 } as const;
export const HEAD_TILE = { w: 176, h: 56 } as const;
const SLOT = 156;
const RING_STEP = 156;
const FIRST_RING_MIN = 180;
const GROUP_PAD = 48;
const GROUP_GAP = 64;
const MAP_PAD = 96;
const GRID_GAP_X = 20;
const GRID_GAP_Y = 16;
const ARROW_GAP = 4;

export type MapTile = { id: string; groupId: string; x: number; y: number; w: number; h: number; head: boolean };

export type MapGroup = { id: string; kind: PackGroup['kind']; label: string; count: number; cx: number; cy: number; r: number };

export type PackMapLayout = { tiles: MapTile[]; groups: MapGroup[]; width: number; height: number };

type Box = { x: number; y: number; w: number; h: number };
type Local = { tiles: MapTile[]; r: number };

function radiusOf(tiles: MapTile[]): number {
  let r = 0;
  for (const t of tiles) {
    r = Math.max(r, Math.hypot(Math.abs(t.x) + t.w / 2, Math.abs(t.y) + t.h / 2));
  }
  return r + GROUP_PAD;
}

/** Radial addon tree: head in the middle, each subtree gets a wedge sized by its leaf count. */
function layoutFamily(group: PackGroup): Local {
  const head = group.headId!;
  const kids = new Map<string, string[]>();
  for (const id of group.memberIds) kids.set(id, []);
  for (const id of group.memberIds) {
    if (id === head) continue;
    kids.get(group.parentById.get(id) ?? head)!.push(id);
  }
  const leaves = new Map<string, number>();
  const depth = new Map<string, number>([[head, 0]]);
  const countLeaves = (id: string): number => {
    const ks = kids.get(id)!;
    for (const k of ks) depth.set(k, depth.get(id)! + 1);
    const n = ks.length ? ks.reduce((s, k) => s + countLeaves(k), 0) : 1;
    leaves.set(id, n);
    return n;
  };
  const total = countLeaves(head);
  const base = Math.max(FIRST_RING_MIN, (SLOT * total) / (2 * Math.PI));
  const ringR = (d: number) => base + (d - 1) * RING_STEP;

  const tiles: MapTile[] = [{ id: head, groupId: group.id, x: 0, y: 0, w: HEAD_TILE.w, h: HEAD_TILE.h, head: true }];
  const place = (id: string, a0: number, a1: number) => {
    let a = a0;
    for (const k of kids.get(id)!) {
      const span = ((a1 - a0) * leaves.get(k)!) / leaves.get(id)!;
      const mid = a + span / 2;
      const r = ringR(depth.get(k)!);
      tiles.push({ id: k, groupId: group.id, x: Math.cos(mid) * r, y: Math.sin(mid) * r, w: TILE.w, h: TILE.h, head: false });
      place(k, a, a + span);
      a += span;
    }
  };
  place(head, -Math.PI / 2, (3 * Math.PI) / 2);
  return { tiles, r: radiusOf(tiles) };
}

/** Square-ish grid of cells, `perCell` tiles side by side per cell (pairs use 2). */
function layoutGrid(group: PackGroup, perCell: number): Local {
  const cellW = perCell * TILE.w + (perCell - 1) * 12;
  const cells: string[][] = [];
  for (let i = 0; i < group.memberIds.length; i += perCell) cells.push(group.memberIds.slice(i, i + perCell));
  const cols = Math.max(1, Math.ceil(Math.sqrt(cells.length)));
  const rows = Math.ceil(cells.length / cols);
  const gridW = cols * cellW + (cols - 1) * GRID_GAP_X;
  const gridH = rows * TILE.h + (rows - 1) * GRID_GAP_Y;
  const tiles: MapTile[] = [];
  cells.forEach((cell, i) => {
    const left = -gridW / 2 + (i % cols) * (cellW + GRID_GAP_X);
    const cy = -gridH / 2 + Math.floor(i / cols) * (TILE.h + GRID_GAP_Y) + TILE.h / 2;
    cell.forEach((id, j) => {
      tiles.push({ id, groupId: group.id, x: left + j * (TILE.w + 12) + TILE.w / 2, y: cy, w: TILE.w, h: TILE.h, head: false });
    });
  });
  return { tiles, r: radiusOf(tiles) };
}

function layoutRing(group: PackGroup): Local {
  const n = group.memberIds.length;
  if (n > 12) return layoutGrid(group, 1);
  const r = Math.max(FIRST_RING_MIN, (SLOT * n) / (2 * Math.PI));
  const tiles = group.memberIds.map((id, i) => {
    const a = -Math.PI / 2 + (i / n) * 2 * Math.PI;
    return { id, groupId: group.id, x: Math.cos(a) * r, y: Math.sin(a) * r, w: TILE.w, h: TILE.h, head: false };
  });
  return { tiles, r: radiusOf(tiles) };
}

function layoutGroup(group: PackGroup): Local {
  if (group.kind === 'family') return layoutFamily(group);
  if (group.kind === 'pairs') return layoutGrid(group, 2);
  return layoutRing(group);
}

/** Biggest neighbourhood in the middle; the rest spiral out around it without touching. */
export function layoutPackMap(classification: PackClassification): PackMapLayout {
  const placed: { cx: number; cy: number; r: number }[] = [];
  const tiles: MapTile[] = [];
  const groups: MapGroup[] = [];
  for (const group of classification.groups) {
    const local = layoutGroup(group);
    let cx = 0;
    let cy = 0;
    if (placed.length) {
      const first = placed[0]!;
      let found = false;
      for (let dist = first.r + local.r + GROUP_GAP; !found; dist += 40) {
        for (let step = 0; step < 72 && !found; step++) {
          const a = -Math.PI / 2 + (step / 72) * 2 * Math.PI;
          const x = first.cx + Math.cos(a) * dist;
          const y = first.cy + Math.sin(a) * dist;
          if (placed.every((p) => Math.hypot(p.cx - x, p.cy - y) >= p.r + local.r + GROUP_GAP)) {
            cx = x;
            cy = y;
            found = true;
          }
        }
      }
    }
    placed.push({ cx, cy, r: local.r });
    groups.push({ id: group.id, kind: group.kind, label: group.label, count: group.memberIds.length, cx, cy, r: local.r });
    for (const t of local.tiles) tiles.push({ ...t, x: t.x + cx, y: t.y + cy });
  }

  if (!groups.length) return { tiles: [], groups: [], width: 0, height: 0 };
  let minX = Infinity;
  let minY = Infinity;
  let maxX = -Infinity;
  let maxY = -Infinity;
  for (const g of groups) {
    minX = Math.min(minX, g.cx - g.r);
    minY = Math.min(minY, g.cy - g.r);
    maxX = Math.max(maxX, g.cx + g.r);
    maxY = Math.max(maxY, g.cy + g.r);
  }
  const sx = MAP_PAD - minX;
  const sy = MAP_PAD - minY;
  for (const t of tiles) {
    t.x += sx;
    t.y += sy;
  }
  for (const g of groups) {
    g.cx += sx;
    g.cy += sy;
  }
  return { tiles, groups, width: maxX - minX + MAP_PAD * 2, height: maxY - minY + MAP_PAD * 2 };
}

/** Straight wire from tile border to tile border (centre-anchored boxes), or null when they touch. */
export function edgePath(a: Box, b: Box): string | null {
  const dx = b.x - a.x;
  const dy = b.y - a.y;
  const len = Math.hypot(dx, dy);
  if (len === 0) return null;
  const ux = dx / len;
  const uy = dy / len;
  const clip = (t: Box) =>
    Math.min(ux === 0 ? Infinity : t.w / 2 / Math.abs(ux), uy === 0 ? Infinity : t.h / 2 / Math.abs(uy));
  const s = clip(a);
  const e = clip(b) + ARROW_GAP;
  if (s + e >= len) return null;
  const r = (n: number) => Math.round(n * 10) / 10;
  return `M ${r(a.x + ux * s)} ${r(a.y + uy * s)} L ${r(b.x - ux * e)} ${r(b.y - uy * e)}`;
}
