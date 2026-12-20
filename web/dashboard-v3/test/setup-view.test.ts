import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireOnboardingDiscoveryStatus, WireOnboardingWizard, WireOutbound } from '../src/api/wire.gen';
import { formFromSettings } from '../src/pages/settings/settingsView';
import {
  DISCOVERY_STAGES, DISCOVERY_TIMEOUT_MS, RELAUNCH_NOTE, STEPS, backupBodies, connectionChanges, connectionRows, deferRecord, discoveryReducer,
  engineChoice, finishRecord, historyBody, minutesLeft, nextBlockedReason, pauseRecord, portWarning, relaunchBody, resumeStep, reviewRows,
  shouldOpenSetup, welcomeFacts, type DiscoveryEvent, type DiscoveryState,
} from '../src/pages/setup/setupView';

const outbound = (rulebookOn = true): WireOutbound => ({
  off_copy: 'Turned off in Internet use',
  calls: [
    { name: 'modrinth-file', sends: 'A request for one mod file.', hosts: ['cdn.modrinth.com'], conf_key: 'MOD_MUTATE_ENABLED', on: false, default_on: false },
    { name: 'modrinth-lookup', sends: 'File hashes, mod ids, loader and Minecraft version of the installed mods.', hosts: ['api.modrinth.com'], conf_key: 'MODRINTH_LOOKUP', on: false, default_on: false },
    { name: 'update-check', sends: 'A request for the latest WatchTower release.', hosts: ['api.github.com'], conf_key: 'UPDATE_CHECK', on: false, default_on: false },
    { name: 'rulebook', sends: 'A request for the rulebook file.', hosts: ['djinnbanter.github.io'], conf_key: 'RULEBOOK_UPDATES', on: rulebookOn, default_on: true },
    { name: 'mod-metadata', sends: 'Version details of one mod.', hosts: ['api.modrinth.com'], conf_key: 'MOD_MUTATE_ENABLED', on: false, default_on: false },
    { name: 'player-avatars', sends: 'A request for one player head.', hosts: ['mc-heads.net'], conf_key: 'PLAYER_AVATARS', on: false, default_on: false },
  ],
});
const settings = (over: Record<string, unknown> = {}) => ({ spark_mod_loaded: true, spark_enabled: true, spark_auto_capture_on_lag: false, modrinth_auto_scan_on_mod_changes: false, rulebook_updates: true, rulebook_source: '', dashboard_port: 8787, ...over }) as never;

const finished = { saved: true, state: { completed: true, completedAt: 1000 } } as WireOnboardingWizard;

// ---------- steps ----------
test('STEPS: the board order, minutes and the two optional steps', () => {
  assert.deepEqual(STEPS.map((s) => s.id), ['welcome', 'look', 'history', 'connections', 'first-check', 'backups', 'two-step', 'review']);
  assert.deepEqual(STEPS.filter((s) => s.optional).map((s) => s.id), ['backups', 'two-step']);
  assert.equal(STEPS.reduce((m, s) => m + s.minutes, 0), 5);
});

test('minutesLeft goes down as the steps go and is zero when done', () => {
  const left = STEPS.map((_, i) => minutesLeft(i));
  assert.equal(left[0], 5);
  for (let i = 1; i < left.length; i++) assert.ok(left[i]! <= left[i - 1]!);
  assert.ok(left[7]! >= 1 && left[7]! < left[0]!);
  assert.equal(minutesLeft(8), 0);
  assert.equal(minutesLeft(99), 0);
});

// ---------- boot check ----------
test('shouldOpenSetup: owner with an unfinished or missing record opens, a finished one does not', () => {
  assert.equal(shouldOpenSetup('owner', { saved: false }, false, { open: false }).open, true);
  assert.equal(shouldOpenSetup('owner', { saved: true, state: { completed: false } }, false, { open: false }).open, true);
  assert.equal(shouldOpenSetup('owner', { saved: true, state: {} }, false, { open: false }).open, true);
  assert.equal(shouldOpenSetup('owner', finished, false, { open: false }).open, false);
});

