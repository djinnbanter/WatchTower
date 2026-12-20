import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { WireBackupsSources, WireOpsCache, WireOverviewMeta, WireSettings } from '../src/api/wire.gen';
import {
  VIEW_ONLY_TITLE,
  backupErrorText,
  backupRows,
  backupWriteGate,
  buildBackups,
  checkLabel,
  CLOUD_SETUP_HREF,
  cloudRow,
  dayDeltaText,
  deltaText,
  dirsWithNew,
  findingText,
  isLate,
  needsVerifyWarning,
  normalizeRow,
  restoreFailureText,
  trackedDirs,
  verifyPollDelay,
  verifyWarnThreshold,
  weekRange,
} from '../src/pages/backups/view';

// Sat 31 Oct 2026 21:46 UTC, the SAMPLE.md moment. The seed backups are 03:00 UTC on the 29th, 30th and 31st.
const NOW = Date.parse('2026-10-31T21:46:00Z');
const D31 = 1793415600;
const DAY = 86400;

function row(day: number, over: Record<string, unknown> = {}) {
  const mtime = D31 - (31 - day) * DAY;
  return {
    age_hours: Math.round(((NOW / 1000 - mtime) / 3600) * 10) / 10,
    file: `ironvale-2026-10-${day}_03.00.zip`,
    mtime,
    path: `/srv/backups/ironvale-2026-10-${day}_03.00.zip`,
    size_mb: 9420 - (31 - day) * 100,
    verify: { status: 'verified', findings: ['archive_ok'], mode: 'light', checked_at: '2026-10-31T03:06:30Z' },
    ...over,
  };
}

const ops = (inv: unknown[], extra: Record<string, unknown> = {}) =>
  ({ backups_live: { inventory: inv, inventory_summary: { file_count: inv.length, total_gb: 27.3 }, ...extra } }) as unknown as WireOpsCache;

const SEED = [row(31), row(30), row(29)];
const view = (o: Partial<Parameters<typeof buildBackups>[0]> = {}) => buildBackups({ ops: ops(SEED), now: NOW, zone: 'UTC', ...o });

function noBadText(v: unknown) {
  const s = JSON.stringify(v);
  assert.ok(!s.includes('NaN') && !s.includes('undefined'), s);
  assert.ok(!s.includes('\u2013') && !s.includes('\u2014'));
}

test('week strip for the SAMPLE week has seven boxes and the last three are made', () => {
  const v = view();
  assert.equal(v.weekDays.length, 7);
  assert.equal(v.weekLabel, 'This week, 25 Oct to 31 Oct');
  assert.deepEqual(v.weekDays.map((d) => d.state), ['none', 'none', 'none', 'none', 'made', 'made', 'made']);
  assert.equal(v.weekDays[6].time, '03:00');
  assert.equal(v.weekDays[6].head, 'Sat 31');
  assert.equal(v.weekDays[6].size, '9.2 GB');
  assert.equal(v.weekDays[6].word, 'Checked');
  assert.equal(v.weekDays[6].tone, 'ink');
  assert.equal(v.weekDays[6].today, true);
  assert.equal(v.weekDays[5].today, false);
  assert.equal(v.weekDays[6].path, '/srv/backups/ironvale-2026-10-31_03.00.zip');
  assert.equal(v.weekDays[0].word, 'None kept');
  assert.equal(v.status, 'healthy');
  assert.equal(v.statusLabel, 'Healthy');
  // B7: the hero is one short line; the made time, size and check sit in the line under the meter.
  assert.equal(v.headline, 'Last backup 18 hours ago.');
  assert.equal(v.headlineDetail, 'Made today at 03:00, 9.2 GB. It was checked.');
  noBadText(v.weekDays);
});

test('delta compares each backup with the one made before it', () => {
  const v = view();
  assert.equal(v.weekDays[6].delta, '+0.1 GB');
  assert.equal(v.weekDays[4].delta, '');
  assert.equal(deltaText(1073741824, 1073741824), 'Same size as the one before');
  assert.equal(deltaText(1073741824 * 2, 1073741824 * 2.5), '-0.5 GB on the one before');
  assert.equal(deltaText(null, 5), 'No earlier backup to compare');
});

