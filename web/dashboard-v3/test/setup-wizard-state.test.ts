import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { ConnectionRow } from '../src/pages/setup/setupView';
import {
  canJump, customDays, daysFromSettings, engineWriteNeeded, footerModel, historyReason, lookbackPreset, previewPalette, progressLabel, progressPercent, railStates,
  checkFailHead, railProgress, railSubs, rowDisabled, rowOn, shouldPostPause, connectionsReadiness, queueWrite, timeLeftLabel, togglePick,
} from '../src/pages/setup/wizardState';

const row = (over: Partial<ConnectionRow>): ConnectionRow => ({
  key: 'X', kind: 'internet', group: 'internet', name: 'x', hint: '', sends: '', notes: [], on: false, locked: false, lockedLine: '', ...over,
});

test('railStates: done before, current at, locked after', () => {
  const r = railStates(2, {});
  assert.deepEqual(r.map((s) => s.state), ['done', 'done', 'current', 'locked', 'locked', 'locked', 'locked', 'locked']);
  assert.equal(r.length, 8);
});

test('railStates: a skipped optional step reads as skipped once passed', () => {
  const r = railStates(7, { backups: true, totp: true });
  assert.equal(r[5]!.skipped, true);
  assert.equal(r[6]!.skipped, true);
  assert.equal(r[4]!.skipped, false);
  assert.equal(railStates(5, { backups: true, totp: true })[5]!.skipped, false);
});

test('canJump only goes back to a finished step', () => {
  assert.equal(canJump(0, 3), true);
  assert.equal(canJump(2, 3), true);
  assert.equal(canJump(3, 3), false);
  assert.equal(canJump(4, 3), false);
  assert.equal(canJump(-1, 3), false);
});

test('progress labels and bar', () => {
  assert.equal(progressLabel(0), 'Step 1 of 8');
  assert.equal(progressLabel(7), 'Step 8 of 8');
  assert.equal(progressPercent(0), 0);
  assert.equal(progressPercent(4), 50);
  assert.equal(timeLeftLabel(0), 'About 5 minutes left');
  assert.equal(timeLeftLabel(7), 'About a minute left');
});

test('footerModel: Back is hidden on step one, labels follow the board', () => {
  assert.deepEqual(footerModel(0, ''), { showBack: false, nextLabel: 'Start setup', blocked: false, reason: '' });
  assert.deepEqual(footerModel(1, ''), { showBack: true, nextLabel: 'Continue', blocked: false, reason: '' });
  assert.equal(footerModel(7, '').nextLabel, 'Finish setup');
  const b = footerModel(3, 'Loading your settings…');
  assert.equal(b.blocked, true);
  assert.equal(b.reason, 'Loading your settings…');
});

test('customDays: whole days from 1 to 30, anything else is null', () => {
  assert.equal(customDays('12'), 12);
  assert.equal(customDays(' 30 '), 30);
  assert.equal(customDays('1'), 1);
  assert.equal(customDays('0'), null);
  assert.equal(customDays('31'), null);
  assert.equal(customDays('2.5'), null);
  assert.equal(customDays(''), null);
  assert.equal(customDays('abc'), null);
});

test('lookbackPreset: 1, 7 and 30 are presets, anything else is your own', () => {
  assert.equal(lookbackPreset(1), 1);
  assert.equal(lookbackPreset(7), 7);
  assert.equal(lookbackPreset(30), 30);
  assert.equal(lookbackPreset(12), null);
});

test('daysFromSettings reads lookback_hours, clamps, and falls back to one day', () => {
  assert.equal(daysFromSettings({ lookback_hours: 168 }), 7);
  assert.equal(daysFromSettings({ lookback_hours: 24 }), 1);
  assert.equal(daysFromSettings({ lookback_hours: 6 }), 1);
  assert.equal(daysFromSettings({ lookback_hours: 24 * 90 }), 30);
  assert.equal(daysFromSettings({}), 1);
  assert.equal(daysFromSettings(undefined), 1);
});

