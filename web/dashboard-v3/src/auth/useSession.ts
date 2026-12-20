import { useCallback, useSyncExternalStore } from 'react';
import { useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query';
import { setUnauthorizedHandler } from '../api/client';
import { gateFor, lostPollMs, type Gate } from './gate';
import { SESSION_ENDED } from './notices';
import { fetchSession, logout } from './api';
import type { AuthSession } from './types';

export const SESSION_KEY = ['auth', 'session'] as const;

type Once = (() => void) & { reset(): void };

/** Runs the action on the first call and ignores the rest until reset. */
export function onUnauthorizedOnce(action: () => void): Once {
  let fired = false;
  const run = (() => {
    if (fired) return;
    fired = true;
    action();
  }) as Once;
  run.reset = () => {
    fired = false;
  };
  return run;
}

let notice: string | undefined;
const listeners = new Set<() => void>();

function setNotice(next: string | undefined) {
  notice = next;
  listeners.forEach((l) => l());
}

export const getNotice = () => notice;
export const clearNotice = () => setNotice(undefined);

function subscribe(l: () => void) {
  listeners.add(l);
  return () => void listeners.delete(l);
}

export const shouldDropData = (prev: AuthSession | undefined, next: AuthSession | undefined): boolean =>
  !!prev?.authenticated && !next?.authenticated;

/** Fully authenticated means no two-step or password change still pending. */
export const shouldRearm = (prev: AuthSession | undefined, next: AuthSession | undefined): boolean =>
  !!next?.authenticated && !next.totp_required && !next.must_change_password && !(prev?.authenticated && !prev.totp_required && !prev.must_change_password);

function dropPageData(qc: QueryClient) {
  void qc.cancelQueries({ predicate: (q) => q.queryKey[0] !== SESSION_KEY[0] });
  qc.removeQueries({ predicate: (q) => q.queryKey[0] !== SESSION_KEY[0] });
}

/** Drops every query except the session, then marks the session signed out so the gate shows login. */
function dropToLogin(qc: QueryClient, next: string | undefined) {
  const current = qc.getQueryData<AuthSession>(SESSION_KEY);
  dropPageData(qc);
  qc.setQueryData<AuthSession>(SESSION_KEY, {
    auth_required: true,
    authenticated: false,
    bind_exposed: current?.bind_exposed ?? false,
    dashboard_bind_host: current?.dashboard_bind_host ?? '',
    security_update: current?.security_update ?? false,
  });
  setNotice(next);
}

export function endSessionOn(qc: QueryClient, next: string): void {
  if (!qc.getQueryData<AuthSession>(SESSION_KEY)?.authenticated) return;
  dropToLogin(qc, next);
}

export async function signOutOn(qc: QueryClient, post: () => Promise<void> = logout): Promise<void> {
  await post();
  dropToLogin(qc, undefined);
}

let guard: Once | undefined;
let unsubscribe: (() => void) | undefined;

/** Installed once from main.tsx. The 401 handler fires one time per signed-in stretch. */
export function installUnauthorizedHandler(qc: QueryClient): void {
  guard = onUnauthorizedOnce(() => endSessionOn(qc, SESSION_ENDED));
  setUnauthorizedHandler(guard);

  // Every path that changes the session (focus refetch, another tab, endSession) goes through the cache.
  unsubscribe?.();
  let last = qc.getQueryData<AuthSession>(SESSION_KEY);
  unsubscribe = qc.getQueryCache().subscribe((event) => {
    if (event.type !== 'updated' || event.query.queryKey[0] !== SESSION_KEY[0] || event.query.queryKey[1] !== SESSION_KEY[1]) return;
    const next = event.query.state.data as AuthSession | undefined;
    if (next === last) return;
    if (shouldDropData(last, next)) dropPageData(qc);
    if (shouldRearm(last, next)) {
      guard?.reset();
    }
    last = next;
  });
}

/** After a sign-in, a failed session refetch is the real problem, not a cookie the browser dropped. */
export function sessionAfterRefresh(qc: QueryClient): AuthSession | undefined {
  const state = qc.getQueryState<AuthSession>(SESSION_KEY);
  if (state?.status === 'error' && state.error) throw state.error;
  return state?.data;
}

export interface SessionState {
  session?: AuthSession;
  /** The session request's own failure, for the sign-in frame. */
  sessionError?: unknown;
  gate: Gate;
  notice?: string;
  /** When the session request last failed. Only meaningful while the gate is lost. */
  lastTry: Date;
  refresh(): Promise<void>;
  /** Login and TOTP screens call this after a 2xx so the next 401 is handled again. */
  /** Resolves to the refetched session so the form can tell whether the gate moved. */
  onSignedIn(): Promise<AuthSession | undefined>;
  signOut(): Promise<void>;
  endSession(notice: string): void;
}

export function useSession(): SessionState {
  const qc = useQueryClient();
  const q = useQuery({
    queryKey: SESSION_KEY,
    queryFn: fetchSession,
    refetchOnWindowFocus: true,
    refetchInterval: (query) => lostPollMs(gateFor(query.state.data, false, query.state.error)),
  });
  const current = useSyncExternalStore(subscribe, getNotice, getNotice);

  const refresh = useCallback(async () => {
    await qc.invalidateQueries({ queryKey: SESSION_KEY });
  }, [qc]);

  const onSignedIn = useCallback(async () => {
    guard?.reset();
    clearNotice();
    dropPageData(qc);
    await refresh();
    return sessionAfterRefresh(qc);
  }, [qc, refresh]);

  return {
    session: q.data,
    sessionError: q.error ?? undefined,
    gate: gateFor(q.data, q.isPending, q.error),
    notice: current,
    lastTry: new Date(q.errorUpdatedAt || Date.now()),
    refresh,
    onSignedIn,
    signOut: useCallback(() => signOutOn(qc), [qc]),
    endSession: useCallback((n: string) => endSessionOn(qc, n), [qc]),
  };
}