test('Earlier moves the strip back a week and Later is off at the current week', () => {
  const now = view({ weekOffset: 0 });
  assert.equal(now.canGoLater, false);
  const older = row(20);
  const earlier = view({ weekOffset: 1, ops: ops([...SEED, older]) });
  assert.equal(earlier.canGoLater, true);
  assert.equal(earlier.weekLabel, '18 Oct to 24 Oct');
  assert.deepEqual(earlier.weekDays.filter((d) => d.path).map((d) => d.head), ['Tue 20']);
  assert.equal(earlier.picked?.file, 'ironvale-2026-10-20_03.00.zip');
  assert.equal(earlier.weekDays[2].delta, '');
  const r = weekRange(0, NOW, 'UTC');
  assert.equal(r.keys[6], '2026-10-31');
  assert.equal(r.keys[0], '2026-10-25');
  assert.equal(weekRange(-3, NOW, 'UTC').keys[6], '2026-10-31');
});

test('the saved zone decides which day a backup falls on', () => {
  const v = view({ zone: 'Pacific/Auckland' });
  // 21:46 UTC on the 31st is already the 1st in Auckland, so the strip ends one day later.
  assert.equal(v.weekDays[6].head, 'Sun 1');
  assert.equal(v.weekDays[5].time, '16:00');
  assert.equal(v.weekDays.filter((d) => d.path).length, 3);
  assert.equal(view({ zone: 'Not/AZone' }).weekDays.length, 7);
});

test('isLate boundaries: equal is not late, just over is, unknown age is not', () => {
  assert.equal(isLate(24, 24), false);
  assert.equal(isLate(24.1, 24), true);
  assert.equal(isLate(null, 24), false);
  assert.equal(isLate(Number.NaN, 24), false);
  assert.equal(isLate(25, undefined), true);
  assert.equal(isLate(23, 0), false);
});

test('a backup older than the stale limit is late and today shows Late', () => {
  const stale = [row(30), row(29)];
  const v = view({ ops: ops(stale, { stale_hours: 24 }) });
  assert.equal(v.status, 'late');
  assert.equal(v.statusLabel, 'Late');
  assert.equal(v.weekDays[6].state, 'late');
  assert.equal(v.weekDays[6].word, 'Late');
  assert.equal(v.weekDays[6].tone, 'warn');
  assert.equal(v.headline, 'Last backup 42 hours ago. Late.');
  assert.equal(v.headlineDetail, 'Made Fri 30 Oct at 03:00, 9.1 GB. WatchTower counts a backup as late after 1 day.');
  const settings = { backup_stale_hours: 96 } as unknown as WireSettings;
  assert.equal(view({ ops: ops(stale), settings }).status, 'healthy');
});

test("a failed check is worded Can't open archive", () => {
  assert.equal(checkLabel('broken'), "Can't open archive");
  const broken = row(31, { verify: { status: 'broken', findings: ['truncated_or_unreadable'], mode: 'light' } });
  const v = view({ ops: ops([broken, row(30)]) });
  assert.equal(v.status, 'cant_open');
  assert.equal(v.statusLabel, "Can't open archive");
  assert.equal(v.weekDays[6].state, 'cant_open');
  assert.equal(v.weekDays[6].word, "Can't open archive");
  assert.equal(v.weekDays[6].tone, 'red');
  assert.equal(v.headline, "Last backup 18 hours ago. It can't be opened.");
  assert.equal(v.headlineDetail, 'Made today at 03:00, 9.2 GB. Check the next one before you rely on it.');
  assert.equal(findingText('truncated_or_unreadable'), 'The archive ends early or cannot be read.');
  assert.equal(findingText('something_new'), 'something new');
  for (const w of ['verified', 'suspicious', 'pending', 'none'] as const) assert.ok(!/restore|delete|verify/i.test(checkLabel(w)));
});

test('the picked backup defaults to the newest in the week and follows a pick', () => {
  assert.equal(view().picked?.file, 'ironvale-2026-10-31_03.00.zip');
  const v = view({ pickedPath: '/srv/backups/ironvale-2026-10-30_03.00.zip' });
  assert.equal(v.picked?.file, 'ironvale-2026-10-30_03.00.zip');
  assert.equal(v.pickedDelta, '+0.1 GB on the one before');
  assert.equal(v.pickedMade, 'Fri 30 Oct at 03:00');
  assert.equal(view({ weekOffset: 5 }).picked, null);
});