test('shouldOpenSetup: admin and viewer never open, even with setup=1 and an unsaved record', () => {
  for (const role of ['admin', 'viewer', undefined]) {
    assert.equal(shouldOpenSetup(role, { saved: false }, false, { open: true }).open, false);
    assert.equal(shouldOpenSetup(role, undefined, false, { open: true }).open, false);
  }
});

test('shouldOpenSetup: setup=1 opens a finished owner', () => {
  assert.equal(shouldOpenSetup('owner', finished, false, { open: true }).open, true);
});

test('shouldOpenSetup: a damaged record opens with the server sentence as the notice', () => {
  const r = shouldOpenSetup('owner', { saved: false, damaged: true, message: 'The file is damaged.' }, false, { open: false });
  assert.deepEqual(r, { open: true, notice: 'The file is damaged.' });
  const blank = shouldOpenSetup('owner', { saved: false, damaged: true }, false, { open: false });
  assert.equal(blank.open, true);
  assert.ok((blank.notice ?? '').length > 10);
});

test('shouldOpenSetup: a failed read opens the desk, and waiting for the read opens nothing', () => {
  assert.equal(shouldOpenSetup('owner', undefined, true, { open: false }).open, false);
  assert.equal(shouldOpenSetup('owner', undefined, false, { open: false }).open, false);
  assert.equal(shouldOpenSetup('owner', undefined, true, { open: true }).open, true);
});

// ---------- the record ----------
test('resumeStep: a saved step, an unknown step, no record', () => {
  assert.equal(resumeStep({ stepId: 'backups' }), 'backups');
  assert.equal(resumeStep({ stepId: 'map-tour' }), 'welcome');
  assert.equal(resumeStep({ stepId: 3 }), 'welcome');
  assert.equal(resumeStep({}), 'welcome');
  assert.equal(resumeStep(undefined), 'welcome');
});

test('pauseRecord writes the v2 pause fields, keeps other keys, and never sets completedAt', () => {
  const r = pauseRecord({ baselineDays: 7, custom: 'kept' }, 'history', 555);
  assert.deepEqual(r, { baselineDays: 7, custom: 'kept', completed: false, pausedAt: 555, pauseReason: 'step', stepId: 'history' });
  assert.equal('completedAt' in r, false);
  assert.equal('completedAt' in pauseRecord({}, 'welcome', 1), false);
});

test('deferRecord only sets its own flag and never sets completedAt', () => {
  const b = deferRecord({ keep: 1 }, 'backups');
  assert.deepEqual(b, { keep: 1, backupsDeferred: true });
  const t = deferRecord(b, 'totp');
  assert.deepEqual(t, { keep: 1, backupsDeferred: true, totpDeferred: true });
  assert.equal('completedAt' in t, false);
});

test('pauseRecord keeps an old completedAt on purpose', () => {
  assert.equal(pauseRecord({ completedAt: 42 }, 'look', 9).completedAt, 42);
});

test('connectionRows: hosts come only from hosts[], and a row with no real host says where it is set', () => {
  const o = outbound();
  o.calls.find((c) => c.name === 'update-check')!.hosts = ['Set in watchtower.conf'];
  o.calls.find((c) => c.name === 'rulebook')!.hosts = ['Set in watchtower.conf', ''];
  const rows = connectionRows(o, settings(), 'owner');
  const upd = rows.find((r) => r.key === 'UPDATE_CHECK')!;
  assert.doesNotMatch(upd.sends, /Goes to/);
  assert.match(upd.sends, /set in watchtower\.conf/);
  const rb = rows.find((r) => r.key === 'RULEBOOK_UPDATES')!;
  assert.match(rb.hint, /djinnbanter\.github\.io/);
  assert.doesNotMatch(rb.hint + rb.sends, /Set in/);
  const ok = connectionRows(outbound(), settings(), 'owner').find((r) => r.key === 'UPDATE_CHECK')!;
  assert.match(ok.sends, /Goes to api\.github\.com/);
});

