import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireOpsCache, WireOverviewMeta } from '../src/api/wire.gen';
import type { RestoreJob } from '../src/pages/backups/types';
import { buildBackupsCard, INVENTORY_CAP, type BackupsCard } from '../src/pages/overview/backupsCard';

// The AMP support pack (14 Dec 2026): one backup, 0.6 GB, 18 days old, test restore passed, same disk. Times sit in
// the 31 Oct 21:46 fixture frame, like every mock route.
const amp = JSON.parse(readFileSync(new URL('../mock/backups/amp.json', import.meta.url), 'utf8')) as {
  backups_live: Record<string, unknown> & { inventory: Record<string, unknown>[] };
  test_restore_job: RestoreJob;
  meta: Record<string, unknown>;
};
const baseMeta = JSON.parse(readFileSync(new URL('../mock/routes/overview-meta.json', import.meta.url), 'utf8')) as WireOverviewMeta;
const NOW = Date.parse('2026-10-31T21:46:00Z');
const DAY = 86400_000;

const metaWith = (over: Record<string, unknown> = {}) => ({ ...baseMeta, ...amp.meta, ...over }) as unknown as WireOverviewMeta;
const opsWith = (live: unknown) => ({ backups_live: live }) as unknown as WireOpsCache;
const card = (o: { live?: unknown; meta?: WireOverviewMeta; restore?: RestoreJob } = {}): BackupsCard =>
  buildBackupsCard({ ops: opsWith(o.live ?? amp.backups_live), meta: o.meta ?? metaWith(), restore: o.restore ?? amp.test_restore_job, nowMs: NOW, zone: 'UTC' })!;

function row(daysAgo: number, over: Record<string, unknown> = {}) {
  const t = new Date(NOW - daysAgo * DAY);
  return {
    path: `/srv/backups/b-${daysAgo}.zip`,
    filename: `b-${daysAgo}.zip`,
    size_gb: 0.6,
    time: t.toISOString().replace(/\.\d{3}Z$/, 'Z'),
    verify: { status: 'verified', mode: 'light', findings: ['archive_ok'], checked_at: t.toISOString() },
    ...over,
  };
}
const liveOf = (inventory: unknown[], extra: Record<string, unknown> = {}) => ({ stale_hours: 24, inventory, inventory_summary: { file_count: inventory.length, total_gb: 1 }, ...extra });

test('AMP state: late, 18 days, a dashed 14 day strip, test restore passed, same disk', () => {
  const c = card();
  assert.equal(c.state, 'late');
  assert.equal(c.word, 'Late');
  assert.equal(c.tone, 'serious');
  assert.equal(c.answer, 'No backup for 18 days. Backups count as late after 1 day.');
  assert.deepEqual(c.big, { value: '18', unit: 'days old', serious: true });
  assert.equal(c.strip?.count, '0 backups');
  assert.equal(c.strip?.aria, 'Backups in the last 14 days: none');
  assert.equal(c.strip?.cells.length, 14);
  assert.ok(c.strip?.cells.every((x) => x.state === 'none'));
  assert.equal(c.strip?.from, '18 Oct');
  assert.equal(c.strip?.cells[0]!.aria, 'Sun 18 Oct, no backup');
  assert.equal(c.strip?.cells[13]!.aria, 'Sat 31 Oct, today, no backup');
  assert.equal(c.detail, 'Last one: 13 Oct, 0.6 GB. Test restore passed today. It unpacked, and the world files were inside. It sits on the same disk as the server.');
  assert.equal(c.watch, true);
});

test('the test restore line claims only what the restore did: unpacked, and world files by the findings', () => {
  const noFindings = card({ restore: { ...amp.test_restore_job, verify: { status: 'verified', findings: ['archive_ok'] } } });
  assert.match(noFindings.detail, /Test restore passed today\. It unpacked\. /);
  const missing = card({ restore: { ...amp.test_restore_job, verify: { status: 'suspicious', findings: ['archive_ok', 'missing:level.dat'] } } });
  assert.match(missing.detail, /unpacked it today, but some world files look missing\./);
  for (const c of [card(), noFindings, missing]) assert.ok(!/loads|boots|plays|safe to restore/i.test(c.detail));
});

test('a test restore for another file, or none, falls back to the check line', () => {
  const other = card({ restore: { ...amp.test_restore_job, path: '/elsewhere/other.zip' } });
  assert.match(other.detail, /Checked: every file in the archive is listed\./);
  const none = card({ restore: {} });
  assert.match(none.detail, /Checked: every file in the archive is listed\./);
  const unchecked = card({ live: liveOf([row(0.1, { verify: { status: 'not_checked', findings: [] } })]), restore: {} });
  assert.match(unchecked.detail, /Not checked yet\./);
});

