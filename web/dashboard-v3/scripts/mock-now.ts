/**
 * The preview fixtures are frozen at 31 Oct 2026, 21:46 UTC. Served as they are, every backup would be weeks old and
 * every job would be late. The dev server moves the time bearing routes forward by the gap between that moment and
 * now, so "18 hours ago" stays "18 hours ago". The route handlers and the committed fixtures are not touched, so the
 * tests still see the frozen values.
 */
export const FIXTURE_NOW = Date.parse('2026-10-31T21:46:00Z');

const ISO = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?Z$/;
const EPOCH_KEYS = new Set(['mtime']);

function move(v: unknown, key: string, ms: number): unknown {
  if (typeof v === 'string') return ISO.test(v) ? new Date(Date.parse(v) + ms).toISOString().replace(/\.\d{3}Z$/, 'Z') : v;
  if (typeof v === 'number') return EPOCH_KEYS.has(key) && v > 1.5e9 && v < 2.5e9 ? v + Math.round(ms / 1000) : v;
  if (Array.isArray(v)) return v.map((x) => move(x, key, ms));
  if (v && typeof v === 'object') return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, move(x, k, ms)]));
  return v;
}

/** The JSON text with every ISO time and every mtime moved forward by `ms`. Text that is not JSON passes through. */
export function shiftDoc(text: string, ms: number): string {
  if (ms === 0) return text;
  try {
    return JSON.stringify(move(JSON.parse(text), '', ms));
  } catch {
    return text;
  }
}

const SHIFTED = ['/api/ops-cache', '/api/performance/dashboard', '/api/overview/meta', '/api/data-sources', '/api/health/jobs', '/api/backups', '/api/modrinth', '/api/mods'];

/** Routes whose times are moved: the ones Backups and Sources read. */
export function shiftsPath(pathname: string): boolean {
  // Release dates are real dates, not fixture-relative: the versions list is never moved.
  if (pathname === '/api/mods/mutate/versions') return false;
  // Config mtimes are already built from the real clock, so moving them again would put them in the future.
  if (pathname === '/api/mods/configs') return false;
  return SHIFTED.some((p) => pathname === p || pathname.startsWith(`${p}/`));
}
