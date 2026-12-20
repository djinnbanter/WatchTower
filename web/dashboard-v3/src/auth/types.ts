import type { WireAuthSession } from '../api/wire.gen';

type SignedOutKeys = 'auth_required' | 'authenticated' | 'bind_exposed' | 'dashboard_bind_host' | 'security_update';

/** Signed out, the server sends only the five required keys. */
export type AuthSession = Pick<WireAuthSession, SignedOutKeys> &
  Partial<Omit<WireAuthSession, SignedOutKeys>>;

export type LoginResult = { ok: true; username: string; role: string; must_change_password: boolean; totp_required: boolean };
export type TotpResult = { ok: true; username: string; must_change_password: boolean };
export type ChangeResult = { ok: true; username: string };