test('backup today and fresh: OK, hours old, one filled cell with its size, no late colour', () => {
  const c = card({ live: liveOf([row(0.2)]), restore: {}, meta: metaWith({ backup_nudge: { active: false, domain: 'backups' } }) });
  assert.equal(c.state, 'ok');
  assert.equal(c.word, 'OK');
  assert.equal(c.tone, 'neutral');
  assert.equal(c.answer, 'Last backup 4 hours ago. Backups count as late after 1 day.');
  assert.deepEqual(c.big, { value: '4', unit: 'hours old', serious: false });
  assert.equal(c.strip?.cells[13]!.state, 'made');
  assert.equal(c.strip?.cells[13]!.tip, 'Sat 31 Oct: 0.6 GB');
  assert.equal(c.strip?.count, '1 backup');
  assert.equal(c.strip?.aria, 'Backups in the last 14 days: 1 backup on 1 day');
  assert.equal(c.watch, false);
});

test('a backup a few minutes old reads in minutes and singular units stay singular', () => {
  assert.deepEqual(card({ live: liveOf([row(0.01)]), restore: {} }).big, { value: '14', unit: 'minutes old', serious: false });
  assert.equal(card({ live: liveOf([row(1 / 24)]), restore: {} }).big?.unit, 'hour old');
});

test('late wording follows the server limit, in hours or days', () => {
  const c = card({ live: liveOf([row(1.5)], { stale_hours: 30 }), restore: {} });
  assert.equal(c.state, 'late');
  assert.match(c.answer, /^No backup for 36 hours\. Backups count as late after 30 hours\.$/);
  assert.match(card({ live: liveOf([row(3)], { stale_hours: 48 }), restore: {} }).answer, /late after 2 days\.$/);
});

test('never backed up: a backup folder is set, the scan found nothing', () => {
  const c = card({ live: liveOf([]), meta: metaWith({ backup_nudge: { active: false, domain: 'backups' } }), restore: {} });
  assert.equal(c.state, 'never');
  assert.equal(c.word, 'None found');
  assert.equal(c.answer, 'No backup found yet. Backups count as late after 1 day.');
  assert.equal(c.big, null);
  assert.equal(c.strip?.count, '0 backups');
  assert.equal(c.strip?.cells.length, 14);
});

test('not configured: no folder and nothing elsewhere', () => {
  const c = buildBackupsCard({ ops: {} as WireOpsCache, meta: metaWith({ backup_mode: 'none', backups_scanned_at: undefined }), nowMs: NOW, zone: 'UTC' })!;
  assert.equal(c.state, 'not_set_up');
  assert.equal(c.word, 'Not set up');
  assert.equal(c.strip, null);
  assert.equal(c.big, null);
});

test('only a backup made somewhere else is tracked: the server label leads, the strip is left out', () => {
  const c = buildBackupsCard({
    ops: {} as WireOpsCache,
    meta: metaWith({ backup_mode: 'external_only', backup_external_tldr: { label: 'Backup elsewhere: made 6 hours ago', stale: false } }),
    nowMs: NOW,
    zone: 'UTC',
  })!;
  assert.equal(c.state, 'elsewhere');
  assert.equal(c.answer, 'Backup elsewhere: made 6 hours ago');
  assert.equal(c.tone, 'neutral');
  assert.equal(c.strip, null);
  const late = buildBackupsCard({ ops: {} as WireOpsCache, meta: metaWith({ backup_mode: 'external_only', backup_external_tldr: { label: 'Elsewhere is late', stale: true } }), nowMs: NOW, zone: 'UTC' })!;
  assert.equal(late.tone, 'needs');
  assert.equal(late.watch, true);
});

test('hybrid adds one sentence about the backup made somewhere else', () => {
  const c = card({ live: liveOf([row(0.2)]), restore: {}, meta: metaWith({ backup_mode: 'hybrid', backup_nudge: { active: false, domain: 'backups' } }) });
  assert.match(c.detail, /A backup made somewhere else is tracked too\.$/);
});

test('checking: a queued check shows Checking, and a running test restore does too', () => {
  const pending = card({ live: liveOf([row(0.2, { verify: { status: 'pending', mode: 'light', findings: [] } })]), restore: {} });
  assert.equal(pending.state, 'checking');
  assert.equal(pending.word, 'Checking');
  assert.equal(pending.answer, 'Last backup 4 hours ago. WatchTower is checking it now.');
  assert.match(pending.detail, /Being checked now\./);
  const running = card({ live: liveOf([row(0.2)]), restore: { status: 'running', path: '/srv/backups/b-0.2.zip' } });
  assert.equal(running.state, 'checking');
  assert.match(running.detail, /A test restore is running on it\./);
  // Late wins over checking.
  assert.equal(card({ live: liveOf([row(5, { verify: { status: 'pending', mode: 'light', findings: [] } })]) }).state, 'late');
});

