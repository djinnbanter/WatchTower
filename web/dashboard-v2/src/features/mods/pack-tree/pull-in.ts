import type { Point } from './camera.ts';

const FIRST_RING_CAP = 6;
const RING_CAP_STEP = 4;

/**
 * Neighbours from other neighbourhoods move onto rings around the selected tile; neighbours in
 * the same neighbourhood stay put. Libraries never pull (their users light up in place).
 * Returns only the tiles that move.
 */
export function pullInPositions(input: {
  homeById: Map<string, Point>;
  groupIdById: Map<string, string>;
  selectedId: string;
  neighborIds: Iterable<string>;
  selectedIsLibrary: boolean;
  baseRadius: number;
  ringGap: number;
}): Map<string, Point> {
  const out = new Map<string, Point>();
  if (input.selectedIsLibrary) return out;
  const sel = input.homeById.get(input.selectedId);
  if (!sel) return out;
  const group = input.groupIdById.get(input.selectedId);
  const movers = [...new Set(input.neighborIds)]
    .filter((id) => id !== input.selectedId && input.homeById.has(id) && input.groupIdById.get(id) !== group)
    .sort();
  let i = 0;
  for (let ring = 0; i < movers.length; ring++) {
    const cap = Math.min(movers.length - i, FIRST_RING_CAP + ring * RING_CAP_STEP);
    const r = input.baseRadius + ring * input.ringGap;
    for (let j = 0; j < cap; j++) {
      const a = -Math.PI / 2 + (j / cap) * 2 * Math.PI;
      out.set(movers[i + j]!, { x: sel.x + Math.cos(a) * r, y: sel.y + Math.sin(a) * r });
    }
    i += cap;
  }
  return out;
}
