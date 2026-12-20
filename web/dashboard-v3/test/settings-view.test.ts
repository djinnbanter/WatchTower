import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { WireOutbound, WireSettings, WireStorage } from '../src/api/wire.gen';
import { FIELDS, fieldsFor } from '../src/pages/settings/fields';
import {
  EDITABLE_KEYS, ONLY_OWNER_CHANGE, SAVE_FAILED, SETTINGS_TILES, aboutView, bindWarning, cpuDisplayChoice, diffForm,
  fieldDisabled, formFromSettings, internetRows, internetView, panelAccess, settingsPageModel, settingsWriteError,
  storageView, tileSummary, toSettingsWritePayload, validateField, withRulebookSource,
} from '../src/pages/settings/settingsView';
import { settingsParams } from '../src/app/pages';

const full = {
  update_check: true, metrics_context_banner: false, cpu_display: 'panel', tps_warn: 19, mspt_warn: 45, ops_poll_sec: 30, ops_log_scan_sec: 30,
  baseline_auto_capture: true, baseline_regression_threshold_pct: 12, spark_enabled: true, spark_auto_capture_on_lag: true,
  spark_auto_capture_window_sec: 60, spark_auto_capture_cooldown_sec: 1200, modrinth_lookup: true, modrinth_auto_scan_on_mod_changes: true,
  rulebook_updates: false, disk_warn_pct: 90, disk_fill_warn_days: 10, disk_io_latency_warn_ms: 40, chunk_write_pressure_enabled: true,
  chunk_write_growth_chunks: 50, chunk_write_sustained_scans: 4, backup_stale_hours: 30, report_retention_days: 60, report_retention_count: 20,
  issue_keep_resolved_days: 90, hostname: 'ironvale-mc', dashboard_port: 8787, lookback_hours: 24, backup_dir: '/srv/backups', backup_dirs: '',
} as unknown as WireSettings;

const CAMEL: Record<string, string> = {
  update_check: 'updateCheck', metrics_context_banner: 'metricsContextBanner', cpu_display: 'cpuDisplay', tps_warn: 'tpsWarn',
  mspt_warn: 'msptWarn', ops_poll_sec: 'opsPollSec', ops_log_scan_sec: 'opsLogScanSec', baseline_auto_capture: 'baselineAutoCapture',
  baseline_regression_threshold_pct: 'baselineRegressionThresholdPct', spark_enabled: 'sparkEnabled', spark_auto_capture_on_lag: 'sparkAutoCaptureOnLag',
  spark_auto_capture_window_sec: 'sparkAutoCaptureWindowSec', spark_auto_capture_cooldown_sec: 'sparkAutoCaptureCooldownSec',
  modrinth_auto_scan_on_mod_changes: 'modrinthAutoScanOnModChanges', rulebook_updates: 'rulebookUpdates',
  disk_warn_pct: 'diskWarnPct', disk_fill_warn_days: 'diskFillWarnDays', disk_io_latency_warn_ms: 'diskIoLatencyWarnMs',
  chunk_write_pressure_enabled: 'chunkWritePressureEnabled', chunk_write_growth_chunks: 'chunkWriteGrowthChunks',
  chunk_write_sustained_scans: 'chunkWriteSustainedScans', backup_stale_hours: 'backupStaleHours', report_retention_days: 'reportRetentionDays',
  report_retention_count: 'reportRetentionCount', issue_keep_resolved_days: 'issueKeepResolvedDays', host_choice: 'hostChoice',
};

test('EDITABLE_KEYS is the pinned v2 list and every key is written in camelCase', () => {
  assert.deepEqual([...EDITABLE_KEYS], Object.keys(CAMEL));
  const payload = toSettingsWritePayload(formFromSettings(full));
  assert.deepEqual(Object.keys(payload).sort(), Object.values(CAMEL).sort());
  assert.equal(payload.tpsWarn, 19);
  assert.equal(payload.cpuDisplay, 'panel');
});

