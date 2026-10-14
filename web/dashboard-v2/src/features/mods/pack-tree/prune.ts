import type { PackGraphEdge } from './types.ts';

export function markTransitiveShortcuts(
  edges: PackGraphEdge[],
  nodeIds: Set<string>,
): Array<PackGraphEdge & { transitiveShortcut: boolean }> {
  const mandatory = edges.filter(
    (e) => e.mandatory && nodeIds.has(e.from) && nodeIds.has(e.to),
  );
  const adj = new Map<string, string[]>();
  for (const id of nodeIds) adj.set(id, []);
  for (const e of mandatory) {
    adj.get(e.from)!.push(e.to);
  }

  return edges.map((e) => {
    if (!e.mandatory || !nodeIds.has(e.from) || !nodeIds.has(e.to)) {
      return { ...e, transitiveShortcut: false };
    }
    const u = e.from;
    const v = e.to;
    const visited = new Set<string>([u]);
    const queue: string[] = [];
    for (const neighbor of adj.get(u) ?? []) {
      if (neighbor !== v && !visited.has(neighbor)) {
        visited.add(neighbor);
        queue.push(neighbor);
      }
    }
    let reachableIndirectly = false;
    while (queue.length) {
      const curr = queue.shift()!;
      if (curr === v) {
        reachableIndirectly = true;
        break;
      }
      for (const next of adj.get(curr) ?? []) {
        if (!visited.has(next)) {
          visited.add(next);
          queue.push(next);
        }
      }
    }
    return { ...e, transitiveShortcut: reachableIndirectly };
  });
}