test('test restore failed: Needs a look, with the plain failure reason, but late still wins', () => {
  const failed: RestoreJob = { status: 'error', error: 'insufficient_disk', path: '/srv/backups/b-0.2.zip' };
  const c = card({ live: liveOf([row(0.2)]), restore: failed });
  assert.equal(c.state, 'restore_failed');
  assert.equal(c.word, 'Needs a look');
  assert.equal(c.tone, 'needs');
  assert.equal(c.answer, 'Last backup 4 hours ago. Its test restore failed.');
  assert.match(c.detail, /The test restore failed\. There is not enough free disk space to unpack this archive\./);
  assert.equal(card({ live: liveOf([row(4)]), restore: { ...failed, path: '/srv/backups/b-4.zip' } }).state, 'late');
});

test("a backup that can't be opened is serious and its cell is marked", () => {
  const c = card({ live: liveOf([row(0.2, { verify: { status: 'broken', mode: 'light', findings: ['truncated_or_unreadable'] } })]), restore: {} });
  assert.equal(c.state, 'cant_open');
  assert.equal(c.tone, 'serious');
  assert.equal(c.answer, "The newest backup can't be opened. Check the next one before you rely on it.");
  assert.equal(c.strip?.cells[13]!.state, 'broken');
  assert.match(c.strip!.cells[13]!.aria, /can't be opened$/);
  assert.equal(c.big?.serious, true);
});

test('a suspicious check says it opens but something looks missing', () => {
  const c = card({ live: liveOf([row(0.2, { verify: { status: 'suspicious', mode: 'light', findings: ['missing:level.dat'] } })]), restore: {} });
  assert.equal(c.state, 'looks_off');
  assert.equal(c.word, 'Needs a look');
});

test('a different disk is said once; unknown placement says nothing', () => {
  const sep = card({ live: liveOf([row(0.2)], { last_backup: { same_volume: false, volume_relation: 'separate' } }), restore: {} });
  assert.match(sep.detail, /It sits on a different disk from the server\./);
  const unknown = card({ live: liveOf([row(0.2)], { last_backup: { volume_relation: 'unknown' } }), restore: {} });
  assert.ok(!/disk/.test(unknown.detail));
});

test('a full file list marks the older days as no data, never as no backup', () => {
  const full = Array.from({ length: INVENTORY_CAP }, (_, i) => row(i * 0.2));
  const c = card({ live: liveOf(full, { inventory_truncated: true }), restore: {} });
  // The server says its 15-file cap cut the list. 15 files over over 2.8 days: every day before the oldest file's day is unknown.
  const states = c.strip!.cells.map((x) => x.state);
  assert.deepEqual(states.slice(0, 11), Array(11).fill('nodata'));
  assert.equal(c.strip!.cells[0]!.aria, 'Sun 18 Oct, no data');
  assert.ok(states.slice(11).every((x) => x === 'made'));
  assert.match(c.detail, /Blank days are not known: WatchTower lists only the 15 newest files\.$/);
  // A short list is the whole folder, so older days really have no backup.
  // Exactly 15 files with no flag is a whole folder, not a cut list.
  const exact = card({ live: liveOf(full), restore: {} });
  assert.ok(exact.strip!.cells.every((x) => x.state !== 'nodata'));
  const short = card({ live: liveOf(full.slice(0, 5)), restore: {} });
  assert.ok(short.strip!.cells.every((x) => x.state !== 'nodata'));
});

test('two backups on one day: one cell, the count says both', () => {
  const c = card({ live: liveOf([row(0.1), row(0.3)]), restore: {} });
  assert.equal(c.strip?.count, '2 backups');
  assert.equal(c.strip?.cells[13]!.aria, 'Sat 31 Oct, today, 0.6 GB, 2 backups, newest first');
  assert.equal(c.strip?.aria, 'Backups in the last 14 days: 2 backups on 1 day');
});

test('no scan yet and no data gives a calm Checking card, and nothing at all hides it', () => {
  const c = buildBackupsCard({ ops: {} as WireOpsCache, meta: metaWith({ backup_mode: 'local_only', backups_scanned_at: undefined, backup_nudge: { active: false, domain: 'backups' } }), nowMs: NOW, zone: 'UTC' })!;
  assert.equal(c.state, 'checking');
  assert.equal(c.answer, 'WatchTower has not looked in the backup folders yet.');
  assert.equal(buildBackupsCard({ nowMs: NOW, zone: 'UTC' }), null);
});

test('no card text has NaN, undefined or dashes, in any state', () => {
  const cards = [
    card(), card({ live: liveOf([row(0.2)]), restore: {} }), card({ live: liveOf([]), restore: {} }),
    card({ live: liveOf([{ path: '/x/y.zip', age_unknown: true }]), restore: {} }),
  ];
  for (const c of cards) {
    const text = JSON.stringify(c);
    assert.ok(!text.includes('NaN') && !text.includes('undefined') && !text.includes('—') && !text.includes('–'), text);
  }
});
