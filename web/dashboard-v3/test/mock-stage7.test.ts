import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { createMockHandler } from '../scripts/mock-api';
import { createStage7State, handleStage7, opsInventoryRows } from '../scripts/mock-stage7';
import { qrSrc } from '../src/pages/settings/accountView';
import { checkAgainstShape } from '../src/api/shape-check';
import { allowCovers, loadAllow } from '../src/api/wire-allow';

const here = path.dirname(fileURLToPath(import.meta.url));
const wireDir = path.join(here, '..', '..', '..', 'contracts', 'wire');
const maps = fs
  .readFileSync(path.join(wireDir, 'maps.txt'), 'utf8')
  .split(/\r?\n/)
  .map((l) => l.trim())
  .filter((l) => l && !l.startsWith('#'));

type Out = { status: number; body: unknown; text: string; headers: Record<string, string> };
type Handler = ReturnType<typeof createMockHandler>;

const seen: string[] = [];

/** One request through the mock; `as` is the page's ?as= switch, sent the way the browser sends it (Referer). */
async function call(h: Handler, method: string, url: string, body?: unknown, as?: string, extra = ''): Promise<Out> {
  const out: Out = { status: 0, body: null, text: '', headers: {} };
  const res = {
    statusCode: 0,
    setHeader(k: string, v: string) {
      out.headers[k.toLowerCase()] = v;
    },
    end(b?: string) {
      out.status = res.statusCode;
      out.text = b ?? '';
    },
  };
  const raw = body === undefined ? [] : [Buffer.from(JSON.stringify(body))];
  const req = {
    method,
    url,
    headers: as ? { referer: `http://127.0.0.1:5174/?as=${as}${extra}` } : {},
    [Symbol.asyncIterator]: async function* () {
      yield* raw;
    },
  };
  await h(req as unknown as IncomingMessage, res as unknown as ServerResponse, () => {});
  seen.push(out.text);
  try {
    out.body = JSON.parse(out.text);
  } catch {
    out.body = null;
  }
  return out;
}

const shapeOf = (name: string) => JSON.parse(fs.readFileSync(path.join(wireDir, `${name}.shape.json`), 'utf8'));
const allow = loadAllow();
/** Shape problems, minus the 'unrecorded' lines preview-allow.json covers for that route (the same rule contract.test.ts uses). */
const matches = (name: string, body: unknown) => {
  const sh = shapeOf(name);
  return checkAgainstShape(body, sh, maps).filter((l) => {
    const m = /^unrecorded: (\S+)/.exec(l);
    return !(m && allow.some((e) => allowCovers(e, sh.route, m[1]!)));
  });
};
const b = (o: Out) => o.body as Record<string, any>;

const ELLA = 'ella';
const SAM = 'sam_ops';
const MARLOWE = 'marlowe';

test('role matrix: owner-only reads', async () => {
  const h = createMockHandler();
  for (const url of ['/api/outbound', '/api/health/jobs', '/api/accounts']) {
    const owner = await call(h, 'GET', url, undefined, ELLA);
    assert.equal(owner.status, 200, url);
    for (const who of [SAM, MARLOWE]) {
      const r = await call(h, 'GET', url, undefined, who);
      assert.equal(r.status, 403, `${url} ${who}`);
      assert.equal(b(r).error, 'owner_required', `${url} ${who}`);
    }
  }
});

test('role matrix: admin-only reads and the audit log', async () => {
  const h = createMockHandler();
  assert.equal((await call(h, 'GET', '/api/fs/roots', undefined, ELLA)).status, 200);
  assert.equal((await call(h, 'GET', '/api/fs/roots', undefined, SAM)).status, 200);
  const v = await call(h, 'GET', '/api/fs/roots', undefined, MARLOWE);
  assert.equal(v.status, 403);
  assert.equal(b(v).error, 'forbidden');
  assert.equal((await call(h, 'GET', '/api/support/bundle', undefined, MARLOWE)).status, 403);
  assert.equal((await call(h, 'GET', '/api/audit-log', undefined, SAM)).status, 200);
});

test('signed out: every stage 7 route answers 401', async () => {
  const h = createMockHandler();
  for (const url of ['/api/settings', '/api/outbound', '/api/accounts', '/api/data-sources', '/api/audit-log', '/api/reports/status']) {
    assert.equal((await call(h, 'GET', url)).status, 401, url);
  }
});

test('a viewer is read only on every write route, an admin is not', async () => {
  const h = createMockHandler();
  for (const [m, url, body] of [
    ['POST', '/api/backups/scan', {}],
    ['POST', '/api/settings', { tpsWarn: 18 }],
    ['POST', '/api/support/compose', {}],
  ] as const) {
    const r = await call(h, m, url, body, MARLOWE);
    assert.equal(r.status, 403, url);
    assert.equal(b(r).error, 'read_only_account', url);
    assert.equal(b(r).message, 'Your account can view WatchTower but not change it.');
  }
  assert.equal((await call(h, 'POST', '/api/backups/scan', {}, SAM)).status, 200);
});

test('a viewer may still manage their own sign-in', async () => {
  const h = createMockHandler();
  // AuthRoutes.java:53-54: the appearance route is not write checked, so a viewer saves their own zone.
  assert.equal((await call(h, 'PUT', '/api/accounts/me/appearance', { timezone: 'Europe/Paris' }, MARLOWE)).status, 200);
  const r = await call(h, 'POST', '/api/accounts/me/minecraft', { uuid: '069a79f4-44e9-4726-a5be-fca90e38aaf5', name: 'Notch' }, MARLOWE);
  assert.equal(r.status, 200);
  assert.equal(b(r).ok, true);
});

