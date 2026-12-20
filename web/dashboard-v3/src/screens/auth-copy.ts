import { ApiError } from '../api/client';
import type { AuthSession } from '../auth/types';
import { gateFor, type Gate } from '../auth/gate';
import { errorText } from '../kit/format';

export const RESET_COMMAND = '/watchtower dashboard reset-password';

type Copy = { title: string; detail?: string };

const NOT_ANSWERING = errorText(new ApiError(0));

export function signInErrorText(err: unknown): Copy {
  if (!(err instanceof ApiError) || err.status === 0) {
    return { title: NOT_ANSWERING.title, detail: NOT_ANSWERING.detail };
  }
  if (err.status === 403 && err.code === 'cross_site') {
    const t = errorText(err);
    return { title: t.title, detail: t.detail };
  }
  if (err.status === 429) return { title: 'Too many sign-in attempts.', detail: 'Wait about 15 minutes, then try again.' };
  if (err.status === 503 && err.code === 'auth_unavailable') {
    return { title: "WatchTower couldn't read the password file.", detail: `Run ${RESET_COMMAND} in the server console.` };
  }
  if (err.status === 401 && err.code === 'invalid_credentials') {
    return {
      title: 'Wrong username or password.',
      detail: 'After 5 wrong tries in 15 minutes, sign-in from this address pauses for 15 minutes.',
    };
  }
  if (err.status >= 500) return { title: 'Something went wrong on the server. Try again.' };
  return { title: 'Sign-in failed. Check your username and password.' };
}

/** What the sign-in frame shows when the session request itself failed. No answer (status 0) and a plain 401 are not shown here. */
export function bootErrorFor(session: AuthSession | undefined, error: unknown): Copy | undefined {
  if (session || !error) return undefined;
  if (error instanceof ApiError) {
    if (error.status === 0 || error.status === 401) return undefined;
    if (error.status === 503 && error.code === 'auth_unavailable') return signInErrorText(error);
  }
  const t = errorText(error);
  return { title: t.title, detail: t.detail };
}

export const isBadCredentials = (err: unknown): boolean => err instanceof ApiError && err.status === 401 && err.code === 'invalid_credentials';

export const codeRejected = (err: unknown): boolean => err instanceof ApiError && err.status === 401 && err.code === 'invalid_code';

export const SESSION_NOT_KEPT: Copy = {
  title: 'Signed in, but the browser did not keep the session. Check that cookies are allowed for this address, then try again.',
};

/** True when the refetched session put the page on a different screen than the form that just succeeded. */
export function gateMoved(frame: Gate, session: AuthSession | undefined): boolean {
  return !!session && gateFor(session, false) !== frame;
}

export function totpErrorText(err: unknown): Copy & { backToLogin?: boolean; notice?: string } {
  if (!(err instanceof ApiError) || err.status === 0) {
    return { title: NOT_ANSWERING.title, detail: NOT_ANSWERING.detail };
  }
  if (err.code === 'session_expired') return { title: 'Your sign-in took too long.', backToLogin: true };
  if (err.code === 'totp_not_enabled') {
    return {
      title: "Two-step sign-in isn't turned on for this account.",
      backToLogin: true,
      notice: "Two-step sign-in isn't turned on for this account. Sign in with your password.",
    };
  }
  if (err.status >= 500) return { title: 'Something went wrong on the server. Try again.' };
  if (err.status === 429) return { title: 'Too many codes tried.', detail: 'Wait 15 minutes, then sign in again.' };
  if (err.status === 403 && err.code === 'cross_site') {
    const t = errorText(err);
    return { title: t.title, detail: t.detail };
  }
  return { title: "That code didn't work.", detail: 'Codes change every 30 seconds, so use the one showing now.' };
}

export function changeErrorText(err: unknown): Copy {
  if (!(err instanceof ApiError) || err.status === 0) {
    return { title: NOT_ANSWERING.title, detail: NOT_ANSWERING.detail };
  }
  switch (err.code) {
    case 'invalid_password':
      return { title: "That isn't your current password.", detail: 'Use the password you just signed in with.' };
    case 'too_many_attempts':
      return { title: 'Too many attempts.', detail: 'Wait about 15 minutes, then try again.' };
    case 'weak_password':
      return { title: 'That password is too short.', detail: 'Use at least 8 characters.' };
    case 'username_default':
      return { title: 'Pick a username other than "watchtower".' };
    case 'invalid_username':
    case 'username_required':
      return { title: 'That username won\'t work.', detail: 'Use 3 to 32 letters, numbers, _ or -.' };
    case 'cross_site': {
      const t = errorText(err);
      return { title: t.title, detail: t.detail };
    }
    default:
      return { title: "WatchTower couldn't save the new login.", detail: 'Nothing was changed. Try again.' };
  }
}

type Group = 'username' | 'password' | 'match';
type Problem = { group: Group; message: string };

function problems(username: string, password: string, confirm: string): Problem[] {
  const out: Problem[] = [];
  if (username.toLowerCase() === 'watchtower') out.push({ group: 'username', message: 'Pick a username other than "watchtower".' });
  if (username.length < 3 || username.length > 32) out.push({ group: 'username', message: 'The username must be 3 to 32 characters.' });
  if (username && !/^[a-zA-Z0-9_-]+$/.test(username)) {
    out.push({ group: 'username', message: 'The username can use letters, numbers, _ and - only.' });
  }
  if (password.length < 8) out.push({ group: 'password', message: 'The password needs at least 8 characters.' });
  if (password !== confirm) out.push({ group: 'match', message: "The two passwords don't match." });
  return out;
}

/** An empty array means the new login is valid. */
export function checkNewAccount(username: string, password: string, confirm: string): string[] {
  return problems(username, password, confirm).map((p) => p.message);
}

const CHECKS: { group: Group; text: string }[] = [
  { group: 'username', text: 'A username of 3 to 32 letters, numbers, _ or -, other than "watchtower"' },
  { group: 'password', text: 'A password of at least 8 characters' },
  { group: 'match', text: 'The same password typed twice' },
];

export function accountChecklist(username: string, password: string, confirm: string): { text: string; ok: boolean }[] {
  const bad = new Set(problems(username, password, confirm).map((p) => p.group));
  return CHECKS.map((c) => ({ text: c.text, ok: !bad.has(c.group) && (c.group !== 'match' || confirm.length > 0) }));
}

/** False while a request is in flight, so a double click cannot send twice. */
export function canSubmit(pending: boolean, fields: string[]): boolean {
  return !pending && fields.every((f) => f.length > 0);
}

export type SubmitState = 'idle' | 'pending';

/** One place decides whether a request goes out: success stays pending because the gate moves on and unmounts the form. Stuck is a success the gate never acted on. */
export function submitState(prev: SubmitState, event: 'submit' | 'fail' | 'success' | 'stuck'): { state: SubmitState; send: boolean } {
  if (event === 'submit') return { state: 'pending', send: prev === 'idle' };
  if (event === 'fail' || event === 'stuck') return { state: 'idle', send: false };
  return { state: prev, send: false };
}

/** Signed out, the server's own port (dashboard_port, a Settings field) is unknown; the page port may be a proxy or tunnel. */
export const BIND_EXPOSED_TITLE = 'The dashboard port is open on every network this machine is on.';

export const FRAME_TITLE = {
  login: 'Sign in, WatchTower',
  totp: 'Two-step sign-in, WatchTower',
  change: 'Make it yours, WatchTower',
  role: 'Signed in, but stuck, WatchTower',
} as const;