test('finishRecord sets completedAt to now, clears the pause, and keeps unknown keys', () => {
  const r = finishRecord({ completed: false, pauseReason: 'step', stepId: 'review', future: { a: 1 }, backupsDeferred: true }, 1_700_000_000_000);
  assert.equal(r.completed, true);
  assert.equal(r.completedAt, 1_700_000_000_000);
  assert.equal(r.pauseReason, null);
  assert.deepEqual(r.future, { a: 1 });
  assert.equal(r.backupsDeferred, true);
  assert.throws(() => finishRecord({}, 0));
  assert.throws(() => finishRecord({}, Number.NaN));
});

test('relaunch clears the saved setup and says what that pauses', () => {
  assert.deepEqual(relaunchBody(), { state: null });
  assert.match(RELAUNCH_NOTE, /rulebook/i);
});

// ---------- connections ----------
test('connectionRows: one row per conf key, rulebook ticked from the server, the rest off', () => {
  const rows = connectionRows(outbound(), settings(), 'owner');
  const keys = rows.map((r) => r.key);
  assert.equal(new Set(keys).size, keys.length);
  assert.equal(keys.filter((k) => k === 'MOD_MUTATE_ENABLED').length, 1);
  const rb = rows.find((r) => r.key === 'RULEBOOK_UPDATES')!;
  assert.equal(rb.on, true);
  assert.deepEqual(rows.filter((r) => r.on).map((r) => r.key).sort(), ['RULEBOOK_UPDATES', 'sparkEnabled']);
  assert.deepEqual(rows.filter((r) => r.on && r.group === 'internet').map((r) => r.key), ['RULEBOOK_UPDATES']);
});

test('connectionRows: the rulebook row says what, where, what is sent, safety and how to stop, with the host from the row', () => {
  const rb = connectionRows(outbound(), settings(), 'owner').find((r) => r.key === 'RULEBOOK_UPDATES')!;
  const text = [rb.name, rb.hint, rb.sends, ...rb.notes].join(' ');
  assert.match(text, /once a day/i);
  assert.match(text, /djinnbanter\.github\.io/);
  assert.match(text, /only the WatchTower version/i);
  assert.match(text, /IP address/);
  assert.match(text, /never touched|never changes/i);
  assert.match(text, /signed/);
  assert.match(text, /last good one stays/);
  assert.match(text, /roll back or pin/);
  assert.match(text, /Settings, under Rules/);
  assert.match(text, /untick this now/);
  assert.match(text, /Settings, under Internet use/);
  const other = outbound();
  other.calls.find((c) => c.name === 'rulebook')!.hosts = ['example.org'];
  const t2 = connectionRows(other, settings(), 'owner').find((r) => r.key === 'RULEBOOK_UPDATES')!;
  assert.match([t2.hint, t2.sends].join(' '), /example\.org/);
  assert.doesNotMatch([t2.hint, t2.sends].join(' '), /djinnbanter/);
});

test('connectionRows: board copy by conf key, the server text for the rest', () => {
  const rows = connectionRows(outbound(), settings(), 'owner');
  assert.equal(rows.find((r) => r.key === 'MODRINTH_LOOKUP')!.name, 'Look up mods on Modrinth');
  assert.match(rows.find((r) => r.key === 'MODRINTH_LOOKUP')!.sends, /File hashes, mod ids/);
  assert.equal(rows.find((r) => r.key === 'PLAYER_AVATARS')!.name, 'Show player skins');
  const mut = rows.find((r) => r.key === 'MOD_MUTATE_ENABLED')!;
  assert.match(mut.sends, /A request for one mod file/);
  assert.ok(mut.name.length > 3);
});

test('connectionRows: the Modrinth child follows its parent, and Spark rows need the mod', () => {
  const rows = connectionRows(outbound(), settings(), 'owner');
  const i = rows.findIndex((r) => r.key === 'MODRINTH_LOOKUP');
  assert.equal(rows[i + 1]!.key, 'modrinthAutoScanOnModChanges');
  assert.equal(rows[i + 1]!.parent, 'MODRINTH_LOOKUP');
  assert.deepEqual(rows.filter((r) => r.group === 'server').map((r) => r.key), ['sparkEnabled', 'sparkAutoCaptureOnLag']);
  const none = connectionRows(outbound(), settings({ spark_mod_loaded: false }), 'owner');
  assert.deepEqual(none.filter((r) => r.group === 'server'), []);
});