test('capability_required: compose needs support.compose', async () => {
  const h = createMockHandler();
  assert.equal((await call(h, 'POST', '/api/support/compose', { preset: 'QUICK' }, SAM)).status, 202);
  await call(h, 'POST', '/api/accounts/update', { id: 'acct_sam_ops', capabilities: ['crashes.review'] }, ELLA);
  const r = await call(h, 'POST', '/api/support/compose', { preset: 'QUICK' }, SAM);
  assert.equal(r.status, 403);
  assert.equal(b(r).error, 'capability_required');
  assert.equal(b(r).capability, 'support.compose');
  assert.equal(b(r).message, 'The owner has not given this account the support.compose right.');
});

test('accounts: create appears in the next list, delete removes it, duplicate is 409', async () => {
  const h = createMockHandler();
  const made = await call(h, 'POST', '/api/accounts', { username: 'bria_dev', role: 'admin' }, ELLA);
  assert.equal(made.status, 200);
  assert.equal(b(made).username, 'bria_dev');
  assert.equal(typeof b(made).temp_password, 'string');
  assert.equal(b(made).temp_password.length, 16);
  const list = await call(h, 'GET', '/api/accounts', undefined, ELLA);
  assert.deepEqual(matches('accounts', list.body), []);
  const row = b(list).accounts.find((a: any) => a.username === 'bria_dev');
  assert.ok(row);
  assert.equal(row.role, 'admin');
  assert.equal(row.is_you, false);
  assert.ok(!list.text.includes(b(made).temp_password), 'the temporary password stays out of later lists');
  const dup = await call(h, 'POST', '/api/accounts', { username: 'BRIA_DEV', role: 'viewer' }, ELLA);
  assert.equal(dup.status, 400);
  assert.equal(b(dup).error, 'invalid_account');
  assert.equal(b(dup).message, 'Username already in use');
  const bad = await call(h, 'POST', '/api/accounts', { username: 'x', role: 'viewer' }, ELLA);
  assert.equal(bad.status, 400);
  assert.equal(b(bad).error, 'invalid_account');
  const gone = await call(h, 'POST', '/api/accounts/delete', { id: row.id }, ELLA);
  assert.equal(gone.status, 200);
  const after = await call(h, 'GET', '/api/accounts', undefined, ELLA);
  assert.ok(!b(after).accounts.some((a: any) => a.username === 'bria_dev'));
});

test('accounts: a created account can sign in with the temporary password', async () => {
  const h = createMockHandler();
  const made = await call(h, 'POST', '/api/accounts', { username: 'bria_dev', role: 'viewer' }, ELLA);
  const login = await call(h, 'POST', '/api/auth/login', { username: 'bria_dev', password: b(made).temp_password });
  assert.equal(login.status, 200);
  assert.equal(b(login).must_change_password, true);
});

test('accounts: owner guards (last owner, self delete, unknown id)', async () => {
  const h = createMockHandler();
  const list = await call(h, 'GET', '/api/accounts', undefined, ELLA);
  const me = b(list).accounts.find((a: any) => a.username === ELLA);
  assert.equal(me.is_you, true);
  const self = await call(h, 'POST', '/api/accounts/delete', { id: me.id }, ELLA);
  assert.equal(self.status, 400);
  assert.equal(b(self).error, 'cannot_delete_self');
  const other = b(list).accounts.find((x: any) => x.username === 'watchtower');
  assert.equal((await call(h, 'POST', '/api/accounts/delete', { id: other.id }, ELLA)).status, 200);
  const demote = await call(h, 'POST', '/api/accounts/update', { id: me.id, role: 'admin' }, ELLA);
  assert.equal(demote.status, 409);
  assert.equal(b(demote).error, 'last_owner');
  const unknown = await call(h, 'POST', '/api/accounts/update', { id: 'acct_nobody', role: 'admin' }, ELLA);
  assert.equal(unknown.status, 400);
  assert.equal(b(unknown).error, 'invalid_account');
});

test('accounts: update changes role and capabilities; reset password returns a one-time secret', async () => {
  const h = createMockHandler();
  const up = await call(h, 'POST', '/api/accounts/update', { id: 'acct_marlowe', role: 'admin', capabilities: ['mods.config'] }, ELLA);
  assert.equal(up.status, 200);
  assert.deepEqual(b(up).capabilities, ['mods.config']);
  const list = await call(h, 'GET', '/api/accounts', undefined, ELLA);
  const row = b(list).accounts.find((a: any) => a.username === 'marlowe');
  assert.equal(row.role, 'admin');
  assert.equal(row.can_edit_configs, true);
  const reset = await call(h, 'POST', '/api/accounts/reset-password', { id: 'acct_marlowe', clear_2fa: true }, ELLA);
  assert.equal(reset.status, 200);
  assert.equal(b(reset).temp_password.length, 16);
  const again = await call(h, 'GET', '/api/accounts', undefined, ELLA);
  assert.ok(!again.text.includes(b(reset).temp_password));
});

