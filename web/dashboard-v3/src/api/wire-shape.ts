/**
 * Jar wire shapes: the field map recorded from the jar (`contracts/wire/*.shape.json`) and the check of a body against it.
 * Moved out of `contract.test.ts` (R48 T2a) so the view-model fixture freezer can reuse the same logic.
 * R65 T11 made the check run both ways: a body field the jar never sends is `missing`; a required jar field the body lacks is `absent`.
 */


export type FieldEntry = string[] | { types: string[]; optional?: boolean; source?: string };
export type ShapeDoc = { route: string; root?: 'object' | 'array'; fields: Record<string, FieldEntry> };
type Node = { types: Set<string>; optional: boolean; recorded: boolean };
export type Shape = { route: string; root: 'object' | 'array'; nodes: Map<string, Node> };

/** Split a shape path into its parent path, or null at the root. `a.b[]` -> `a.b`, `a.{*}` -> `a`, `a.b` -> `a`. */
function parentOf(path: string): { parent: string; kind: 'array' | 'object' } | null {
  if (path === '' ) return null;
  if (path.endsWith('[]')) return { parent: path.slice(0, -2), kind: 'array' };
  const dot = path.lastIndexOf('.');
  if (dot < 0) return { parent: '', kind: 'object' };
  return { parent: path.slice(0, dot), kind: 'object' };
}

export function loadShape(doc: ShapeDoc): Shape {
  const root = doc.root === 'array' ? 'array' : 'object';
  const nodes = new Map<string, Node>();
  const touch = (path: string): Node => {
    let n = nodes.get(path);
    if (!n) {
      n = { types: new Set(), optional: false, recorded: false };
      nodes.set(path, n);
    }
    return n;
  };
  for (const [path, entry] of Object.entries(doc.fields)) {
    const types = Array.isArray(entry) ? entry : entry.types;
    const n = touch(path);
    n.recorded = true;
    for (const t of types) n.types.add(t);
    if (!Array.isArray(entry) && entry.optional) n.optional = true;
    // Parents implied by a deeper path (generator rule 3).
    let p = parentOf(path);
    while (p && p.parent !== '') {
      touch(p.parent).types.add(p.kind);
      p = parentOf(p.parent);
    }
  }
  return { route: doc.route, root, nodes };
}

function typeOf(v: unknown): string {
  if (v === null) return 'null';
  if (Array.isArray(v)) return 'array';
  return typeof v === 'object' ? 'object' : typeof v;
}

function hasChildren(shape: Shape, path: string): boolean {
  const pre = path === '' ? '' : path;
  for (const k of shape.nodes.keys()) {
    if (pre === '' ? k !== '' : k.startsWith(pre + '.') || k.startsWith(pre + '[]')) return true;
  }
  return false;
}

export type ShapeProblem = { field: string; kind: 'missing' | 'absent' | 'type' | 'unrecorded' | 'root'; detail: string };

/** Names of the recorded, non-optional fields directly under `path` (not map, list-item or deeper nodes). */
function requiredChildren(shape: Shape, path: string): string[] {
  const pre = path === '' ? '' : path + '.';
  const out: string[] = [];
  for (const [k, n] of shape.nodes) {
    if (!k.startsWith(pre) || !n.recorded || n.optional) continue;
    const rest = k.slice(pre.length);
    if (rest === '' || /[.[\]{}*]/.test(rest)) continue;
    out.push(rest);
  }
  return out;
}

/**
 * Both ways. Every field in `value` must exist in the jar shape with one of its types. A missing field is reported once
 * (its children are not walked). A non-empty list or object whose items the jar recorded nothing for (the
 * samples held it empty) is `unrecorded`: it cannot be checked, so it must be named in the allow file too.
 * The other way (R65 T11): a field the jar shape lists without `optional`, under an object the body has, that the body
 * lacks is `absent` (the jar always sends it, the fixture does not). Array items are checked the same way.
 */
