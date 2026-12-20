import { panelAccess } from '../../pages/settings/settingsView';
import type { SearchItem, SearchKind } from './searchIndex';

export const GROUP_ORDER: readonly SearchKind[] = ['page', 'setting', 'mod', 'issue', 'crash', 'guide'];
export const GROUP_LABELS: Record<SearchKind, string> = {
  page: 'Pages',
  setting: 'Settings',
  mod: 'Mods',
  issue: 'Issues',
  crash: 'Crashes',
  guide: 'Guides',
};

export type SearchGroup = { kind: SearchKind; label: string; items: SearchItem[] };

/** Lower case and no accents, so "Zuerich" and "Zürich" meet. */
export function fold(text: string): string {
  return text.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();
}

const wordsOf = (text: string): string[] => fold(text).split(/[^\p{L}\p{N}]+/u).filter(Boolean);

/**
 * How well one item answers the query, or 0 when it does not. Every word of the query must match.
 * A word scores 3 at the start of the title, 2 at the start of a word in the title, 1 anywhere in the title or the extra words.
 * No fuzzy matching: a typo finds nothing.
 */
export function scoreItem(item: SearchItem, query: string): number {
  const words = wordsOf(query);
  if (words.length === 0) return 0;
  const title = fold(item.title);
  const titleWords = wordsOf(item.title);
  const extra = item.keywords.map(fold);
  let total = 0;
  for (const w of words) {
    if (title.startsWith(w)) total += 3;
    else if (titleWords.some((t) => t.startsWith(w))) total += 2;
    else if (title.includes(w) || extra.some((k) => k.includes(w))) total += 1;
    else return 0;
  }
  return total;
}

/**
 * The results, grouped in a fixed order. An empty query lists the pages. `canSee` hides what the reader's role may not open.
 */
export function rankSearch(items: readonly SearchItem[], query: string, canSee: (item: SearchItem) => boolean, limitPerKind = 5): SearchGroup[] {
  const visible = items.filter(canSee);
  if (query.trim() === '') {
    const pages = visible.filter((i) => i.kind === 'page');
    return pages.length > 0 ? [{ kind: 'page', label: GROUP_LABELS.page, items: pages }] : [];
  }
  const groups: SearchGroup[] = [];
  for (const kind of GROUP_ORDER) {
    const hits = visible
      .filter((i) => i.kind === kind)
      .map((i) => ({ i, s: scoreItem(i, query) }))
      .filter((x) => x.s > 0)
      .sort((a, b) => b.s - a.s || a.i.title.localeCompare(b.i.title))
      .slice(0, limitPerKind)
      .map((x) => x.i);
    if (hits.length > 0) groups.push({ kind, label: GROUP_LABELS[kind], items: hits });
  }
  return groups;
}

/** The same access rule the Settings page uses, so a panel the reader cannot open is not offered. */
export function canSeeFor(role: string | undefined): (item: SearchItem) => boolean {
  return (item) => (item.kind === 'setting' && item.panel ? panelAccess(item.panel, role) === 'open' : true);
}