test('appearance: a saved zone shows in auth/session, null clears it, empty body is 400', async () => {
  const h = createMockHandler();
  const empty = await call(h, 'PUT', '/api/accounts/me/appearance', {}, ELLA);
  assert.equal(empty.status, 400);
  assert.equal(b(empty).error, 'invalid_appearance');
  assert.match(b(empty).message, /Nothing to save/);
  const bad = await call(h, 'PUT', '/api/accounts/me/appearance', { timezone: 'Mars/Olympus' }, ELLA);
  assert.equal(bad.status, 400);
  const ok = await call(h, 'PUT', '/api/accounts/me/appearance', { timezone: 'Europe/Paris' }, ELLA);
  assert.equal(ok.status, 200);
  assert.equal(b(ok).ui_timezone, 'Europe/Paris');
  const s = await call(h, 'GET', '/api/auth/session', undefined, ELLA);
  assert.equal(b(s).ui_timezone, 'Europe/Paris');
  assert.deepEqual(matches('auth-session', s.body), []);
  const clear = await call(h, 'PUT', '/api/accounts/me/appearance', { timezone: null }, ELLA);
  assert.equal(clear.status, 200);
  const s2 = await call(h, 'GET', '/api/auth/session', undefined, ELLA);
  assert.equal(b(s2).ui_timezone, undefined);
});

test('minecraft link: saved then shown in session and list; clear removes it; bad uuid is 400', async () => {
  const h = createMockHandler();
  const bad = await call(h, 'POST', '/api/accounts/me/minecraft', { uuid: 'nope', name: 'Notch' }, ELLA);
  assert.equal(bad.status, 400);
  assert.equal(b(bad).error, 'invalid_minecraft_link');
  const ok = await call(h, 'POST', '/api/accounts/me/minecraft', { uuid: '069A79F444E94726A5BEFCA90E38AAF5', name: 'Notch' }, ELLA);
  assert.equal(b(ok).minecraft_uuid, '069a79f4-44e9-4726-a5be-fca90e38aaf5');
  const s = await call(h, 'GET', '/api/auth/session', undefined, ELLA);
  assert.equal(b(s).minecraft_name, 'Notch');
  const list = await call(h, 'GET', '/api/accounts', undefined, ELLA);
  assert.equal(b(list).accounts.find((a: any) => a.username === ELLA).minecraft_name, 'Notch');
  const taken = await call(h, 'POST', '/api/accounts/me/minecraft', { uuid: '069a79f4-44e9-4726-a5be-fca90e38aaf5', name: 'Notch' }, SAM);
  assert.equal(taken.status, 400);
  await call(h, 'POST', '/api/accounts/me/minecraft', { clear: true }, ELLA);
  const s2 = await call(h, 'GET', '/api/auth/session', undefined, ELLA);
  assert.equal(b(s2).minecraft_name, undefined);
});

test('settings: GET matches the shape, a save shows in the next GET, owner-only Internet use', async () => {
  const h = createMockHandler();
  const get = await call(h, 'GET', '/api/settings', undefined, SAM);
  assert.equal(get.status, 200);
  assert.deepEqual(matches('settings', get.body), []);
  const save = await call(h, 'POST', '/api/settings', { tpsWarn: 17.5, opsPollSec: 20 }, SAM);
  assert.equal(save.status, 200);
  assert.equal(b(save).ok, true);
  assert.equal(b(save).settings.tps_warn, 17.5);
  const after = await call(h, 'GET', '/api/settings', undefined, SAM);
  assert.equal(b(after).tps_warn, 17.5);
  assert.equal(b(after).ops_poll_sec, 20);
  const denied = await call(h, 'POST', '/api/settings', { internetUse: { MODRINTH_LOOKUP: false } }, SAM);
  assert.equal(denied.status, 403);
  assert.equal(b(denied).error, 'owner_required');
  assert.equal(b(denied).message, 'Only the owner can change Internet use.');
  const same = await call(h, 'POST', '/api/settings', { internetUse: { MODRINTH_LOOKUP: true } }, SAM);
  assert.equal(same.status, 200);
  const owner = await call(h, 'POST', '/api/settings', { internetUse: { MODRINTH_LOOKUP: false } }, ELLA);
  assert.equal(owner.status, 200);
  const out = await call(h, 'GET', '/api/outbound', undefined, ELLA);
  assert.equal(b(out).calls.find((c: any) => c.conf_key === 'MODRINTH_LOOKUP').on, false);
  assert.equal(b(await call(h, 'GET', '/api/settings', undefined, ELLA)).modrinth_lookup, false);
});

test('settings: bad values are 400 with the server wording', async () => {
  const h = createMockHandler();
  const num = await call(h, 'POST', '/api/settings', { tpsWarn: 'fast' }, ELLA);
  assert.equal(num.status, 400);
  assert.equal(b(num).error, 'tpsWarn needs a number.');
  const keep = await call(h, 'POST', '/api/settings', { issueKeepResolvedDays: -1 }, ELLA);
  assert.equal(keep.status, 400);
  assert.equal(b(keep).error, 'Closed issues retention must be between 0 and 3650 days.');
  const keepCustom = await call(h, 'POST', '/api/settings', { issueKeepResolvedDays: 45 }, ELLA);
  assert.equal(keepCustom.status, 200);
  assert.equal(b(keepCustom).settings.issue_keep_resolved_days, 45);
  const unknown = await call(h, 'POST', '/api/settings', { internetUse: { NOT_A_KEY: true } }, ELLA);
  assert.equal(unknown.status, 400);
  assert.equal(b(unknown).error, 'Internet use has no setting called NOT_A_KEY.');
  const clamp = await call(h, 'POST', '/api/settings', { reportRetentionDays: 99999 }, ELLA);
  assert.equal(b(clamp).settings.report_retention_days, 3650);
});