test('connectionRows: a non-owner sees every row locked with the owner line', () => {
  for (const role of ['admin', 'viewer']) {
    const rows = connectionRows(outbound(), settings(), role);
    assert.ok(rows.length > 0);
    for (const r of rows) {
      assert.equal(r.locked, true);
      assert.match(r.lockedLine, /The owner sets this/);
    }
  }
  assert.ok(connectionRows(outbound(), settings(), 'owner').every((r) => !r.locked));
  assert.deepEqual(connectionRows(undefined, settings(), 'owner').filter((r) => r.group === 'internet'), []);
});

test('connectionChanges: leaving everything gives null', () => {
  const rows = connectionRows(outbound(), settings(), 'owner');
  assert.equal(connectionChanges(rows, {}, formFromSettings(settings())), null);
  assert.equal(connectionChanges(rows, { RULEBOOK_UPDATES: true, MODRINTH_LOOKUP: false }, formFromSettings(settings())), null);
});

test('connectionChanges: unticking the rulebook sends only RULEBOOK_UPDATES false', () => {
  const rows = connectionRows(outbound(), settings(), 'owner');
  assert.deepEqual(connectionChanges(rows, { RULEBOOK_UPDATES: false }, formFromSettings(settings())), { internetUse: { RULEBOOK_UPDATES: false } });
});

test('connectionChanges: turning the rulebook on adds rulebookSource official, unless the owner chose another', () => {
  const rows = connectionRows(outbound(false), settings({ rulebook_updates: false }), 'owner');
  const form = formFromSettings(settings({ rulebook_updates: false }));
  assert.deepEqual(connectionChanges(rows, { RULEBOOK_UPDATES: true }, form), { internetUse: { RULEBOOK_UPDATES: true }, rulebookSource: 'official' });
  const custom = formFromSettings(settings({ rulebook_updates: false, rulebook_source: 'https://rules.example/' }));
  assert.deepEqual(connectionChanges(rows, { RULEBOOK_UPDATES: true }, custom), { internetUse: { RULEBOOK_UPDATES: true } });
});

test('connectionChanges: Spark and the Modrinth child go at the top level', () => {
  const rows = connectionRows(outbound(), settings(), 'owner');
  const form = formFromSettings(settings());
  assert.deepEqual(connectionChanges(rows, { sparkAutoCaptureOnLag: true }, form), { sparkAutoCaptureOnLag: true });
  assert.deepEqual(connectionChanges(rows, { MODRINTH_LOOKUP: true, modrinthAutoScanOnModChanges: true }, form), {
    internetUse: { MODRINTH_LOOKUP: true }, modrinthAutoScanOnModChanges: true,
  });
});

test('connectionChanges: turning a parent off turns its child off too', () => {
  const on = settings({ modrinth_auto_scan_on_mod_changes: true, spark_auto_capture_on_lag: true });
  const out = outbound();
  out.calls.find((c) => c.name === 'modrinth-lookup')!.on = true;
  const rows = connectionRows(out, on, 'owner');
  const body = connectionChanges(rows, { MODRINTH_LOOKUP: false, sparkEnabled: false }, formFromSettings(on));
  assert.deepEqual(body, {
    internetUse: { MODRINTH_LOOKUP: false }, modrinthAutoScanOnModChanges: false, sparkEnabled: false, sparkAutoCaptureOnLag: false,
  });
});

test('connectionChanges: a non-owner never sends anything', () => {
  const rows = connectionRows(outbound(), settings(), 'admin');
  assert.equal(connectionChanges(rows, { RULEBOOK_UPDATES: false, MODRINTH_LOOKUP: true }, formFromSettings(settings())), null);
});