test('stored rows and collector rows both normalise', () => {
  const stored = normalizeRow(row(31), NOW)!;
  assert.equal(stored.file, 'ironvale-2026-10-31_03.00.zip');
  assert.equal(stored.verify, 'verified');
  assert.equal(Math.round((stored.ageHours ?? 0) * 10) / 10, 18.8);
  const collector = normalizeRow(
    { path: '/srv/backups/a.zip', filename: 'a.zip', size_gb: 9.2, time: '2026-10-31T03:00:00Z', age_days: 0.8, matches_server: true },
    NOW,
  )!;
  assert.equal(collector.file, 'a.zip');
  assert.equal(collector.mtime, D31);
  assert.equal(collector.verify, 'none');
  assert.equal(Math.round((collector.sizeBytes ?? 0) / 1073741824 * 10) / 10, 9.2);
  assert.equal(normalizeRow({ path: '/x/b.zip', age_unknown: true, mtime: D31 + 99999 }, NOW)!.ageHours, null);
  assert.equal(normalizeRow({}, NOW), null);
  assert.equal(normalizeRow({ path: '/x/c.zip', verify: { status: 'pending' } }, NOW)!.verify, 'pending');
  assert.equal(normalizeRow({ path: '/x/c.zip', verify: { status: 'not_checked', findings: ['unsupported_format'] } }, NOW)!.verify, 'none');
  assert.deepEqual(backupRows(ops([row(29), row(31), { nope: true }]), NOW).map((r) => r.file[17] + r.file[18]), ['31', '29']);
});

test('a stripped ops-cache gives the none state with no NaN or undefined', () => {
  for (const o of [undefined, {} as WireOpsCache, { backups_live: {} } as unknown as WireOpsCache, ops([])]) {
    const v = buildBackups({ ops: o, now: NOW, zone: 'UTC' });
    assert.equal(v.status, 'none');
    assert.equal(v.statusLabel, 'No backups');
    assert.equal(v.lastBackup, null);
    assert.equal(v.picked, null);
    assert.equal(v.canTestRestore, false);
    assert.equal(v.weekDays.length, 7);
    assert.ok(v.weekDays.every((d) => d.state === 'none'));
    assert.equal(v.countLine, 'No backups are in the folders WatchTower watches.');
    assert.deepEqual(v.stats.map((t) => [t.label, t.value]), [['Free space', 'Not known'], ['Disk lasts', 'Not known'], ['Late after', '1 day'], ['Folders watched', 'None']]);
    assert.equal(v.headlineDetail, 'It looks in the folders listed under Disk and settings.');
    noBadText({ ...v, lastBackup: 0, picked: 0 });
  }
  noBadText(buildBackups({ now: NOW, ops: ops([{ path: '/x/y.zip' }]) }));
});

test('count, disk and external lines come from the server fields', () => {
  const v = view({
    meta: { disk_projection: { disk_free_gb: 387, message: 'About 19 days left at the current rate.' } } as unknown as WireOverviewMeta,
    settings: { backup_external_configured: true } as unknown as WireSettings,
  });
  assert.equal(v.countLine, '3 backups are in the folder. Your backup tool decides what to keep.');
  assert.equal(v.stats[0]!.value, '387 GB');
  assert.equal(v.externalNote, 'WatchTower also tracks a backup made somewhere else.');
  assert.equal(view().externalNote, 'No backup made somewhere else is tracked.');
  assert.equal(view({ ops: ops([row(31)]) }).countLine, '1 backup is in the folder. Your backup tool decides what to keep.');
});

test('the test restore job maps to calm words and only counts for its own backup', () => {
  const p = '/srv/backups/ironvale-2026-10-31_03.00.zip';
  assert.equal(view().restore.state, 'idle');
  const run = view({ job: { id: 'tr-1', status: 'running', progress_pct: 40, path: p } });
  assert.equal(run.restore.state, 'running');
  assert.equal(run.restore.pct, 40);
  assert.equal(run.restore.forPicked, true);
  assert.equal(run.canTestRestore, false);
  assert.equal(view({ job: { status: 'ok', path: '/srv/backups/other.zip' } }).restore.forPicked, false);
  assert.match(view({ job: { status: 'ok' } }).restore.text, /sandbox/);
  assert.equal(view().canTestRestore, true);
  assert.equal(restoreFailureText('insufficient_disk'), 'The test restore failed. There is not enough free disk space to unpack this archive.');
  assert.equal(restoreFailureText('weird_code'), 'The test restore failed.');
  assert.equal(restoreFailureText(undefined), 'The test restore failed.');
  assert.equal(restoreFailureText('Disk full'), 'The test restore failed. Disk full');
});