test('backups: scan, verify, test restore job and cleanup', async () => {
  const h = createMockHandler();
  const scan = await call(h, 'POST', '/api/backups/scan', {}, ELLA);
  assert.equal(scan.status, 200);
  // Java sends backup_inventory as a JSON array of collector rows (CraftyCollector.java:653-684), not an object.
  const rows = b(scan).backup_inventory;
  assert.ok(Array.isArray(rows));
  assert.equal(rows.length, 3);
  assert.deepEqual(Object.keys(rows[0]).sort(), ['age_days', 'filename', 'matches_server', 'path', 'size_gb', 'time']);
  assert.equal(rows[0].filename, 'ironvale-2026-10-31_03.00.zip');
  assert.equal(rows[0].verify, undefined);
  assert.equal(b(scan).last_backup.path, 'ironvale-2026-10-31_03.00.zip');
  assert.equal(b(scan).last_backup.size_gb, 9.2);
  assert.equal(b(scan).inventory_summary, undefined);
  assert.equal(b(scan).refreshing, false);
  assert.equal(b(await call(h, 'POST', '/api/backups/verify', {}, ELLA)).error, 'missing_path');
  const outside = await call(h, 'POST', '/api/backups/verify', { path: '/etc/passwd' }, ELLA);
  assert.equal(outside.status, 403);
  assert.equal(b(outside).error, 'path_not_allowed');
  const missing = await call(h, 'POST', '/api/backups/verify', { path: '/srv/backups/nope.zip' }, ELLA);
  assert.equal(missing.status, 404);
  const path1 = '/srv/backups/ironvale-2026-10-31_03.00.zip';
  const ver = await call(h, 'POST', '/api/backups/verify', { path: path1 }, ELLA);
  assert.equal(b(ver).verify.status, 'pending');
  const idle = await call(h, 'GET', '/api/backups/test-restore/status', undefined, ELLA);
  assert.deepEqual(b(idle).job, {});
  const start = await call(h, 'POST', '/api/backups/test-restore', { path: path1 }, ELLA);
  assert.equal(start.status, 200);
  assert.equal(b(start).job.status, 'running');
  assert.equal((await call(h, 'POST', '/api/backups/test-restore', { path: path1 }, ELLA)).status, 409);
  const busy = await call(h, 'POST', '/api/backups/test-restore/cleanup', {}, ELLA);
  assert.equal(busy.status, 409);
  assert.equal(b(busy).error, 'busy');
  let last = await call(h, 'GET', '/api/backups/test-restore/status', undefined, ELLA);
  for (let i = 0; i < 6 && b(last).job.status === 'running'; i++) last = await call(h, 'GET', '/api/backups/test-restore/status', undefined, ELLA);
  assert.equal(b(last).job.status, 'ok');
  assert.equal(b(last).job.progress_pct, 100);
  const id = b(last).job.id;
  assert.equal((await call(h, 'POST', '/api/backups/test-restore/cleanup', { id }, ELLA)).status, 200);
  assert.deepEqual(b(await call(h, 'GET', '/api/backups/test-restore/status', undefined, ELLA)).job, {});
});

test('backups: the damaged copy fails verify with truncated_or_unreadable, and dirs saves a folder', async () => {
  const h = createMockHandler();
  await call(h, 'POST', '/api/backups/verify', { path: '/srv/backups/ironvale-2026-10-29_03.00.zip' }, ELLA);
  // A queued check shows as pending on its row only (BackupPendingOverlay.java:41-54); a finished one is not in the reply.
  const scan = await call(h, 'POST', '/api/backups/scan', {}, ELLA);
  const row = b(scan).backup_inventory.find((e: any) => e.filename === 'ironvale-2026-10-29_03.00.zip');
  assert.deepEqual(row.verify, { status: 'pending', mode: 'light', findings: [] });
  assert.equal(b(scan).backup_inventory.filter((e: any) => e.verify).length, 1);
  let final = row;
  for (let i = 0; i < 4 && final.verify; i++) {
    final = b(await call(h, 'POST', '/api/backups/scan', {}, ELLA)).backup_inventory.find((e: any) => e.filename === row.filename);
  }
  assert.equal(final.verify, undefined);
  // The stored row keeps the finished answer: opsInventoryRows is what GET /api/ops-cache holds.
  const st7 = createStage7State();
  st7.verify.set('/srv/backups/ironvale-2026-10-29_03.00.zip', { polls: 2 });
  const owner = { name: 'ella', role: 'owner' as const, twoStep: true, mustChange: false, capabilities: [], password: 'x' };
  const hs = handleStage7(
    { method: 'POST', pathname: '/api/backups/scan', query: new URLSearchParams(), body: {} },
    { user: owner, fullyAuthed: true, accounts: new Map(), state: st7, load: () => ({}), storageDoc: () => ({}), password: 'x', twoStepCode: 'x' },
  );
  assert.equal(hs?.status, 200);
  const stored = opsInventoryRows(st7).find((e: any) => e.file === 'ironvale-2026-10-29_03.00.zip') as any;
  assert.equal(stored.verify.status, 'broken');
  assert.deepEqual(stored.verify.findings, ['truncated_or_unreadable']);
  const none = await call(h, 'POST', '/api/backups/dirs', {}, ELLA);
  assert.equal(none.status, 400);
  const dirs = await call(h, 'POST', '/api/backups/dirs', { dirs: '/srv/backups;/mnt/offsite/ironvale' }, ELLA);
  assert.equal(dirs.status, 200);
  assert.deepEqual(b(dirs).backup_dirs, ['/srv/backups', '/mnt/offsite/ironvale']);
  const st = await call(h, 'GET', '/api/settings', undefined, ELLA);
  assert.deepEqual(b(st).backup_dirs_list, ['/srv/backups', '/mnt/offsite/ironvale']);
});

