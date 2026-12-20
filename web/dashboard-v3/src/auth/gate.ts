import { ApiError } from '../api/client';
import type { AuthSession } from './types';

export type Gate = 'boot' | 'lost' | 'login' | 'totp' | 'change' | 'role' | 'ready';

const ROLES = new Set(['owner', 'admin', 'viewer']);

/** TOTP is checked before the password change, as v2 does. */
export function gateFor(session: AuthSession | undefined, loading: boolean, error?: unknown): Gate {
  if (loading && !session) return 'boot';
  if (!session && error instanceof ApiError && error.status === 0) return 'lost';
  if (!session?.authenticated) return 'login';
  if (session.totp_required) return 'totp';
  if (session.must_change_password) return 'change';
  if (!session.role || !ROLES.has(session.role)) return 'role';
  return 'ready';
}

export const LOST_RETRY_MS = 10_000;

/** The session query polls only while the server cannot be reached. */
export const lostPollMs = (gate: Gate): number | false => (gate === 'lost' ? LOST_RETRY_MS : false);
