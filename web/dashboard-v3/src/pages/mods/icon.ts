/** Where a mod icon can come from, best first. */
export function iconSources(mod: { id: string; modrinthIconUrl?: string }, opts?: { lookupOn?: boolean }): string[] {
  // Modrinth lookup off: no pictures, the letter tile shows.
  if (opts?.lookupOn === false) return [];
  const out: string[] = [];
  const url = mod.modrinthIconUrl?.trim();
  if (url && /^https:\/\//i.test(url)) out.push(url);
  if (mod.id) out.push(`/api/mods/icon?id=${encodeURIComponent(mod.id)}`);
  return out;
}

/** The source to try after `failed` of them did not load, or null for the letter tile. */
export function pickIconSource(sources: readonly string[], failed: number): string | null {
  return failed >= 0 && failed < sources.length ? sources[failed] : null;
}

/** One letter for the placeholder tile. */
export function iconLetter(name: string): string {
  const m = name.trim().match(/[A-Za-z0-9]/);
  return m ? m[0].toUpperCase() : '?';
}

/** Short label for the list-row tag: a count, never the full title. */
export function problemCountLabel(count: number): string {
  const n = Math.max(1, Math.floor(count));
  return `${n} ${n === 1 ? 'problem' : 'problems'}`;
}