test('folder browser: roots match the shape, list walks, escapes are refused', async () => {
  const h = createMockHandler();
  const roots = await call(h, 'GET', '/api/fs/roots', undefined, SAM);
  assert.deepEqual(matches('fs-roots', roots.body), []);
  const list = await call(h, 'GET', '/api/fs/list?path=%2Fsrv%2Fbackups', undefined, SAM);
  assert.equal(list.status, 200);
  assert.equal(b(list).path, '/srv/backups');
  assert.ok(b(list).entries.some((e: any) => e.kind === 'file' && e.archive === true));
  assert.equal((await call(h, 'GET', '/api/fs/list', undefined, SAM)).status, 400);
  const out = await call(h, 'GET', '/api/fs/list?path=%2Fetc', undefined, SAM);
  assert.equal(out.status, 400);
  assert.equal(b(out).error, 'Path outside allowed browse roots');
});

test('read-only data routes match their shapes', async () => {
  const h = createMockHandler();
  for (const [url, shape] of [
    ['/api/data-sources', 'data-sources'],
    ['/api/health/jobs', 'health-jobs'],
    ['/api/audit-log', 'audit-log'],
    ['/api/reports/status', 'reports-status'],
    ['/api/support/catalog', 'support-catalog'],
    ['/api/rulebook', 'rulebook'],
    ['/api/rulebook/rules', 'rulebook-rules'],
    ['/api/outbound', 'outbound'],
    ['/api/config', 'config'],
  ] as const) {
    const r = await call(h, 'GET', url, undefined, ELLA);
    assert.equal(r.status, 200, url);
    const problems = matches(shape, r.body).filter((l) => !/^(unknown|type): (update\.|rules\[\]\.replaced_by)/.test(l));
    assert.deepEqual(problems, [], url);
  }
});

test('audit log records a change the user just made', async () => {
  const h = createMockHandler();
  const before = b(await call(h, 'GET', '/api/audit-log', undefined, ELLA)).entries.length;
  await call(h, 'POST', '/api/accounts', { username: 'bria_dev', role: 'viewer' }, ELLA);
  const log = b(await call(h, 'GET', '/api/audit-log', undefined, ELLA));
  assert.equal(log.entries.length, before + 1);
  assert.equal(log.entries[0].event, 'account_created');
  assert.equal(log.entries[0].actor, ELLA);
  assert.equal(log.entries[0].target, 'bria_dev');
});

test('support: gate, compose, status advances to zip_ready, bundle downloads', async () => {
  const h = createMockHandler();
  const gate = await call(h, 'POST', '/api/support/quality-gate', { preset: 'SERVER_TRIAGE' }, SAM);
  assert.equal(gate.status, 200);
  assert.equal(b(gate).ok, true);
  assert.ok(b(gate).checks.some((c: any) => c.id === 'secrets_redacted'));
  const nb = await call(h, 'GET', '/api/support/bundle', undefined, SAM);
  assert.equal(nb.status, 404);
  assert.equal(b(nb).error, 'not_ready');
  const c = await call(h, 'POST', '/api/support/compose', { preset: 'QUICK' }, SAM);
  assert.equal(c.status, 202);
  assert.equal(b(c).status, 'started');
  assert.equal((await call(h, 'POST', '/api/support/compose', { preset: 'QUICK' }, SAM)).status, 409);
  const running = await call(h, 'GET', '/api/support/bundle', undefined, SAM);
  assert.equal(b(running).error, 'compose_running');
  let st = await call(h, 'GET', '/api/reports/status', undefined, SAM);
  assert.equal(b(st).running, true);
  for (let i = 0; i < 8 && !b(st).zip_ready; i++) st = await call(h, 'GET', '/api/reports/status', undefined, SAM);
  assert.equal(b(st).zip_ready, true);
  assert.equal(b(st).running, false);
  const dl = await call(h, 'GET', '/api/support/bundle', undefined, SAM);
  assert.equal(dl.status, 200);
  assert.equal(dl.headers['content-type'], 'application/zip');
  assert.match(dl.headers['content-disposition'] ?? '', /watchtower-support-.*\.zip/);
});

