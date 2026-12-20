import assert from 'node:assert/strict';
import { afterEach, test } from 'node:test';
import { QueryClient } from '@tanstack/react-query';
import { ApiError, getJson } from '../src/api/client';
import { gateFor, lostPollMs } from '../src/auth/gate';
import { SESSION_ENDED, TOTP_EXPIRED } from '../src/auth/notices';
import { clearNotice, endSessionOn, getNotice, installUnauthorizedHandler, onUnauthorizedOnce, shouldDropData, shouldRearm, SESSION_KEY, signOutOn, sessionAfterRefresh } from '../src/auth/useSession';
import type { AuthSession } from '../src/auth/types';

const signedOut: AuthSession = {
  auth_required: true,
  authenticated: false,
  bind_exposed: false,
  dashboard_bind_host: '127.0.0.1',
  security_update: false,
};
const signedIn = (extra: Partial<AuthSession> = {}): AuthSession => ({ ...signedOut, authenticated: true, role: 'owner', ...extra });

test('gateFor: loading with no session is boot', () => {
  assert.equal(gateFor(undefined, true), 'boot');
});

test('gateFor: the signed-out body (only the five keys) is login and does not throw', () => {
  assert.equal(gateFor(signedOut, false), 'login');
  assert.equal(gateFor(undefined, false), 'login');
});

test('gateFor: totp comes before must-change-password', () => {
  assert.equal(gateFor(signedIn({ totp_required: true, must_change_password: true }), false), 'totp');
});

test('gateFor: must-change only is change', () => {
  assert.equal(gateFor(signedIn({ must_change_password: true }), false), 'change');
});

test('gateFor: unknown role is role, the three real roles are ready', () => {
  assert.equal(gateFor(signedIn({ role: 'guest' }), false), 'role');
  assert.equal(gateFor(signedIn({ role: undefined }), false), 'role');
  for (const role of ['owner', 'admin', 'viewer']) assert.equal(gateFor(signedIn({ role }), false), 'ready');
});

test('gateFor: no session and a network failure is lost, not login', () => {
  assert.equal(gateFor(undefined, false, new ApiError(0, '/api/auth/session')), 'lost');
});

test('gateFor: other errors, or an error with a session, keep the normal gate', () => {
  assert.equal(gateFor(undefined, false, new ApiError(500, '/api/auth/session')), 'login');
  assert.equal(gateFor(signedIn(), false, new ApiError(0, '/api/auth/session')), 'ready');
  assert.equal(gateFor(signedOut, false, new ApiError(0, '/api/auth/session')), 'login');
});

test('notice copy', () => {
  assert.equal(SESSION_ENDED, "You've been signed out. Your session ran out.");
  assert.equal(TOTP_EXPIRED, 'Your sign-in took too long. Enter your password again.');
});

test('onUnauthorizedOnce runs the action once until reset', () => {
  let n = 0;
  const once = onUnauthorizedOnce(() => void n++);
  once();
  once();
  assert.equal(n, 1);
  once.reset();
  once();
  assert.equal(n, 2);
});

function seeded(): QueryClient {
  const qc = new QueryClient();
  qc.setQueryData(SESSION_KEY, signedIn());
  qc.setQueryData(['live'], { x: 1 });
  qc.setQueryData(['overview-meta'], { y: 1 });
  return qc;
}

afterEach(clearNotice);

test('endSession clears page data, flips the session to signed out and sets the notice', () => {
  const qc = seeded();
  endSessionOn(qc, SESSION_ENDED);
  assert.equal(qc.getQueryData(['live']), undefined);
  assert.equal(qc.getQueryData(['overview-meta']), undefined);
  const s = qc.getQueryData<AuthSession>(SESSION_KEY);
  assert.equal(s?.authenticated, false);
  assert.equal(s?.dashboard_bind_host, '127.0.0.1');
  assert.equal(gateFor(s, false), 'login');
  assert.equal(getNotice(), SESSION_ENDED);
});

