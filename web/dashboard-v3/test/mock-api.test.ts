import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { createMockHandler, issueWriteDenial, mockFileFor, mockPlugins } from '../scripts/mock-api';
import { getJobJson, putJson } from '../src/api/client';
import viteConfig from '../vite.config';

const here = path.dirname(fileURLToPath(import.meta.url));
const dir = path.join(here, '..', 'mock', 'routes');

function run(method: string, url: string) {
  const out = { status: 0, headers: {} as Record<string, string>, body: '', nextCalled: false };
  const res = {
    statusCode: 0,
    setHeader(k: string, v: string) {
      out.headers[k.toLowerCase()] = v;
    },
    end(b?: string) {
      out.status = res.statusCode;
      out.body = b ?? '';
    },
  };
  createMockHandler(dir)({ method, url } as IncomingMessage, res as unknown as ServerResponse, () => {
    out.nextCalled = true;
  });
  return out;
}

test('mockFileFor uses the contracts/wire naming', () => {
  assert.equal(mockFileFor('/api/overview/meta'), 'overview-meta.json');
  assert.equal(mockFileFor('/api/auth/session'), 'auth-session.json');
});

test('GET of a mocked route answers the file with status 200', () => {
  const r = run('GET', '/api/overview/meta');
  assert.equal(r.status, 200);
  assert.match(r.headers['content-type'], /application\/json/);
  assert.equal(r.body, fs.readFileSync(path.join(dir, 'overview-meta.json'), 'utf8'));
});

test('a query string does not change the route', () => {
  assert.equal(run('GET', '/api/auth/session?x=1').status, 200);
});

test('an unmocked /api path answers 404 JSON', () => {
  const r = run('GET', '/api/nothing/here');
  assert.equal(r.status, 404);
  assert.deepEqual(JSON.parse(r.body), { error: 'no mock for /api/nothing/here' });
});

test('a POST to /api answers 404 JSON', () => {
  const r = run('POST', '/api/auth/session');
  assert.equal(r.status, 404);
  assert.deepEqual(JSON.parse(r.body), { error: 'no mock for /api/auth/session' });
});

test('a non-API path falls through', () => {
  const r = run('GET', '/index.html');
  assert.equal(r.nextCalled, true);
  assert.equal(r.status, 0);
});

test('mocks are served only in preview mode', async () => {
  const names = async (mode: string) => {
    const cfg = await (viteConfig as unknown as (e: { mode: string; command: string }) => Promise<{ plugins: unknown[] }> | { plugins: unknown[] })({ mode, command: 'serve' });
    return (cfg.plugins.flat(Infinity) as { name?: string }[]).map((p) => p.name);
  };
  assert.equal(mockPlugins('preview').length, 1);
  assert.equal(mockPlugins('development').length, 0);
  assert.equal(mockPlugins('production').length, 0);
  assert.ok((await names('preview')).includes('watchtower-mock-api'));
  assert.ok(!(await names('development')).includes('watchtower-mock-api'));
});

type Sent = { method: string; url: string; referer?: string; body?: unknown; rawBody?: Buffer; headers?: Record<string, string> };

function session() {
  const handler = createMockHandler(dir);
  return async (a: Sent) => {
    const out = { status: 0, headers: {} as Record<string, string>, body: '' };
    const res = {
      statusCode: 0,
      setHeader(k: string, v: string) {
        out.headers[k.toLowerCase()] = v;
      },
      end(b?: string) {
        out.status = res.statusCode;
        out.body = b ?? '';
      },
    };
    const headers: Record<string, string> = { ...(a.headers ?? {}) };
    if (a.referer) headers.referer = a.referer;
    const req = {
      method: a.method,
      url: a.url,
      headers,
      [Symbol.asyncIterator]: async function* () {
        if (a.rawBody !== undefined) yield a.rawBody;
        else if (a.body !== undefined) yield Buffer.from(JSON.stringify(a.body));
      },
    };
    await handler(req as unknown as IncomingMessage, res as unknown as ServerResponse, () => {});
    const ct = out.headers['content-type'] ?? '';
    const json = out.body && ct.includes('application/json') ? JSON.parse(out.body) : null;
    return { status: out.status, headers: out.headers, text: out.body, json };
  };
}

const post = (url: string, body: unknown, referer?: string): Sent => ({ method: 'POST', url, body, referer });
const get = (url: string, referer?: string): Sent => ({ method: 'GET', url, referer });
const PW = 'lantern-2026';

test('preview starts signed out', async () => {
  const send = session();
  const r = await send(get('/api/auth/session'));
  assert.equal(r.json.authenticated, false);
  assert.equal(r.json.auth_required, true);
});

test('ella needs the two-step code, then is fully signed in', async () => {
  const send = session();
  const login = await send(post('/api/auth/login', { username: 'ella', password: PW, remember: false }));
  assert.equal(login.status, 200);
  assert.deepEqual(login.json, { ok: true, username: 'ella', role: 'owner', must_change_password: false, totp_required: true });
  const mid = await send(get('/api/auth/session'));
  assert.equal(mid.json.authenticated, true);
  assert.equal(mid.json.totp_required, true);
  assert.equal(mid.json.fully_authenticated, false);
  const totp = await send(post('/api/auth/totp', { code: '246810', recovery: false }));
  assert.deepEqual(totp.json, { ok: true, username: 'ella', must_change_password: false });
  const done = await send(get('/api/auth/session'));
  assert.equal(done.json.totp_required, false);
  assert.equal(done.json.fully_authenticated, true);
  assert.equal(done.json.role, 'owner');
});

test('the recovery code works in place of the two-step code, a wrong code does not', async () => {
  const send = session();
  await send(post('/api/auth/login', { username: 'ella', password: PW, remember: false }));
  const bad = await send(post('/api/auth/totp', { code: '000000', recovery: false }));
  assert.equal(bad.status, 401);
  assert.equal(bad.json.error, 'invalid_code');
  const ok = await send(post('/api/auth/totp', { code: 'ABCD-EFGH-IJKL', recovery: true }));
  assert.equal(ok.status, 200);
});

test('a wrong password answers 401 invalid_credentials and the sixth try 429', async () => {
  const send = session();
  for (let i = 0; i < 5; i++) {
    const r = await send(post('/api/auth/login', { username: 'ella', password: 'nope', remember: false }));
    assert.equal(r.status, 401);
    assert.equal(r.json.error, 'invalid_credentials');
  }
  const sixth = await send(post('/api/auth/login', { username: 'ella', password: 'nope', remember: false }));
  assert.equal(sixth.status, 429);
  assert.equal(sixth.json.error, 'too_many_attempts');
});

test('watchtower must change the password and cannot keep the default name', async () => {
  const send = session();
  const login = await send(post('/api/auth/login', { username: 'watchtower', password: PW, remember: false }));
  assert.equal(login.json.must_change_password, true);
  const same = await send(post('/api/auth/change-password', { current_password: PW, new_password: 'a-new-password', username: 'watchtower' }));
  assert.equal(same.status, 400);
  assert.equal(same.json.error, 'username_default');
  const weak = await send(post('/api/auth/change-password', { current_password: PW, new_password: 'short', username: 'jordan' }));
  assert.equal(weak.json.error, 'weak_password');
  const ok = await send(post('/api/auth/change-password', { current_password: PW, new_password: 'a-new-password', username: 'jordan' }));
  assert.deepEqual(ok.json, { ok: true, username: 'jordan' });
});