test('two-step: setup, confirm and disable, with the secrets in the reply only', async () => {
  const h = createMockHandler();
  const noPw = await call(h, 'POST', '/api/auth/totp/setup', {}, MARLOWE);
  assert.equal(noPw.status, 403);
  assert.equal(b(noPw).error, 'password_required');
  const wrongPw = await call(h, 'POST', '/api/auth/totp/setup', { current_password: 'nope' }, MARLOWE);
  assert.equal(b(wrongPw).error, 'password_required');
  const setup = await call(h, 'POST', '/api/auth/totp/setup', { current_password: 'lantern-2026' }, MARLOWE);
  assert.equal(setup.status, 200);
  assert.match(b(setup).secret, /^[A-Z2-7]{32}$/);
  assert.match(b(setup).otpauth_uri, /^otpauth:\/\/totp\/WatchTower:marlowe\?secret=/);
  assert.equal(b(setup).otpauth_url, undefined);
  assert.match(b(setup).qr_data_url, /^data:image\/png;base64,/);
  assert.equal(qrSrc(b(setup).qr_data_url), b(setup).qr_data_url, 'the Account panel will draw the mock QR');
  const wrong = await call(h, 'POST', '/api/auth/totp/confirm', { code: '000000' }, MARLOWE);
  assert.equal(wrong.status, 400);
  assert.equal(b(wrong).error, 'invalid_code');
  const done = await call(h, 'POST', '/api/auth/totp/confirm', { code: '246810' }, MARLOWE);
  assert.equal(done.status, 200);
  assert.equal(b(done).recovery_codes.length, 8);
  assert.match(b(done).recovery_codes[0], /^[A-HJ-NP-Z2-9]{5}-[A-HJ-NP-Z2-9]{5}$/);
  const s = await call(h, 'GET', '/api/auth/session', undefined, MARLOWE);
  assert.equal(b(s).totp_enabled, true);
  assert.ok(!s.text.includes(b(setup).secret));
  assert.ok(!(await call(h, 'GET', '/api/accounts', undefined, ELLA)).text.includes(b(done).recovery_codes[0]));
  const again = await call(h, 'POST', '/api/auth/totp/setup', { current_password: 'lantern-2026' }, MARLOWE);
  assert.equal(b(again).error, 'code_required');
  const regen = await call(h, 'POST', '/api/auth/recovery/regenerate', {}, MARLOWE);
  assert.equal(b(regen).recovery_codes.length, 8);
  assert.notDeepEqual(b(regen).recovery_codes, b(done).recovery_codes);
  const badOff = await call(h, 'POST', '/api/auth/totp/disable', { password: 'lantern-2026', code: '111111' }, MARLOWE);
  assert.equal(b(badOff).error, 'disable_failed');
  const off = await call(h, 'POST', '/api/auth/totp/disable', { password: 'lantern-2026', code: '246810' }, MARLOWE);
  assert.equal(b(off).ok, true);
  assert.equal(b(await call(h, 'GET', '/api/auth/session', undefined, MARLOWE)).totp_enabled, false);
  assert.equal(b(await call(h, 'POST', '/api/auth/recovery/regenerate', {}, MARLOWE)).error, 'regenerate_failed');
});

test('change username: valid, invalid and taken', async () => {
  const h = createMockHandler();
  assert.equal(b(await call(h, 'POST', '/api/auth/change-username', { username: 'x' }, MARLOWE)).error, 'invalid_username');
  assert.equal(b(await call(h, 'POST', '/api/auth/change-username', { username: 'sam_ops' }, MARLOWE)).error, 'invalid_username');
  const ok = await call(h, 'POST', '/api/auth/change-username', { username: 'marlowe_k' }, MARLOWE);
  assert.equal(b(ok).username, 'marlowe_k');
});

test('rulebook: rules list, switch off and on, orphan clear, needs-newer, update actions', async () => {
  const h = createMockHandler();
  const rules = b(await call(h, 'GET', '/api/rulebook/rules', undefined, SAM)).rules as any[];
  assert.ok(rules.length >= 5);
  const rule = rules.find((r) => r.on && !r.needs_newer);
  const off = await call(h, 'POST', '/api/rulebook/rules/switch', { id: rule.id, on: false }, SAM);
  assert.equal(off.status, 200);
  assert.equal(b(off).on, false);
  const after = b(await call(h, 'GET', '/api/rulebook/rules', undefined, SAM)).rules.find((r: any) => r.id === rule.id);
  assert.equal(after.on, false);
  assert.equal(b(await call(h, 'GET', '/api/rulebook', undefined, SAM)).switched_off, 1);
  assert.equal((await call(h, 'POST', '/api/rulebook/rules/switch', { id: 'no-such', on: true }, SAM)).status, 404);
  const newer = rules.find((r) => r.needs_newer);
  assert.equal((await call(h, 'POST', '/api/rulebook/rules/switch', { id: newer.id, on: true }, SAM)).status, 409);
  assert.equal((await call(h, 'POST', '/api/rulebook/rules/switch', { on: true }, SAM)).status, 400);
  const viewer = await call(h, 'POST', '/api/rulebook/rules/switch', { id: rule.id, on: true }, MARLOWE);
  assert.equal(b(viewer).error, 'read_only_account');
  // Rulebook updates start on (12 Dec); switched off, a check is refused.
  await call(h, 'POST', '/api/settings', { internetUse: { RULEBOOK_UPDATES: false } }, ELLA);
  const off409 = await call(h, 'POST', '/api/rulebook/update', { action: 'check' }, SAM);
  assert.equal(off409.status, 200);
  assert.equal(b(off409).result, 'skipped');
  assert.equal(b(off409).last_reason, 'Rulebook updates are off.');
  await call(h, 'POST', '/api/settings', { internetUse: { RULEBOOK_UPDATES: true } }, ELLA);
  const check = await call(h, 'POST', '/api/rulebook/update', { action: 'check' }, SAM);
  assert.equal(check.status, 200);
  const pin = await call(h, 'POST', '/api/rulebook/update', { action: 'pin', version: 'bad version!' }, SAM);
  assert.equal(pin.status, 400);
  assert.equal(b(pin).error, 'A pinned version can only use letters, numbers, dots, dashes, plus signs and underscores.');
  assert.equal((await call(h, 'POST', '/api/rulebook/update', { action: 'rollback' }, SAM)).status, 200);
});

