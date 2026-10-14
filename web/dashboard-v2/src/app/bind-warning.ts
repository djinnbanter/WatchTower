import { forcePreviewBind, isFixturePreview } from './runtime';

export const BIND_EXPOSED_COPY =
  'Port 8787 is bound on all interfaces. Do not expose it to the open internet — use localhost or an SSH tunnel.';

export const BIND_WIKI_SLUG = 'Security-and-Access';

export const AUTH_UNAVAILABLE_COPY =
  'WatchTower could not read the password file. Someone with OP 4 can run /watchtower dashboard reset-password.';

export function bindExposed(raw: Record<string, unknown> | null | undefined): boolean {
  if (!raw) return false;
  const v = raw.bind_exposed;
  return v === true || v === 'true';
}

export function shouldShowBindWarning(
  raw: Record<string, unknown> | null | undefined,
  search = '',
): boolean {
  if (bindExposed(raw)) return true;
  return isFixturePreview() && forcePreviewBind(search);
}

export function loginErrorIsAuthUnavailable(message: string): boolean {
  return /auth_unavailable/i.test(message);
}