test('logout makes the session signed out', async () => {
  const send = session();
  await send(post('/api/auth/login', { username: 'marlowe', password: PW, remember: false }));
  assert.equal((await send(get('/api/auth/session'))).json.authenticated, true);
  assert.deepEqual((await send(post('/api/auth/logout', {}))).json, { ok: true });
  assert.equal((await send(get('/api/auth/session'))).json.authenticated, false);
});

test('?as= on the page URL starts signed in', async () => {
  const send = session();
  const r = await send(get('/api/auth/session', 'http://127.0.0.1:5174/?as=sam_ops'));
  assert.equal(r.json.username, 'sam_ops');
  assert.equal(r.json.role, 'admin');
  assert.equal(r.json.can_manage_accounts, false);
});

test('?storage=damaged adds the degraded storage object to /api/live', async () => {
  const send = session();
  const plain = await send(get('/api/live'));
  assert.equal(plain.json.storage?.state, undefined);
  const r = await send(get('/api/live', 'http://127.0.0.1:5174/?storage=damaged'));
  assert.equal(r.json.storage.state, 'degraded');
  assert.equal(r.json.storage.cause, 'damaged');
  assert.match(r.json.storage.since, /Z$/);
  const s = await send(get('/api/storage', 'http://127.0.0.1:5174/?storage=stopped'));
  assert.equal(s.json.health.state, 'degraded');
  assert.equal(s.json.health.cause, 'STOPPED_SAVING');
  assert.equal(s.json.health.note, undefined);
  const d = await send(get('/api/storage', 'http://127.0.0.1:5174/?storage=damaged'));
  assert.equal(d.json.health.state, 'damaged');
  assert.equal(d.json.health.cause, 'DAMAGED');
  assert.equal(d.json.health.note, undefined);
  assert.match(d.json.health.since, /Z$/);
});

test('?storage=unknown sends the unknown shape with a note and no live block', async () => {
  const send = session();
  const r = await send(get('/api/storage', 'http://127.0.0.1:5174/?storage=unknown'));
  assert.equal(r.json.health.state, 'unknown');
  assert.equal(r.json.health.cause, null);
  assert.equal(r.json.health.since, null);
  assert.match(r.json.health.note, /start-up check ran out of time/);
  assert.equal((await send(get('/api/live'))).json.storage?.state, undefined);
});

const OWNER_DAMAGED = 'http://127.0.0.1:5174/?as=ella&storage=damaged';

test('recovery and cancel answer the storage doc for the owner on a damaged database', async () => {
  const send = session();
  const r = await send(post('/api/storage/recovery', { action: 'restore' }, OWNER_DAMAGED));
  assert.equal(r.status, 200);
  assert.equal(r.json.recoveryPending, 'restore');
  const again = await send(post('/api/storage/recovery', { action: 'new' }, OWNER_DAMAGED));
  assert.equal(again.status, 409);
  assert.equal(again.json.error, 'A recovery is already waiting for the next restart.');
  const c = await send(post('/api/storage/cancel', {}, OWNER_DAMAGED));
  assert.equal(c.status, 409);
  assert.equal(c.json.error, 'There is no switch waiting to cancel.');
  const still = await send(get('/api/storage', OWNER_DAMAGED));
  assert.equal(still.json.recoveryPending, 'restore');
});

test('recovery and cancel need a signed-in owner', async () => {
  const body = { action: 'restore' };
  for (const as of [undefined, 'sam_ops', 'marlowe']) {
    const ref = as ? `http://127.0.0.1:5174/?as=${as}&storage=damaged` : 'http://127.0.0.1:5174/?storage=damaged';
    const send = session();
    for (const r of [await send(post('/api/storage/recovery', body, ref)), await send(post('/api/storage/cancel', {}, ref))]) {
      assert.equal(r.status, 403, String(as));
      assert.equal(r.json.error, 'Only the owner can change where records are kept.');
    }
  }
});

test('recovery on a working database answers 409 and a bad action 400', async () => {
  const send = session();
  const ok = 'http://127.0.0.1:5174/?as=ella';
  const working = await send(post('/api/storage/recovery', { action: 'restore' }, ok));
  assert.equal(working.status, 409);
  assert.equal(working.json.error, 'The database is working. Recovery is only for a database with a problem.');
  const bad = await send(post('/api/storage/recovery', { action: 'burn' }, OWNER_DAMAGED));
  assert.equal(bad.status, 400);
  assert.equal(bad.json.error, 'WatchTower could not read that request.');
});

test('a changed password or name in one handler does not leak into the next', async () => {
  const first = session();
  await first(post('/api/auth/login', { username: 'watchtower', password: PW, remember: false }));
  await first(post('/api/auth/change-password', { current_password: PW, new_password: 'a-new-password', username: 'jordan' }));
  const second = session();
  const r = await second(post('/api/auth/login', { username: 'watchtower', password: PW, remember: false }));
  assert.equal(r.status, 200);
  assert.equal(r.json.must_change_password, true);
});

test('the can_* flags come from role and stored capabilities like the server', async () => {
  const flags = async (as: string) => {
    const send = session();
    const r = await send(get('/api/auth/session', `http://127.0.0.1:5174/?as=${as}`));
    const j = r.json;
    return {
      caps: j.capabilities,
      write: j.can_write,
      accounts: j.can_manage_accounts,
      mutate: j.can_mutate_mods,
      disable: j.can_disable_mods,
      config: j.can_edit_configs,
      review: j.can_review_crashes,
      support: j.can_compose_support,
    };
  };
  assert.deepEqual(await flags('ella'), { caps: [], write: true, accounts: true, mutate: true, disable: true, config: true, review: true, support: true });
  assert.deepEqual(await flags('sam_ops'), { caps: ['crashes.review', 'support.compose'], write: true, accounts: false, mutate: false, disable: false, config: false, review: true, support: true });
  assert.deepEqual(await flags('marlowe'), { caps: [], write: false, accounts: false, mutate: false, disable: false, config: false, review: false, support: false });
});

test('change-password follows the server order and messages', async () => {
  const send = session();
  const code = async (body: Record<string, unknown>) => {
    const r = await send(post('/api/auth/change-password', body));
    return [r.status, r.json.error, r.json.message];
  };
  await send(post('/api/auth/login', { username: 'watchtower', password: PW, remember: false }));
  assert.deepEqual(await code({ current_password: PW, new_password: 'a-new-password' }), [400, 'username_required', 'Choose a new username']);
  assert.deepEqual(await code({ current_password: PW, new_password: 'a-new-password', username: 'ab' }), [400, 'invalid_username', 'Username must be 3-32 characters']);
  assert.deepEqual(await code({ current_password: PW, new_password: 'a-new-password', username: 'jo.rdan' }), [400, 'invalid_username', 'Username may only contain letters, numbers, _ and -']);
  assert.deepEqual(await code({ current_password: PW, new_password: 'a-new-password', username: 'Marlowe' }), [400, 'invalid_username', 'Username already in use']);
  const ok = await send(post('/api/auth/change-password', { current_password: PW, new_password: 'a-new-password', username: '  Jordan_K ' }));
  assert.deepEqual(ok.json, { ok: true, username: 'Jordan_K' });
  assert.equal((await send(get('/api/auth/session'))).json.must_change_password, false);
});