export function shapeProblems(shape: Shape, value: unknown): ShapeProblem[] {
  const out: ShapeProblem[] = [];
  const seenAbsent = new Set<string>(); // one line per field, not one per list item
  const rootType = typeOf(value);
  if (rootType !== shape.root) {
    out.push({ field: '(root)', kind: 'root', detail: `fixture ${rootType}, jar ${shape.root}` });
    return out;
  }
  const walk = (path: string, v: unknown) => {
    const t = typeOf(v);
    if (path !== '') {
      const node = shape.nodes.get(path);
      if (!node) {
        out.push({ field: path, kind: 'missing', detail: `fixture ${t}, jar never sends it` });
        return;
      }
      if (!node.types.has(t)) {
        out.push({ field: path, kind: 'type', detail: `fixture ${t}, jar [${[...node.types].sort().join(', ')}]` });
        return;
      }
    }
    if (t === 'array') {
      const items = v as unknown[];
      if (items.length === 0) return;
      const item = path + '[]';
      if (!shape.nodes.has(item)) {
        out.push({ field: path || '(root)', kind: 'unrecorded', detail: 'jar list recorded empty; items not checked' });
        return;
      }
      for (const x of items) walk(item, x);
      return;
    }
    if (t === 'object') {
      const obj = v as Record<string, unknown>;
      const keys = Object.keys(obj);
      const mapPath = path === '' ? '{*}' : path + '.{*}';
      if (!shape.nodes.has(mapPath)) {
        for (const name of requiredChildren(shape, path)) {
          if (name in obj) continue;
          const field = path === '' ? name : `${path}.${name}`;
          if (seenAbsent.has(field)) continue;
          seenAbsent.add(field);
          out.push({ field, kind: 'absent', detail: 'the jar always sends it, the fixture lacks it' });
        }
      }
      if (keys.length === 0) return;
      if (shape.nodes.has(mapPath)) {
        for (const k of keys) walk(mapPath, obj[k]);
        return;
      }
      if (!hasChildren(shape, path)) {
        out.push({ field: path || '(root)', kind: 'unrecorded', detail: 'jar object recorded empty; fields not checked' });
        return;
      }
      for (const k of keys) walk(path === '' ? k : `${path}.${k}`, obj[k]);
    }
  };
  walk('', value);
  return out;
}

function pathTokens(field: string): string[] {
  return field.match(/\{\*\}|\[\]|[^.[\]{}]+/g) ?? [];
}

/**
 * Remove the values `shapeProblems` named: a missing or mistyped member is deleted (an array item is filtered out);
 * a list or object the jar recorded empty is emptied. `fields` are problem field paths. Returns a copy.
 */
export function pruneFields(value: unknown, fields: Array<{ field: string; kind: ShapeProblem['kind'] }>): unknown {
  const copy = JSON.parse(JSON.stringify(value)) as unknown;
  for (const { field, kind } of fields) {
    if (field === '(root)') continue;
    const tokens = pathTokens(field);
    const apply = (node: unknown, i: number): void => {
      if (node == null || typeof node !== 'object') return;
      const t = tokens[i]!;
      const last = i === tokens.length - 1;
      if (t === '[]') {
        if (!Array.isArray(node)) return;
        if (last) { node.length = 0; return; }
        for (const item of node) apply(item, i + 1);
        return;
      }
      if (t === '{*}') {
        const obj = node as Record<string, unknown>;
        for (const k of Object.keys(obj)) {
          if (last) delete obj[k];
          else apply(obj[k], i + 1);
        }
        return;
      }
      const obj = node as Record<string, unknown>;
      if (!(t in obj)) return;
      if (!last) { apply(obj[t], i + 1); return; }
      const next = tokens[i + 1];
      if (kind === 'unrecorded') obj[t] = Array.isArray(obj[t]) ? [] : {};
      else if (next === undefined) delete obj[t];
    };
    apply(copy, 0);
  }
  return copy;
}
