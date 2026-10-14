import type { PackGraph } from './types.ts';

export function neighborIds(
  graph: PackGraph,
  id: string,
): { nodes: Set<string>; edges: Set<string> } {
  const nodes = new Set<string>();
  const edges = new Set<string>();

  for (const e of graph.edges) {
    if (e.from === id || e.to === id) {
      nodes.add(e.from);
      nodes.add(e.to);
      edges.add(`${e.from}\0${e.to}`);
    }
  }

  if (!nodes.has(id)) {
    nodes.add(id);
  }

  return { nodes, edges };
}
