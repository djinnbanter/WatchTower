/** How the static demo names a baked answer. The bake script and the browser shim both call this, so they always agree. */

/** Query words that only change how much of an answer comes back. Dropped when no exact match is baked. */
const SOFT_PARAMS = new Set(['tail', 'minutes', 'hours', 'max_points', 'window', 'limit', 'format', 'view', 'points_at', 'max_nodes']);

export function demoKey(pathname: string, search: string, soft = true): string {
  const params = new URLSearchParams(search);
  const kept = [...params.entries()].filter(([k]) => soft || !SOFT_PARAMS.has(k));
  kept.sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0));
  const qs = new URLSearchParams(kept).toString();
  return qs ? `${pathname}?${qs}` : pathname;
}

/** Keys to try, most specific first: the exact query, then without the soft words, then the bare path. */
export function demoKeyLadder(pathname: string, search: string): string[] {
  const ladder = [demoKey(pathname, search), demoKey(pathname, search, false), pathname];
  return ladder.filter((k, i) => ladder.indexOf(k) === i);
}