// ---------- history and storage ----------
test('historyBody clamps the days to 1 to 30 and writes lookbackHours only', () => {
  assert.deepEqual(historyBody(7), { lookbackHours: 168 });
  assert.deepEqual(historyBody(1), { lookbackHours: 24 });
  assert.deepEqual(historyBody(0), { lookbackHours: 24 });
  assert.deepEqual(historyBody(99), { lookbackHours: 720 });
  assert.deepEqual(historyBody(12.9), { lookbackHours: 288 });
  assert.deepEqual(historyBody(Number.NaN), { lookbackHours: 24 });
});

test('engineChoice: only the owner can pick SQLite, and only when the server can run it', () => {
  const ok = engineChoice({ sqliteAvailable: true }, 'owner');
  assert.equal(ok.canPickSqlite, true);
  assert.equal(ok.why, '');
  const no = engineChoice({ sqliteAvailable: false, sqliteUnavailableReason: 'No native access.' }, 'owner');
  assert.equal(no.canPickSqlite, false);
  assert.match(no.why, /plain files it is/);
  assert.equal(no.detail, 'No native access.');
  const admin = engineChoice({ sqliteAvailable: true }, 'admin');
  assert.equal(admin.canPickSqlite, false);
  assert.match(admin.why, /Only the owner/);
  assert.equal(engineChoice(undefined, 'owner').canPickSqlite, false);
});

// ---------- the first check ----------
const T0 = 1_000_000;
const run = (events: Parameters<typeof discoveryReducer>[1][]): DiscoveryState => events.reduce(discoveryReducer, { phase: 'idle' } as DiscoveryState);
const running = (stage: string): WireOnboardingDiscoveryStatus => ({ running: true, stage });

test('DISCOVERY_STAGES: the board seven, keyed by the Java stage ids', () => {
  assert.deepEqual(DISCOVERY_STAGES.map((s) => s.id), ['window', 'collect', 'analyze', 'enrich', 'write', 'finalize', 'done']);
  assert.equal(DISCOVERY_STAGES[0]!.label, 'Determine time window');
  assert.equal(DISCOVERY_STAGES[6]!.label, 'Finish setup');
});

test('discovery: start, accepted, polls walk the stages, success carries the counts', () => {
  let s = run([{ type: 'start' }]);
  assert.equal(s.phase, 'starting');
  s = discoveryReducer(s, { type: 'start-reply', status: 202, now: T0 });
  assert.equal(s.phase, 'running');
  s = discoveryReducer(s, { type: 'poll', reply: running('analyze'), now: T0 + 400 });
  assert.equal(s.phase === 'running' && s.stageIndex, 2);
  s = discoveryReducer(s, { type: 'poll', reply: { running: false, success: true, counts: { logs: 12, crashes: 3, jars: 146, active_issues: 3 } }, now: T0 + 6000 });
  assert.deepEqual(s, { phase: 'done', counts: { logs: 12, crashes: 3, jars: 146, issues: 3 } });
});

test('discovery: 409 joins the poll as if it had started', () => {
  const s = run([{ type: 'start' }, { type: 'start-reply', status: 409, now: T0 }]);
  assert.equal(s.phase, 'running');
});

test('discovery: another start reply is a failure with a sentence', () => {
  const s = run([{ type: 'start' }, { type: 'start-reply', status: 503, now: T0 }]);
  assert.equal(s.phase, 'failed');
  assert.ok(s.phase === 'failed' && s.message.length > 10);
});

test('discovery: success false fails with the server message', () => {
  let s = run([{ type: 'start' }, { type: 'start-reply', status: 202, now: T0 }, { type: 'poll', reply: running('analyze'), now: T0 + 400 }]);
  s = discoveryReducer(s, { type: 'poll', reply: { running: false, success: false, message: 'Disk full.' }, now: T0 + 800 });
  assert.deepEqual(s, { phase: 'failed', message: 'Disk full.', stageIndex: 2 });
  const blank = discoveryReducer({ phase: 'running', stageIndex: 1, fails: 0, startedAt: T0 }, { type: 'poll', reply: { running: false, success: false }, now: T0 + 1 });
  assert.equal(blank.phase === 'failed' && blank.message.length > 10, true);
});

