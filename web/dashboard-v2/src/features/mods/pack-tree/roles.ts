import { categoryDisplayName, MODRINTH_CATEGORY_PRIORITY, pickPrimaryCategory } from './categories.ts';
import type { PackGraph, PackGraphNode } from './types.ts';

export type PackRole = 'library' | 'family' | 'pair' | 'library_users' | 'standalone';

export type PackGroup = {
  id: string;
  kind: 'family' | 'pairs' | 'library_users';
  label: string;
  headId: string | null;
  memberIds: string[];
  parentById: Map<string, string>;
};

export type PackClassification = {
  roleById: Map<string, PackRole>;
  groupIdById: Map<string, string>;
  groups: PackGroup[];
  libraryIds: string[];
  standaloneIds: string[];
  librariesUsedById: Map<string, string[]>;
  usedByCount: Map<string, number>;
};

export type ShelfSection = { id: string; label: string; ids: string[] };

const LIB_NAME_RE = /(^|[\s_\-])(lib|library|api|core|config|framework|utils?)($|[\s_\-])/i;
const LIB_ID_SUFFIX_RE = /(lib|api)$/i;
const COUNT_RULE_MIN = 3;
const FAMILY_MIN = 3;
const LIBRARY_USERS_MIN = 3;

function byName(nodes: Map<string, PackGraphNode>) {
  return (a: string, b: string) =>
    (nodes.get(a)?.display_name ?? a).localeCompare(nodes.get(b)?.display_name ?? b) || a.localeCompare(b);
}

export function looksLikeLibraryName(node: Pick<PackGraphNode, 'id' | 'display_name'>): boolean {
  return LIB_NAME_RE.test(node.id) || LIB_NAME_RE.test(node.display_name) || LIB_ID_SUFFIX_RE.test(node.id);
}

/**
 * Parent = the in-family dependency on the longest path back to the head, so an addon of an
 * addon sits beside that addon. Members that do not lead back to the head attach to the first
 * placed neighbour.
 */
export function familyTree(
  head: string,
  members: string[],
  needs: Map<string, Set<string>>,
  neededBy: Map<string, Set<string>>,
  cmp: (a: string, b: string) => number,
): { parentById: Map<string, string>; order: string[]; depthById: Map<string, number> } {
  const inFam = new Set(members);
  const leadsToHead = new Set<string>([head]);
  const queue = [head];
  while (queue.length) {
    const cur = queue.shift()!;
    for (const dep of neededBy.get(cur) ?? []) {
      if (inFam.has(dep) && !leadsToHead.has(dep)) {
        leadsToHead.add(dep);
        queue.push(dep);
      }
    }
  }

  const depthById = new Map<string, number>([[head, 0]]);
  const visiting = new Set<string>();
  const depthOf = (id: string): number => {
    const known = depthById.get(id);
    if (known != null) return known;
    if (visiting.has(id)) return 0;
    visiting.add(id);
    let best = 0;
    for (const d of needs.get(id) ?? []) {
      if (leadsToHead.has(d)) best = Math.max(best, depthOf(d) + 1);
    }
    visiting.delete(id);
    depthById.set(id, best);
    return best;
  };

  const parentById = new Map<string, string>();
  for (const id of [...leadsToHead].sort(cmp)) {
    if (id === head) continue;
    const myDepth = depthOf(id);
    const deps = [...(needs.get(id) ?? [])].filter((d) => leadsToHead.has(d) && d !== id);
    deps.sort((a, b) => depthOf(b) - depthOf(a) || cmp(a, b));
    parentById.set(id, deps.find((d) => depthOf(d) < myDepth) ?? head);
  }

  const placed = new Set(leadsToHead);
  const orderSeed = [...leadsToHead].sort((a, b) => depthById.get(a)! - depthById.get(b)! || cmp(a, b));
  for (let i = 0; i < orderSeed.length; i++) {
    const cur = orderSeed[i]!;
    const around = [...(neededBy.get(cur) ?? []), ...(needs.get(cur) ?? [])]
      .filter((x) => inFam.has(x) && !placed.has(x))
      .sort(cmp);
    for (const x of around) {
      if (placed.has(x)) continue;
      placed.add(x);
      parentById.set(x, cur);
      orderSeed.push(x);
    }
  }

  const depthFromHead = new Map<string, number>([[head, 0]]);
  for (const id of inFam) {
    if (id === head) continue;
    let cur = id;
    let depth = 0;
    const seen = new Set<string>();
    while (cur !== head) {
      if (seen.has(cur)) break;
      seen.add(cur);
      const p = parentById.get(cur);
      if (!p) break;
      cur = p;
      depth++;
    }
    if (cur === head) depthFromHead.set(id, depth);
  }

  const order = [...inFam].sort((a, b) => (depthFromHead.get(a) ?? 0) - (depthFromHead.get(b) ?? 0) || cmp(a, b));
  return { parentById, order, depthById: depthFromHead };
}

