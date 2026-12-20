import { loadShape, shapeProblems, type ShapeDoc, type ShapeProblem } from './wire-shape';

/** A recorded jar shape: the `contracts/wire/*.shape.json` document. */
export type Shape = { fields: Record<string, unknown>; root?: 'array' };

/** The path a map name stands for in a shape: the name itself, or any path ending in `.name`. */
function pathsOf(paths: string[], m: string): string[] {
  return paths.filter((p) => p === m || p.endsWith('.' + m));
}

/** maps.txt names that match no path in any of the shapes (a typo would otherwise pass silently on every route). */
export function unmatchedMapNames(maps: string[], shapes: Shape[]): string[] {
  const all = shapes.flatMap((s) => Object.keys(s.fields));
  return maps.filter((m) => pathsOf(all, m).length === 0);
}

type NodeTypes = Map<string, { types: Set<string> }>;

/** One v2 problem as a v3 line. The type lines read the v2 detail text; if its wording changes this throws instead of printing "undefined". */
export function problemLine(p: ShapeProblem, nodes: NodeTypes): string {
  if (p.kind === 'absent') return `missing: ${p.field}`;
  if (p.kind === 'missing') return `unknown: ${p.field}`;
  if (p.kind === 'unrecorded') return `unrecorded: ${p.field}`;
  const m = /^fixture (\w+), jar (.+)$/.exec(p.detail);
  if (!m) throw new Error(`shape-check cannot read the v2 detail for ${p.kind} ${p.field}: "${p.detail}"`);
  if (p.kind === 'root') return `type: (root) is ${m[1]}, shape says ${m[2]}`;
  const jar = [...(nodes.get(p.field)?.types ?? [])].join(' or ');
  return `type: ${p.field} is ${m[1]}, shape says ${jar}`;
}

/**
 * Returns the problems found; an empty list means the body matches the shape.
 * The walk is the v2 one (`shapeProblems`, R65 T13), so v2 and v3 cannot disagree. Line format is unchanged:
 * a jar field the body lacks is `missing: <field>`, a body field the jar never sends is `unknown: <field>`.
 * A non-empty list or object the jar recorded nothing for is `unrecorded: <field>`.
 * `maps` names the map paths. A map node is a `{*}` node in the shape, so a name that matches paths in this shape
 * needs a `{*}` node at every one of them, or this throws. A name that matches no path belongs to another route.
 */
export function checkAgainstShape(body: unknown, shape: Shape, maps: string[]): string[] {
  const paths = Object.keys(shape.fields);
  for (const m of maps) {
    const at = pathsOf(paths, m);
    const bare = at.filter((p) => !paths.includes(p + '.{*}'));
    if (bare.length > 0) {
      throw new Error(`map "${m}" is a path in the shape but has no {*} node at ${bare.join(', ')}`);
    }
  }
  const v2 = loadShape({ route: '', ...shape } as ShapeDoc);
  return shapeProblems(v2, body).map((p) => problemLine(p, v2.nodes));
}