test('discovery: a status that is not running and has no verdict keeps waiting', () => {
  const s = run([{ type: 'start' }, { type: 'start-reply', status: 202, now: T0 }, { type: 'poll', reply: { running: false }, now: T0 + 400 }]);
  assert.equal(s.phase, 'running');
});

test('discovery: three failed polls in a row fail, a good poll in between resets the count', () => {
  const base = run([{ type: 'start' }, { type: 'start-reply', status: 202, now: T0 }]);
  const two: DiscoveryEvent[] = [{ type: 'poll-failed', now: T0 + 1 }, { type: 'poll-failed', now: T0 + 2 }];
  let s = two.reduce(discoveryReducer, base);
  assert.equal(s.phase, 'running');
  s = discoveryReducer(s, { type: 'poll-failed', now: T0 + 3 });
  assert.equal(s.phase, 'failed');
  let t = two.reduce(discoveryReducer, base);
  t = discoveryReducer(t, { type: 'poll', reply: running('collect'), now: T0 + 4 });
  t = ([{ type: 'poll-failed', now: T0 + 5 }, { type: 'poll-failed', now: T0 + 6 }] as DiscoveryEvent[]).reduce(discoveryReducer, t);
  assert.equal(t.phase, 'running');
});

test('discovery: 120 seconds without a verdict fails, on a tick or on a poll', () => {
  const base = run([{ type: 'start' }, { type: 'start-reply', status: 202, now: T0 }]);
  assert.equal(DISCOVERY_TIMEOUT_MS, 120_000);
  assert.equal(discoveryReducer(base, { type: 'tick', now: T0 + 119_999 }).phase, 'running');
  assert.equal(discoveryReducer(base, { type: 'tick', now: T0 + 120_000 }).phase, 'failed');
  assert.equal(discoveryReducer(base, { type: 'poll', reply: running('write'), now: T0 + 130_000 }).phase, 'failed');
});

test('discovery: try again after a failure, and nothing starts while running', () => {
  const failed = run([{ type: 'start' }, { type: 'start-reply', status: 500, now: T0 }]);
  assert.equal(discoveryReducer(failed, { type: 'start' }).phase, 'starting');
  const live = run([{ type: 'start' }, { type: 'start-reply', status: 202, now: T0 }]);
  assert.equal(discoveryReducer(live, { type: 'start' }), live);
  assert.deepEqual(discoveryReducer(live, { type: 'reset' }), { phase: 'idle' });
});

// ---------- backups (M3: only what 1.0.0 has) ----------
test('backupBodies: the v2 bodies for folder, none, and a script', () => {
  assert.deepEqual(backupBodies.folder('  backups/main '), { dirs: { dirs: ['backups/main'] }, external: { trackingEnabled: true, trackingMode: 'off' } });
  assert.equal(backupBodies.folder('   '), null);
  assert.deepEqual(backupBodies.none(), { trackingEnabled: false, trackingMode: 'off' });
  assert.deepEqual(backupBodies.other(false, false, ''), { trackingEnabled: true, generateWebhookToken: true, backupSuppressLocalMissing: true, trackingMode: 'webhook' });
  assert.deepEqual(backupBodies.other(true, false, ' /srv/backups/last-ok '), { trackingEnabled: true, backupSuppressLocalMissing: true, backupExternalMarker: '/srv/backups/last-ok', trackingMode: 'both' });
  assert.equal(backupBodies.other(true, true, '').generateWebhookToken, true);
});

test('the setup module offers no host panel, OneDrive, Dropbox, Azure or Google Drive choice', () => {
  for (const f of ['setupView.ts', 'setupCopy.ts']) {
    const src = readFileSync(new URL(`../src/pages/setup/${f}`, import.meta.url), 'utf8');
    assert.doesNotMatch(src, /pterodactyl|pelican|crafty|onedrive|dropbox|azure|google drive|\bAMP\b/i, f);
  }
});

// ---------- gates ----------
const gate = (over: Record<string, unknown> = {}) => ({
  discovery: { phase: 'idle' } as DiscoveryState, connectionsReady: true,
  backup: { chosen: false, saved: false, busy: false }, tfa: { on: false, codesSaved: false }, ...over,
}) as Parameters<typeof nextBlockedReason>[1];

