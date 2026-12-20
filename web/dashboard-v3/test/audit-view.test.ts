import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  AUDIT_FOOT,
  BANDS,
  NO_MATCH,
  VIEWER_STATE,
  auditCsv,
  auditGate,
  auditWhen,
  bandCounts,
  bandOf,
  csvCell,
  csvFileName,
  describeAuditEvent,
  exportToast,
  filterAudit,
  isBlocked,
  parseAuditRows,
  retentionLine,
  type AuditRow,
} from '../src/pages/settings/auditView';

const NOW = new Date('2026-10-31T21:46:00Z');
const entry = (at: string, event: string, actor: string, extra: Record<string, unknown> = {}) => ({ at, event, actor, ip: '10.0.0.1', result: 'ok', ...extra });
const doc = {
  entries: [
    entry('2026-10-31T21:02:00Z', 'login_ok', 'ella', { role: 'owner' }),
    entry('2026-10-31T20:41:00Z', 'login_failed', 'admin', { ip: '203.0.113.7', detail: 'password, count=5', result: 'failed' }),
    entry('2026-10-31T08:12:00Z', 'backup_verified', 'ella', { target: 'ironvale-2026-10-31_0300.tar.gz', detail: 'verified' }),
    entry('2026-10-29T14:31:00Z', 'settings_changed', 'sam_ops', { detail: 'ops_poll_sec, ops_log_scan_sec' }),
    entry('2026-10-27T19:40:00Z', 'write_denied', 'marlowe', { target: 'POST /api/mods/disable', result: 'denied', role: 'viewer' }),
    entry('2026-10-24T11:48:00Z', 'account_capabilities_changed', 'ella', { target: 'sam_ops' }),
    entry('2026-10-20T16:30:00Z', 'account_created', 'ella', { target: 'marlowe', detail: 'role=viewer' }),
  ],
  truncated: false,
  retention_days: 90,
  max_entries: 2000,
};
const parsed = parseAuditRows(doc);
const rows = parsed.rows;

test('parseAuditRows reads the Java entries and the three limits', () => {
  assert.equal(rows.length, 7);
  assert.equal(parsed.retentionDays, 90);
  assert.equal(parsed.maxEntries, 2000);
  assert.equal(parsed.truncated, false);
  assert.equal(rows[0].role, 'owner');
  assert.equal(rows[0].detail, '');
  assert.equal(parseAuditRows({ entries: [{ at: '', event: 'x' }, { at: 'a', event: '' }, 5, null, { at: 't', event: 'logout' }] }).rows.length, 1);
  assert.equal(parseAuditRows({ entries: [{ at: 't', event: 'logout' }] }).rows[0].actor, 'unknown');
  assert.equal(parseAuditRows({ entries: [{ at: 't', event: 'logout' }] }).rows[0].result, 'ok');
  assert.deepEqual(parseAuditRows(undefined).rows, []);
  assert.equal(parseAuditRows({ entries: [], truncated: true }).truncated, true);
});

test('events read as plain sentences without the actor', () => {
  const text = (event: string) => describeAuditEvent(rows.find((r) => r.event === event)!);
  assert.equal(text('login_ok'), 'Signed in');
  assert.equal(text('login_failed'), 'Sign-in as admin failed 5 times from 203.0.113.7');
  assert.equal(text('backup_verified'), 'Checked backup ironvale-2026-10-31_0300.tar.gz: verified');
  assert.equal(text('settings_changed'), 'Changed settings: ops_poll_sec, ops_log_scan_sec');
  assert.equal(text('write_denied'), 'Was blocked from POST /api/mods/disable');
  assert.equal(text('account_capabilities_changed'), 'Changed the extras for sam_ops');
  assert.equal(text('account_created'), 'Added the account marlowe (viewer)');
});

test('failed sign-in details and unknown events never break the list', () => {
  const r = (event: string, detail = ''): AuditRow => ({ id: 'x', at: 't', event, actor: 'ella', role: '', target: '', detail, ip: '', result: 'failed' });
  assert.equal(describeAuditEvent(r('login_failed', '2fa_code')), 'Entered a wrong two-step code');
  assert.equal(describeAuditEvent(r('login_failed', '2fa_locked')), 'Locked out after too many wrong two-step codes');
  assert.equal(describeAuditEvent(r('login_failed', 'password, count=1')), 'Sign-in as ella failed 1 time');
  assert.equal(describeAuditEvent(r('login_failed')), 'Sign-in failed');
  assert.equal(describeAuditEvent(r('some_new_event')), 'Some new event');
  assert.equal(describeAuditEvent(r('')), 'Something happened');
  assert.equal(describeAuditEvent(r('storage_switch', 'Asked to switch storage to the database at the next restart.')), 'Asked to switch storage to the database at the next restart.');
});

test('the Blocked tag comes from result: denied or failed', () => {
  assert.deepEqual(rows.map(isBlocked), [false, true, false, false, true, false, false]);
  assert.equal(isBlocked({ ...rows[0], result: 'failed' }), true);
  assert.equal(isBlocked({ ...rows[0], result: 'weird' }), false);
});

test('bands do not overlap, and Blocked cuts across them', () => {
  assert.deepEqual(rows.map(bandOf), ['signins', 'signins', 'changes', 'changes', 'changes', 'accounts', 'accounts']);
  for (const e of ['logout', 'totp_enabled', 'password_changed', 'recovery_codes_regenerated']) assert.equal(bandOf({ ...rows[0], event: e }), 'signins');
  assert.equal(bandOf({ ...rows[0], event: 'account_minecraft_link' }), 'accounts');
});