test('a normal change-password renames when a username is sent', async () => {
  const send = session();
  const ref = 'http://127.0.0.1:5174/?as=marlowe';
  const r = await send(post('/api/auth/change-password', { current_password: PW, new_password: 'a-new-password', username: 'marlowe_k' }, ref));
  assert.deepEqual(r.json, { ok: true, username: 'marlowe_k' });
  assert.equal((await send(get('/api/auth/session'))).json.username, 'marlowe_k');
});

test('a wrong current password counts toward the limit and the sixth try is 429', async () => {
  const send = session();
  const ref = 'http://127.0.0.1:5174/?as=marlowe';
  for (let i = 0; i < 5; i++) {
    const r = await send(post('/api/auth/change-password', { current_password: 'nope', new_password: 'a-new-password' }, ref));
    assert.equal(r.status, 401);
    assert.equal(r.json.error, 'invalid_password');
  }
  const sixth = await send(post('/api/auth/change-password', { current_password: PW, new_password: 'a-new-password' }, ref));
  assert.equal(sixth.status, 429);
  assert.equal(sixth.json.error, 'too_many_attempts');
});

test('two-step errors use the server messages', async () => {
  const send = session();
  const none = await send(post('/api/auth/totp', { code: '246810', recovery: false }));
  assert.equal(none.status, 401);
  assert.equal(none.json.error, 'session_expired');
  assert.equal(none.json.message, 'Session expired, sign in again');
  await send(post('/api/auth/login', { username: 'marlowe', password: PW, remember: false }));
  const off = await send(post('/api/auth/totp', { code: '246810', recovery: false }));
  assert.equal(off.status, 400);
  assert.deepEqual(off.json, { error: 'totp_not_enabled', message: '2FA is not enabled' });
});

test('?as= and ?storage= stick until a new value or logout', async () => {
  const send = session();
  await send(get('/api/auth/session', 'http://127.0.0.1:5174/?as=ella&storage=stopped'));
  const later = 'http://127.0.0.1:5174/?tab=issues';
  assert.equal((await send(get('/api/auth/session', later))).json.username, 'ella');
  assert.equal((await send(get('/api/live', later))).json.storage.cause, 'stopped');
  assert.equal((await send(get('/api/storage', later))).json.health.state, 'degraded');
  await send(get('/api/live', 'http://127.0.0.1:5174/?storage=damaged'));
  assert.equal((await send(get('/api/live', later))).json.storage.cause, 'damaged');
  await send(get('/api/auth/session', 'http://127.0.0.1:5174/?as=marlowe'));
  assert.equal((await send(get('/api/auth/session', later))).json.username, 'marlowe');
  await send(post('/api/auth/logout', {}, later));
  assert.equal((await send(get('/api/auth/session', 'http://127.0.0.1:5174/?as=marlowe'))).json.authenticated, false);
});

const AS_SAM = 'http://127.0.0.1:5174/?as=sam_ops';
const AS_MARLOWE = 'http://127.0.0.1:5174/?as=marlowe';
const LAG_KEY = 'lag:lag-2026-10-31-2058';

type OpsRow = { key: string; in_queue: boolean; ledger: boolean };
const queued = (rows: OpsRow[], acks: Record<string, unknown>) =>
  rows.filter((r) => r.in_queue && (r.ledger || !(r.key in acks))).map((r) => r.key);

test('acking an issue as sam_ops moves the row out of the queue, and un-acking puts it back', async () => {
  const send = session();
  const before = (await send(get('/api/ops-cache', AS_SAM))).json;
  const seeded = (await send(get('/api/issues/acks', AS_SAM))).json.acknowledged_issues;
  assert.ok(queued(before.issues_list, seeded).includes(LAG_KEY));
  const ok = await send(post('/api/issues/ack', { id: LAG_KEY, reviewed: true }, AS_SAM));
  assert.equal(ok.status, 200);
  assert.equal(ok.json.ok, true);
  assert.ok(LAG_KEY in ok.json.acknowledged_issues);
  const acks = (await send(get('/api/issues/acks', AS_SAM))).json.acknowledged_issues;
  assert.ok(LAG_KEY in acks);
  const after = (await send(get('/api/ops-cache', AS_SAM))).json;
  assert.ok(!queued(after.issues_list, acks).includes(LAG_KEY));
  assert.equal(after.status.open_issue_count, queued(before.issues_list, seeded).length - 1);
  const back = await send(post('/api/issues/ack', { id: LAG_KEY, reviewed: false }, AS_SAM));
  assert.equal(back.status, 200);
  assert.ok(!(LAG_KEY in back.json.acknowledged_issues));
  const again = (await send(get('/api/ops-cache', AS_SAM))).json;
  assert.equal(again.status.open_issue_count, before.status.open_issue_count);
});

test('ack without an id is a 400, and a viewer is refused by capability', async () => {
  const send = session();
  const none = await send(post('/api/issues/ack', { reviewed: true }, AS_SAM));
  assert.equal(none.status, 400);
  assert.equal(none.json.error, 'Missing id');
  const viewer = await send(post('/api/issues/ack', { id: LAG_KEY, reviewed: true }, AS_MARLOWE));
  assert.equal(viewer.status, 403);
  assert.equal(viewer.json.error, 'read_only_account');
});

test('meta, ops-cache and peek keep one open count after every ack', async () => {
  const send = session();
  const count = async () => {
    const m = (await send(get('/api/overview/meta', AS_SAM))).json.status.open_issue_count;
    const o = (await send(get('/api/ops-cache', AS_SAM))).json.status.open_issue_count;
    const p = (await send(get('/api/issues/peek', AS_SAM))).json.status.open_issue_count;
    return [m, o, p];
  };
  const [m0] = await count();
  assert.deepEqual(await count(), [m0, m0, m0]);
  await send(post('/api/issues/ack', { id: LAG_KEY, reviewed: true }, AS_SAM));
  assert.deepEqual(await count(), [m0 - 1, m0 - 1, m0 - 1]);
});

test('a reviewed ledger row that reopened stays in the queue, and acknowledge-all answers the server shape', async () => {
  const send = session();
  const ops = (await send(get('/api/ops-cache', AS_SAM))).json;
  const acks = (await send(get('/api/issues/acks', AS_SAM))).json.acknowledged_issues;
  // The seeded acks match the board, so no ledger row is acked. Ack one here: a ledger row that is open still counts.
  const reopened = ops.issues_list.find((r: OpsRow & { status: string }) => r.ledger && r.in_queue);
  assert.ok(reopened, 'the list holds an open ledger row');
  assert.ok(!(reopened.key in acks));
  const withAck = { ...acks, [reopened.key]: { ackedAt: '2026-10-30T08:00:00Z', by: 'ella' } };
  assert.ok(queued(ops.issues_list, withAck).includes(reopened.key));
  const all = await send(post('/api/issues/acknowledge-all', { ids: [LAG_KEY, 'mod:jei-duplicate'] }, AS_SAM));
  assert.equal(all.status, 200);
  assert.equal(all.json.ok, true);
  assert.equal(all.json.acknowledged, 2);
  assert.ok(LAG_KEY in all.json.acknowledged_issues);
});

