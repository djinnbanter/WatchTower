import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { WireStorage } from '../src/api/wire.gen';
import { hrefFor } from '../src/app/pages';
import {
  INTERNET_INTRO, RULE_LOCKED_TIP, checkBody, checkRows,
  checkToast, engineBody, engineModel, fullDetailBody, internetGoes, lastMoveLine, moveWhen, oldFiles, ruleSwitchBody, sizeWord, storageFacts,
} from '../src/pages/settings/engineView';
import { internetView } from '../src/pages/settings/settingsView';
import { sparkIngestError } from '../src/pages/spark/view';
import { ApiError } from '../src/api/client';
import { bannerFor } from '../src/storage/banner';
import type { StorageDoc } from '../src/storage/storage-view';

const GB = 1024 ** 3;
const MB = 1024 ** 2;

const storage = (over: Record<string, unknown> = {}): StorageDoc =>
  ({
    engine: 'sqlite',
    fullDetailChoices: [24, 72, 168],
    fullDetailHours: 24,
    health: { state: 'ok' },
    importSkipped: [],
    javaNativeAccessNote: false,
    migrationBackups: [{ folder: '2026-10-17-091522', bytes: 86 * MB }],
    sqliteAvailable: true,
    usage: { backupBytes: 1.2 * GB, backupCount: 3, backupSkippedLowDisk: false, databaseBytes: 412 * MB, freeBytes: 387 * GB, preMigrateBytes: 0, preMigrateCount: 0, totalBytes: 1.6 * GB },
    lastMove: { kind: 'import', at: '2026-10-17T09:15:00Z', ok: true, message: '' },
    ...over,
  }) as unknown as StorageDoc;

const NOW = new Date('2026-10-30T12:00:00Z');

// ---------- link moves ----------

test('Spark internet-off link and the storage banner use panel=', () => {
  const err = sparkIngestError(new ApiError(403, '/api/spark/import', JSON.stringify({ error: 'turned_off' }), 'turned_off'));
  assert.equal(err.sourcesHref, '?tab=settings&panel=internet');
  assert.equal(err.sourcesHref, hrefFor('settings', { panel: 'internet' }));
  const live = { storage: { state: 'degraded', cause: 'damaged', since: '2026-11-20T21:12:00Z' } };
  assert.equal(bannerFor(live, 'UTC', new Date('2026-11-20T22:00:00Z'))?.href, '?tab=settings&panel=storage');
});

// ---------- storage: board DeskSettings Storage ----------

test('engine model for the owner on the database: confirm text, switch label, no cancel', () => {
  const m = engineModel(storage(), 'owner', 'UTC', NOW);
  assert.equal(m.engineLabel, 'Database (SQLite)');
  assert.equal(m.health, 'Working');
  assert.equal(m.canSwitch, true);
  assert.equal(m.canCancel, false);
  assert.equal(m.pending, null);
  assert.equal(m.switchLabel, 'Switch back to JSON files');
  assert.equal(m.switchTo, 'json');
  assert.equal(
    m.confirm.text,
    'WatchTower copies its records back to JSON files at the next restart and keeps the database as watchtower.db.disabled, so you can switch again later. The server keeps running on the database until then.',
  );
  assert.equal(m.confirm.yes, 'Switch at the next restart');
  assert.equal(m.confirm.no, 'Keep the database');
  assert.deepEqual(engineBody(m.switchTo), { engine: 'json' });
});

test('engine model on JSON files offers the switch to the database, or says why not', () => {
  const m = engineModel(storage({ engine: 'json' }), 'owner', 'UTC', NOW);
  assert.equal(m.switchLabel, 'Switch to the database');
  assert.equal(m.confirm.no, 'Keep JSON files');
  assert.deepEqual(engineBody(m.switchTo), { engine: 'sqlite' });
  const no = engineModel(storage({ engine: 'json', sqliteAvailable: false, sqliteUnavailableReason: 'Needs Java 21.' }), 'owner', 'UTC', NOW);
  assert.equal(no.canSwitch, false);
  assert.match(no.blocked ?? '', /Needs Java 21/);
});

test('cancel shows only while a switch is pending, and only for the owner', () => {
  const pend = engineModel(storage({ pending: 'export' }), 'owner', 'UTC', NOW);
  assert.equal(pend.canCancel, true);
  assert.equal(pend.canSwitch, false);
  assert.equal(pend.pending, 'Switching back to JSON files at the next restart. Until then the server keeps using the database.');
  assert.equal(engineModel(storage({ pending: 'export' }), 'admin', 'UTC', NOW).canCancel, false);
  assert.equal(engineModel(storage({ pending: null }), 'owner', 'UTC', NOW).canCancel, false);
  assert.equal(engineModel(storage({ engine: 'json', pending: 'import' }), 'owner', 'UTC', NOW).pending, 'Switching to the database at the next restart. Until then the server keeps using JSON files.');
});

