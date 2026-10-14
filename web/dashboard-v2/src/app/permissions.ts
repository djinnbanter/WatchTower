import { useSessionStore } from '@/app/session-store';

/** Tooltip when the signed-in role cannot mutate server settings. */
export const VIEW_ONLY_TITLE = 'Your account can view WatchTower but not change it';

export type Role = 'owner' | 'admin' | 'viewer';
export type ResolvedRole = Role | 'unknown';

const ROLES: readonly Role[] = ['owner', 'admin', 'viewer'];

export function roleFromSession(
  session: Record<string, unknown> | null | undefined,
): ResolvedRole {
  const raw = session?.role;
  if (typeof raw !== 'string') return 'unknown';
  const lowered = raw.trim().toLowerCase();
  return ROLES.includes(lowered as Role) ? (lowered as Role) : 'unknown';
}

export function canWrite(role: Role): boolean {
  return role === 'owner' || role === 'admin';
}

export function canManageAccounts(role: Role): boolean {
  return role === 'owner';
}

const ROLE_LABELS: Record<Role, string> = {
  owner: 'Owner',
  admin: 'Admin',
  viewer: 'Viewer',
};

export function roleLabel(role: Role): string {
  return ROLE_LABELS[role];
}

export function usernameFromSession(session: Record<string, unknown> | null | undefined): string {
  const raw = session?.username;
  return typeof raw === 'string' && raw.trim() ? raw.trim() : 'Signed in';
}

export function useRole(): Role {
  const resolved = roleFromSession(useSessionStore((s) => s.session));
  if (resolved === 'unknown') return 'viewer';
  return resolved;
}

export function useCanWrite(): boolean {
  const resolved = roleFromSession(useSessionStore((s) => s.session));
  if (resolved === 'unknown') return false;
  return canWrite(resolved);
}

export function useIsOwner(): boolean {
  const resolved = roleFromSession(useSessionStore((s) => s.session));
  if (resolved === 'unknown') return false;
  return canManageAccounts(resolved);
}

const MODS_MUTATE_CAP = 'mods.mutate';

/**
 * True when the session may run assisted mod jar changes (swap / install / quarantine).
 * Owner always may; others need can_mutate_mods or the mods.mutate capability.
 */
export function canMutateMods(session: Record<string, unknown> | null | undefined): boolean {
  if (!session || typeof session !== 'object') return false;
  if (session.can_mutate_mods === true) return true;
  if (roleFromSession(session) === 'owner') return true;
  const caps = session.capabilities;
  if (Array.isArray(caps)) {
    return caps.some((c) => typeof c === 'string' && c.trim() === MODS_MUTATE_CAP);
  }
  return false;
}

export function useCanMutateMods(): boolean {
  return canMutateMods(useSessionStore((s) => s.session));
}

const MODS_DISABLE_CAP = 'mods.disable';

/**
 * True when the session may disable or enable mod jars without swapping.
 * Owner always may; others need can_disable_mods or the mods.disable capability.
 */
export function canDisableMods(session: Record<string, unknown> | null | undefined): boolean {
  if (!session || typeof session !== 'object') return false;
  if (session.can_disable_mods === true) return true;
  if (roleFromSession(session) === 'owner') return true;
  const caps = session.capabilities;
  if (Array.isArray(caps)) {
    return caps.some((c) => typeof c === 'string' && c.trim() === MODS_DISABLE_CAP);
  }
  return false;
}

export function useCanDisableMods(): boolean {
  return canDisableMods(useSessionStore((s) => s.session));
}

const MODS_CONFIG_CAP = 'mods.config';

/**
 * True when the session may edit mod config files in the desk.
 * Owner always may; others need can_edit_configs or the mods.config capability.
 */
export function canEditConfigs(session: Record<string, unknown> | null | undefined): boolean {
  if (!session || typeof session !== 'object') return false;
  if (session.can_edit_configs === true) return true;
  if (roleFromSession(session) === 'owner') return true;
  const caps = session.capabilities;
  if (Array.isArray(caps)) {
    return caps.some((c) => typeof c === 'string' && c.trim() === MODS_CONFIG_CAP);
  }
  return false;
}

export function useCanEditConfigs(): boolean {
  return canEditConfigs(useSessionStore((s) => s.session));
}

const CRASHES_REVIEW_CAP = 'crashes.review';

/**
 * True when the session may mark crashes reviewed or ack the inbox.
 * Owner always may; others need can_review_crashes or the crashes.review capability.
 */
export function canReviewCrashes(session: Record<string, unknown> | null | undefined): boolean {
  if (!session || typeof session !== 'object') return false;
  if (session.can_review_crashes === true) return true;
  if (roleFromSession(session) === 'owner') return true;
  const caps = session.capabilities;
  if (Array.isArray(caps)) {
    return caps.some((c) => typeof c === 'string' && c.trim() === CRASHES_REVIEW_CAP);
  }
  return false;
}

export function useCanReviewCrashes(): boolean {
  return canReviewCrashes(useSessionStore((s) => s.session));
}

const SUPPORT_COMPOSE_CAP = 'support.compose';

/**
 * True when the session may build and download support packs.
 * Owner always may; others need can_compose_support or the support.compose capability.
 */
export function canComposeSupport(session: Record<string, unknown> | null | undefined): boolean {
  if (!session || typeof session !== 'object') return false;
  if (session.can_compose_support === true) return true;
  if (roleFromSession(session) === 'owner') return true;
  const caps = session.capabilities;
  if (Array.isArray(caps)) {
    return caps.some((c) => typeof c === 'string' && c.trim() === SUPPORT_COMPOSE_CAP);
  }
  return false;
}

export function useCanComposeSupport(): boolean {
  return canComposeSupport(useSessionStore((s) => s.session));
}

export const LOCAL_FIRST_STAMP =
  'WatchTower runs on this Minecraft server. Files it writes stay in the server’s watchtower folder. Nothing is sent to us. Modrinth lookup is optional in Settings; WatchTower never downloads jars.';