test('engineWriteNeeded: only when SQLite is picked, allowed, and not already the engine', () => {
  assert.equal(engineWriteNeeded('sqlite', 'json', true), true);
  assert.equal(engineWriteNeeded('sqlite', 'sqlite', true), false);
  assert.equal(engineWriteNeeded('sqlite', 'json', false), false);
  assert.equal(engineWriteNeeded('json', 'json', true), false);
  assert.equal(engineWriteNeeded('json', 'sqlite', true), false);
});

test('rowOn, rowDisabled and togglePick: a child waits for its parent', () => {
  const rows = [row({ key: 'MODRINTH_LOOKUP', on: false }), row({ key: 'child', kind: 'setting', parent: 'MODRINTH_LOOKUP', on: true })];
  assert.equal(rowOn(rows, {}, rows[0]!), false);
  assert.equal(rowOn(rows, {}, rows[1]!), false);
  assert.equal(rowDisabled(rows, {}, rows[1]!), true);
  assert.equal(rowDisabled(rows, {}, rows[0]!), false);
  const p = togglePick(rows, {}, rows[0]!);
  assert.deepEqual(p, { MODRINTH_LOOKUP: true });
  assert.equal(rowOn(rows, p, rows[1]!), true);
  assert.equal(rowDisabled(rows, p, rows[1]!), false);
  const off = togglePick(rows, p, rows[0]!);
  assert.equal(rowOn(rows, off, rows[1]!), false);
});

test('togglePick does nothing on a locked row or a child with its parent off', () => {
  const rows = [row({ key: 'A', locked: true }), row({ key: 'B', parent: 'A' })];
  assert.deepEqual(togglePick(rows, {}, rows[0]!), {});
  const free = [row({ key: 'P' }), row({ key: 'C', parent: 'P' })];
  assert.deepEqual(togglePick(free, {}, free[1]!), {});
});

test('previewPalette follows the theme and the accent, and system follows the computer', () => {
  assert.equal(previewPalette('dark', 'amber', false).bg, '#121214');
  assert.equal(previewPalette('light', 'teal', false).accent, '#2DD4BF');
  assert.equal(previewPalette('system', 'amber', true).bg, previewPalette('light', 'amber', false).bg);
  assert.equal(previewPalette('system', 'amber', false).bg, previewPalette('dark', 'amber', false).bg);
  assert.equal(previewPalette('nope', 'nope', false).bg, previewPalette('dark', 'amber', false).bg);
});

test('historyReason: a bad own number blocks Continue with its own sentence', () => {
  assert.equal(historyReason(true, ''), 'Type a whole number of days from 1 to 30.');
  assert.equal(footerModel(2, historyReason(true, '')).blocked, true);
  assert.equal(historyReason(false, ''), '');
  assert.equal(footerModel(2, historyReason(false, '')).blocked, false);
});

test('shouldPostPause: no pause record is posted after a failed read of the saved record', () => {
  assert.equal(shouldPostPause(true), false);
  assert.equal(shouldPostPause(false), true);
});

// ---------- Task 4b: first check, backups, two-step, review, finish ----------

import {
  backupSummary, s3Requests, discoveryPatch, doneBadge, finishBody, issuesCount, laterNames, laterNote, rowsWithCodes, s3Body, s3Outcome, s3Problem, tfaGate, webhookAddress,
  type S3Form,
} from '../src/pages/setup/wizardState';
import { deferRecord, finishRecord, pauseRecord, reviewRows, type DiscoveryState } from '../src/pages/setup/setupView';

const form = (over: Partial<S3Form> = {}): S3Form => ({ endpoint: 's3.example.com', region: '', bucket: 'my-backups', prefix: '', accessKey: 'AK', secretKey: 'SK', ...over });