test('storage: engine switch goes pending, cancel clears it, full detail needs the database', async () => {
  const h = createMockHandler();
  assert.equal(b(await call(h, 'POST', '/api/storage/engine', { engine: 'sqlite' }, ELLA)).error, 'This server already keeps its records in the database.');
  assert.equal(b(await call(h, 'POST', '/api/storage/engine', { engine: 'banana' }, ELLA)).error, 'WatchTower could not read that request.');
  const sw = await call(h, 'POST', '/api/storage/engine', { engine: 'json' }, ELLA);
  assert.equal(sw.status, 200);
  assert.equal(b(sw).pending, 'export');
  assert.equal((await call(h, 'GET', '/api/storage', undefined, ELLA)).status, 200);
  assert.equal(b(await call(h, "POST", "/api/storage/engine", { engine: "json" }, ELLA)).error, "A switch is already waiting for the next restart. Cancel it first.");
  const cancel = await call(h, 'POST', '/api/storage/cancel', {}, ELLA);
  assert.equal(cancel.status, 200);
  assert.equal(b(cancel).pending, null);
  assert.equal(b(await call(h, 'POST', '/api/storage/cancel', {}, ELLA)).error, 'There is no switch waiting to cancel.');
  const bad = await call(h, 'POST', '/api/storage/full-detail', { hours: 5 }, ELLA);
  assert.equal(b(bad).error, 'Pick 1, 3 or 7 days.');
  const ok = await call(h, 'POST', '/api/storage/full-detail', { hours: 72 }, ELLA);
  assert.equal(ok.status, 200);
  assert.equal(b(ok).fullDetailPendingHours, 72);
  const notOwner = await call(h, 'POST', '/api/storage/full-detail', { hours: 72 }, SAM);
  assert.equal(notOwner.status, 403);
});

test('no stage 7 payload carries an em or en dash', async () => {
  const h = createMockHandler();
  const get = ['/api/settings', '/api/outbound', '/api/health/jobs', '/api/data-sources', '/api/audit-log', '/api/accounts', '/api/support/catalog', '/api/rulebook', '/api/rulebook/rules', '/api/reports/status', '/api/fs/roots', '/api/backups/test-restore/status'];
  for (const u of get) await call(h, 'GET', u, undefined, ELLA);
  await call(h, 'POST', '/api/backups/test-restore', { path: '/srv/backups/ironvale-2026-10-31_03.00.zip' }, ELLA);
  await call(h, 'POST', '/api/backups/test-restore/cleanup', {}, ELLA);
  await call(h, 'POST', '/api/accounts/update', { id: 'acct_ella', role: 'admin' }, ELLA);
  await call(h, 'POST', '/api/accounts/delete', { id: 'acct_ella' }, ELLA);
  await call(h, 'POST', '/api/support/compose', {}, ELLA);
  await call(h, 'GET', '/api/support/bundle', undefined, ELLA);
  await call(h, 'POST', '/api/support/compose', {}, ELLA);
  await call(h, 'GET', '/api/support/bundle', undefined, ELLA);
  await call(h, 'POST', '/api/backups/dirs', {}, ELLA);
  await call(h, 'POST', '/api/storage/cancel', {}, ELLA);
  assert.ok(seen.length > 20);
  for (const t of seen) assert.ok(!new RegExp(String.fromCharCode(91, 0x2013, 0x2014, 93)).test(t), t.slice(0, 120));
});

test('board data 9a: the cloud backup source is owner only, never returns a key, and its check lands in the history', async () => {
  const h = createMockHandler();
  for (const who of [SAM, MARLOWE]) {
    const r = await call(h, 'GET', '/api/backups/sources', undefined, who);
    assert.equal(r.status, 403, who);
    assert.equal(b(r).error, 'owner_required', who);
  }
  const first = await call(h, 'GET', '/api/backups/sources', undefined, ELLA);
  assert.equal(first.status, 200);
  assert.deepEqual(matches('backups-sources', first.body), []);
  const s = b(first).sources[0];
  assert.equal(s.has_secret, true);
  assert.equal(s.last.state, 'ok');
  assert.ok(!('access_key' in s) && !('secret_key' in s));

  const refused = await call(h, 'PUT', '/api/backups/sources', { endpoint: 'https://s3.example.com' }, ELLA);
  assert.equal(refused.status, 400);
  assert.equal(b(refused).error, 'bad_endpoint');

  const put = await call(h, 'PUT', '/api/backups/sources', { bucket: 'ironvale-other', secret_key: 'abc' }, ELLA);
  assert.equal(put.status, 200);
  assert.equal(b(put).sources[0].bucket, 'ironvale-other');
  assert.ok(!JSON.stringify(put.body).includes('abc'));

  const before = b(await call(h, 'GET', '/api/backups/sources', undefined, ELLA)).sources[0].history.length;
  const run = await call(h, 'POST', '/api/backups/sources/check', undefined, ELLA);
  assert.equal(run.status, 200);
  assert.equal(b(run).ran, true);
  const after = b(await call(h, 'GET', '/api/backups/sources', undefined, ELLA)).sources[0];
  assert.equal(after.history.length, before + 1);
  assert.equal(after.last.checked_at, after.history[0].checked_at);

  const gone = await call(h, 'DELETE', '/api/backups/sources/s3', undefined, ELLA);
  assert.equal(gone.status, 200);
  const empty = b(gone).sources[0];
  assert.equal(empty.enabled, false);
  assert.equal(empty.has_secret, false);
  assert.ok(!('last' in empty));
  assert.equal(b(await call(h, 'POST', '/api/backups/sources/check', undefined, ELLA)).ran, false);
});