test('suppress is refused for a viewer with read_only_account and works for the owner', async () => {
  const send = session();
  const viewer = await send(post('/api/issues/suppress', { issue_id: 'x' }, AS_MARLOWE));
  assert.equal(viewer.status, 403);
  assert.equal(viewer.json.error, 'read_only_account');
  const ok = await send(post('/api/issues/suppress', { issue_id: 'x' }, AS_SAM));
  assert.equal(ok.status, 200);
});

test('issueWriteDenial: viewer is read_only_account first, a writer without the capability is capability_required', () => {
  assert.equal(issueWriteDenial({ role: 'viewer', capabilities: ['crashes.review'] }, 'crashes.review'), 'read_only_account');
  assert.equal(issueWriteDenial({ role: 'admin', capabilities: [] }, 'crashes.review'), 'capability_required');
  assert.equal(issueWriteDenial({ role: 'admin', capabilities: ['crashes.review'] }, 'crashes.review'), null);
  assert.equal(issueWriteDenial({ role: 'owner', capabilities: [] }, 'crashes.review'), null);
  assert.equal(issueWriteDenial({ role: 'admin', capabilities: [] }, null), null);
});

test('ack and acknowledge-all by a viewer are read_only_account; ackedAt has no milliseconds', async () => {
  const send = session();
  const a = await send(post('/api/issues/ack', { id: LAG_KEY, reviewed: true }, AS_MARLOWE));
  assert.equal(a.status, 403);
  assert.equal(a.json.error, 'read_only_account');
  const b = await send(post('/api/issues/acknowledge-all', { ids: [LAG_KEY] }, AS_MARLOWE));
  assert.equal(b.status, 403);
  assert.equal(b.json.error, 'read_only_account');
  const ok = await send(post('/api/issues/ack', { id: LAG_KEY, reviewed: true }, AS_SAM));
  assert.match(ok.json.acknowledged_issues[LAG_KEY].ackedAt, /^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$/);
  const all = await send(post('/api/issues/acknowledge-all', { ids: ['issue:X'] }, AS_SAM));
  assert.match(all.json.acknowledged_issues['issue:X'].ackedAt, /^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$/);
});

test('acking a ledger row updates its in_queue and status, and un-acking restores it', async () => {
  const send = session();
  const before = (await send(get('/api/ops-cache', AS_SAM))).json;
  const count0 = before.status.open_issue_count;
  const heap0 = before.issues_list.find((r: OpsRow & { status: string }) => r.key === 'issue:MEMORY_HOST_SHARE');
  assert.equal(heap0.in_queue, true);
  assert.equal(heap0.status, 'open');

  await send(post('/api/issues/ack', { id: 'issue:JOIN_PACK_MISMATCH', reviewed: true }, AS_SAM));
  const mid = (await send(get('/api/ops-cache', AS_SAM))).json;
  const joinMid = mid.issues_list.find((r: OpsRow & { status: string }) => r.key === 'issue:JOIN_PACK_MISMATCH');
  assert.equal(joinMid.in_queue, false);
  assert.equal(joinMid.status, 'reviewed');
  assert.equal(mid.status.open_issue_count, count0 - 1);
  assert.equal((await send(get('/api/overview/meta', AS_SAM))).json.status.open_issue_count, count0 - 1);
  assert.equal((await send(get('/api/issues/peek', AS_SAM))).json.status.open_issue_count, count0 - 1);

  await send(post('/api/issues/ack', { id: 'issue:JOIN_PACK_MISMATCH', reviewed: false }, AS_SAM));
  const after = (await send(get('/api/ops-cache', AS_SAM))).json;
  const joinAfter = after.issues_list.find((r: OpsRow & { status: string }) => r.key === 'issue:JOIN_PACK_MISMATCH');
  assert.equal(joinAfter.in_queue, true);
  assert.equal(joinAfter.status, 'open');
  assert.equal(after.status.open_issue_count, count0);

  const dumpOk = await send(get('/api/soft-hang/dump?file=hang-1.txt', AS_SAM));
  assert.equal(dumpOk.status, 200);
  assert.equal(typeof dumpOk.json.content, 'string');
  const dumpBad = await send(get('/api/soft-hang/dump?file=../secret.txt', AS_SAM));
  assert.equal(dumpBad.status, 404);
});

test('?story=calm serves a healthy overview and empty open queue, and ?story=degraded switches back', async () => {
  const send = session();
  const calmRef = 'http://127.0.0.1:5174/?as=sam_ops&story=calm';
  const metaCalm = (await send(get('/api/overview/meta', calmRef))).json;
  const liveCalm = (await send(get('/api/live', calmRef))).json;
  const opsCalm = (await send(get('/api/ops-cache', calmRef))).json;
  const peekCalm = (await send(get('/api/issues/peek', calmRef))).json;

  assert.equal(metaCalm.status.grade, 'healthy');
  assert.equal(metaCalm.status.open_issue_count, 0);
  assert.equal(metaCalm.lag_tldr, undefined);
  assert.equal(liveCalm.latest.tps, 20);
  assert.equal(liveCalm.latest.mspt, 18);
  assert.equal(liveCalm.latest.players_online, 12);
  assert.equal(opsCalm.issues_list.length, 0);
  assert.equal(opsCalm.status.open_issue_count, 0);
  assert.equal(peekCalm.status.open_issue_count, 0);

  const degRef = 'http://127.0.0.1:5174/?as=sam_ops&story=degraded';
  const metaDeg = (await send(get('/api/overview/meta', degRef))).json;
  assert.equal(metaDeg.status.grade, 'degraded');
  assert.ok(metaDeg.status.open_issue_count > 0);
});

test('rulebook limits, logs list/index and logs content enforce roles and slice tail', async () => {
  const out = await session()(get('/api/logs/content?file=latest.log&tail=10'));
  assert.equal(out.status, 401);

  const send = session();
  const limits = await send(get('/api/rulebook/limits', AS_SAM));
  assert.equal(limits.status, 200);
  assert.ok(Array.isArray(limits.json.limits) && limits.json.limits.length >= 6);

  const listA = await send(get('/api/logs/list', AS_SAM));
  const listB = await send(get('/api/logs/index', AS_SAM));
  assert.equal(listA.status, 200);
  assert.deepEqual(listA.json, listB.json);
  assert.ok(listA.json.files.some((f: { name: string }) => f.name === 'latest.log'));

  const viewer = await send(get('/api/logs/content?file=latest.log&tail=10', AS_MARLOWE));
  assert.equal(viewer.status, 403);
  assert.equal(viewer.json.error, 'forbidden');

  const missingParam = await send(get('/api/logs/content', AS_SAM));
  assert.equal(missingParam.status, 400);
  const missingFile = await send(get('/api/logs/content?file=nope.log', AS_SAM));
  assert.equal(missingFile.status, 404);

  const full = await send(get('/api/logs/content?file=latest.log&tail=500', AS_SAM));
  assert.equal(full.status, 200);
  assert.equal(full.json.file, 'latest.log');
  assert.equal(full.json.truncated, false);
  assert.ok(full.json.lines >= 20);

  const sliced = await send(get('/api/logs/content?file=latest.log&tail=5', AS_SAM));
  assert.equal(sliced.status, 200);
  assert.equal(sliced.json.lines, 5);
  assert.equal(sliced.json.truncated, true);
  assert.ok(typeof sliced.json.notice === 'string' && sliced.json.notice.length > 0);
});

