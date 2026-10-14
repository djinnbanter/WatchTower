/**
 * Plausible Modrinth categories for Create+ / common pack leftovers in Desk preview.
 * Used so Tree category territories appear without a live Modrinth API call.
 * Keys are mod ids as parsed from jars / TOML (lowercase).
 */
export const PREVIEW_MODRINTH_CATEGORIES = {
  farmersdelight: ['food', 'adventure'],
  create_enchantment_industry: ['technology', 'magic'],
  createaddition: ['technology'],
  createbigcannons: ['technology', 'adventure'],
  createoreexcavation: ['technology'],
  createdieselgenerators: ['technology'],
  create_new_age: ['technology'],
  create_connected: ['technology', 'decoration'],
  copycats: ['decoration', 'technology'],
  sophisticatedbackpacks: ['storage', 'equipment'],
  sophisticatedcore: ['library', 'storage'],
  storage_drawers: ['storage'],
  ironchests: ['storage'],
  waystones: ['magic', 'utility'],
  curios: ['equipment', 'library'],
  artifacts: ['equipment', 'adventure'],
  alexsmobs: ['mobs', 'adventure'],
  iceandfire: ['mobs', 'magic', 'adventure'],
  irons_spellbooks: ['magic'],
  biomesoplenty: ['worldgen'],
  terralith: ['worldgen'],
  yungsapi: ['library'],
  yungsextrasettings: ['utility'],
  when_dungeons_arise: ['adventure', 'worldgen'],
  bettervillage: ['worldgen', 'adventure'],
  supplementaries: ['decoration', 'utility'],
  amphitheater: ['decoration'],
  another_furniture: ['decoration'],
  handcrafted: ['decoration'],
  comforts: ['utility', 'equipment'],
  sleeping_bags: ['utility'],
  gravestone: ['utility', 'game-mechanics'],
  journeymap: ['utility'],
  xaerominimap: ['utility'],
  xaeroworldmap: ['utility'],
  jei: ['utility'],
  jade: ['utility'],
  appleskin: ['food', 'utility'],
  solcarrot: ['food'],
  corn_delight: ['food'],
  brewery: ['food', 'magic'],
  exposure: ['equipment', 'utility'],
  camera: ['equipment'],
  chipped: ['decoration'],
  macawsbridges: ['decoration', 'transportation'],
  macawsdoors: ['decoration'],
  macawsfurniture: ['decoration'],
  create: ['technology'],
  flywheel: ['library', 'technology'],
  ponder: ['library', 'utility'],
  railways: ['technology', 'transportation'],
  steam_rails: ['technology', 'transportation'],
};

/**
 * Stamp `modrinth_categories` (+ preview project id) onto matching mods.
 * Does not overwrite non-empty categories from a real scan.
 */
export function applyPreviewModrinthCategoryStubs(mods) {
  if (!Array.isArray(mods)) return mods;
  for (const m of mods) {
    if (!m || typeof m !== 'object') continue;
    const id = String(m.id ?? m.mod_id ?? '')
      .trim()
      .toLowerCase();
    if (!id) continue;
    const cats = PREVIEW_MODRINTH_CATEGORIES[id];
    if (!cats) continue;
    const existing = m.modrinth_categories;
    if (Array.isArray(existing) && existing.length) continue;
    m.modrinth_categories = [...cats];
    if (!m.modrinth_project_id) m.modrinth_project_id = `preview-stub-${id}`;
  }
  return mods;
}