test('every key the form saves is one the server reads, and every field key is known', () => {
  const known = new Set<string>([...EDITABLE_KEYS, 'hostname', 'dashboard_port', 'lookback_hours', 'backup_dir', 'backup_dirs']);
  for (const f of FIELDS) assert.ok(known.has(f.key), f.key);
  const settable = FIELDS.filter((f) => !f.readOnly).map((f) => f.key);
  for (const k of settable) assert.ok((EDITABLE_KEYS as readonly string[]).includes(k), k);
  // the Baseline panel is back (board ST10): both baseline keys have a field
  assert.ok(settable.includes('baseline_auto_capture') && settable.includes('baseline_regression_threshold_pct'));
});

test('an unchanged form has no dirty keys; a change shows only that key', () => {
  const base = formFromSettings(full);
  assert.deepEqual(diffForm(base, { ...base }), []);
  assert.deepEqual(diffForm(base, { ...base, tps_warn: 18 }), ['tps_warn']);
  const body = toSettingsWritePayload({ ...base, tps_warn: 18 }, ['tps_warn']);
  assert.deepEqual(body, { tpsWarn: 18 });
});

test('number fields refuse text and values outside Java bounds', () => {
  const tps = FIELDS.find((f) => f.key === 'tps_warn')!;
  assert.deepEqual(validateField(tps, '19.5'), { ok: true, value: 19.5 });
  assert.equal(validateField(tps, '0').ok, false);
  assert.equal(validateField(tps, '21').ok, false);
  assert.equal(validateField(tps, '').ok, false);
  assert.equal(validateField(tps, 'abc').ok, false);
  const poll = FIELDS.find((f) => f.key === 'ops_poll_sec')!;
  assert.equal(validateField(poll, '14').ok, false);
  assert.equal(validateField(poll, '15').ok, true);
  const bad = validateField(poll, '12.5');
  assert.equal(bad.ok, false);
  if (!bad.ok) assert.match(bad.error, /whole number from 15 to 3600/);
});

test('bounds match ConfKeys', () => {
  const b = (k: string) => { const f = FIELDS.find((x) => x.key === k)!; return [f.min, f.max]; };
  assert.deepEqual(b('backup_stale_hours'), [1, 720]);
  assert.deepEqual(b('disk_warn_pct'), [50, 99]);
  assert.deepEqual(b('spark_auto_capture_window_sec'), [5, 300]);
  assert.deepEqual(b('spark_auto_capture_cooldown_sec'), [60, 86400]);
  assert.equal(FIELDS.some((x) => x.key === 'report_retention_days'), false);
  assert.deepEqual(b('chunk_write_growth_chunks'), [8, 2000]);
});

test('owner-only keys are flagged', () => {
  const owner = FIELDS.filter((f) => f.ownerOnly).map((f) => f.key).sort();
  // rulebook_updates has no field: the board draws no switch for it and Internet use carries it
  assert.deepEqual(owner, ['update_check']);
});

test('a dependent field is off until its switch is on', () => {
  const f = FIELDS.find((x) => x.key === 'chunk_write_growth_chunks')!;
  assert.equal(fieldDisabled(f, { chunk_write_pressure_enabled: false }), true);
  assert.equal(fieldDisabled(f, { chunk_write_pressure_enabled: true }), false);
});

test('a stripped settings read gives a calm form with no undefined', () => {
  for (const input of [{}, null, undefined, { tps_warn: 'x', update_check: 'yes' } as unknown as WireSettings]) {
    const form = formFromSettings(input as never);
    for (const k of EDITABLE_KEYS) assert.notEqual(form[k], undefined, k);
    for (const f of FIELDS) assert.notEqual(form[f.key], undefined, f.key);
    assert.equal(form.tps_warn, 18);
    assert.equal(form.update_check, false);
    assert.equal(form.spark_enabled, true);
    assert.equal(form.cpu_display, 'auto');
    assert.ok(!JSON.stringify(toSettingsWritePayload(form)).includes('undefined'));
  }
});

test('cpu display falls back to auto like the server', () => {
  assert.equal(cpuDisplayChoice(' Panel '), 'panel');
  assert.equal(cpuDisplayChoice('cores_equiv'), 'auto');
  assert.equal(cpuDisplayChoice(undefined), 'auto');
});

