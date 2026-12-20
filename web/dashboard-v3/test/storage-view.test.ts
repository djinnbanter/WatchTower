import assert from 'node:assert/strict';
import { test } from 'node:test';
import { ApiError } from '../src/api/client';
import type { WireStorage } from '../src/api/wire.gen';
import { choicesFor, pendingLine, recoveryErrorText, statusFor } from '../src/storage/storage-view';

const doc = (over: Record<string, unknown> = {}): WireStorage =>
  ({
    engine: 'sqlite',
    fullDetailChoices: [6, 12, 24, 48],
    fullDetailHours: 24,
    health: { state: 'damaged', cause: 'DAMAGED', since: '2026-10-31T21:32:00Z' },
    importSkipped: [],
    javaNativeAccessNote: false,
    latestBackup: { at: '2026-10-31T03:00:12Z', file: 'latest.db' },
    migrationBackups: [],
    sqliteAvailable: true,
    usage: { backupBytes: 0, backupCount: 0, backupSkippedLowDisk: false, freeBytes: 0, preMigrateBytes: 0, preMigrateCount: 0, totalBytes: 0 },
    ...over,
  }) as unknown as WireStorage;

test('choicesFor gives restore, new, json in that order', () => {
  assert.deepEqual(choicesFor(doc()).map((c) => c.action), ['restore', 'new', 'json']);
});

test('restore is disabled with a reason when there is no backup', () => {
  const restore = choicesFor(doc({ latestBackup: null }))[0];
  assert.equal(restore.disabledReason, 'There is no backup to restore.');
  assert.equal(choicesFor(doc())[0].disabledReason, undefined);
  assert.equal(choicesFor(doc({ latestBackup: undefined }))[0].disabledReason, 'There is no backup to restore.');
});

test('restore says what is lost, as the board words it', () => {
  const restore = choicesFor(doc(), 'UTC')[0];
  assert.equal(
    restore.lose,
    'The last backup becomes the database. Lost: everything since that backup, which is history, reviews, audit entries, incidents and reports.',
  );
});

test('each choice has a short heading and keeps the action label as its title', () => {
  const cs = choicesFor(doc());
  assert.deepEqual(cs.map((c) => c.heading), ['Last backup', 'New database', 'JSON files']);
  assert.deepEqual(cs.map((c) => c.title), ['Restore the last backup', 'Start a new database', 'Go back to JSON files']);
});

test('the restore note names the safe copy and its time (StorageApi.java:105-117)', () => {
  const note = choicesFor(doc(), 'UTC', new Date('2026-10-31T23:00:00Z'))[0].note;
  assert.equal(note, 'Newest safe copy: watchtower/backups/latest.db, from 03:00.');
  assert.equal(choicesFor(doc({ latestBackup: null }))[0].note, undefined);
});

test('an unreadable backup time is shown as sent', () => {
  assert.match(choicesFor(doc({ latestBackup: { at: 'last night', file: 'latest.db' } }))[0].note ?? '', /from last night/);
});

test('new and json use the board sentences', () => {
  const [, fresh, json] = choicesFor(doc());
  assert.equal(
    fresh.lose,
    'WatchTower starts an empty database. Chart history is rebuilt as the server runs. Lost: reviews, the audit trail, incidents and reports start empty. Settings and logins are kept.',
  );
  assert.equal(
    json.lose,
    'WatchTower goes back to JSON files and starts with them empty. Lost: everything saved in the database since then.',
  );
});

test('json names the old files and their date only when the server lists a folder', () => {
  const old = doc({ migrationBackups: [{ folder: '2026-10-17-091522', bytes: 90177536 }] });
  assert.equal(
    choicesFor(old)[2].lose,
    'WatchTower goes back to JSON files and starts with them empty. Your old files from Sat 17 Oct are in watchtower/.migration-backup/ if you want to copy them back by hand. Lost: everything saved in the database since then.',
  );
});

test('old files are named only when the server lists a folder', () => {
  assert.equal(choicesFor(doc())[2].note, undefined);
  const note = choicesFor(doc({ migrationBackups: [{ folder: '2026-10-17-091522', bytes: 90177536 }] }))[2].note;
  assert.equal(note, 'Old files kept: watchtower/.migration-backup/2026-10-17-091522, 86 MB, from the switch on Sat 17 Oct.');
});

test('pendingLine words each action and gives null for none', () => {
  assert.equal(pendingLine('restore'), 'Asked to restore the last backup at the next restart.');
  assert.equal(pendingLine('new'), 'Asked to start a new database at the next restart.');
  assert.equal(pendingLine('json'), 'Asked to go back to JSON files at the next restart.');
  assert.equal(pendingLine(undefined), null);
  assert.equal(pendingLine('other'), null);
});

test('recoveryErrorText shows a storage sentence as it is', () => {
  const body = JSON.stringify({ error: 'There is no backup to restore.' });
  assert.equal(recoveryErrorText(new ApiError(409, '/api/storage/recovery', body)), 'There is no backup to restore.');
});

test('recoveryErrorText falls back for anything else', () => {
  const fallback = 'WatchTower could not make that change. Nothing was changed.';
  assert.equal(recoveryErrorText(new ApiError(500, '/api/storage/recovery', 'oops')), fallback);
  assert.equal(recoveryErrorText(new ApiError(0, '/api/storage/recovery')), fallback);
  assert.equal(recoveryErrorText(new Error('x')), fallback);
  assert.equal(recoveryErrorText(new ApiError(403, '/x', JSON.stringify({ error: 'forbidden', message: 'No.' }))), fallback);
});

