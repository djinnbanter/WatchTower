/**
 * The account time zone and the once-only move from a v2 browser setting. Pure, so the shell can load it without
 * pulling the account panels. Ported from v2 app/shell/prefs-sync.ts (decideZoneSync, canSyncPrefs, decideZoneEffect)
 * and lib/datetime.ts. The server side is PUT /api/accounts/me/appearance (DashboardAuthHttp.java:813-856), which
 * keeps a zone in DashboardAuthStore.updateAppearance (watchtower-core .../core/auth/DashboardAuthStore.java:317-349).
 */
import type { AuthSession } from '../../auth/types';

export type ZonePref = { mode: 'browser' } | { mode: 'utc' } | { mode: 'iana'; zone: string };
export type ZoneDecision = { adopt?: ZonePref; push?: string };

/** v2 keeps the browser setting here (v2 lib/datetime.ts TIMEZONE_STORAGE_KEY) and marks the move done here. */
export const ZONE_STORAGE_KEY = 'wt-timezone';
export const ZONE_SYNCED_KEY = 'wt-timezone-synced';
export const ZONE_DEBOUNCE_MS = 400;

export const ZONE_SAVE_FAILED = 'Time zone not saved to your account. Your times did not change.';

export function isValidZone(zone: string | null | undefined): boolean {
  if (!zone || typeof zone !== 'string') return false;
  try {
    new Intl.DateTimeFormat('en-US', { timeZone: zone }).format(new Date());
    return true;
  } catch {
    return false;
  }
}

export function browserZone(): string {
  try {
    return Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
  } catch {
    return 'UTC';
  }
}

export function resolveZone(pref: ZonePref): string {
  if (pref.mode === 'utc') return 'UTC';
  if (pref.mode === 'iana' && isValidZone(pref.zone.trim())) return pref.zone.trim();
  return browserZone();
}

/** What v2 stored: {"mode":"browser"|"utc"|"iana","zone"?}. Anything else counts as the browser default. */
export function parseZonePref(raw: string | null): ZonePref {
  if (!raw) return { mode: 'browser' };
  try {
    const p = JSON.parse(raw) as { mode?: unknown; zone?: unknown };
    if (p.mode === 'utc') return { mode: 'utc' };
    if (p.mode === 'iana' && typeof p.zone === 'string' && isValidZone(p.zone)) return { mode: 'iana', zone: p.zone };
  } catch {
    // damaged storage: browser default
  }
  return { mode: 'browser' };
}

function prefFromServerZone(zone: unknown): ZonePref | null {
  if (typeof zone !== 'string' || !isValidZone(zone.trim())) return null;
  const z = zone.trim();
  return z === 'UTC' ? { mode: 'utc' } : { mode: 'iana', zone: z };
}

/**
 * `synced` means this browser already went through one sync with the account. The one-time push of a local zone is
 * only for browsers that predate account zones. Once synced, a missing account zone means "browser default" (it was
 * cleared on purpose), so the local zone is dropped, not pushed.
 */
export function decideZoneSync(serverZone: unknown, local: ZonePref, synced = false): ZoneDecision {
  const server = prefFromServerZone(serverZone);
  const localZone = resolveZone(local);
  if (server) return resolveZone(server) === localZone ? {} : { adopt: server };
  if (local.mode === 'browser') return {};
  return synced ? { adopt: { mode: 'browser' } } : { push: localZone };
}

/**
 * Fully signed in: no two-step or password change pending. Any role may save its own zone, because the route is not
 * write checked (AuthRoutes.java:53-54 sets writeChecked false; Route.java:15-18 gives the flag order).
 */
export function canSyncPrefs(s: AuthSession | undefined): boolean {
  return !!s && s.authenticated === true && !s.totp_required && !s.must_change_password;
}

export type ZoneEffectPlan = { run: boolean; adopt?: ZonePref; push?: string };

/** What the load-time effect does. `run: false` means leave the one-time work for later. */
export function decideZoneEffect(i: { canSync: boolean; done: boolean; serverZone: unknown; local: ZonePref; synced?: boolean }): ZoneEffectPlan {
  if (!i.canSync || i.done) return { run: false };
  return { run: true, ...decideZoneSync(i.serverZone, i.local, i.synced ?? false) };
}

type Timers = { set: (fn: () => void, ms: number) => unknown; clear: (handle: unknown) => void };
const REAL: Timers = { set: (fn, ms) => setTimeout(fn, ms), clear: (h) => clearTimeout(h as ReturnType<typeof setTimeout>) };

/** Waits `ms` after the last choice, then sends it. A null choice is real (it clears the zone), so it is boxed. */
export function zoneDebouncer(send: (zone: string | null) => void, ms: number = ZONE_DEBOUNCE_MS, timers: Timers = REAL) {
  let handle: unknown;
  let pending: { zone: string | null } | null = null;
  const stop = () => {
    if (handle !== undefined) timers.clear(handle);
    handle = undefined;
  };
  const flush = () => {
    stop();
    const p = pending;
    pending = null;
    if (p) send(p.zone);
  };
  return {
    push(zone: string | null) {
      pending = { zone };
      stop();
      handle = timers.set(flush, ms);
    },
    flush,
    cancel() {
      stop();
      pending = null;
    },
  };
}