/** Sort a pack into libraries, families, small groups, library-user groups and standalone mods. Required links only. */
export function classifyPack(graph: PackGraph): PackClassification {
  const nodes = new Map(graph.nodes.map((n) => [n.id, n]));
  const cmp = byName(nodes);
  const needs = new Map<string, Set<string>>();
  const neededBy = new Map<string, Set<string>>();
  for (const id of nodes.keys()) {
    needs.set(id, new Set());
    neededBy.set(id, new Set());
  }
  for (const e of graph.edges) {
    if (!e.mandatory || !nodes.has(e.from) || !nodes.has(e.to) || e.from === e.to) continue;
    needs.get(e.from)!.add(e.to);
    neededBy.get(e.to)!.add(e.from);
  }

  const libs = new Set<string>();
  for (const [id, n] of nodes) {
    if (n.ghost) continue;
    if (needs.get(id)!.size === 0 && neededBy.get(id)!.size >= COUNT_RULE_MIN) libs.add(id);
  }
  for (let changed = true; changed; ) {
    changed = false;
    for (const [id, n] of nodes) {
      if (libs.has(id) || n.ghost) continue;
      const tagged =
        (n.modrinth_categories ?? []).includes('library') ||
        (looksLikeLibraryName(n) && neededBy.get(id)!.size >= 1);
      if (!tagged) continue;
      if (![...needs.get(id)!].every((d) => libs.has(d))) continue;
      libs.add(id);
      changed = true;
    }
  }

  const roleById = new Map<string, PackRole>();
  const groupIdById = new Map<string, string>();
  const groups: PackGroup[] = [];
  for (const id of libs) roleById.set(id, 'library');

  const rest = [...nodes.keys()].filter((id) => !libs.has(id)).sort(cmp);
  const adj = new Map<string, Set<string>>(rest.map((id) => [id, new Set<string>()]));
  for (const id of rest) {
    for (const d of needs.get(id)!) {
      if (!adj.has(d)) continue;
      adj.get(id)!.add(d);
      adj.get(d)!.add(id);
    }
  }
  const seen = new Set<string>();
  const singles: string[] = [];
  const pairIds: string[] = [];
  for (const start of rest) {
    if (seen.has(start)) continue;
    const comp: string[] = [];
    const stack = [start];
    seen.add(start);
    while (stack.length) {
      const x = stack.pop()!;
      comp.push(x);
      for (const y of adj.get(x)!) {
        if (!seen.has(y)) {
          seen.add(y);
          stack.push(y);
        }
      }
    }
    if (comp.length === 1) {
      singles.push(comp[0]!);
      continue;
    }
    if (comp.length < FAMILY_MIN) {
      pairIds.push(...comp.sort(cmp));
      continue;
    }
    const inComp = new Set(comp);
    const inDeg = (id: string) => [...neededBy.get(id)!].filter((x) => inComp.has(x)).length;
    const head = comp
      .slice()
      .sort((a, b) => inDeg(b) - inDeg(a) || neededBy.get(b)!.size - neededBy.get(a)!.size || cmp(a, b))[0]!;
    const { parentById, order } = familyTree(head, comp, needs, neededBy, cmp);
    const gid = `family:${head}`;
    groups.push({ id: gid, kind: 'family', label: nodes.get(head)!.display_name, headId: head, memberIds: order, parentById });
    for (const id of order) {
      roleById.set(id, 'family');
      groupIdById.set(id, gid);
    }
  }

  const libraryUsers = new Map<string, string[]>();
  const loners: string[] = [];
  for (const id of singles) {
    const usedLibs = [...needs.get(id)!].filter((d) => libs.has(d));
    if (!usedLibs.length) {
      loners.push(id);
      continue;
    }
    libraryUsers.set(id, usedLibs);
  }
  const usersPerLib = new Map<string, number>();
  for (const ls of libraryUsers.values()) for (const l of ls) usersPerLib.set(l, (usersPerLib.get(l) ?? 0) + 1);
  const assigned = new Map<string, string[]>();
  for (const [id, ls] of libraryUsers) {
    const pick = ls.slice().sort((a, b) => (usersPerLib.get(b) ?? 0) - (usersPerLib.get(a) ?? 0) || cmp(a, b))[0]!;
    if (!assigned.has(pick)) assigned.set(pick, []);
    assigned.get(pick)!.push(id);
  }
  for (const [lib, users] of [...assigned].sort((a, b) => b[1].length - a[1].length || cmp(a[0], b[0]))) {
    if (users.length < LIBRARY_USERS_MIN) {
      loners.push(...users);
      continue;
    }
    const gid = `library_users:${lib}`;
    const members = users.sort(cmp);
    groups.push({
      id: gid,
      kind: 'library_users',
      label: `${nodes.get(lib)!.display_name} users`,
      headId: null,
      memberIds: members,
      parentById: new Map(),
    });
    for (const id of members) {
      roleById.set(id, 'library_users');
      groupIdById.set(id, gid);
    }
  }

  if (pairIds.length) {
    groups.push({ id: 'pairs', kind: 'pairs', label: 'Small groups', headId: null, memberIds: pairIds, parentById: new Map() });
    for (const id of pairIds) {
      roleById.set(id, 'pair');
      groupIdById.set(id, 'pairs');
    }
  }

  const standaloneIds = loners.sort(cmp);
  for (const id of standaloneIds) roleById.set(id, 'standalone');

  groups.sort((a, b) => {
    if (a.kind === 'pairs') return 1;
    if (b.kind === 'pairs') return -1;
    return b.memberIds.length - a.memberIds.length || a.label.localeCompare(b.label);
  });

  const librariesUsedById = new Map<string, string[]>();
  for (const id of nodes.keys()) {
    librariesUsedById.set(id, [...needs.get(id)!].filter((d) => libs.has(d)).sort(cmp));
  }
  const usedByCount = new Map([...nodes.keys()].map((id) => [id, neededBy.get(id)!.size]));
  const libraryIds = [...libs].sort((a, b) => (usedByCount.get(b) ?? 0) - (usedByCount.get(a) ?? 0) || cmp(a, b));

  return { roleById, groupIdById, groups, libraryIds, standaloneIds, librariesUsedById, usedByCount };
}