test('turning rulebook updates on picks the official source unless the owner set another', () => {
  const off = formFromSettings({ ...full, rulebook_updates: false } as WireSettings);
  const on = { rulebookUpdates: true };
  assert.deepEqual(withRulebookSource(on, off), { rulebookUpdates: true, rulebookSource: 'official' });
  assert.deepEqual(withRulebookSource(on, { ...off, rulebook_source: 'mirror' }), on);
  assert.deepEqual(withRulebookSource(on, { ...off, rulebook_updates: true }), on);
  assert.deepEqual(withRulebookSource(on, off, false), on);
  assert.deepEqual(withRulebookSource({ tpsWarn: 18 }, off), { tpsWarn: 18 });
});

const outbound = {
  off_copy: 'Everything here is off until you turn it on.',
  calls: [
    { name: 'modrinth-file', conf_key: 'MOD_MUTATE_ENABLED', on: false, default_on: false, hosts: ['https://cdn.modrinth.com/data'], sends: 'The file name' },
    { name: 'mod-metadata', conf_key: 'MOD_MUTATE_ENABLED', on: true, default_on: false, hosts: ['api.modrinth.com'], sends: 'Mod ids' },
    { name: 'update-check', conf_key: 'UPDATE_CHECK', on: false, default_on: false, hosts: [], sends: 'Your version' },
    { name: 'mystery', conf_key: 'MYSTERY', on: false, default_on: false, hosts: ['example.org'], sends: '' },
    { name: 'no-key', conf_key: '', on: true, default_on: false, hosts: [], sends: '' },
  ],
} as unknown as WireOutbound;

test('internetRows merges calls that share a conf key and labels them', () => {
  const rows = internetRows(outbound);
  assert.equal(rows.length, 3);
  assert.equal(rows[0]!.key, 'MOD_MUTATE_ENABLED');
  assert.equal(rows[0]!.label, 'Download mod files from Modrinth');
  assert.deepEqual(rows[0]!.alsoFor, ['Read mod version details from Modrinth']);
  assert.equal(rows[0]!.on, true);
  assert.equal(rows[0]!.hostText, 'cdn.modrinth.com');
  assert.equal(rows[1]!.hostText, 'Set in watchtower.conf');
  assert.equal(rows[2]!.label, 'mystery');
  assert.deepEqual(internetRows(undefined), []);
});

test('internetView for each role and state', () => {
  assert.deepEqual(internetView('admin', outbound), { kind: 'owner_only', text: ONLY_OWNER_CHANGE });
  assert.deepEqual(internetView('viewer', undefined), { kind: 'owner_only', text: ONLY_OWNER_CHANGE });
  assert.deepEqual(internetView('owner', undefined), { kind: 'loading' });
  assert.deepEqual(internetView('owner', undefined, new Error('boom')), { kind: 'failed' });
  assert.equal(internetView('owner', undefined, { status: 403 }).kind, 'owner_only');
  const v = internetView('owner', outbound);
  assert.equal(v.kind, 'list');
  if (v.kind === 'list') {
    assert.equal(v.summary, '1 of 3 on');
    assert.equal(v.offCopy, 'Everything here is off until you turn it on.');
  }
});

test('owner_required maps to the owner sentence; other refusals keep the server words', () => {
  const body = (o: unknown) => JSON.stringify(o);
  assert.equal(settingsWriteError({ status: 403, body: body({ error: 'owner_required', message: 'x' }) }), ONLY_OWNER_CHANGE);
  assert.equal(settingsWriteError({ status: 403, code: 'owner_required', body: '' }), ONLY_OWNER_CHANGE);
  assert.equal(settingsWriteError({ status: 400, body: body({ error: 'Use a number between 1 and 20.' }) }), 'Use a number between 1 and 20.');
  assert.equal(settingsWriteError({ status: 500, body: body({ error: 'save_failed' }) }), SAVE_FAILED);
  assert.equal(settingsWriteError(new Error('network')), SAVE_FAILED);
  assert.equal(settingsWriteError(null), SAVE_FAILED);
});

