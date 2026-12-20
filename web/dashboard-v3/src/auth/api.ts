import { getJson, postJson, putJson } from '../api/client';
import type { WireStorage } from '../api/wire.gen';
import type { AppearanceReply, MinecraftReply, TotpConfirmReply, TotpSetupReply } from './replies';
import type { AuthSession, ChangeResult, LoginResult, TotpResult } from './types';

export function fetchSession(): Promise<AuthSession> {
  return getJson<AuthSession>('/api/auth/session');
}

export function login(username: string, password: string, remember: boolean): Promise<LoginResult> {
  return postJson<LoginResult>('/api/auth/login', { username, password, remember });
}

export function submitTotp(code: string, recovery: boolean): Promise<TotpResult> {
  return postJson<TotpResult>('/api/auth/totp', { code, recovery });
}

export function changePassword(current: string, next: string, username?: string): Promise<ChangeResult> {
  return postJson<ChangeResult>('/api/auth/change-password', {
    current_password: current,
    new_password: next,
    ...(username ? { username } : {}),
  });
}

/** The code is sent only when two-step is already on (DashboardAuthHttp.java:462). The reply holds the secret: never cache it. */
export function totpSetup(currentPassword: string, code?: string): Promise<TotpSetupReply> {
  return postJson<TotpSetupReply>('/api/auth/totp/setup', { current_password: currentPassword, ...(code ? { code } : {}) });
}

export function totpConfirm(code: string): Promise<TotpConfirmReply> {
  return postJson<TotpConfirmReply>('/api/auth/totp/confirm', { code });
}

export function totpDisable(password: string, code: string): Promise<{ ok: true }> {
  return postJson<{ ok: true }>('/api/auth/totp/disable', { password, code });
}

export function linkMinecraft(body: { uuid: string; name: string } | { clear: true }): Promise<MinecraftReply> {
  return postJson<MinecraftReply>('/api/accounts/me/minecraft', body);
}

/** A PUT. `{timezone: null}` clears the zone; an empty body is a 400, so the caller never sends one. */
export function saveAppearance(body: {
  theme?: string;
  accent?: string;
  font?: string;
  spacing?: string;
  motion?: string;
  density?: string;
  timezone?: string | null;
}): Promise<AppearanceReply> {
  return putJson<AppearanceReply>('/api/accounts/me/appearance', body);
}

export async function logout(): Promise<void> {
  try {
    await postJson('/api/auth/logout', {});
  } catch {
    // The server clears the session either way; the caller signs out locally.
  }
}

export function requestRecovery(action: 'restore' | 'new' | 'json'): Promise<WireStorage> {
  return postJson<WireStorage>('/api/storage/recovery', { action });
}

/** The server rejects a POST without a JSON content type, so the empty body is sent on purpose. */
export function cancelRecovery(): Promise<WireStorage> {
  return postJson<WireStorage>('/api/storage/cancel', {});
}