test('crashes routes enforce roles, sync unreviewed counts and support scan and find-class', async () => {
  const many = await session()(get('/api/crashes', 'http://127.0.0.1:5174/?as=sam_ops&crashes=many'));
  assert.equal(many.status, 200);
  assert.ok(many.json.unreviewed_groups >= 4);

  const send = session();
  const crashes0 = await send(get('/api/crashes', AS_SAM));
  assert.equal(crashes0.status, 200);
  assert.equal(crashes0.json.unreviewed, 1);
  assert.equal(crashes0.json.unreviewed_groups, 1);

  const crashFile = crashes0.json.groups[0].members[0].file;
  const ctxViewer = await send(get(`/api/crashes/context?file=${encodeURIComponent(crashFile)}`, AS_MARLOWE));
  assert.equal(ctxViewer.status, 403);
  const repViewer = await send(get(`/api/crashes/report?file=${encodeURIComponent(crashFile)}`, AS_MARLOWE));
  assert.equal(repViewer.status, 403);

  const ctxOk = await send(get(`/api/crashes/context?file=${encodeURIComponent(crashFile)}&minutes=15`, AS_SAM));
  assert.equal(ctxOk.status, 200);
  assert.equal(ctxOk.json.minutes, 15);
  const repOk = await send(get(`/api/crashes/report?file=${encodeURIComponent(crashFile)}`, AS_SAM));
  assert.equal(repOk.status, 200);
  assert.equal(repOk.json.file, crashFile);

  const ackMissing = await send(post('/api/crashes/ack', { reviewed: true }, AS_SAM));
  assert.equal(ackMissing.status, 400);
  assert.equal(ackMissing.json.error, 'Missing file');

  const ackViewer = await send(post('/api/crashes/ack', { file: crashFile, reviewed: true }, AS_MARLOWE));
  assert.equal(ackViewer.status, 403);
  assert.equal(ackViewer.json.error, 'read_only_account');

  const ackOk = await send(post('/api/crashes/ack', { file: crashFile, reviewed: true }, AS_SAM));
  assert.equal(ackOk.status, 200);
  assert.equal(ackOk.json.ok, true);
  assert.ok(crashFile in ackOk.json.acknowledged_crashes);
  assert.equal((await send(get('/api/overview/meta', AS_SAM))).json.status.unreviewed_crashes, 0);
  assert.equal((await send(get('/api/ops-cache', AS_SAM))).json.status.unreviewed_crashes, 0);
  assert.equal((await send(get('/api/issues/peek', AS_SAM))).json.status.unreviewed_crashes, 0);

  const unack = await send(post('/api/crashes/ack', { file: crashFile, reviewed: false }, AS_SAM));
  assert.equal(unack.status, 200);
  assert.equal((await send(get('/api/overview/meta', AS_SAM))).json.status.unreviewed_crashes, 1);

  const ackAll = await send(post('/api/crashes/acknowledge-all', { scope: 'unreviewed' }, AS_SAM));
  assert.equal(ackAll.status, 200);
  assert.equal(ackAll.json.ok, true);
  assert.equal(ackAll.json.acknowledged, 1);
  assert.equal(ackAll.json.unreviewed, 0);

  const scan = await send(post('/api/crashes/scan', {}, AS_SAM));
  assert.equal(scan.status, 200);
  assert.equal(scan.json.refreshing, false);
  assert.ok(Array.isArray(scan.json.crashes));

  const findViewer = await send(post('/api/mods/forensics/find-class', { class: 'com.simibubi.create.content.contraptions.ContraptionCollider' }, AS_MARLOWE));
  assert.equal(findViewer.status, 403);
  const findOk = await send(post('/api/mods/forensics/find-class', { class: 'com.simibubi.create.content.contraptions.ContraptionCollider', include_nested: true }, AS_SAM));
  assert.equal(findOk.status, 200);
  assert.equal(findOk.json.refreshing, false);
  assert.ok(findOk.json.matches.length >= 1);
});

test('activity routes filter by hours and gate scan and pin on write access', async () => {
  const send = session();
  const h24 = await send(get('/api/activity?hours=24', AS_SAM));
  const h168 = await send(get('/api/activity?hours=168', AS_SAM));
  const h720 = await send(get('/api/activity?hours=720', AS_SAM));
  assert.equal(h24.status, 200);
  assert.equal(h24.json.hours, 24);
  assert.equal(h168.json.hours, 168);
  assert.equal(h720.json.hours, 720);
  assert.ok(h24.json.events.length < h168.json.events.length);
  assert.ok(h168.json.events.length < h720.json.events.length);

  const scanViewer = await send(post('/api/activity/scan', {}, AS_MARLOWE));
  assert.equal(scanViewer.status, 403);
  const scanOk = await send(post('/api/activity/scan', {}, AS_SAM));
  assert.equal(scanOk.status, 200);
  assert.equal(scanOk.json.refreshing, false);

  const pinViewer = await send(post('/api/incidents/pin', { note: 'Check farm' }, AS_MARLOWE));
  assert.equal(pinViewer.status, 403);
  const pinOk = await send(post('/api/incidents/pin', { note: 'Check farm' }, AS_SAM));
  assert.equal(pinOk.status, 200);
  assert.ok(typeof pinOk.json.id === 'string' && pinOk.json.incident);
});