test('finishBody is the only record that carries completedAt; pause and defer never do', () => {
  assert.equal('completedAt' in pauseRecord({}, 'review', 5), false);
  assert.equal('completedAt' in deferRecord(pauseRecord({}, 'backups', 5), 'backups'), false);
  assert.equal('completedAt' in deferRecord({}, 'totp'), false);
  const b = finishBody({ stepId: 'review' }, 1234) as { state: Record<string, unknown> };
  assert.equal(b.state.completedAt, 1234);
  assert.equal(b.state.completed, true);
  assert.deepEqual(b, { state: finishRecord({ stepId: 'review' }, 1234) });
  assert.throws(() => finishBody({}, 0));
});

test('discoveryPatch saves discovery ok only when the check is done', () => {
  const done: DiscoveryState = { phase: 'done', counts: { logs: 1, crashes: 0, jars: 2, issues: 3 } };
  assert.deepEqual(discoveryPatch(done), { discovery: 'ok' });
  assert.deepEqual(discoveryPatch({ phase: 'idle' }), {});
  assert.deepEqual(discoveryPatch({ phase: 'failed', message: 'x' }), {});
  assert.equal(issuesCount(done), 3);
  assert.equal(issuesCount({ phase: 'idle' }), null);
});

test('s3Problem asks for what is missing and rejects an address with a scheme or a slash', () => {
  assert.equal(s3Problem(form(), false), '');
  assert.match(s3Problem(form({ bucket: ' ' }), false), /bucket/);
  assert.match(s3Problem(form({ endpoint: 'https://s3.example.com' }), false), /no https:\/\//);
  assert.match(s3Problem(form({ endpoint: 's3.example.com/x' }), false), /no slashes/);
  assert.match(s3Problem(form({ accessKey: '', secretKey: '' }), false), /key/);
  assert.equal(s3Problem(form({ accessKey: '', secretKey: '' }), true), '');
});

test('s3Body sends only what was typed and never an empty key', () => {
  assert.deepEqual(s3Body(form({ prefix: ' world/ ', region: 'eu-west-2' })), {
    enabled: true, endpoint: 's3.example.com', region: 'eu-west-2', bucket: 'my-backups', prefix: 'world/', access_key: 'AK', secret_key: 'SK',
  });
  const kept = s3Body(form({ accessKey: '', secretKey: '' }));
  assert.equal('access_key' in kept, false);
  assert.equal('secret_key' in kept, false);
});

test('s3Outcome reads the check reply in plain words', () => {
  assert.equal(s3Outcome({ ran: true, results: [{ state: 'ok', count: 14 }] }).ok, true);
  assert.match(s3Outcome({ ran: true, results: [{ state: 'ok', count: 14 }] }).text, /14 backups/);
  assert.match(s3Outcome({ ran: true, results: [{ state: 'ok', count: 1 }] }).text, /1 backup\b/);
  const bad = s3Outcome({ ran: true, results: [{ state: 'error', error: 'The storage turned the keys down.' }] });
  assert.equal(bad.ok, false);
  assert.equal(bad.text, 'The storage turned the keys down.');
  assert.equal(s3Outcome({ ran: false, results: [] }).ok, false);
  assert.equal(s3Outcome(undefined).ok, false);
});

test('webhookAddress drops a trailing slash and adds the heartbeat path', () => {
  assert.equal(webhookAddress('http://127.0.0.1:8787/'), 'http://127.0.0.1:8787/api/backups/heartbeat');
});

test('backupSummary says what was saved', () => {
  assert.equal(backupSummary('folder', ' /srv/backups '), 'Folder: /srv/backups');
  assert.equal(backupSummary('s3', 'my-backups'), 'S3-style storage, bucket my-backups');
  assert.equal(backupSummary('other', ''), 'Reported by a script');
  assert.equal(backupSummary('none', ''), 'Not tracked');
});

test('tfaGate: free when already enrolled, else on after the codes and open once they are ticked', () => {
  assert.deepEqual(tfaGate(true, 'none'), { on: true, codesSaved: true });
  assert.deepEqual(tfaGate(false, 'none'), { on: false, codesSaved: false });
  assert.deepEqual(tfaGate(false, 'shown'), { on: true, codesSaved: false });
  assert.deepEqual(tfaGate(false, 'saved'), { on: true, codesSaved: true });
});

test('laterNames and laterNote name the steps that were put off', () => {
  const rows = reviewRows({}, {
    theme: 'dark', accent: 'amber', timeLabel: 'UTC', days: 1, engine: 'json', issues: 2, sparkLoaded: false, sparkOn: false, sparkAuto: false, internet: [], backup: '', tfa: false, codes: 0,
  });
  assert.deepEqual(laterNames(rows), ['backups', 'two-step sign-in']);
  assert.equal(laterNote(['backups', 'two-step sign-in']), 'You skipped backups and two-step sign-in. A reminder stays on Overview until you set them up or dismiss it.');
  assert.equal(laterNote(['backups']), 'You skipped backups. A reminder stays on Overview until you set it up or dismiss it.');
  assert.equal(laterNote([]), '');
});

test('rowsWithCodes does not claim saved codes for an account that was already enrolled', () => {
  const rows = reviewRows({}, {
    theme: 'dark', accent: 'amber', timeLabel: 'UTC', days: 1, engine: 'json', issues: null, sparkLoaded: false, sparkOn: false, sparkAuto: false, internet: [], backup: 'x', tfa: true, codes: 0,
  });
  assert.equal(rowsWithCodes(rows, 0)[7]!.v, 'On');
  assert.equal(rowsWithCodes(rows, 8)[7]!.v, rows[7]!.v);
});

test('doneBadge counts what the first check found', () => {
  assert.equal(doneBadge(null), '');
  assert.equal(doneBadge(0), '');
  assert.equal(doneBadge(1), '1 thing from the first check is waiting');
  assert.equal(doneBadge(3), '3 things from the first check are waiting');
});

test('s3Requests saves the storage details first, then turns the check on, then checks', () => {
  const r = s3Requests(form());
  assert.deepEqual(r.map((x) => x.method + ' ' + x.path), ['PUT /api/backups/sources', 'POST /api/settings', 'POST /api/backups/sources/check']);
  assert.deepEqual(r[1]!.body, { internetUse: { BACKUP_CLOUD_CHECK_ENABLED: true } });
});

// ---------- rail sub labels and the finished rail (board DeskSetup subFor) ----------

const facts = { theme: 'dark', accent: 'amber', days: 7, engine: 'json' as const, internetOn: 2, issues: 3, backup: 'Folder: backups/ironvale', tfa: true };

test('railSubs: steps not reached yet show Optional on the two optional steps only', () => {
  const s = railSubs(0, false, {}, facts);
  assert.deepEqual(s.map((x) => x.text), ['', '', '', '', '', 'Optional', 'Optional', '']);
  assert.ok(s.every((x) => !x.warn));
});

test('railSubs: finished steps say what was picked, from what the wizard knows', () => {
  const s = railSubs(5, false, {}, facts);
  assert.equal(s[0]!.text, '');
  assert.equal(s[1]!.text, 'Dark · Lantern amber');
  assert.equal(s[2]!.text, '7 days · Plain files');
  assert.equal(s[3]!.text, '2 turned on');
  assert.equal(s[4]!.text, '3 things to look at');
  assert.equal(s[5]!.text, 'Optional');
});

test('railSubs: singular and empty wording', () => {
  const s = railSubs(5, false, {}, { ...facts, days: 1, engine: 'sqlite', internetOn: 0, issues: 1 });
  assert.equal(s[2]!.text, '1 day · SQLite database');
  assert.equal(s[3]!.text, 'Nothing online');
  assert.equal(s[4]!.text, '1 thing to look at');
  assert.equal(railSubs(5, false, {}, { ...facts, issues: 0 })[4]!.text, 'Nothing to look at');
  assert.equal(railSubs(5, false, {}, { ...facts, issues: null })[4]!.text, '');
});

test('railSubs: a passed optional step shows its result, or a warning when it was put off', () => {
  const ok = railSubs(7, false, {}, facts);
  assert.equal(ok[5]!.text, 'Folder: backups/ironvale');
  assert.equal(ok[6]!.text, 'On');
  assert.equal(ok[5]!.warn, false);
  const off = railSubs(7, false, { backups: true, totp: true }, { ...facts, backup: '', tfa: false });
  assert.deepEqual([off[5]!.text, off[5]!.warn], ['Set up later', true]);
  assert.deepEqual([off[6]!.text, off[6]!.warn], ['Skipped for now', true]);
});

test('railSubs: on the done screen every step reads as passed', () => {
  const s = railSubs(8, true, { totp: true }, { ...facts, tfa: false });
  assert.equal(s[1]!.text, 'Dark · Lantern amber');
  assert.equal(s[5]!.text, 'Folder: backups/ironvale');
  assert.deepEqual([s[6]!.text, s[6]!.warn], ['Skipped for now', true]);
  assert.equal(s[7]!.text, '');
});

test('railProgress: finished reads Setup finished, All done and a full bar', () => {
  assert.deepEqual(railProgress(3, false), { label: 'Step 4 of 8', time: 'About 4 minutes left', percent: 38, finished: false });
  assert.deepEqual(railProgress(8, true), { label: 'Setup finished', time: 'All done', percent: 100, finished: true });
});

test('checkFailHead names the stage it stopped in, and falls back without one', () => {
  assert.equal(checkFailHead(2), 'The first check stopped while it was analysing server health.');
  assert.equal(checkFailHead(undefined), 'The first check stopped.');
  assert.equal(checkFailHead(99), 'The first check stopped.');
});

test('connectionsReadiness: Continue is never stuck loading when either read failed', () => {
  const some = {};
  assert.equal(connectionsReadiness(false, undefined, undefined, false, false), true, 'not the owner: nothing to wait for');
  assert.equal(connectionsReadiness(true, undefined, undefined, false, false), false, 'still loading');
  assert.equal(connectionsReadiness(true, some, undefined, false, false), false, 'settings still loading');
  assert.equal(connectionsReadiness(true, some, some, false, false), true);
  assert.equal(connectionsReadiness(true, undefined, undefined, true, false), true, 'outbound failed');
  assert.equal(connectionsReadiness(true, some, undefined, false, true), true, 'settings failed, outbound answered');
});

test('queueWrite: the finish write runs only after every earlier pause write has settled', async () => {
  const log: string[] = [];
  let release: () => void = () => {};
  const slow = () => new Promise<void>((res) => { release = () => { log.push('pause done'); res(); }; });
  let tail = queueWrite(Promise.resolve(), () => { log.push('pause start'); return slow(); });
  const finishRan = tail.then(() => log.push('finish'));
  await Promise.resolve();
  assert.deepEqual(log, ['pause start'], 'finish has not run while the pause is in flight');
  release();
  await finishRan;
  assert.deepEqual(log, ['pause start', 'pause done', 'finish']);
  tail = queueWrite(Promise.resolve(), () => Promise.reject(new Error('boom')));
  await tail;
  assert.ok(true, 'a failed pause write does not reject the chain');
});

test('queueWrite: two pauses run in the order they were made', async () => {
  const log: string[] = [];
  let tail = queueWrite(Promise.resolve(), async () => { await new Promise((r) => setTimeout(r, 5)); log.push('a'); });
  tail = queueWrite(tail, async () => { log.push('b'); });
  await tail;
  assert.deepEqual(log, ['a', 'b']);
});
