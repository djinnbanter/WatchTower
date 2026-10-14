/**
 * One-shot pack-tree analysis for a PREVIEW_MODS_DIR (not imported by the app).
 */
import { loadPreviewModsFromDir, listJarInJarEntries } from './preview-mods-dir.mjs';

const IMPLICIT = new Set([
  'minecraft',
  'neoforge',
  'forge',
  'java',
  'fabric',
  'fabricloader',
  'quilt_loader',
]);

const dir = process.argv[2] || process.env.PREVIEW_MODS_DIR;
if (!dir) {
  console.error('Usage: node scripts/analyze-pack-tree.mjs <mods-dir>');
  process.exit(1);
}

const mods = loadPreviewModsFromDir(dir, { nested: false });
const byId = new Map(mods.map((m) => [m.id, m]));

function depsOf(m, { mandatoryOnly } = { mandatoryOnly: true }) {
  return (m.dependencies || []).filter((d) => (mandatoryOnly ? d.mandatory !== false : true));
}

const nestedSample = [];
for (const m of mods) {
  if (!/create|flywheel|ponder/i.test(m.id) && !/create|flywheel|ponder/i.test(m.jar_file || '')) continue;
  const nested = listJarInJarEntries(m.jar_path);
  if (nested.length) nestedSample.push({ id: m.id, jar: m.jar_file, nested: nested.map((n) => n.id) });
}

const missingRequired = new Map();
const missingOptional = new Map();
for (const m of mods) {
  for (const d of m.dependencies || []) {
    if (IMPLICIT.has(d.modId) || byId.has(d.modId)) continue;
    const bucket = d.mandatory !== false ? missingRequired : missingOptional;
    const list = bucket.get(d.modId) ?? [];
    list.push(m.id);
    bucket.set(d.modId, list);
  }
}

const realEdges = [];
for (const m of mods) {
  for (const d of depsOf(m)) {
    if (IMPLICIT.has(d.modId)) continue;
    if (!byId.has(d.modId)) continue;
    realEdges.push({ from: m.id, to: d.modId });
  }
}

const adj = new Map();
for (const m of mods) adj.set(m.id, new Set());
for (const e of realEdges) {
  adj.get(e.from).add(e.to);
  adj.get(e.to).add(e.from);
}

const seen = new Set();
const components = [];
for (const id of byId.keys()) {
  if (seen.has(id)) continue;
  const stack = [id];
  const comp = [];
  seen.add(id);
  while (stack.length) {
    const cur = stack.pop();
    comp.push(cur);
    for (const n of adj.get(cur) ?? []) {
      if (seen.has(n)) continue;
      seen.add(n);
      stack.push(n);
    }
  }
  components.push(comp);
}

function neededBy(id) {
  return realEdges.filter((e) => e.to === id).map((e) => e.from);
}
function needs(id) {
  return realEdges.filter((e) => e.from === id).map((e) => e.to);
}

const sized = components
  .map((ids) => {
    const hubs = ids
      .map((id) => ({ id, neededBy: neededBy(id).length, needs: needs(id).length }))
      .sort((a, b) => b.neededBy - a.neededBy || b.needs - a.needs);
    return {
      size: ids.length,
      edges: realEdges.filter((e) => ids.includes(e.from) && ids.includes(e.to)).length,
      hubs: hubs.filter((h) => h.neededBy > 0).slice(0, 8),
      isolates: ids.filter((id) => neededBy(id).length === 0 && needs(id).length === 0),
      sample: ids.slice(0, 12),
    };
  })
  .sort((a, b) => b.size - a.size);

const onlyLoader = mods.filter((m) => {
  const real = depsOf(m).filter((d) => !IMPLICIT.has(d.modId));
  return real.length === 0;
});

const onlyLoaderWithChildren = onlyLoader.filter((m) => neededBy(m.id).length > 0);
const trueStandalone = onlyLoader.filter((m) => neededBy(m.id).length === 0);

const multiParent = mods
  .map((m) => {
    const p = depsOf(m).filter((d) => !IMPLICIT.has(d.modId) && byId.has(d.modId));
    return { id: m.id, parents: p.map((d) => d.modId) };
  })
  .filter((x) => x.parents.length > 1);

console.log(
  JSON.stringify(
    {
      dir,
      jars: mods.length,
      nestedJars: nestedSample.length,
      nestedWithFlywheel: nestedSample.filter((n) => n.nested.includes('flywheel')),
      nestedSample: nestedSample.slice(0, 15),
      implicitOnlyDeps: onlyLoader.length,
      trueStandalone: trueStandalone.length,
      librariesWithNoRealParents: onlyLoaderWithChildren.map((m) => ({
        id: m.id,
        neededBy: neededBy(m.id).length,
      })),
      missingRequired: [...missingRequired.entries()]
        .map(([id, from]) => ({ id, fromCount: from.length, from: from.slice(0, 8) }))
        .sort((a, b) => b.fromCount - a.fromCount),
      missingOptional: [...missingOptional.entries()].map(([id, from]) => ({
        id,
        fromCount: from.length,
      })),
      realEdges: realEdges.length,
      components: sized.length,
      componentSizes: sized.map((c) => ({
        size: c.size,
        edges: c.edges,
        hubs: c.hubs,
        isolateCount: c.isolates.length,
        sample: c.sample,
      })),
      multiParent: multiParent.slice(0, 30),
      multiParentCount: multiParent.length,
      create: byId.has('create')
        ? {
            needs: needs('create'),
            neededBy: neededBy('create'),
            rawDeps: (byId.get('create').dependencies || []).map((d) => ({
              modId: d.modId,
              mandatory: d.mandatory,
              type: d.type,
            })),
          }
        : null,
    },
    null,
    2,
  ),
);