test('Stage 5 Live, Insights, Config Audit, Digest and Spark handlers enforce roles and support stateful mutations', async () => {
  const send = session();

  const s60 = await send(get('/api/samples?minutes=60&max_points=30', AS_SAM));
  assert.equal(s60.status, 200);
  assert.equal(s60.json.minutes, 60);
  assert.ok(Array.isArray(s60.json.mspt) && s60.json.mspt.length > 0 && s60.json.mspt.length <= 30);

  const d7 = await send(get('/api/performance/dashboard?window=7d', AS_SAM));
  const d30 = await send(get('/api/performance/dashboard?window=30d', AS_SAM));
  assert.equal(d7.status, 200);
  assert.equal(d7.json.window, '7d');
  assert.equal(d30.status, 200);
  assert.equal(d30.json.window, '30d');
  assert.equal(d30.json.hours, 720);

  const rollups = await send(get('/api/performance/rollups?hours=336', AS_SAM));
  assert.equal(rollups.status, 200);
  assert.equal(rollups.json.hours, 336);
  assert.ok(Array.isArray(rollups.json.rows) && rollups.json.rows.length >= 14);

  const baseViewer = await send(post('/api/performance/baseline', { action: 'set_now' }, AS_MARLOWE));
  assert.equal(baseViewer.status, 403);
  assert.equal(baseViewer.json.error, 'read_only_account');

  const baseOk = await send(post('/api/performance/baseline', { action: 'set_now' }, AS_SAM));
  assert.equal(baseOk.status, 200);
  assert.equal(baseOk.json.ok, true);
  assert.equal(baseOk.json.baseline_regression.has_baseline, true);

  const csvBad = await send(get('/api/performance/export?format=json&window=7d', AS_SAM));
  assert.equal(csvBad.status, 400);
  const csvOk = await send(get('/api/performance/export?format=csv&window=7d', AS_SAM));
  assert.equal(csvOk.status, 200);
  assert.match(csvOk.headers['content-type'], /text\/csv/);
  assert.match(csvOk.headers['content-disposition'], /watchtower-performance-7d\.csv/);
  assert.match(csvOk.text, /players_band/);

  const audit = await send(get('/api/config-audit', AS_SAM));
  assert.equal(audit.status, 200);
  assert.ok(Array.isArray(audit.json.properties) && audit.json.properties.length >= 3);

  const digViewer = await send(post('/api/weekly-digest', { action: 'generate_now' }, AS_MARLOWE));
  assert.equal(digViewer.status, 403);
  const digBad = await send(post('/api/weekly-digest', { action: 'nope' }, AS_SAM));
  assert.equal(digBad.status, 400);
  const digBefore = (await send(get('/api/weekly-digest', AS_SAM))).json.history.length;
  const digOk = await send(post('/api/weekly-digest', { action: 'generate_now' }, AS_SAM));
  assert.equal(digOk.status, 200);
  assert.equal(digOk.json.ok, true);
  assert.equal(digOk.json.refreshing, false);
  assert.equal((await send(get('/api/weekly-digest', AS_SAM))).json.history.length, digBefore + 1);

  const spList = await send(get('/api/spark/profiles', AS_SAM));
  assert.equal(spList.status, 200);
  assert.ok(spList.json.profiles.length >= 2);
  const p1 = spList.json.profiles[0].source_path;
  const p2 = spList.json.profiles[1].source_path;

  assert.equal((await send(get('/api/spark/profile', AS_SAM))).status, 400);
  assert.equal((await send(get('/api/spark/profile?path=missing.sparkprofile', AS_SAM))).status, 404);
  const sp1 = await send(get(`/api/spark/profile?path=${encodeURIComponent(p1)}`, AS_SAM));
  const sp2 = await send(get(`/api/spark/profile?path=${encodeURIComponent(p2)}`, AS_SAM));
  assert.equal(sp1.status, 200);
  assert.equal(sp2.status, 200);

  assert.equal((await send(get('/api/spark/tree', AS_SAM))).status, 400);
  const tree = await send(get(`/api/spark/tree?path=${encodeURIComponent(p1)}&max_nodes=250000`, AS_SAM));
  assert.equal(tree.status, 200);
  assert.ok(tree.json.tree && Array.isArray(tree.json.tree.threads));

  assert.equal((await send(get('/api/spark/compare', AS_SAM))).status, 400);
  const cmp = await send(get(`/api/spark/compare?baseline=${encodeURIComponent(p2)}&target=${encodeURIComponent(p1)}`, AS_SAM));
  assert.equal(cmp.status, 200);
  assert.equal(cmp.json.compatible, true);
  assert.ok(cmp.json.deltas && Array.isArray(cmp.json.source_deltas));

  const impViewer = await send(post('/api/spark/import', { url: 'https://spark.lucko.me/abc12345' }, AS_MARLOWE));
  assert.equal(impViewer.status, 403);
  assert.equal(impViewer.json.error, 'read_only_account');

  const impOff = await send(post('/api/spark/import', { url: 'https://spark.lucko.me/refuse' }, AS_SAM));
  assert.equal(impOff.status, 403);
  assert.equal(impOff.json.error, 'turned_off');

  const impOk = await send(post('/api/spark/import', { url: 'https://spark.lucko.me/xyz98765' }, AS_SAM));
  assert.equal(impOk.status, 200);
  assert.equal(impOk.json.ok, true);
  assert.ok(typeof impOk.json.source_path === 'string' && impOk.json.entry);

  const upViewer = await send({ method: 'POST', url: '/api/spark/upload?name=test.sparkprofile', referer: AS_MARLOWE, rawBody: Buffer.from('spark') });
  assert.equal(upViewer.status, 403);
  const upEmpty = await send({ method: 'POST', url: '/api/spark/upload?name=empty.sparkprofile', referer: AS_SAM, rawBody: Buffer.alloc(0) });
  assert.equal(upEmpty.status, 400);
  const upOk = await send({ method: 'POST', url: '/api/spark/upload?name=evening.sparkprofile', referer: AS_SAM, rawBody: Buffer.from('mock-spark-binary') });
  assert.equal(upOk.status, 201);
  assert.equal(upOk.json.ok, true);
  assert.ok(upOk.json.source_path.includes('evening.sparkprofile'));
});

const AS_ELLA = 'http://127.0.0.1:5174/?as=ella';
const put = (url: string, body: unknown, referer?: string): Sent => ({ method: 'PUT', url, body, referer });

test('putJson and getJobJson send PUT JSON and GET encoded job paths', async () => {
  const realFetch = globalThis.fetch;
  const calls: Array<{ url: string; init: RequestInit }> = [];
  globalThis.fetch = (async (url: string, init: RequestInit) => {
    calls.push({ url: String(url), init });
    return new Response(JSON.stringify({ ok: true }), { status: 200, headers: { 'content-type': 'application/json' } });
  }) as typeof fetch;
  try {
    await putJson('/api/mods/configs', { path: 'config/create-common.toml', expected_mtime: 100, content: 'x = 1\n' });
    assert.equal(calls[0].url, '/api/mods/configs');
    assert.equal(calls[0].init.method, 'PUT');
    assert.equal((calls[0].init.headers as Record<string, string>)['Content-Type'], 'application/json');

    await getJobJson('mut/123');
    assert.equal(calls[1].url, '/api/mods/mutate/jobs/mut%2F123');
    assert.equal((calls[1].init.headers as Record<string, string>).Accept, 'application/json');
  } finally {
    globalThis.fetch = realFetch;
  }
});