test('endSession does nothing when already on login', () => {
  const qc = new QueryClient();
  qc.setQueryData(SESSION_KEY, signedOut);
  qc.setQueryData(['live'], { x: 1 });
  endSessionOn(qc, SESSION_ENDED);
  assert.deepEqual(qc.getQueryData(['live']), { x: 1 });
  assert.equal(getNotice(), undefined);
});

test('signOut posts logout, clears the cache, and sets no notice', async () => {
  const qc = seeded();
  let posted = '';
  await signOutOn(qc, async () => void (posted = 'logout'));
  assert.equal(posted, 'logout');
  assert.equal(qc.getQueryData(['live']), undefined);
  assert.equal(qc.getQueryData<AuthSession>(SESSION_KEY)?.authenticated, false);
  assert.equal(getNotice(), undefined);
});

test('shouldDropData: only when a signed-in session turns signed out', () => {
  assert.equal(shouldDropData(signedIn(), signedOut), true);
  assert.equal(shouldDropData(signedIn(), undefined), true);
  assert.equal(shouldDropData(signedOut, signedIn()), false);
  assert.equal(shouldDropData(signedIn(), signedIn()), false);
  assert.equal(shouldDropData(undefined, signedOut), false);
});

test('shouldRearm: when the session becomes fully authenticated', () => {
  assert.equal(shouldRearm(signedOut, signedIn()), true);
  assert.equal(shouldRearm(undefined, signedIn()), true);
  assert.equal(shouldRearm(signedIn(), signedIn()), false);
  assert.equal(shouldRearm(signedOut, signedIn({ totp_required: true })), false);
  assert.equal(shouldRearm(signedOut, signedIn({ must_change_password: true })), false);
  assert.equal(shouldRearm(signedOut, signedOut), false);
});

test('a session that turns signed out through the session query itself drops page data', () => {
  const qc = seeded();
  installUnauthorizedHandler(qc);
  qc.setQueryData(SESSION_KEY, signedOut);
  assert.equal(qc.getQueryData(['live']), undefined);
  assert.equal(qc.getQueryData(['overview-meta']), undefined);
});

test('the real client 401 path runs the handler once, and again after the session is signed in again', async () => {
  const realFetch = globalThis.fetch;
  globalThis.fetch = (async () => new Response('{}', { status: 401 })) as typeof fetch;
  try {
    const qc = seeded();
    installUnauthorizedHandler(qc);
    await assert.rejects(getJson('/api/live'));
    assert.equal(getNotice(), SESSION_ENDED);
    clearNotice();
    await assert.rejects(getJson('/api/live'));
    assert.equal(getNotice(), undefined);
    qc.setQueryData(SESSION_KEY, signedIn());
    await assert.rejects(getJson('/api/live'));
    assert.equal(getNotice(), SESSION_ENDED);
  } finally {
    globalThis.fetch = realFetch;
  }
});

test('lostPollMs polls every 10 s only while lost', () => {
  assert.equal(lostPollMs('lost'), 10_000);
  for (const g of ['boot', 'login', 'totp', 'change', 'role', 'ready'] as const) assert.equal(lostPollMs(g), false, g);
});

test('sessionAfterRefresh: a failed refetch throws its error, so sign-in shows the real reason, not the cookie message', async () => {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const fail = new ApiError(0, '/api/auth/session');
  await qc.fetchQuery({ queryKey: SESSION_KEY, queryFn: () => Promise.reject(fail) }).catch(() => {});
  assert.throws(() => sessionAfterRefresh(qc), (e) => e === fail);
  const ok: AuthSession = { auth_required: true, authenticated: true, bind_exposed: false, dashboard_bind_host: '127.0.0.1', security_update: false };
  qc.setQueryData(SESSION_KEY, ok);
  assert.equal(sessionAfterRefresh(qc), ok);
});