test('chip counts ignore the search and match the filter', () => {
  assert.deepEqual(bandCounts(rows), { all: 7, changes: 3, accounts: 2, signins: 2, blocked: 2 });
  assert.deepEqual(BANDS.map((b) => b.label), ['All', 'Changes', 'Accounts', 'Sign-ins', 'Blocked']);
  for (const b of BANDS) assert.equal(filterAudit(rows, b.id, '').length, bandCounts(rows)[b.id]);
});

test('search looks at who, event, what happened, target and detail', () => {
  assert.equal(filterAudit(rows, 'all', 'sam_ops').length, 2);
  assert.equal(filterAudit(rows, 'all', '  MARLOWE ').length, 2);
  assert.equal(filterAudit(rows, 'all', 'login_failed').length, 1);
  assert.equal(filterAudit(rows, 'all', 'signed in').length, 1);
  assert.equal(filterAudit(rows, 'all', 'tar.gz').length, 1);
  assert.equal(filterAudit(rows, 'all', 'ops_poll_sec').length, 1);
  assert.equal(filterAudit(rows, 'signins', 'ella').length, 1);
  assert.equal(filterAudit(rows, 'blocked', 'marlowe').length, 1);
  assert.equal(filterAudit(rows, 'all', 'zzzz').length, 0);
  assert.equal(NO_MATCH, 'No entries match that.');
});

test('time column: Today, then weekday and day', () => {
  assert.equal(auditWhen(rows[0], NOW, 'UTC'), 'Today 21:02');
  assert.equal(auditWhen(rows[3], NOW, 'UTC'), 'Thu 29 14:31');
  assert.equal(auditWhen({ ...rows[0], at: 'garbage' }, NOW, 'UTC'), 'Unknown time');
});

test('csvCell quotes commas, quotes and line breaks, and defuses spreadsheet formulas', () => {
  assert.equal(csvCell('plain'), 'plain');
  assert.equal(csvCell('a,b'), '"a,b"');
  assert.equal(csvCell('say "hi"'), '"say ""hi"""');
  assert.equal(csvCell('line1\nline2'), '"line1\nline2"');
  assert.equal(csvCell('line1\r\nline2'), '"line1\r\nline2"');
  assert.equal(csvCell('=SUM(A1)'), "'=SUM(A1)");
  assert.equal(csvCell('@cmd'), "'@cmd");
  assert.equal(csvCell('+1'), "'+1");
  assert.equal(csvCell('-2+3'), "'-2+3");
  assert.equal(csvCell('\tcmd'), "'\tcmd");
  assert.equal(csvCell('\rcmd'), '"\'\rcmd"', 'a leading CR is guarded, then quoted for the line break');
  assert.equal(csvCell('a-b=c'), 'a-b=c', 'only the first character counts');
  assert.equal(csvCell(''), '');
  assert.equal(csvCell('2026-10-31T21:02:00Z'), '2026-10-31T21:02:00Z');
});

test('auditCsv has a header, one line per entry, and keeps awkward text in one cell', () => {
  const tricky: AuditRow = { id: 'q', at: '2026-10-31T21:02:00Z', event: 'settings_changed', actor: 'ella', role: 'owner', target: '', detail: 'a,b "c"\nd', ip: '', result: 'ok' };
  const csv = auditCsv([rows[0], tricky]);
  const lines = csv.split('\r\n');
  assert.equal(lines[0], 'Time,Who,Role,Event,What happened,Target,Detail,Result');
  assert.equal(lines[1], '2026-10-31T21:02:00Z,ella,owner,login_ok,Signed in,,,ok');
  assert.ok(csv.includes('"a,b ""c""\nd"'));
  assert.ok(csv.endsWith('\r\n'));
  assert.equal(auditCsv([]), 'Time,Who,Role,Event,What happened,Target,Detail,Result\r\n');
});

test('export file name and toast follow the board', () => {
  assert.equal(csvFileName('2026-10-31'), 'watchtower-audit-2026-10-31.csv');
  assert.equal(exportToast(15, 'watchtower-audit-2026-10-31.csv'), 'Exported 15 entries as watchtower-audit-2026-10-31.csv.');
  assert.equal(exportToast(1, 'f.csv'), 'Exported 1 entry as f.csv.');
});

test('truncated note appears only when the server cut the list', () => {
  assert.equal(retentionLine(2000, 90, false), '');
  assert.equal(retentionLine(2000, 90, true), 'Showing the newest entries only. WatchTower keeps up to 2000 entries for 90 days.');
  assert.equal(retentionLine(0, 0, true), 'Showing the newest entries only.');
});

test('a viewer gets a calm read-only state and no request; admins and owners read', () => {
  assert.equal(auditGate(undefined), 'wait');
  assert.equal(auditGate({ can_write: false }), 'refused');
  assert.equal(auditGate({}), 'refused');
  assert.equal(auditGate({ can_write: true }), 'read');
  assert.match(VIEWER_STATE.title, /admins and owners/);
  assert.equal(AUDIT_FOOT, 'Entries cannot be edited or removed from the dashboard.');
});

test('copy and every sentence are free of em and en dashes', () => {
  const sample = ['login_ok', 'login_failed', 'logout', 'settings_changed', 'storage_switch', 'mod_swap', 'rule_switched', 'backup_verified', 'weird_event', 'account_created'];
  for (const e of sample) {
    const t = describeAuditEvent({ id: 'x', at: 't', event: e, actor: 'a', role: '', target: 't', detail: 'd', ip: '', result: 'ok' });
    assert.equal(/[\u2013\u2014]/.test(t), false, e);
  }
  for (const t of [VIEWER_STATE.title, VIEWER_STATE.detail, AUDIT_FOOT, NO_MATCH]) assert.equal(/[\u2013\u2014]/.test(t), false, t);
});