test('Stage 6 Modrinth, mods scan, disable/enable, tree, icon, and forensics routes enforce roles and state', async () => {
  const send = session();

  const mrStatus = await send(get('/api/modrinth/status', AS_SAM));
  assert.equal(mrStatus.status, 200);
  assert.equal(mrStatus.json.enabled, true);

  assert.equal((await send(post('/api/modrinth/scan', {}, AS_MARLOWE))).status, 403);
  assert.equal((await send(post('/api/modrinth/scan', {}, 'http://127.0.0.1:5174/?as=ella&modrinthOff=1'))).status, 400);
  const mrScan = await send(post('/api/modrinth/scan', {}, AS_SAM));
  assert.equal(mrScan.status, 202);
  assert.equal(mrScan.json.running, true);
  // Advances / finishes cleanly across status polls
  const poll1 = await send(get('/api/modrinth/status', AS_SAM));
  const poll2 = await send(get('/api/modrinth/status', AS_SAM));
  assert.equal(poll1.status, 200);
  assert.equal(poll2.status, 200);
  assert.equal(poll2.json.running, false);
  assert.equal(poll2.json.success, true);

  assert.equal((await send(post('/api/mods/scan', {}, AS_MARLOWE))).status, 403);
  const modsScan = await send(post('/api/mods/scan', {}, AS_SAM));
  assert.equal(modsScan.status, 200);
  assert.ok(Array.isArray(modsScan.json.mod_log_errors));
  assert.ok(Array.isArray(modsScan.json.running_mods));

  assert.equal((await send(post('/api/mods/disable', { jar: 'create-1.21.1-6.0.6.jar' }, AS_SAM))).status, 403);
  assert.equal((await send(post('/api/mods/disable', { jar: 'create-1.21.1-6.0.6.jar' }, AS_SAM))).json.error, 'capability_required');

  const wr = await send(post('/api/mods/disable', { jar: 'create-1.21.1-6.0.6.jar' }, AS_ELLA));
  assert.equal(wr.status, 400);
  assert.equal(wr.json.error, 'world_risk_confirm_required');
  assert.ok(Array.isArray(wr.json.world_risk?.reasons) && wr.json.world_risk.reasons.length > 0);

  const disOk = await send(post('/api/mods/disable', { jar: 'create-1.21.1-6.0.6.jar', confirm_world_risk: true }, AS_ELLA));
  assert.equal(disOk.status, 200);
  assert.equal(disOk.json.ok, true);
  assert.match(disOk.json.jar_after, /\.jar\.disabled$/);
  const mutStatus = await send(get('/api/mods/mutate/status', AS_ELLA));
  assert.equal(mutStatus.json.needs_restart, true);
  assert.ok(mutStatus.json.needs_restart_detail.jars.length >= 1);

  const enOk = await send(post('/api/mods/enable', { jar: disOk.json.jar_after }, AS_ELLA));
  assert.equal(enOk.status, 200);
  assert.equal(enOk.json.ok, true);

  assert.equal((await send(get('/api/mods/tree', AS_SAM))).status, 400);
  assert.equal((await send(get('/api/mods/tree?mod_id=no_such_mod', AS_SAM))).status, 404);
  const tree = await send(get('/api/mods/tree?mod_id=create', AS_SAM));
  assert.equal(tree.status, 200);
  assert.equal(tree.json.mod_id, 'create');
  assert.ok(tree.json.dependents && tree.json.dependencies);

  const icon = await send(get('/api/mods/icon?id=create', AS_SAM));
  assert.equal(icon.status, 200);
  assert.equal((await send(get('/api/mods/icon', AS_SAM))).status, 404);

  const fStatus = await send(get('/api/mods/forensics/status', AS_SAM));
  assert.equal(fStatus.status, 200);
  assert.ok(fStatus.json.index && fStatus.json.config);
  const fHealth = await send(get('/api/mods/forensics/config-health', AS_SAM));
  assert.equal(fHealth.status, 200);
  assert.ok(Array.isArray(fHealth.json.issues));
  const fPkg = await send(post('/api/mods/forensics/find-package', { package: 'com.simibubi.create' }, AS_SAM));
  assert.equal(fPkg.status, 200);
  assert.ok(Array.isArray(fPkg.json.matches) && fPkg.json.matches.length >= 1);
  const fCorrupt = await send(post('/api/mods/forensics/scan-corrupt', {}, AS_SAM));
  assert.equal(fCorrupt.status, 200);
  assert.equal(typeof fCorrupt.json.corrupt_count, 'number');
});