test('a code from the shared guard becomes the owner line', () => {
  const err = new ApiError(403, '/x', JSON.stringify({ error: 'owner_required', message: 'x' }), 'owner_required');
  assert.equal(recoveryErrorText(err), 'Only the owner can change where records are kept.');
});

test('statusFor names the cause and time for a damaged database', () => {
  const same = new Date('2026-10-31T23:00:00Z');
  const s = statusFor(doc(), 'UTC', same);
  assert.equal(s.problem, true);
  assert.equal(s.word, 'Damaged');
  assert.equal(s.head, 'The database is damaged. Nothing new is saved.');
  assert.match(s.sub, /21:32/);
  assert.match(s.sub, /the server started at 21:32/);
  assert.match(s.sub, /so the last 1 hour|so the last hour/);
  assert.equal(s.sinceLabel, '21:32');
});

test('an earlier day carries its date', () => {
  const s = statusFor(doc(), 'UTC', new Date('2026-11-02T10:00:00Z'));
  assert.equal(s.sinceLabel, '21:32 on 31 Oct');
  assert.match(s.head, /at 21:32 on 31 Oct|damaged/);
  assert.match(s.sub, /21:32 on 31 Oct/);
});

test('every choice loses data, so every choice is danger', () => {
  assert.ok(choicesFor(doc(), 'UTC').every((c) => c.danger === true));
});

test('statusFor handles stopped, and a missing time', () => {
  const now = new Date('2026-10-31T23:00:00Z');
  const s = statusFor(doc({ health: { state: 'degraded', cause: 'STOPPED_SAVING', since: '2026-10-31T21:32:00Z' } }), 'UTC', now);
  assert.equal(s.word, 'Stopped saving');
  assert.equal(s.head, 'WatchTower stopped saving at 21:32.');
  const none = statusFor(doc({ health: { state: 'degraded', cause: 'STOPPED_SAVING' } }));
  assert.equal(none.head, 'WatchTower stopped saving.');
  assert.doesNotMatch(none.sub, /undefined|null/);
});

test('statusFor says the database is fine when health is ok', () => {
  const s = statusFor(doc({ health: { state: 'ok' } }));
  assert.equal(s.problem, false);
  assert.equal(s.head, 'The database is fine.');
});

test('the real Java shapes: damaged, stopped saving and ok', () => {
  const now = new Date('2026-10-31T23:00:00Z');
  const since = '2026-10-31T21:32:00Z';
  const damaged = statusFor(doc({ health: { state: 'damaged', cause: 'DAMAGED', since } }), 'UTC', now);
  assert.equal(damaged.word, 'Damaged');
  assert.doesNotMatch(damaged.what ?? '', /undefined|null/);
  const stopped = statusFor(doc({ health: { state: 'degraded', cause: 'STOPPED_SAVING', since } }), 'UTC', now);
  assert.equal(stopped.word, 'Stopped saving');
  assert.equal(stopped.head, 'WatchTower stopped saving at 21:32.');
  const ok = statusFor(doc({ health: { state: 'ok', cause: null, since: null } }));
  assert.equal(ok.problem, false);
  assert.equal(ok.word, 'Working');
});

test('an unknown state shows the note Java sends and is not a problem', () => {
  const note = 'Database health unknown: the start-up check ran out of time. WatchTower is saving normally and checks again next start.';
  const s = statusFor(doc({ health: { state: 'unknown', cause: null, since: null, note } }));
  assert.equal(s.problem, false);
  assert.equal(s.word, 'Not checked');
  assert.match(s.sub, /start-up check ran out of time/);
  const bare = statusFor(doc({ health: { state: 'unknown', cause: null, since: null } }));
  assert.equal(bare.word, 'Not checked');
  assert.doesNotMatch(bare.sub, /undefined|null/);
});

test('recoveryErrorText maps cross_site the way it maps owner_required', () => {
  const e = new ApiError(403, '/api/storage/recovery', JSON.stringify({ error: 'cross_site' }), 'cross_site');
  assert.equal(
    recoveryErrorText(e),
    "This address doesn't match the one WatchTower runs on. Open WatchTower at its own address. If you use a proxy, check that it passes the Host header.",
  );
});

test('the damaged sentence says how long the lost stretch is', () => {
  const since = '2026-10-30T07:47:00Z';
  const s = statusFor(doc({ health: { state: 'damaged', cause: 'DAMAGED', since } }), 'UTC', new Date('2026-10-31T21:47:00Z'));
  assert.match(s.sub, /so the last 38 hours are lost at the next restart unless you pick a way forward first./);
  const days = statusFor(doc({ health: { state: 'damaged', cause: 'DAMAGED', since } }), 'UTC', new Date('2026-11-04T07:47:00Z'));
  assert.match(days.sub, /the last 5 days are lost/);
  const soon = statusFor(doc({ health: { state: 'damaged', cause: 'DAMAGED', since } }), 'UTC', new Date('2026-10-30T07:50:00Z'));
  assert.match(soon.sub, /the last few minutes are lost/);
});

test('what happened names the quarantine folder without inventing its time', () => {
  const s = statusFor(doc(), 'UTC', new Date('2026-10-31T23:00:00Z'));
  assert.match(s.what ?? '', /corrupt-quarantine\//);
  assert.match(s.what ?? '', /never deletes/);
});