test('non-owners read the section but cannot change it', () => {
  for (const role of ['admin', 'viewer', undefined]) {
    const m = engineModel(storage(), role, 'UTC', NOW);
    assert.equal(m.owner, false);
    assert.equal(m.canSwitch, false);
    assert.equal(m.canCancel, false);
    assert.equal(m.facts.length, 3);
  }
});

test('a damaged database blocks the switch and flags the problem', () => {
  const m = engineModel(storage({ health: { state: 'damaged', cause: 'DAMAGED', since: '2026-10-30T10:00:00Z' } }), 'owner', 'UTC', NOW);
  assert.equal(m.problem, true);
  assert.equal(m.health, 'Damaged');
  assert.equal(m.canSwitch, false);
  assert.match(m.blocked ?? '', /recovery buttons/);
});

test('full detail window: chips, running line, pending line and the hours payload', () => {
  const m = engineModel(storage(), 'owner', 'UTC', NOW);
  assert.equal(m.detail.running, '1 day');
  assert.deepEqual(m.detail.chips.map((c) => [c.hours, c.label, c.pressed]), [[24, '1 day', true], [72, '3 days', false], [168, '7 days', false]]);
  assert.equal(m.detail.pendingLine, null);
  assert.deepEqual(fullDetailBody(168), { hours: 168 });
  const p = engineModel(storage({ fullDetailPendingHours: 168 }), 'owner', 'UTC', NOW);
  assert.equal(p.detail.pendingLine, 'Changes to 7 days at the next restart.');
  assert.deepEqual(p.detail.chips.map((c) => c.pressed), [false, false, true]);
  assert.equal(p.detail.running, '1 day');
  const four = engineModel(storage({ fullDetailChoices: [24, 72, 168, 336], fullDetailHours: 72 }), 'owner', 'UTC', NOW);
  assert.equal(four.detail.chips[3]!.label, '14 days');
  assert.equal(four.detail.running, '3 days');
  const json = engineModel(storage({ engine: 'json' }), 'owner', 'UTC', NOW);
  assert.equal(json.detail.locked, true);
  assert.match(json.detail.note, /always keep 1 day/);
});

test('facts row: database size, total with backup copies, free space', () => {
  assert.deepEqual(storageFacts(storage()), [
    { k: 'Database size', v: '412 MB' },
    { k: 'Total with 3 backup copies', v: '1.6 GB' },
    { k: 'Free on this disk', v: '387 GB' },
  ]);
  const one = storageFacts(storage({ usage: { backupCount: 1, totalBytes: 5 * MB, freeBytes: 2 * GB } }));
  assert.deepEqual(one, [{ k: 'Total with 1 backup copy', v: '5 MB' }, { k: 'Free on this disk', v: '2 GB' }]);
  assert.equal(storageFacts(storage({ usage: { backupCount: 0, totalBytes: 10 * MB, freeBytes: -1 } }))[0]!.k, 'Total on disk');
  assert.equal(sizeWord(Number.NaN), '');
  assert.equal(sizeWord(2048), '2 KB');
});

test('Old files row: date from the folder name, mono path, size', () => {
  assert.deepEqual(oldFiles(storage()), [{ date: '17 Oct 2026', folder: '2026-10-17-091522', path: 'watchtower/.migration-backup/2026-10-17-091522', size: '86 MB' }]);
  const r = oldFiles(storage({ migrationBackups: [{ folder: '2026-11-02-040000-replaced', bytes: 3 * MB }, { folder: 'odd-name', bytes: 0 }, { bytes: 4 }] }));
  assert.equal(r.length, 2);
  assert.equal(r[0]!.date, '2 Nov 2026');
  assert.equal(r[0]!.folder, '2026-11-02-040000-replaced');
  assert.equal(r[1]!.date, '');
  assert.equal(r[1]!.size, '0 KB');
  assert.deepEqual(oldFiles(storage({ migrationBackups: [] })), []);
  assert.deepEqual(oldFiles({} as never), []);
});