test('Stage 6 configs and mutate jobs/swap/batch/quarantine/undo enforce capabilities and state transitions', async () => {
  const send = session();

  assert.equal((await send(get('/api/mods/configs', AS_SAM))).status, 403);
  assert.equal((await send(get('/api/mods/configs', 'http://127.0.0.1:5174/?as=ella&configsOff=1'))).json.error, 'mod_config_edit_disabled');

  const cfgList = await send(get('/api/mods/configs', AS_ELLA));
  assert.equal(cfgList.status, 200);
  assert.ok(Array.isArray(cfgList.json.files) && cfgList.json.files.length >= 2);
  const formCfg = await send(get('/api/mods/configs?path=config%2Fcreate-common.toml', AS_ELLA));
  assert.equal(formCfg.status, 200);
  assert.equal(formCfg.json.editor, 'form');
  assert.ok(Array.isArray(formCfg.json.fields));

  const conflict = await send(put('/api/mods/configs', { path: 'config/create-common.toml', expected_mtime: 1, content: 'x = 1\n' }, AS_ELLA));
  assert.equal(conflict.status, 409);
  assert.equal(conflict.json.error, 'mtime_conflict');

  const saved = await send(put('/api/mods/configs', { path: 'config/create-common.toml', expected_mtime: formCfg.json.mtime, fields: formCfg.json.fields }, AS_ELLA));
  assert.equal(saved.status, 200);
  assert.ok(saved.json.mtime >= formCfg.json.mtime);

  const undoneCfg = await send(post('/api/mods/configs/undo', { path: 'config/create-common.toml' }, AS_ELLA));
  assert.equal(undoneCfg.status, 200);
  const noBak = await send(post('/api/mods/configs/undo', { path: 'config/create-common.toml' }, AS_ELLA));
  assert.equal(noBak.status, 404);
  assert.equal(noBak.json.error, 'no_backup');

  const versions = await send(get('/api/mods/mutate/versions?mod_id=jei', AS_ELLA));
  assert.equal(versions.status, 200);
  assert.ok(Array.isArray(versions.json.versions) && versions.json.versions.length >= 1);
  const targetVer = versions.json.versions[0];

  assert.equal((await send(post('/api/mods/mutate/swap', { mod_id: 'jei', modrinth_version_id: targetVer.id, impact_fingerprint: targetVer.impact_fingerprint, confirm: true }, AS_SAM))).status, 403);
  assert.equal((await send(post('/api/mods/mutate/swap', { mod_id: 'jei', modrinth_version_id: targetVer.id, impact_fingerprint: targetVer.impact_fingerprint, confirm: true }, 'http://127.0.0.1:5174/?as=ella&mutateOff=1'))).json.error, 'feature_disabled');

  const swapJob = await send(post('/api/mods/mutate/swap', { mod_id: 'jei', modrinth_version_id: targetVer.id, impact_fingerprint: targetVer.impact_fingerprint, confirm: true }, AS_ELLA));
  assert.equal(swapJob.status, 202);
  const jobId = swapJob.json.job_id as string;
  assert.equal((await send(get('/api/mods/mutate/jobs', AS_ELLA))).status, 400);
  assert.equal((await send(get('/api/mods/mutate/jobs/missing', AS_ELLA))).status, 404);
  let jobState = swapJob.json.state as string;
  for (let i = 0; i < 6 && jobState !== 'done'; i++) {
    const j = await send(get(`/api/mods/mutate/jobs/${encodeURIComponent(jobId)}`, AS_ELLA));
    assert.equal(j.status, 200);
    jobState = j.json.state;
  }
  assert.equal(jobState, 'done');

  const batchRefused = await send(post('/api/mods/mutate/batch', {
    confirm: true,
    steps: [{ mod_id: 'create', version_id: 'create-6.0.1' }],
    impact_fingerprints: [{ mod_id: 'create', version_id: 'create-6.0.1', fingerprint: 'ifp_create_6011' }],
  }, AS_ELLA));
  assert.equal(batchRefused.status, 400);
  assert.equal(batchRefused.json.error, 'non_safe_confirm_required');

  const quarRefused = await send(post('/api/mods/mutate/quarantine', { mod_id: 'create', jar: 'create-1.21.1-6.0.6.jar', confirm: true }, AS_ELLA));
  assert.equal(quarRefused.status, 400);
  assert.equal(quarRefused.json.error, 'world_risk_confirm_required');

  const quarOk = await send(post('/api/mods/mutate/quarantine', { mod_id: 'create', jar: 'create-1.21.1-6.0.6.jar', confirm: true, confirm_world_risk: true }, AS_ELLA));
  assert.equal(quarOk.status, 202);
  let qState = quarOk.json.state as string;
  for (let i = 0; i < 6 && qState !== 'done'; i++) {
    qState = (await send(get(`/api/mods/mutate/jobs/${encodeURIComponent(quarOk.json.job_id)}`, AS_ELLA))).json.state;
  }
  assert.equal(qState, 'done');

  // Quarantine undo requires mods.disable even if mods.mutate were checked; sam_ops lacks both
  const backups = await send(get('/api/mods/mutate/backups?mod_id=create', AS_ELLA));
  assert.equal(backups.status, 200);
  const qBackup = backups.json.backups.find((b: { kind: string }) => b.kind === 'quarantine');
  assert.ok(qBackup);
  assert.equal((await send(post('/api/mods/mutate/undo', { backup_id: qBackup.backup_id, confirm: true }, AS_SAM))).status, 403);
  const undoQ = await send(post('/api/mods/mutate/undo', { backup_id: qBackup.backup_id, confirm: true }, AS_ELLA));
  assert.equal(undoQ.status, 202);
  let uState = undoQ.json.state as string;
  for (let i = 0; i < 6 && uState !== 'done'; i++) {
    uState = (await send(get(`/api/mods/mutate/jobs/${encodeURIComponent(undoQ.json.job_id)}`, AS_ELLA))).json.state;
  }
  assert.equal(uState, 'done');

  // Stage 1 preview mock: Supplementaries without Moonlight fails at requirements check, then succeeds when Moonlight is added
  const reqFail = await send(post('/api/mods/mutate/batch', {
    confirm: true,
    steps: [{ mod_id: 'supplementaries', modrinth_version_id: 'supplementaries-3.1.13' }],
    impact_fingerprints: [{ mod_id: 'supplementaries', version_id: 'supplementaries-3.1.13', fingerprint: 'ifp_supplementaries_3113' }],
  }, AS_ELLA));
  assert.equal(reqFail.status, 202);
  let reqJob = reqFail.json.job as { state: string; error_code?: string; requirements_problems?: unknown[]; suggested_additions?: Array<{ mod_id: string; version_id: string; impact_fingerprint: string }> };
  for (let i = 0; i < 6 && !['done', 'failed'].includes(reqJob.state); i++) {
    reqJob = (await send(get(`/api/mods/mutate/jobs/${encodeURIComponent(reqFail.json.job_id)}`, AS_ELLA))).json;
  }
  assert.equal(reqJob.state, 'failed');
  assert.equal(reqJob.error_code, 'requirements_unmet');
  assert.ok((reqJob.requirements_problems?.length ?? 0) >= 1);
  const mlAdd = reqJob.suggested_additions?.find((a) => a.mod_id === 'moonlight');
  assert.ok(mlAdd);

  const reqRetry = await send(post('/api/mods/mutate/batch', {
    confirm: true,
    allow_non_safe: true,
    steps: [
      { mod_id: 'supplementaries', modrinth_version_id: 'supplementaries-3.1.13' },
      { mod_id: 'moonlight', modrinth_version_id: mlAdd.version_id },
    ],
    impact_fingerprints: [
      { mod_id: 'supplementaries', version_id: 'supplementaries-3.1.13', fingerprint: 'ifp_supplementaries_3113' },
      { mod_id: 'moonlight', version_id: mlAdd.version_id, fingerprint: mlAdd.impact_fingerprint },
    ],
  }, AS_ELLA));
  assert.equal(reqRetry.status, 202);
  let retryState = reqRetry.json.state as string;
  for (let i = 0; i < 6 && retryState !== 'done'; i++) {
    retryState = (await send(get(`/api/mods/mutate/jobs/${encodeURIComponent(reqRetry.json.job_id)}`, AS_ELLA))).json.state;
  }
  assert.equal(retryState, 'done');
});

test('mod log lines: admin sees 6, 2,000 of 2,500, or a rotated log; viewer is refused', async () => {
  const send = session();
  const six = await send(get('/api/mods/log-lines?mod=create_things_and_misc', AS_SAM));
  assert.equal(six.status, 200);
  assert.equal(six.json.total, 6);
  assert.equal(six.json.lines.length, 6);
  const big = await send(get('/api/mods/log-lines?mod=railways', AS_SAM));
  assert.equal(big.json.total, 2500);
  assert.equal(big.json.lines.length, 2000);
  assert.equal(big.json.truncated, true);
  const gone = await send(get('/api/mods/log-lines?mod=createcasing', AS_SAM));
  assert.equal(gone.json.log_missing, true);
  const viewer = await send(get('/api/mods/log-lines?mod=railways', AS_MARLOWE));
  assert.equal(viewer.status, 403);
});

test('mod log lines with points_at: echoed, one line per points_at line, each with its file and missing item', async () => {
  const send = session();
  const byg = await send(get('/api/mods/log-lines?mod=railways&points_at=byg', AS_SAM));
  assert.equal(byg.status, 200);
  assert.equal(byg.json.points_at, 'byg');
  assert.equal(byg.json.total, 1008, 'the railways points_at row for byg');
  assert.equal(byg.json.lines.length, 1008);
  assert.equal(byg.json.truncated, false);
  for (const l of byg.json.lines) {
    assert.match(l.file, /^data\/railways\/recipe\/.+\.json$/);
    assert.match(l.missing, /^byg:/);
  }
  const again = await send(get('/api/mods/log-lines?mod=railways&points_at=byg', AS_SAM));
  assert.deepEqual(again.json.lines.slice(0, 5), byg.json.lines.slice(0, 5), 'the same answer every time');
  const self = await send(get('/api/mods/log-lines?mod=railways&points_at=railways', AS_SAM));
  assert.equal(self.json.total, 48);
  assert.ok(self.json.lines.every((l: { missing: string }) => l.missing.startsWith('railways:')));
  const none = await send(get('/api/mods/log-lines?mod=railways&points_at=nobody', AS_SAM));
  assert.equal(none.json.total, 0);
});
