import assert from 'node:assert/strict';
import { afterEach, beforeEach, test } from 'node:test';
import { ApiError, getJson, parseBody, postJson, setUnauthorizedHandler } from '../src/api/client';
import { POLL, createQueryClient, shouldRetry } from '../src/api/query';

type Call = { url: string; init: RequestInit };
const realFetch = globalThis.fetch;
let calls: Call[] = [];

function stub(status: number, body: unknown = {}) {
  globalThis.fetch = (async (url: string, init: RequestInit) => {
    calls.push({ url: String(url), init });
    return new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json' } });
  }) as typeof fetch;
}

beforeEach(() => {
  calls = [];
  setUnauthorizedHandler(() => {});
});
afterEach(() => {
  globalThis.fetch = realFetch;
});

test('getJson sends credentials and Accept, and appends the query string', async () => {
  stub(200, { ok: true });
  const out = await getJson<{ ok: boolean }>('/api/activity', { limit: '5', q: 'a b' });
  assert.deepEqual(out, { ok: true });
  assert.equal(calls[0].url, '/api/activity?limit=5&q=a+b');
  assert.equal(calls[0].init.credentials, 'include');
  assert.equal((calls[0].init.headers as Record<string, string>).Accept, 'application/json');
});

test('postJson sends a JSON body with Content-Type', async () => {
  stub(200, {});
  await postJson('/api/activity/scan', { a: 1 });
  const h = calls[0].init.headers as Record<string, string>;
  assert.equal(calls[0].init.method, 'POST');
  assert.equal(calls[0].init.body, '{"a":1}');
  assert.equal(h['Content-Type'], 'application/json');
});

test('a 403 rejects with ApiError carrying the status', async () => {
  stub(403, { error: 'no' });
  await assert.rejects(getJson('/api/activity'), (e: unknown) => e instanceof ApiError && e.status === 403 && e.path === '/api/activity');
});

test('a network failure becomes ApiError with status 0', async () => {
  globalThis.fetch = (async () => {
    throw new TypeError('fetch failed');
  }) as typeof fetch;
  await assert.rejects(getJson('/api/activity'), (e: unknown) => e instanceof ApiError && e.status === 0);
});

// Was: 'parallel 401s call the unauthorized handler once, and again after reset'. The once-only flag now lives
// only in useSession (onUnauthorizedOnce, tested in gate.test.ts), so the client reports every session-ending 401.
test('clientCallsHandlerEveryTime: two 401s call the handler twice with no reset between', async () => {
  let n = 0;
  setUnauthorizedHandler(() => {
    n += 1;
  });
  stub(401);
  await Promise.allSettled([getJson('/api/activity'), getJson('/api/audit-log')]);
  assert.equal(n, 2);
});

test('a failed sign-in does not fire the unauthorized handler', async () => {
  let n = 0;
  setUnauthorizedHandler(() => {
    n += 1;
  });
  stub(401);
  await Promise.allSettled([postJson('/api/auth/login', {})]);
  assert.equal(n, 0);
});

test('shouldRetry', () => {
  for (const s of [401, 403, 404]) assert.equal(shouldRetry(0, new ApiError(s)), false);
  assert.equal(shouldRetry(0, new ApiError(500)), true);
  assert.equal(shouldRetry(2, new ApiError(500)), false);
  assert.equal(shouldRetry(0, new ApiError(0)), true);
});

test('query client defaults and POLL values', () => {
  const q = createQueryClient().getDefaultOptions().queries!;
  assert.equal(q.refetchIntervalInBackground, false);
  assert.equal(q.refetchOnWindowFocus, true);
  assert.deepEqual(POLL, { live: 5000, page: 30000, slow: 120000 });
});

test('a 401 with a wrong-input code does not fire the handler', async () => {
  let n = 0;
  setUnauthorizedHandler(() => {
    n += 1;
  });
  for (const [path, code] of [
    ['/api/auth/change-password', 'invalid_password'],
    ['/api/auth/totp/confirm', 'invalid_code'],
    ['/api/auth/change-password', 'invalid_credentials'],
  ] as const) {
    stub(401, { error: code });
    await assert.rejects(postJson(path, {}), (e: unknown) => e instanceof ApiError && e.code === code);
  }
  assert.equal(n, 0);
});

test('a 401 with no code, or an expired-session code, fires the handler', async () => {
  let n = 0;
  setUnauthorizedHandler(() => {
    n += 1;
  });
  stub(401, {});
  await assert.rejects(getJson('/api/overview/meta'));
  assert.equal(n, 1);
  stub(401, { error: 'session_expired' });
  await assert.rejects(getJson('/api/overview/meta'));
  assert.equal(n, 2);
});

test('a 200 with a non-JSON body becomes ApiError with the status and text', async () => {
  globalThis.fetch = (async () => new Response('not json', { status: 200 })) as typeof fetch;
  await assert.rejects(getJson('/api/activity'), (e: unknown) => e instanceof ApiError && e.status === 200 && e.body === 'not json');
});

test('parseBody: an empty 200 or 204 body is not an error', () => {
  assert.equal(parseBody('/api/auth/logout', 200, ''), undefined);
  assert.equal(parseBody('/api/auth/logout', 204, '  \n'), undefined);
});

test('parseBody: bad JSON throws ApiError with the status, and good JSON parses', () => {
  assert.throws(() => parseBody('/api/live', 200, '<html>'), (e) => e instanceof ApiError && e.status === 200 && e.body === '<html>');
  assert.deepEqual(parseBody('/api/live', 200, '{"a":1}'), { a: 1 });
});