test('the big-backup warning fires only past the threshold with a known count', () => {
  assert.equal(verifyWarnThreshold(undefined), 50_000);
  assert.equal(verifyWarnThreshold({ limits: [{ name: 'limit.backup.verify_warn_files', value: 20000 }] }), 20000);
  assert.equal(verifyWarnThreshold({ limits: [{ name: 'limit.backup.verify_warn_files', value: 0 }] }), 50_000);
  assert.equal(needsVerifyWarning(50_001, 50_000), true);
  assert.equal(needsVerifyWarning(50_000, 50_000), false);
  assert.equal(needsVerifyWarning(null, 50_000), false);
  assert.equal(needsVerifyWarning(undefined, 50_000), false);
});

test('verify polling backs off to a cap', () => {
  assert.deepEqual([0, 59_999, 60_000, 299_999, 300_000].map(verifyPollDelay), [3_000, 3_000, 10_000, 10_000, 15_000]);
});

test('adding a folder merges, keeps the first spelling, and ignores blanks', () => {
  assert.deepEqual(dirsWithNew(['/srv/backups'], '/mnt/offsite'), ['/srv/backups', '/mnt/offsite']);
  assert.deepEqual(dirsWithNew(['/srv/backups'], '/srv/backups/'), ['/srv/backups']);
  assert.deepEqual(dirsWithNew(['/srv/Backups'], '/srv/backups'), ['/srv/Backups', '/srv/backups']);
  assert.deepEqual(dirsWithNew(['D:\\Backups'], 'd:/backups'), ['D:\\Backups']);
  assert.deepEqual(dirsWithNew(['/a'], '  '), ['/a']);
  assert.deepEqual(trackedDirs({ backup_dir: '/srv/backups', backup_dirs_list: ['/mnt/offsite'] } as unknown as WireSettings), ['/srv/backups', '/mnt/offsite']);
  assert.deepEqual(trackedDirs(undefined), []);
});

test('a viewer cannot write: the gate is off with the view-only title', () => {
  assert.deepEqual(backupWriteGate({ can_write: false }), { disabled: true, title: VIEW_ONLY_TITLE });
  assert.deepEqual(backupWriteGate(undefined), { disabled: true, title: VIEW_ONLY_TITLE });
  assert.deepEqual(backupWriteGate({ can_write: true }), { disabled: false, title: undefined });
});

test('no copy built here offers restore, delete or a cloud service', () => {
  const v = view({ job: { status: 'error', error: 'weird_code' } });
  const text = JSON.stringify([v.headline, v.headlineDetail, v.countLine, v.stats, v.externalNote, v.weekDays, v.restore, v.statusLabel]);
  assert.ok(!/\bdelete\b|onedrive|dropbox|azure|verif(y|ied)\b/i.test(text.replace(/"verify"/g, '')), text);
});

test('write failures read in plain words, and 503 verify_unavailable is a calm notice', () => {
  const api = (status: number, body: unknown) => ({ status, body: JSON.stringify(body) });
  const un = backupErrorText(api(503, { ok: false, error: 'verify_unavailable', message: 'Backup checks are not running right now.' }));
  assert.deepEqual(un, { kind: 'unavailable', text: 'Backup checks are not running right now.' });
  assert.equal(backupErrorText(api(409, { error: 'test_restore_disabled' })).text, 'Test restore is turned off on this server.');
  assert.equal(backupErrorText(api(409, { error: 'busy' })).text, 'A test restore is already running.');
  assert.equal(backupErrorText(api(403, { error: 'read_only_account' })).text, VIEW_ONLY_TITLE);
  assert.equal(backupErrorText(api(500, { error: 'server_error', message: 'WatchTower could not read the backup folder. Nothing was changed.' })).text, 'WatchTower could not read the backup folder. Nothing was changed.');
  assert.equal(backupErrorText(new Error('x')).text, 'That did not work. Try again.');
  assert.equal(backupErrorText({ status: 400, body: 'not json' }).kind, 'error');
});

