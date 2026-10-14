/** Locked Modrinth mod category priority (standalone shelf sections). */
export const MODRINTH_CATEGORY_PRIORITY = [
  'technology',
  'magic',
  'food',
  'adventure',
  'decoration',
  'mobs',
  'equipment',
  'storage',
  'transportation',
  'worldgen',
  'game-mechanics',
  'economy',
  'social',
  'optimization',
  'library',
  'utility',
  'cursed',
] as const;

export function pickPrimaryCategory(tags: string[] | null | undefined): string | null {
  if (!tags?.length) return null;
  const set = new Set(tags.map((t) => t.trim()).filter(Boolean));
  for (const id of MODRINTH_CATEGORY_PRIORITY) {
    if (set.has(id)) return id;
  }
  return null;
}

export function categoryDisplayName(id: string): string {
  const raw = id.replace(/-/g, ' ').trim();
  if (!raw) return id;
  return raw.charAt(0).toUpperCase() + raw.slice(1);
}