/** Shelf sections by Modrinth category; one A–Z list when nothing has been scanned. */
export function standaloneSections(ids: string[], nodes: Map<string, PackGraphNode>): ShelfSection[] {
  if (!ids.length) return [];
  const byCat = new Map<string, string[]>();
  for (const id of ids) {
    const cat = pickPrimaryCategory(nodes.get(id)?.modrinth_categories) ?? 'other';
    if (!byCat.has(cat)) byCat.set(cat, []);
    byCat.get(cat)!.push(id);
  }
  if (byCat.size === 1 && byCat.has('other')) return [{ id: 'all', label: 'A–Z', ids }];
  const order: string[] = [...MODRINTH_CATEGORY_PRIORITY, 'other'];
  return order
    .filter((c) => byCat.has(c))
    .map((c) => ({ id: c, label: c === 'other' ? 'Other' : categoryDisplayName(c), ids: byCat.get(c)! }));
}

/** One plain-English line under the mod name in the inspector. */
export function roleLine(id: string, c: PackClassification, nodes: Map<string, PackGraphNode>): string {
  const name = (x: string) => nodes.get(x)?.display_name ?? x;
  const role = c.roleById.get(id);
  if (role === 'library') return `Library · used by ${c.usedByCount.get(id) ?? 0}`;
  const group = c.groups.find((g) => g.id === c.groupIdById.get(id));
  if (role === 'family' && group) {
    if (group.headId === id) return `${group.label} family · main mod`;
    const parent = group.parentById.get(id);
    return parent ? `${group.label} family · addon of ${name(parent)}` : `${group.label} family`;
  }
  if (role === 'library_users' && group) return group.label;
  if (role === 'pair') return 'Small group';
  const cat = pickPrimaryCategory(nodes.get(id)?.modrinth_categories);
  return cat ? `Standalone · ${categoryDisplayName(cat)}` : 'Standalone';
}