const storage = (over: Record<string, unknown> = {}) =>
  ({
    engine: 'sqlite', fullDetailChoices: [24, 72, 168], fullDetailHours: 24, fullDetailPendingHours: null, health: { state: 'ok' },
    importSkipped: [], javaNativeAccessNote: false, migrationBackups: [], sqliteAvailable: true, pending: null, recoveryPending: null,
    usage: { backupBytes: 0, backupCount: 0, backupSkippedLowDisk: false, freeBytes: 0, preMigrateBytes: 0, preMigrateCount: 0, totalBytes: 0 },
    ...over,
  }) as unknown as WireStorage;

test('storageView: owner switch, pending, cancel, blocked reasons, detail window', () => {
  const ok = storageView(storage(), 'owner');
  assert.equal(ok.canChange, true);
  assert.equal(ok.switchTo, 'json');
  assert.equal(ok.switchBlocked, null);
  assert.equal(ok.canCancel, false);
  assert.equal(storageView(storage(), 'admin').canChange, false);
  assert.deepEqual(ok.detail.choices.map((c) => [c.hours, c.label, c.active]), [[24, '1 day', true], [72, '3 days', false], [168, '7 days', false]]);
  const pend = storageView(storage({ pending: 'export', fullDetailPendingHours: 72 }), 'owner');
  assert.equal(pend.canCancel, true);
  assert.match(pend.pendingLine ?? '', /JSON files at the next restart/);
  assert.match(pend.switchBlocked ?? '', /Cancel it first/);
  assert.equal(pend.detail.choices[1]!.pending, true);
  const json = storageView(storage({ engine: 'json', sqliteAvailable: false, sqliteUnavailableReason: 'Needs Java 21.' }), 'owner');
  assert.equal(json.detail.locked, true);
  assert.match(json.switchBlocked ?? '', /Needs Java 21/);
  const bad = storageView(storage({ health: { state: 'damaged' } }), 'owner');
  assert.equal(bad.problem, true);
  assert.match(bad.switchBlocked ?? '', /recovery buttons/);
  assert.equal(storageView(storage({ recoveryPending: 'new' }), 'owner').recoveryLine, 'Asked to start a new database at the next restart.');
  const moved = storageView(storage({ lastMove: { kind: 'import', at: '2026-10-30T10:00:00Z', ok: true, message: 'Copied 12 files.' } }), 'owner', 'UTC', new Date('2026-10-30T12:00:00Z'));
  assert.equal(moved.lastMove, 'Done at 10:00: Copied 12 files.');
});

test('aboutView and bindWarning', () => {
  const a = aboutView({ mod_version: '1.0.0-alpha.3', bind_exposed: true } as never, { enabled: true, update_available: false, current: '1.0.0-alpha.3' } as never, { dashboard_port: 8787 } as never);
  assert.equal(a.version, '1.0.0-alpha.3');
  assert.equal(a.updateLine, 'You have the newest version.');
  assert.equal(a.port, 8787);
  assert.equal(a.bind.show, true);
  assert.match(a.bind.text, /^Port 8787 is bound on all interfaces/);
  assert.equal(a.bind.wikiSlug, 'Security-and-Access');
  assert.equal(aboutView({ bind_exposed: false } as never, null, null).bind.show, false);
  assert.equal(aboutView(null, null, null).version, 'unknown');
  assert.match(aboutView(null, { enabled: false } as never, null).updateLine, /Update checks are off/);
  assert.equal(aboutView(null, { enabled: true, error: 'x' } as never, null).updateLine, "Couldn't reach GitHub or Modrinth. Check again later.");
  assert.equal(aboutView(null, { enabled: true, error: 'no_release', current: '1.0.0-beta.4' } as never, null).updateLine, "No release of WatchTower found on GitHub or Modrinth yet. You're on 1.0.0-beta.4.");
  assert.equal(aboutView(null, { enabled: true, update_available: true } as never, null).updateLine, 'A newer build is on Modrinth.');
  assert.equal(bindWarning({ bind_exposed: true } as never).text.startsWith('The dashboard port is bound'), true);
});

