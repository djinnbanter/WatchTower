/**
 * Freeze a real pack as a Mod Tree test fixture (ids, names, versions, deps, categories only;
 * no paths, no jars). From web/dashboard-v2:
 *   $env:PREVIEW_MODS_DIR='D:/minecraft/profiles/Create+ (1)/mods'; node scripts/export-mod-tree-fixture.mjs
 */
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { applyPreviewModrinthCategoryStubs } from './preview-category-stubs.mjs';
import { loadPreviewModsFromDir, resolvePreviewModsDir, toFixtureRunningMods } from './preview-mods-dir.mjs';

const KEEP = ['id', 'display_name', 'version', 'disabled', 'dependencies', 'jar_in_jar', 'nested_mod_ids', 'modrinth_categories'];
const here = dirname(fileURLToPath(import.meta.url));
const out = join(here, '..', '..', '..', 'samples', 'fixtures', 'mod-tree', 'create-plus-mods.json');

const dir = resolvePreviewModsDir();
if (!dir) {
  console.error('Set PREVIEW_MODS_DIR to a mods folder.');
  process.exit(1);
}
const mods = toFixtureRunningMods(loadPreviewModsFromDir(dir, { nested: false }));
applyPreviewModrinthCategoryStubs(mods);
const rows = mods.map((m) => {
  const row = {};
  for (const k of KEEP) if (m[k] != null) row[k] = m[k];
  if (Array.isArray(row.dependencies)) {
    row.dependencies = row.dependencies.map(({ modId, type, mandatory }) => ({ modId, type, mandatory }));
  }
  if (Array.isArray(row.jar_in_jar)) {
    row.jar_in_jar = row.jar_in_jar.map(({ id, display_name, version }) => ({ id, display_name, version }));
  }
  return row;
});
mkdirSync(dirname(out), { recursive: true });
writeFileSync(out, `${JSON.stringify(rows, null, 1)}\n`);
console.log(`wrote ${rows.length} mods -> ${out}`);