test('nextBlockedReason: the board reason lines, and none when the step can go on', () => {
  assert.equal(nextBlockedReason('welcome', gate()), '');
  assert.equal(nextBlockedReason('first-check', gate()), 'Run the first check to carry on.');
  assert.match(nextBlockedReason('first-check', gate({ discovery: { phase: 'running', stageIndex: 0, fails: 0, startedAt: 0 } })), /Working on it/);
  assert.equal(nextBlockedReason('first-check', gate({ discovery: { phase: 'done', counts: { logs: 1, crashes: 0, jars: 1, issues: 0 } } })), '');
  assert.equal(nextBlockedReason('backups', gate()), 'Pick one, or set it up later.');
  assert.equal(nextBlockedReason('backups', gate({ backup: { chosen: true, saved: false, busy: false } })), 'Finish connecting to carry on.');
  assert.match(nextBlockedReason('backups', gate({ backup: { chosen: true, saved: false, busy: true } })), /Checking/);
  assert.equal(nextBlockedReason('backups', gate({ backup: { chosen: true, saved: true, busy: false } })), '');
  assert.equal(nextBlockedReason('two-step', gate()), 'Set it up, or skip it for now.');
  assert.equal(nextBlockedReason('two-step', gate({ tfa: { on: true, codesSaved: false } })), 'Tick the box once your codes are saved.');
  assert.equal(nextBlockedReason('two-step', gate({ tfa: { on: true, codesSaved: true } })), '');
  assert.match(nextBlockedReason('connections', gate({ connectionsReady: false })), /Loading/);
  assert.equal(nextBlockedReason('connections', gate()), '');
});

// ---------- welcome, port, review ----------
test('welcomeFacts: five facts from three reads, with fallbacks', () => {
  const f = welcomeFacts({ running_mod_count: 146 } as never, { minecraft: '1.21.1', loader: 'NeoForge', loader_version: '21.1.233', java: '21' } as never, { hostname: 'box' } as never);
  assert.deepEqual(f, [
    { k: 'Server', v: 'box' }, { k: 'Minecraft', v: '1.21.1' }, { k: 'Loader', v: 'NeoForge 21.1.233' }, { k: 'Mods', v: '146 mods' }, { k: 'Java', v: '21' },
  ]);
  const g = welcomeFacts({ running_mod_count: 1 } as never, { minecraft: '1.21.1', loader: 'NeoForge', java: '21' } as never, { hostname: 'box' } as never);
  assert.equal(g[0]!.v, 'box');
  assert.equal(g[2]!.v, 'NeoForge');
  assert.equal(g[3]!.v, '1 mod');
  assert.equal(welcomeFacts({ server_name: 'ghost' } as never, undefined, undefined)[0]!.v, 'Not known yet', 'no Java route sends server_name');
  const empty = welcomeFacts(undefined, undefined, undefined);
  assert.equal(empty.length, 5);
  assert.ok(empty.every((x) => x.v === 'Not known yet'));
});

test('portWarning wraps the bind warning with the port from settings', () => {
  const w = portWarning({ bind_exposed: true } as never, { dashboard_port: 8787 } as never);
  assert.equal(w.show, true);
  assert.match(w.detail, /Port 8787/);
  assert.match(w.detail, /SSH tunnel/);
  assert.equal(w.wikiSlug, 'Security-and-Access');
  assert.equal(portWarning({ bind_exposed: false } as never, {} as never).show, false);
  assert.match(portWarning({ bind_exposed: true } as never, {} as never).detail, /The dashboard port/);
});

const choices = (over: Record<string, unknown> = {}) => ({
  theme: 'dark', accent: 'amber', timeLabel: 'Europe/London', days: 7, engine: 'json', issues: 3, sparkLoaded: true, sparkOn: true, sparkAuto: false,
  internet: ['Rulebook updates'], backup: 'Folder backups/ironvale', tfa: true, codes: 8, ...over,
}) as Parameters<typeof reviewRows>[1];