test('tiles cover every panel id once and carry a one-line summary', () => {
  const ids = SETTINGS_TILES.flatMap((g) => g.tiles.map((t) => t.id)).sort();
  assert.deepEqual(ids, ['about', 'account', 'accounts', 'alerts', 'appearance', 'audit', 'backups', 'data_kept', 'general', 'integrations', 'internet', 'monitoring', 'security', 'storage']);
  const base = formFromSettings({});
  assert.equal(tileSummary('general', formFromSettings(full)), 'ironvale-mc. The dashboard is on port 8787.');
  assert.equal(tileSummary('monitoring', base), '');
});

test('panel access and the page model by role', () => {
  assert.equal(panelAccess('internet', 'admin'), 'owner_only');
  assert.equal(panelAccess('accounts', 'viewer'), 'owner_only');
  assert.equal(panelAccess('internet', 'owner'), 'open');
  assert.equal(panelAccess('audit', 'viewer'), 'admin_only');
  assert.equal(panelAccess('audit', 'admin'), 'open');
  assert.equal(panelAccess('general', 'viewer'), 'open');
  const home = settingsPageModel(settingsParams(''), { role: 'owner' });
  assert.equal(home.home, true);
  assert.equal(home.documentTitle, 'Settings, WatchTower');
  const alias = settingsPageModel(settingsParams('?section=storage'), { role: 'admin' });
  assert.equal(alias.panel, 'storage');
  assert.equal(alias.formPanel, null);
  const form = settingsPageModel(settingsParams('?panel=alerts'), null);
  assert.equal(form.formPanel, 'alerts');
  assert.equal(form.documentTitle, 'Alerts, Settings, WatchTower');
  assert.equal(settingsPageModel(settingsParams('?panel=internet'), { role: 'admin' }).access, 'owner_only');
});

test('every form panel has fields and copy has no em or en dashes', () => {
  for (const p of ['general', 'monitoring', 'backups', 'alerts', 'integrations'] as const) assert.ok(fieldsFor(p).length > 0, p);
  const copy = JSON.stringify([FIELDS, SETTINGS_TILES, aboutView(null, null, null)]);
  assert.ok(!copy.includes(String.fromCharCode(0x2013)) && !copy.includes(String.fromCharCode(0x2014)));
});

// Audit M3: one failed refetch must not replace a loaded Settings page.
test('settingsLoadState keeps loaded data on screen when a refetch fails', async () => {
  const { settingsLoadState, SETTINGS_STALE_LINE } = await import('../src/pages/settings/settingsView');
  assert.equal(settingsLoadState({ isPending: true, isError: false }, false), 'loading');
  assert.equal(settingsLoadState({ isPending: false, isError: true }, false), 'error');
  assert.equal(settingsLoadState({ isPending: false, isError: true }, true), 'stale');
  assert.equal(settingsLoadState({ isPending: false, isError: false }, true), 'ok');
  assert.equal(/[\u2013\u2014]/.test(SETTINGS_STALE_LINE), false);
});

// Audit M4: the label's htmlFor must land on a real id, so a click on the label text toggles the switch.
test('a form switch carries the id its label points at', async () => {
  const { readFileSync } = await import('node:fs');
  const parts = readFileSync(new URL('../src/pages/settings/EngineParts.tsx', import.meta.url), 'utf8');
  const form = readFileSync(new URL('../src/pages/settings/FieldForm.tsx', import.meta.url), 'utf8');
  assert.match(parts, /<button type="button" id=\{id\} className="en-sw"/);
  assert.match(form, /<SwitchButton id=\{id\} /);
});

test('the cloud backup check has a plain name, never its call id (tidy-up, stage 8)', () => {
  const doc = { calls: [{ name: 'backup-s3', sends: 'A signed request.', hosts: [], conf_key: 'BACKUP_CLOUD_CHECK_ENABLED', on: false, default_on: false }] } as unknown as WireOutbound;
  const [row] = internetRows(doc);
  assert.equal(row?.label, 'Check backups in cloud storage');
});
