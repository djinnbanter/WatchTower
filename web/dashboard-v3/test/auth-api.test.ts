import assert from 'node:assert/strict';
import { afterEach, test } from 'node:test';
import { cancelRecovery, changePassword, fetchSession, linkMinecraft, login, logout, requestRecovery, saveAppearance, submitTotp, totpConfirm, totpDisable, totpSetup } from '../src/auth/api';

type Call = { url: string; init: RequestInit };
const realFetch = globalThis.fetch;
let calls: Call[] = [];

function stub(reply: unknown = { ok: true }, fail = false) {
  calls = [];
  globalThis.fetch = (async (url: string, init: RequestInit = {}) => {
    calls.push({ url: String(url), init });
    if (fail) throw new Error('offline');
    return new Response(JSON.stringify(reply), { status: 200 });
  }) as typeof fetch;
}

afterEach(() => {
  globalThis.fetch = realFetch;
});

function sent(i = 0) {
  const { url, init } = calls[i];
  const headers = init.headers as Record<string, string>;
  return { url, method: init.method, type: headers['Content-Type'], body: init.body === undefined ? undefined : JSON.parse(String(init.body)) };
}

test('fetchSession GETs the session route', async () => {
  stub({ auth_required: true, authenticated: false });
  const s = await fetchSession();
  assert.equal(s.authenticated, false);
  assert.equal(calls[0].url, '/api/auth/session');
  assert.equal(calls[0].init.method, undefined);
});

test('login posts username, password and remember', async () => {
  stub();
  await login('ella', 'pw', true);
  assert.deepEqual(sent(), { url: '/api/auth/login', method: 'POST', type: 'application/json', body: { username: 'ella', password: 'pw', remember: true } });
});

test('submitTotp posts code and recovery', async () => {
  stub();
  await submitTotp('246810', false);
  assert.deepEqual(sent(), { url: '/api/auth/totp', method: 'POST', type: 'application/json', body: { code: '246810', recovery: false } });
});

test('changePassword sends the username only when set', async () => {
  stub();
  await changePassword('old', 'new-password');
  assert.deepEqual(sent(0).body, { current_password: 'old', new_password: 'new-password' });
  await changePassword('old', 'new-password', 'ella');
  assert.deepEqual(sent(1), { url: '/api/auth/change-password', method: 'POST', type: 'application/json', body: { current_password: 'old', new_password: 'new-password', username: 'ella' } });
});

test('logout posts and resolves when fetch rejects', async () => {
  stub({ ok: true }, true);
  await assert.doesNotReject(logout());
  assert.equal(calls[0].url, '/api/auth/logout');
  assert.equal(calls[0].init.method, 'POST');
});

test('requestRecovery posts the action', async () => {
  stub({ engine: 'sqlite' });
  await requestRecovery('restore');
  assert.deepEqual(sent(), { url: '/api/storage/recovery', method: 'POST', type: 'application/json', body: { action: 'restore' } });
});

test('cancelRecovery posts an empty JSON body, which the server requires', async () => {
  stub({ engine: 'sqlite' });
  await cancelRecovery();
  assert.deepEqual(sent(), { url: '/api/storage/cancel', method: 'POST', type: 'application/json', body: {} });
});

test('totpSetup posts the password, and the code only when one is given', async () => {
  stub({ ok: true, secret: 'K' });
  await totpSetup('pw');
  assert.deepEqual(sent(0), { url: '/api/auth/totp/setup', method: 'POST', type: 'application/json', body: { current_password: 'pw' } });
  await totpSetup('pw', '123456');
  assert.deepEqual(sent(1).body, { current_password: 'pw', code: '123456' });
});

test('totpConfirm and totpDisable post the fields the server reads', async () => {
  stub({ ok: true, recovery_codes: [] });
  await totpConfirm('246810');
  assert.deepEqual(sent(0), { url: '/api/auth/totp/confirm', method: 'POST', type: 'application/json', body: { code: '246810' } });
  await totpDisable('pw', 'AAAA-1111');
  assert.deepEqual(sent(1), { url: '/api/auth/totp/disable', method: 'POST', type: 'application/json', body: { password: 'pw', code: 'AAAA-1111' } });
});

test('linkMinecraft posts a link or a clear', async () => {
  stub({ ok: true });
  await linkMinecraft({ uuid: 'u-1', name: 'Alex' });
  assert.deepEqual(sent(0), { url: '/api/accounts/me/minecraft', method: 'POST', type: 'application/json', body: { uuid: 'u-1', name: 'Alex' } });
  await linkMinecraft({ clear: true });
  assert.deepEqual(sent(1).body, { clear: true });
});

test('saveAppearance PUTs the zone, and null reaches the server as null', async () => {
  stub({ ok: true });
  await saveAppearance({ timezone: 'Europe/Paris' });
  assert.deepEqual(sent(0), { url: '/api/accounts/me/appearance', method: 'PUT', type: 'application/json', body: { timezone: 'Europe/Paris' } });
  await saveAppearance({ timezone: null });
  assert.equal(calls[1].init.body, '{"timezone":null}');
});

test('saveAppearance PUTs a theme or an accent colour on its own', async () => {
  stub({ ok: true });
  await saveAppearance({ theme: 'light' });
  assert.deepEqual(sent(0), { url: '/api/accounts/me/appearance', method: 'PUT', type: 'application/json', body: { theme: 'light' } });
  await saveAppearance({ accent: 'teal' });
  assert.deepEqual(sent(1).body, { accent: 'teal' });
});