test('reviewRows: eight rows in board order with the edit target', () => {
  const rows = reviewRows({}, choices());
  assert.deepEqual(rows.map((r) => r.k), ['Where it runs', 'Look', 'First check', 'Records', 'On this server', 'Over the internet', 'Backups', 'Two-step sign-in']);
  assert.equal(rows[1]!.v, 'Dark theme, lantern amber accent, times in Europe/London');
  assert.equal(rows[1]!.step, 'look');
  assert.equal(rows[2]!.v, 'Read the last 7 days, and found 3 things worth a look');
  assert.equal(rows[3]!.v, 'Plain files');
  assert.equal(rows[0]!.v, 'Not found');
  assert.equal(rows[0]!.step, 'welcome');
  assert.equal(rows[4]!.v, 'Spark profiles on');
  assert.equal(rows[5]!.v, 'Rulebook updates');
  assert.equal(rows[6]!.v, 'Folder backups/ironvale');
  assert.equal(rows[7]!.v, 'On, with 8 recovery codes saved');
  assert.ok(rows.every((r) => !r.later));
  assert.equal(rows[7]!.step, 'two-step');
});

test('reviewRows: the board empty texts and Later tags', () => {
  const rows = reviewRows({ baselineDays: 1 }, choices({ days: undefined, engine: 'sqlite', issues: null, sparkLoaded: false, internet: [], backup: '', tfa: false, theme: 'system' }));
  assert.equal(rows[1]!.v, 'Match my computer theme, lantern amber accent, times in Europe/London');
  assert.equal(rows[2]!.v, 'Read the last day');
  assert.equal(rows[3]!.v, 'SQLite database, from the next restart');
  assert.equal(rows[4]!.v, 'Spark isn’t installed');
  assert.equal(rows[5]!.v, 'Nothing. Every connection is off');
  assert.equal(rows[6]!.v, 'Not set up yet');
  assert.equal(rows[6]!.later, true);
  assert.equal(rows[7]!.v, 'Off for now');
  assert.equal(rows[7]!.later, true);
  assert.equal(reviewRows({}, choices({ sparkOn: false })).at(4)!.v, 'Spark profiles off');
  assert.equal(reviewRows({}, choices({ sparkAuto: true })).at(4)!.v, 'Spark profiles on, taken when lag lasts');
});

// ---------- copy hygiene ----------
test('setupCopy and setupView have no em or en dashes', () => {
  for (const f of ['setupCopy.ts', 'setupView.ts']) {
    const src = readFileSync(new URL(`../src/pages/setup/${f}`, import.meta.url), 'utf8');
    assert.equal(/[\u2013\u2014]/.test(src), false, f);
  }
  const self = readFileSync(new URL(import.meta.url), 'utf8');
  assert.equal(/[\u2013\u2014]/.test(self), false);
});

test('reviewRows: SQLite says next restart only when the server is not on it yet (browser walk, 12 Dec)', () => {
  assert.equal(reviewRows({}, choices({ engine: 'sqlite', engineNow: 'sqlite' })).at(3)!.v, 'SQLite database');
  assert.equal(reviewRows({}, choices({ engine: 'sqlite', engineNow: 'json' })).at(3)!.v, 'SQLite database, from the next restart');
  assert.equal(reviewRows({}, choices({ engine: 'json', engineNow: 'json' })).at(3)!.v, 'Plain files');
});

test('connectionRows: the cloud backup check has a plain name, never the raw call id (browser walk, 12 Dec)', () => {
  const o = { calls: [{ name: 'backup-s3', sends: 'A signed request that lists the files in your backup bucket.', hosts: [], conf_key: 'BACKUP_CLOUD_CHECK_ENABLED', on: true, default_on: false }] };
  const row = connectionRows(o as never, {} as never, 'owner').find((r) => r.key === 'BACKUP_CLOUD_CHECK_ENABLED')!;
  assert.equal(row.name, 'Check backups in cloud storage');
  assert.doesNotMatch(row.name, /backup-s3/);
});