test('the age bar has a plain label and the board axis: made, now, late', () => {
  const v = view();
  // Made 03:00, now 21:46 is 18 h 46 min, late 24 h after the backup is 03:00 the next day.
  assert.equal(v.ageLabel, '18 hours 46 minutes old, late at 24 hours');
  assert.deepEqual(v.axis, ['03:00 made', 'now 21:46', 'late 03:00']);
  const none = buildBackups({ now: NOW, ops: ops([]) });
  assert.deepEqual(none.axis, []);
  assert.equal(none.ageLabel, '');
  noBadText([v.axis, v.ageLabel, none.axis]);
});

test('the four facts: free space, Disk lasts from days_until_full, Late after from the limit, Folders watched', () => {
  const settings = { backup_dir: '/srv/backups', backup_dirs_list: ['/mnt/offsite'] } as unknown as WireSettings;
  const withDisk = view({ settings, ops: { ...(ops(SEED) as unknown as Record<string, unknown>), disk_projection: { days_until_full: 19.2, disk_free_gb: 387.04 } } as unknown as WireOpsCache });
  assert.deepEqual(withDisk.stats, [
    { label: 'Free space', value: '387 GB', unit: 'on the server disk' },
    { label: 'Disk lasts', value: '19 days', unit: 'at this rate' },
    { label: 'Late after', value: '1 day' },
    { label: 'Folders watched', value: '2' },
  ]);
  // AMP numbers: 149.86 GB free reads 149.9 GB, 99.5 days reads 100 days.
  const amp = view({ ops: { ...(ops(SEED) as unknown as Record<string, unknown>), disk_projection: { days_until_full: 99.5, disk_free_gb: 149.86 } } as unknown as WireOpsCache });
  assert.equal(amp.stats[0]!.value, '149.9 GB');
  assert.equal(amp.stats[1]!.value, '100 days');
  // No projection or folder list: still four facts, each one saying it is not known. Nothing is made up.
  assert.deepEqual(view().stats.map((t) => [t.label, t.value, t.muted ?? false]), [['Free space', 'Not known', true], ['Disk lasts', 'Not known', true], ['Late after', '1 day', false], ['Folders watched', 'None', true]]);
  const one = view({ ops: { ...(ops(SEED) as unknown as Record<string, unknown>), disk_projection: { days_until_full: 1 } } as unknown as WireOpsCache });
  assert.equal(one.stats[1]!.value, '1 day');
  const under = view({ ops: { ...(ops(SEED) as unknown as Record<string, unknown>), disk_projection: { days_until_full: 0.4 } } as unknown as WireOpsCache });
  assert.equal(under.stats[1]!.value, 'Under a day');
  assert.equal(under.stats[1]!.unit, undefined);
  assert.equal(view({ ops: ops(SEED, { stale_hours: 48 }) }).stats[2]!.value, '2 days');
  assert.equal(view({ ops: ops(SEED, { stale_hours: 36 }) }).stats[2]!.value, '36 hours');
  noBadText([withDisk.stats, under.stats]);
});

test('the hero line: one short sentence per state, the facts live in the line under the meter', () => {
  assert.equal(buildBackups({ now: NOW, ops: ops([]) }).headline, 'WatchTower has not found a backup yet.');
  const amp = { ...row(31), time: undefined, mtime: Math.round(NOW / 1000) - 441.8 * 3600 };
  const v = view({ ops: ops([amp], { stale_hours: 24 }) });
  assert.equal(v.headline, 'Last backup 18 days ago. Late.');
  assert.ok(v.headline.length < 40);
  assert.equal(view({ ops: ops([row(31, { mtime: Math.round(NOW / 1000) - 600 })]) }).headline, 'Last backup 10 minutes ago.');
  assert.equal(view({ ops: ops([row(31, { mtime: Math.round(NOW / 1000) - 3600 })]) }).headline, 'Last backup 1 hour ago.');
  assert.equal(view({ ops: ops([{ path: '/x/y.zip', age_unknown: true }]) }).headline, 'Last backup time is not known.');
});

