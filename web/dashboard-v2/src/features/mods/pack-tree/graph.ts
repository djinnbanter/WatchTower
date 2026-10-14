import { LOADER_IDS, type PackGraph, type PackGraphEdge, type PackGraphNode } from './types.ts';

export const IMPLICIT_DEP_IDS = new Set([
  'minecraft',
  'neoforge',
  'forge',
  'java',
  'fabric',
  'fabricloader',
  'quilt_loader',
]);

const SKIP_DEP_TYPES = new Set(['incompatible', 'disallowed']);

type ModLike = Record<string, unknown>;

function resolveModId(mod: ModLike): string {
  return String(mod.id ?? mod.mod_id ?? '').trim();
}

function resolveDepTarget(dep: ModLike): string {
  return String(dep.modId ?? dep.mod_id ?? '').trim();
}

function resolveDepType(dep: ModLike): string {
  return String(dep.type ?? 'required').toLowerCase();
}

function resolveDisplayName(mod: ModLike, id: string): string {
  return String(mod.modrinth_title ?? mod.display_name ?? id);
}

function resolveLoaderHint(mod: ModLike): string | null | undefined {
  const meta = mod.meta as ModLike | undefined;
  const hint = mod.loader_hint ?? meta?.loader_hint;
  if (hint == null) return hint as null | undefined;
  return String(hint);
}

function nodeFromMod(mod: ModLike, id: string, extra?: Partial<PackGraphNode>): PackGraphNode {
  return {
    id,
    display_name: resolveDisplayName(mod, id),
    version: mod.version != null ? String(mod.version) : undefined,
    side_score: mod.side_score != null ? String(mod.side_score) : undefined,
    disabled: Boolean(mod.disabled),
    ghost: false,
    is_mcreator: mod.is_mcreator ? true : undefined,
    loader_hint: resolveLoaderHint(mod),
    modrinth_icon_url:
      mod.modrinth_icon_url != null ? String(mod.modrinth_icon_url) : undefined,
    logo_path: typeof mod.logo_path === 'string' ? mod.logo_path : undefined,
    logo_w: typeof mod.logo_w === 'number' ? mod.logo_w : undefined,
    logo_h: typeof mod.logo_h === 'number' ? mod.logo_h : undefined,
    modrinth_categories: Array.isArray(mod.modrinth_categories)
      ? (mod.modrinth_categories as unknown[]).map(String)
      : undefined,
    world_risk:
      mod.world_risk != null && typeof mod.world_risk === 'object'
        ? (mod.world_risk as Record<string, unknown>)
        : undefined,
    ...extra,
  };
}

function ghostNode(id: string): PackGraphNode {
  return {
    id,
    display_name: id,
    ghost: true,
    disabled: false,
  };
}

function nestedEntries(mod: ModLike): { id: string; display_name?: string; version?: string }[] {
  const jarInJar = Array.isArray(mod.jar_in_jar) ? (mod.jar_in_jar as ModLike[]) : [];
  if (jarInJar.length) {
    return jarInJar
      .map((row) => ({
        id: String(row.id ?? '').trim(),
        display_name: row.display_name != null ? String(row.display_name) : undefined,
        version: row.version != null ? String(row.version) : undefined,
      }))
      .filter((row) => row.id);
  }
  const ids = Array.isArray(mod.nested_mod_ids) ? (mod.nested_mod_ids as unknown[]) : [];
  return ids.map((id) => ({ id: String(id).trim() })).filter((row) => row.id);
}

export function buildPackGraph(mods: ModLike[] | null | undefined): PackGraph {
  if (!mods?.length) {
    return { nodes: [], edges: [] };
  }

  const installed = new Map<string, ModLike>();
  for (const mod of mods) {
    const id = resolveModId(mod);
    if (!id) continue;
    installed.set(id, mod);
  }

  const referenced = new Set<string>();
  for (const mod of mods) {
    const deps = Array.isArray(mod.dependencies) ? (mod.dependencies as ModLike[]) : [];
    for (const dep of deps) {
      const target = resolveDepTarget(dep);
      if (!target) continue;
      if (SKIP_DEP_TYPES.has(resolveDepType(dep))) continue;
      const mandatory = dep.mandatory !== false && resolveDepType(dep) !== 'optional';
      if (mandatory) referenced.add(target);
    }
  }

  const nestedPresent = new Set<string>();
  for (const mod of mods) {
    for (const nested of nestedEntries(mod)) {
      if (IMPLICIT_DEP_IDS.has(nested.id)) continue;
      nestedPresent.add(nested.id);
      if (installed.has(nested.id) || !referenced.has(nested.id)) continue;
      installed.set(nested.id, {
        id: nested.id,
        display_name: nested.display_name ?? nested.id,
        version: nested.version,
      });
    }
  }

  const nodeMap = new Map<string, PackGraphNode>();
  for (const [id, mod] of installed) {
    nodeMap.set(id, nodeFromMod(mod, id));
  }

  const edgeKeys = new Set<string>();
  const edges: PackGraphEdge[] = [];

  for (const [sourceId, mod] of installed) {
    const deps = Array.isArray(mod.dependencies) ? mod.dependencies : [];
    for (const dep of deps as ModLike[]) {
      const target = resolveDepTarget(dep);
      if (!target || target === sourceId) continue;
      if (IMPLICIT_DEP_IDS.has(target)) continue;
      if (SKIP_DEP_TYPES.has(resolveDepType(dep))) continue;

      const mandatory = dep.mandatory !== false && resolveDepType(dep) !== 'optional';

      if (!installed.has(target) && !nodeMap.has(target)) {
        if (nestedPresent.has(target)) continue;
        if (!mandatory) continue;
        nodeMap.set(target, ghostNode(target));
      }
      if (!nodeMap.has(target)) continue;

      const key = `${sourceId}\0${target}\0${mandatory}`;
      if (edgeKeys.has(key)) continue;
      edgeKeys.add(key);
      edges.push({ from: sourceId, to: target, mandatory });
    }
  }

  const nodes = [...nodeMap.values()].sort((a, b) => a.id.localeCompare(b.id));
  edges.sort((a, b) => a.from.localeCompare(b.from) || a.to.localeCompare(b.to));

  return { nodes, edges };
}

export { LOADER_IDS } from './types.ts';

export function visibleGraph(
  graph: PackGraph,
  opts: { hideLoader: boolean; includeOptional: boolean },
): PackGraph {
  const hidden = new Set<string>(IMPLICIT_DEP_IDS);
  if (opts.hideLoader) {
    for (const id of LOADER_IDS) hidden.add(id);
  }
  const nodes = graph.nodes.filter((n) => !hidden.has(n.id));
  const keep = new Set(nodes.map((n) => n.id));
  const edges = graph.edges.filter((e) => {
    if (!keep.has(e.from) || !keep.has(e.to)) return false;
    if (!opts.includeOptional && !e.mandatory) return false;
    return true;
  });
  return { nodes, edges };
}
