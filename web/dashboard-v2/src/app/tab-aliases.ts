/** Hidden / legacy `?tab=` values → Desk tab ids. Shared by NavProvider and router. */
export const HIDDEN_TAB_REDIRECTS: Record<string, string> = {
  help: 'docs',
  lab: 'overview',
  wizard: 'overview',
};

/** Canonical desk tab from the query string (aliases applied; unknown tabs unchanged). */
export function canonicalTab(search: URLSearchParams): string {
  let tab = (search.get('tab') || 'overview').toLowerCase();
  if (search.has('help') || tab === 'help') {
    tab = 'docs';
  }
  return HIDDEN_TAB_REDIRECTS[tab] ?? tab;
}

/** Canonical tab, or overview when the result is not an implemented Desk page. */
export function resolveDeskTab(search: URLSearchParams, implemented: readonly string[]): string {
  const tab = canonicalTab(search);
  return implemented.includes(tab) ? tab : 'overview';
}