test('the picked backup tells its story as three steps with a verdict and a tag', () => {
  const p = '/srv/backups/ironvale-2026-10-31_03.00.zip';
  const checked = view();
  assert.equal(checked.pickedFolder, '/srv/backups');
  assert.deepEqual(checked.pickedSteps, { checked: true, restored: false });
  assert.equal(checked.pickedVerdict, 'Checked: every file in the archive is listed. Not test restored yet.');
  assert.deepEqual(checked.pickedTag, { text: 'Checked', tone: 'good' });
  assert.equal(checked.checkState, 'Checked today at 03:06, all files listed');
  assert.equal(checked.restoreState, 'Not yet');

  const both = view({ job: { status: 'ok', path: p } });
  assert.deepEqual(both.pickedSteps, { checked: true, restored: true });
  assert.equal(both.pickedVerdict, 'Checked and test restored.');
  assert.equal(both.restoreState, 'Unpacked into the sandbox');

  const fresh = view({ ops: ops([row(31, { verify: { status: 'none', findings: [] } })]) });
  assert.equal(fresh.pickedVerdict, 'Not checked yet, and not test restored.');
  assert.deepEqual(fresh.pickedTag, { text: 'Not checked', tone: 'neutral' });
  assert.equal(fresh.checkState, 'Not yet');

  const broken = view({ ops: ops([row(31, { verify: { status: 'broken', findings: ['truncated_or_unreadable'] } })]) });
  assert.deepEqual(broken.pickedTag, { text: "Can't open archive", tone: 'serious' });
  assert.match(broken.pickedVerdict, /^Can't open archive. It may be cut short. Make a new backup, then check that one.$/);
  assert.deepEqual(broken.pickedSteps, { checked: false, restored: false });

  const failedRestore = view({ job: { status: 'error', error: 'insufficient_disk', path: p } });
  assert.equal(failedRestore.restoreState, 'Failed');
  noBadText([checked, both, fresh, broken]);
});

test('the check word on a week card follows the check, never the word verify', () => {
  const sus = view({ ops: ops([row(31, { verify: { status: 'suspicious', findings: ['missing:level.dat'] } })]) });
  assert.equal(sus.weekDays[6].word, 'Needs a look');
  assert.equal(sus.weekDays[6].tone, 'warn');
  const none = view({ ops: ops([row(31, { verify: { status: 'none', findings: [] } })]) });
  assert.equal(none.weekDays[6].word, 'Not checked');
  assert.equal(none.weekDays[6].tone, 'mute');
  const pend = view({ ops: ops([row(31, { verify: { status: 'pending', findings: [] } })]) });
  assert.equal(pend.weekDays[6].word, 'Checking now');
});

test('day cards show the short change the board draws, the picked step keeps the full phrase', () => {
  assert.equal(dayDeltaText(1073741824 * 2.2, 1073741824 * 2), '+0.2 GB');
  assert.equal(dayDeltaText(1073741824 * 2, 1073741824 * 2.5), '-0.5 GB');
  assert.equal(dayDeltaText(1073741824, 1073741824), 'Same size');
  assert.equal(dayDeltaText(null, 5), '');
  assert.equal(view().pickedDelta, '+0.1 GB on the one before');
});

// ---- Cloud storage block ----
const CNOW = new Date('2026-10-31T21:46:00Z');
type Last = NonNullable<WireBackupsSources['sources'][number]['last']>;
const OK_LAST: Last = { state: 'ok', count: 14, newest_at: '2026-10-31T03:00:41Z', newest_size_bytes: 19757547520, checked_at: '2026-10-31T20:46:12Z' };
function cloud(over: Partial<WireBackupsSources['sources'][number]> = {}, gate = true): WireBackupsSources {
  return {
    check_enabled: gate,
    sources: [{ id: 's3', provider: 's3', label: 'Cloud storage', enabled: true, endpoint: 's3.example.com', region: 'r', bucket: 'ironvale-backups', prefix: '', has_secret: true, last: OK_LAST, ...over }],
  };
}

test('cloud row: no answer, no row', () => {
  assert.equal(cloudRow(undefined, CNOW), null);
});

test('cloud row: no source, off, or no key is not set up, with the setup link', () => {
  for (const d of [{ check_enabled: true, sources: [] } as WireBackupsSources, cloud({ enabled: false }), cloud({ has_secret: false }), cloud({ bucket: '  ' })]) {
    const r = cloudRow(d, CNOW)!;
    assert.equal(r.kind, 'not-set-up');
    assert.equal(r.tag, 'Not set up');
    assert.deepEqual(r.link, { text: 'Set up cloud backups', href: CLOUD_SETUP_HREF });
  }
});

test('cloud row: set up but the check is off links to Internet use', () => {
  const r = cloudRow(cloud({}, false), CNOW)!;
  assert.equal(r.kind, 'check-off');
  assert.deepEqual(r.link, { text: 'Turn it on in Internet use', href: '?tab=settings&panel=internet' });
});

test('cloud row: set up and on but never checked', () => {
  const r = cloudRow(cloud({ last: undefined }), CNOW)!;
  assert.equal(r.kind, 'not-checked');
  assert.equal(r.link, null);
});

test('cloud row: ok says how many, the newest, its size and when it was checked', () => {
  const r = cloudRow(cloud(), CNOW)!;
  assert.equal(r.kind, 'ok');
  assert.equal(r.tone, 'good');
  assert.deepEqual(r.lines, ['Found 14 backups in ironvale-backups.', 'Newest made 18 h ago, 18.4 GB.', 'Checked 59 min ago.']);
});

test('cloud row: one backup is singular', () => {
  assert.equal(cloudRow(cloud({ last: { ...OK_LAST, count: 1 } }), CNOW)!.lines[0], 'Found 1 backup in ironvale-backups.');
});

test('cloud row: stale names the 30 hour window the server uses', () => {
  const r = cloudRow(cloud({ last: { ...OK_LAST, state: 'stale', count: 9, newest_at: '2026-10-29T03:00:39Z' } }), CNOW)!;
  assert.equal(r.kind, 'stale');
  assert.equal(r.tone, 'needs');
  assert.equal(r.lines[1], 'The newest was made 2 days ago, 18.4 GB. That is older than the 30 hours WatchTower expects.');
});

test('cloud row: empty', () => {
  const r = cloudRow(cloud({ last: { state: 'empty', count: 0, checked_at: '2026-10-31T20:46:12Z' } }), CNOW)!;
  assert.equal(r.kind, 'empty');
  assert.equal(r.tone, 'needs');
  assert.deepEqual(r.lines, ['No backups found in ironvale-backups.', 'Checked 59 min ago.']);
});

test('cloud row: error shows the server sentence as it is, or a plain fallback', () => {
  const sentence = 'The storage refused the key. Check the key, the secret and the bucket name.';
  const r = cloudRow(cloud({ last: { state: 'error', count: 0, error: sentence, checked_at: '2026-10-31T21:40:00Z' } }), CNOW)!;
  assert.equal(r.kind, 'error');
  assert.equal(r.tone, 'serious');
  assert.equal(r.lines[0], sentence);
  assert.ok(cloudRow(cloud({ last: { state: 'error', count: 0 } }), CNOW)!.lines[0].startsWith('The storage did not answer'));
});

test('cloud row: a cut-short count says at least, stops counting once, and says nothing when the count is zero', () => {
  const r = cloudRow(cloud({ last: { ...OK_LAST, count: 2500, truncated: true } }), CNOW)!;
  assert.equal(r.lines[0], 'Found at least 2,500 backups in ironvale-backups.');
  assert.equal(r.lines.filter((l) => l.includes('2,500')).length, 2);
  assert.ok(r.lines.includes('WatchTower stopped counting at 2,500.'));
  assert.ok(!r.lines.some((l) => l.startsWith('Counted')));
  const e = cloudRow(cloud({ last: { state: 'error', count: 0, error: 'Too many.', truncated: true, checked_at: '2026-10-31T21:40:00Z' } }), CNOW)!;
  assert.ok(!e.lines.some((l) => l.startsWith('WatchTower stopped')));
});

test('cloud row: the setup link opens the Cloud storage section in Settings > Backups', () => {
  assert.equal(CLOUD_SETUP_HREF, '?tab=settings&panel=backups&focus=cloud');
  assert.ok(!CLOUD_SETUP_HREF.includes('setup'));
});

test('cloud row: a state word it does not know gets its own neutral row', () => {
  for (const state of ['sideways', undefined]) {
    const r = cloudRow(cloud({ last: { ...OK_LAST, state } }), CNOW)!;
    assert.equal(r.kind, 'unknown');
    assert.equal(r.tone, 'neutral');
    assert.equal(r.tag, 'Result not recognised');
    assert.ok(r.lines[0].endsWith('Run it again.'));
  }
  assert.equal(cloudRow(cloud({ last: undefined }), CNOW)!.kind, 'not-checked');
});

test('cloud row: no dashes or NaN in any state', () => {
  for (const last of [OK_LAST, { ...OK_LAST, state: 'stale' }, { state: 'empty', count: 0 }, { state: 'error', count: 0 }]) noBadText(cloudRow(cloud({ last }), CNOW));
});
