import { ApiError } from '../api/client';

const UNKNOWN = 'Not known yet';

export function formatValue(v: unknown, unit?: string): string {
  let text: string;
  if (typeof v === 'number') {
    text = Number.isFinite(v) ? v.toLocaleString('en-US', { maximumFractionDigits: 1 }) : UNKNOWN;
  } else if (typeof v === 'string') {
    text = v.trim() === '' ? UNKNOWN : v;
  } else if (typeof v === 'boolean') {
    text = String(v);
  } else {
    text = UNKNOWN;
  }
  if (text === UNKNOWN || !unit) return text;
  return unit === '%' ? `${text}%` : `${text} ${unit}`;
}

export function formatAgo(iso: string, now: Date): string {
  const then = Date.parse(iso);
  if (Number.isNaN(then)) return UNKNOWN;
  const secs = Math.floor((now.getTime() - then) / 1000);
  if (secs < 60) return 'just now';
  const mins = Math.floor(secs / 60);
  if (mins < 60) return `${Math.max(mins, 1)} min ago`;
  const hours = Math.floor(mins / 60);
  if (hours < 24) return `${hours} h ago`;
  const days = Math.floor(hours / 24);
  return days === 1 ? '1 day ago' : `${days} days ago`;
}

export function formatBytes(n: number): string {
  if (!Number.isFinite(n) || n < 0) return UNKNOWN;
  const GB = 1024 ** 3;
  const MB = 1024 ** 2;
  // A small file (a config, a log) reads better in whole KB than as 0.0 MB.
  if (n > 0 && n < MB / 2) return `${Math.max(1, Math.round(n / 1024))} KB`;
  const mb = Math.round((n / MB) * 10) / 10;
  return mb >= 1024 ? `${(n / GB).toFixed(1)} GB` : `${mb.toFixed(1)} MB`;
}

export type ErrorTone = 'neutral' | 'serious';
export type ErrorCopy = { title: string; detail: string; tone: ErrorTone };

const NOT_ANSWERING: ErrorCopy = {
  title: "WatchTower isn't answering.",
  detail: 'Check that the server is running, then try again.',
  tone: 'serious',
};

const SOMETHING_WRONG: ErrorCopy = {
  title: 'WatchTower hit an error it did not expect.',
  detail: 'Try again. If it keeps happening, reload the page.',
  tone: 'serious',
};

const UNREADABLE: ErrorCopy = {
  title: "WatchTower sent something it couldn't read.",
  detail: 'The server answered, but not in a form the dashboard understands. Try again in a moment.',
  tone: 'serious',
};

const ROLE_DENIED: ErrorCopy = {
  title: "Your role can't see this.",
  detail: 'Ask an owner if you need access.',
  tone: 'neutral',
};

export const CROSS_SITE: ErrorCopy = {
  title: "This address doesn't match the one WatchTower runs on.",
  detail: 'Open WatchTower at its own address. If you use a proxy, check that it passes the Host header.',
  tone: 'neutral',
};

const FORBIDDEN_BY_CODE: Record<string, ErrorCopy> = {
  cross_site: CROSS_SITE,
  password_change_required: {
    title: 'Change your password first.',
    detail: 'WatchTower needs a new password for this account before it shows this.',
    tone: 'neutral',
  },
  totp_required: {
    title: 'Enter your authenticator code.',
    detail: 'Sign in again with the code from your authenticator app.',
    tone: 'neutral',
  },
};

const ROLE_CODES = new Set(['forbidden', 'owner_required', 'read_only_account']);

export function errorText(error: unknown): ErrorCopy {
  if (error instanceof ApiError) {
    if (error.status === 403) {
      if (!error.code || ROLE_CODES.has(error.code)) return ROLE_DENIED;
      return (
        FORBIDDEN_BY_CODE[error.code] ?? {
          title: 'The server refused that request.',
          detail: 'Try again. If it keeps happening, sign in again.',
          tone: 'neutral',
        }
      );
    }
    if (error.status === 0) return NOT_ANSWERING;
    if (error.status >= 200 && error.status < 300) return UNREADABLE;
    return { title: 'That request failed.', detail: `The server answered ${error.status} for ${error.path}.`, tone: 'serious' };
  }
  return SOMETHING_WRONG;
}

export function cubeVars(tone: 'serious' | 'needs' | 'neutral' | 'good'): { t: string; l: string; r: string } {
  return { t: `var(--cube-${tone}-t)`, l: `var(--cube-${tone}-l)`, r: `var(--cube-${tone}-r)` };
}