test('cloud block: each ?cloud= scenario answers the state it is named for, and only the owner can read it', async () => {
  const want: Record<string, { gate: boolean; enabled: boolean; state?: string }> = {
    off: { gate: true, enabled: false },
    'gate-off': { gate: false, enabled: true, state: 'ok' },
    unchecked: { gate: true, enabled: true },
    stale: { gate: true, enabled: true, state: 'stale' },
    empty: { gate: true, enabled: true, state: 'empty' },
    error: { gate: true, enabled: true, state: 'error' },
    truncated: { gate: true, enabled: true, state: 'ok' },
  };
  for (const [name, w] of Object.entries(want)) {
    const h = createMockHandler();
    const r = await call(h, 'GET', '/api/backups/sources', undefined, ELLA, `&cloud=${name}`);
    assert.equal(r.status, 200, name);
    assert.deepEqual(matches('backups-sources', r.body), [], name);
    const doc = b(r);
    assert.equal(doc.check_enabled, w.gate, name);
    const s = doc.sources[0];
    assert.equal(s.enabled, w.enabled, name);
    assert.equal(s.last?.state, w.state, name);
    assert.ok(!/access_key|secret_key/.test(JSON.stringify(doc)), name);
    const denied = await call(h, 'GET', '/api/backups/sources', undefined, SAM, `&cloud=${name}`);
    assert.equal(denied.status, 403, name);
  }
  const h = createMockHandler();
  const t = b(await call(h, 'GET', '/api/backups/sources', undefined, ELLA, '&cloud=truncated')).sources[0].last;
  assert.equal(t.truncated, true);
  assert.equal(t.count, 2500);
  const e = b(await call(h, 'GET', '/api/backups/sources', undefined, ELLA, '&cloud=error')).sources[0].last;
  assert.ok(e.error.length > 10 && !/[\u2013\u2014]/.test(e.error));
  const st = b(await call(createMockHandler(), 'GET', '/api/backups/sources', undefined, ELLA, '&cloud=stale')).sources[0].last;
  assert.ok(Date.parse('2026-10-31T21:46:00Z') - Date.parse(st.newest_at) > 30 * 3600 * 1000, 'stale means older than the 30 hour window');
});

test('cloud block: set up from nothing, keep the saved secret on a blank save, check once the gate is on, then remove', async () => {
  const h = createMockHandler();
  const get = async () => b(await call(h, 'GET', '/api/backups/sources', undefined, ELLA, '&cloud=off')).sources[0];
  assert.equal((await get()).has_secret, false);
  const put = await call(h, 'PUT', '/api/backups/sources', { enabled: true, endpoint: 's3.example.com', region: 'eu', bucket: 'my-bucket', prefix: 'mc', access_key: 'AK', secret_key: 'SK' }, ELLA);
  assert.equal(put.status, 200);
  assert.equal(b(put).sources[0].has_secret, true);
  const again = await call(h, 'PUT', '/api/backups/sources', { enabled: true, endpoint: 's3.example.com', region: 'eu', bucket: 'my-bucket-2', prefix: 'mc' }, ELLA);
  assert.equal(b(again).sources[0].has_secret, true, 'a blank key and secret keep the saved pair');
  assert.equal(b(again).sources[0].bucket, 'my-bucket-2');
  assert.ok(!JSON.stringify(again.body).includes('SK'));
  // The Settings section never turns the gate on itself, so with it off the check does not run.
  await call(h, 'POST', '/api/settings', { internetUse: { BACKUP_CLOUD_CHECK_ENABLED: false } }, ELLA);
  const off = b(await call(h, 'POST', '/api/backups/sources/check', undefined, ELLA));
  assert.equal(off.ran, false);
  assert.equal(b(await call(h, 'GET', '/api/backups/sources', undefined, ELLA)).check_enabled, false);
  await call(h, 'POST', '/api/settings', { internetUse: { BACKUP_CLOUD_CHECK_ENABLED: true } }, ELLA);
  const on = b(await call(h, 'POST', '/api/backups/sources/check', undefined, ELLA));
  assert.equal(on.ran, true);
  assert.equal(on.results[0].state, 'ok');
  const gone = await call(h, 'DELETE', '/api/backups/sources/s3', undefined, ELLA);
  assert.equal(b(gone).sources[0].has_secret, false);
  assert.equal(b(gone).sources[0].bucket, '');
});

test('cloud block: the mock refuses the addresses the server refuses, and strips :443', async () => {
  const h = createMockHandler();
  for (const bad of ['localhost', 'minio.localhost', '127.0.0.1', '127.1.2.3', '0.0.0.0', '169.254.169.254', '10.1.2', '300.1.1.1', 's3.example.com:0', 's3.example.com:70000', 'https://s3.example.com']) {
    const r = await call(h, 'PUT', '/api/backups/sources', { endpoint: bad }, ELLA);
    assert.equal(r.status, 400, bad);
    assert.equal(b(r).error, 'bad_endpoint', bad);
  }
  for (const good of ['s3.example.com', '192.168.1.20', '10.0.0.5:9000']) {
    assert.equal((await call(h, 'PUT', '/api/backups/sources', { endpoint: good }, ELLA)).status, 200, good);
  }
  const r = await call(h, 'PUT', '/api/backups/sources', { endpoint: 's3.example.com:443' }, ELLA);
  assert.equal(b(r).sources[0].endpoint, 's3.example.com');
});