test('last move sentence reads from kind, at, ok and message', () => {
  assert.equal(lastMoveLine(storage(), 'UTC'), 'Moved to the database on Sat 17 Oct at 09:15. Every page reads from it.');
  assert.equal(moveWhen('2026-10-17T09:15:00Z', 'Europe/Berlin'), 'Sat 17 Oct at 11:15');
  assert.match(lastMoveLine(storage({ lastMove: { kind: 'export', at: '2026-10-17T09:15:00Z', ok: true, message: '' } }), 'UTC') ?? '', /^Moved back to JSON files on Sat 17 Oct at 09:15\./);
  assert.equal(
    lastMoveLine(storage({ lastMove: { kind: 'export', at: '2026-10-17T09:15:00Z', ok: false, message: 'The disk is full' } }), 'UTC'),
    'The last move back to JSON files, on Sat 17 Oct at 09:15, did not finish. The disk is full.',
  );
  assert.equal(lastMoveLine(storage({ lastMove: undefined }), 'UTC'), null);
  assert.equal(lastMoveLine(storage({ lastMove: { kind: 'import', at: 'nope', ok: true, message: '' } }), 'UTC'), null);
  assert.ok(moveWhen('2026-10-17T09:15:00Z', 'Not/AZone'));
});

// ---------- Internet use ----------

test('Internet use: owner only, loading, failed, list', () => {
  assert.equal(internetView('admin', undefined).kind, 'owner_only');
  assert.equal(internetView('viewer', { calls: [], off_copy: '' }).kind, 'owner_only');
  assert.equal(internetView('owner', undefined).kind, 'loading');
  assert.equal(internetView('owner', undefined, new Error('x')).kind, 'failed');
  assert.equal(internetView('owner', undefined, { status: 403 }).kind, 'owner_only');
  assert.match(INTERNET_INTRO, /Only rulebook updates start on/);
  assert.doesNotMatch(INTERNET_INTRO, /starts off/);
  assert.equal(internetGoes('api.modrinth.com', []), 'Goes to api.modrinth.com.');
  assert.equal(internetGoes('cdn.modrinth.com', ['Read mod version details from Modrinth']), 'Goes to cdn.modrinth.com. Also covers: Read mod version details from Modrinth.');
});

// ---------- Rules ----------

test('rule switch body, lock tip and undo word', () => {
  assert.deepEqual(ruleSwitchBody('crash.oom', false), { id: 'crash.oom', on: false });
  assert.equal(RULE_LOCKED_TIP, 'This rule needs a newer WatchTower');
});

// ---------- Checks ----------

test('check rows carry the board help line and post {checks:{KEY:bool}}', () => {
  const rows = checkRows([
    { key: 'WORLD_PRESSURE_ENABLED', name: 'Overloaded world', enabled: true },
    { key: 'JOIN_CLINIC_ENABLED', name: 'Player cannot join', enabled: false },
    { key: 'NEW_ONE', name: '', enabled: true },
    { name: 'no key' },
  ]);
  assert.equal(rows.length, 3);
  assert.equal(rows[0]!.help, 'Too many entities or loaded chunks in one place, like an item pile.');
  assert.equal(rows[1]!.on, false);
  assert.deepEqual([rows[2]!.name, rows[2]!.help], ['NEW_ONE', '']);
  assert.deepEqual(checkBody('WORLD_PRESSURE_ENABLED', false), { checks: { WORLD_PRESSURE_ENABLED: false } });
  assert.equal(checkToast('Overloaded world', false), 'Overloaded world is off. It no longer raises issues.');
  assert.equal(checkToast('Overloaded world', true), 'Overloaded world is on again.');
  assert.deepEqual(checkRows(undefined), []);
});

test('copy has no em or en dashes', () => {
  const text = [INTERNET_INTRO, engineModel(storage(), 'owner', 'UTC', NOW).confirm.text].join(' ');
  assert.equal([8211, 8212].some((c) => text.includes(String.fromCharCode(c))), false);
});

// Types stay honest: a WireStorage fixture still fits the doc.
test('a WireStorage reads through engineModel', () => {
  const wire: WireStorage = { engine: 'json', fullDetailChoices: [24], fullDetailHours: 24, health: { state: 'ok' }, importSkipped: [], javaNativeAccessNote: false, migrationBackups: [], sqliteAvailable: true, usage: { backupBytes: 0, backupCount: 0, backupSkippedLowDisk: false, freeBytes: 1, preMigrateBytes: 0, preMigrateCount: 0, totalBytes: 0 } };
  assert.equal(engineModel(wire as StorageDoc, 'owner').engineLabel, 'JSON files');
});
