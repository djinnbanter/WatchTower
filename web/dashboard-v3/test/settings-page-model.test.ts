import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  aboutFacts, aboutSummary, appearanceSummary, auditSummary, changedIn, editedKeys, fieldAccess, fieldErrors, fieldHelp, formWith, groupNote,
  hostPanelLine, panelsFor, savedToast, sectionFromSearch, storageSummary, tileGroups, unsavedLine, updateLine, whenSentence,
} from '../src/pages/settings/pageModel';
import { FIELDS } from '../src/pages/settings/fields';
import { SETTINGS_TILES, formFromSettings, internetStateLine } from '../src/pages/settings/settingsView';
import { SETTINGS_GLYPHS } from '../src/app/icons';
import type { WireSettings } from '../src/api/wire.gen';

const settings = { hostname: 'ironvale-mc', dashboard_port: 8787, backup_dir: '/srv/backups/ironvale', backup_dirs: '', lookback_hours: 24 } as unknown as WireSettings;
const base = formFromSettings(settings);
const now = new Date('2026-10-31T22:00:00Z');
const ctx = (over: Record<string, unknown> = {}) => ({ now, role: 'owner', username: 'ella', twoStep: true, hostname: 'ironvale-mc', port: 8787, backupDir: '/srv/backups/ironvale', ...over });
const tile = (groups: ReturnType<typeof tileGroups>, id: string) => groups.flatMap((g) => g.tiles).find((t) => t.id === id)!;

test('the section comes from panel or section, account is its own, old rules links open About', () => {
  assert.deepEqual(sectionFromSearch('?tab=settings'), {});
  assert.deepEqual(sectionFromSearch('?tab=settings&panel=alerts'), { section: 'alerts' });
  assert.deepEqual(sectionFromSearch('?tab=settings&section=audit'), { section: 'audit' });
  assert.deepEqual(sectionFromSearch('?tab=settings&panel=account'), { section: 'account' });
  assert.deepEqual(sectionFromSearch('?tab=settings&panel=rules'), { section: 'about' });
  assert.deepEqual(sectionFromSearch('?tab=settings&panel=nonsense'), {});
});

test('home groups and tiles follow the board, with no Rules tile', () => {
  const g = tileGroups(base, ctx());
  assert.deepEqual(g.map((x) => x.name), ['Server', 'People', 'This dashboard']);
  assert.deepEqual(g[0]!.tiles.map((t) => t.id), ['general', 'monitoring', 'alerts', 'integrations', 'backups', 'storage', 'data_kept', 'internet']);
  assert.deepEqual(g[1]!.tiles.map((t) => t.id), ['account', 'accounts', 'security', 'audit']);
  assert.deepEqual(g[2]!.tiles.map((t) => t.id), ['appearance', 'about']);
});

test('the Internet use tile shows to the owner only', () => {
  for (const role of ['admin', 'viewer']) assert.ok(!tileGroups(base, ctx({ role })).flatMap((x) => x.tiles).some((t) => t.id === 'internet'), role);
});

test('tile anatomy: summary only, open labels', () => {
  const g = tileGroups(base, ctx());
  assert.equal(tile(g, 'general').openLabel, 'Open General');
  assert.equal(tile(g, 'storage').openLabel, 'Open Database');
  assert.equal(tile(g, 'audit').openLabel, 'Open Audit log');
  assert.equal(tile(g, 'account').openLabel, 'Open your account');
  assert.equal(tile(g, 'monitoring').href, '?tab=settings&panel=monitoring');
});

test('every tile has the same shape: id, title, one non-empty line, open label, link', () => {
  const tiles = tileGroups(base, ctx({ role: 'owner' })).flatMap((x) => x.tiles);
  assert.ok(tiles.length >= 13);
  for (const t of tiles) {
    assert.deepEqual(Object.keys(t).sort(), ['href', 'id', 'line', 'openLabel', 'title'], t.id);
    assert.ok(t.line.trim() !== '', `${t.id} has a line`);
    assert.ok(!t.line.includes('\n'), t.id);
    assert.ok(t.href.startsWith('?tab=settings&panel='), t.id);
  }
});

test('every setting stays reachable: each tile links to the panel that holds its fields', () => {
  const tiles = tileGroups(base, ctx({ role: 'owner' })).flatMap((x) => x.tiles);
  for (const g of SETTINGS_TILES) for (const t of g.tiles) {
    const view = tiles.find((x) => x.id === t.id)!;
    assert.equal(view.href, `?tab=settings&panel=${t.id}`);
    for (const k of t.keys) assert.equal(FIELDS.find((f) => f.key === k)?.panel, t.id, k);
  }
});

test('form tiles say how things stand from the form values', () => {
  const g = tileGroups(base, ctx());
  assert.equal(tile(g, 'monitoring').line, 'Lag is flagged below 18 TPS or above 50 ms a tick. Checked every 60 seconds.');
  assert.match(tile(g, 'alerts').line, /^Disk warning at 85% full, or 14 days from full/);
  assert.equal(tile(g, 'integrations').line, 'Modrinth lookup is off. Spark is on.');
  const moved = formWith(base, { tps_warn: '19' });
  assert.match(tile(tileGroups(moved, ctx()), 'monitoring').line, /below 19 TPS/);
});

test('tile summaries read what the server sent', () => {
  const g = tileGroups(base, ctx({
    storage: { engine: 'sqlite', health: { state: 'ok' } },
    accounts: { accounts: [{ id: 'a', username: 'ella' }, { id: 'b', username: 'sam_ops' }, { id: 'c', username: 'marlowe', disabled: true }] },
    audit: { entries: [{ at: '2026-10-31T09:00:00Z', event: 'login_ok', actor: 'sam_ops' }, { at: '2026-10-31T21:02:00Z', event: 'login_ok', actor: 'ella' }] },
    theme: 'dark', accent: 'amber', version: '1.0.0-alpha.1', update: { enabled: true, update_available: false },
  }));
  assert.equal(tile(g, 'general').line, 'ironvale-mc. The dashboard is on port 8787.');
  assert.equal(tile(g, 'backups').line, 'Backups are read from /srv/backups/ironvale.');
  assert.equal(tile(g, 'storage').line, 'Records are in the database (SQLite), working normally.');
  assert.equal(tile(tileGroups(base, ctx({ dataKeptBytes: 2 * 1024 * 1024 })), 'data_kept').line, 'Using 2.0 MB across saved history and charts.');
  assert.equal(tile(g, 'account').line, 'Signed in as ella, Owner. Two-step sign-in is on.');
  assert.equal(tile(g, 'accounts').line, 'ella, sam_ops can sign in.');
  assert.equal(tile(g, 'security').line, 'Two-step sign-in is on for your account.');
  assert.equal(tile(g, 'audit').line, 'The newest entry: ella signed in today at 21:02.');
  assert.equal(tile(g, 'appearance').line, 'Dark theme, Amber accent.');
  assert.equal(tile(g, 'about').line, 'WatchTower 1.0.0-alpha.1. You have the newest release.');
  assert.ok(tile(g, 'monitoring').line.length > 0);
});

test('owner only and admin only tiles say so instead of showing nothing', () => {
  const admin = tileGroups(base, ctx({ role: 'admin' }));
  assert.equal(tile(admin, 'accounts').line, 'Only the owner can manage accounts.');
  const viewer = tileGroups(base, ctx({ role: 'viewer', canRead: false }));
  assert.equal(tile(viewer, 'audit').line, 'Only admins and the owner can read the audit log.');
  assert.equal(tile(viewer, 'account').line, 'Signed in as ella, Viewer. Two-step sign-in is on.');
});

test('storage summary covers pending, a problem and a switch the other way', () => {
  assert.equal(storageSummary({ engine: 'sqlite', pending: 'export', health: { state: 'ok' } } as never), 'Switching back to JSON files at the next restart.');
  assert.equal(storageSummary({ engine: 'json', pending: 'import', health: { state: 'ok' } } as never), 'Switching to the database at the next restart.');
  assert.equal(storageSummary({ engine: 'json', health: { state: 'ok' } } as never), 'Records are in JSON files, working normally.');
  assert.equal(storageSummary(null), '');
});

test('summaries stay calm on empty reads', () => {
  assert.equal(auditSummary({ entries: [] }, now, undefined), '');
  assert.equal(auditSummary(null, now, undefined), '');
  assert.equal(aboutSummary(undefined, null), 'WatchTower unknown.');
  assert.equal(aboutSummary('1.0.0', { enabled: true, update_available: true }), 'WatchTower 1.0.0. A newer build is on Modrinth.');
  assert.equal(appearanceSummary(undefined, 'nope'), 'Dark theme, Amber accent.');
  assert.equal(appearanceSummary('light', 'teal'), 'Light theme, Teal accent.');
});

test('edits: an unchanged value is not a change, a typed one is', () => {
  assert.deepEqual(editedKeys(base, {}), []);
  assert.deepEqual(editedKeys(base, { tps_warn: '18.00' }), []);
  assert.deepEqual(editedKeys(base, { tps_warn: '19.5', update_check: true }), ['update_check', 'tps_warn']);
  assert.deepEqual(editedKeys(base, { tps_warn: '' }), ['tps_warn']);
  assert.equal(formWith(base, { tps_warn: '18' }).tps_warn, 18);
  assert.equal(formWith(base, { tps_warn: 'x' }).tps_warn, 'x');
});

test('errors name the board sentence, ignore a box that is switched off, and ignore untouched boxes', () => {
  assert.deepEqual(fieldErrors(base, { tps_warn: '25' }), { tps_warn: 'Use a number from 1 to 20.' });
  assert.deepEqual(fieldErrors(base, { tps_warn: '19' }), {});
  const off = formFromSettings({ ...settings, chunk_write_pressure_enabled: false } as never);
  assert.deepEqual(fieldErrors(off, { chunk_write_growth_chunks: '1' }), {});
  const on = formFromSettings({ ...settings, chunk_write_pressure_enabled: true } as never);
  assert.deepEqual(fieldErrors(on, { chunk_write_growth_chunks: '1' }), { chunk_write_growth_chunks: 'Use a number from 8 to 2000.' });
  assert.deepEqual(fieldErrors(base, {}), {});
});

test('the save bar line counts, names the sections, and adds the red-box sentence', () => {
  assert.equal(unsavedLine(['tps_warn'], false), '1 unsaved change in Monitoring.');
  assert.equal(unsavedLine(['update_check', 'tps_warn'], false), '2 unsaved changes in General and Monitoring.');
  assert.equal(unsavedLine(['update_check', 'tps_warn', 'disk_warn_pct'], true), '3 unsaved changes in General, Monitoring and Alerts. Fix the one in red first.');
  assert.deepEqual(changedIn(['baseline_auto_capture', 'tps_warn']), ['Monitoring']);
});

test('the saved toast uses the log scan seconds', () => {
  assert.equal(savedToast(15), 'Saved. The new settings apply from the next check, within 15 seconds.');
  assert.equal(savedToast(undefined), 'Saved. The new settings apply from the next check, within 60 seconds.');
});

test('a viewer cannot change anything and an admin cannot change owner only keys', () => {
  const upd = FIELDS.find((f) => f.key === 'update_check')!;
  const tps = FIELDS.find((f) => f.key === 'tps_warn')!;
  assert.equal(fieldAccess(tps, 'viewer', false).disabled, true);
  assert.match(fieldAccess(tps, 'viewer', false).title, /can view WatchTower/);
  assert.deepEqual(fieldAccess(tps, 'admin', true), { disabled: false, title: '' });
  assert.deepEqual(fieldAccess(upd, 'admin', true), { disabled: true, title: 'Only the owner can change these.' });
  assert.equal(fieldAccess(upd, 'owner', true).disabled, false);
});

test('a switched off field says what to turn on', () => {
  const growth = FIELDS.find((f) => f.key === 'chunk_write_growth_chunks')!;
  const window = FIELDS.find((f) => f.key === 'spark_auto_capture_window_sec')!;
  const auto = FIELDS.find((f) => f.key === 'spark_auto_capture_on_lag')!;
  assert.equal(fieldHelp(growth, { chunk_write_pressure_enabled: false }), 'Turn on chunk write pressure to use this.');
  assert.equal(fieldHelp(growth, { chunk_write_pressure_enabled: true }), 'How many new chunks in one scan count as heavy.');
  assert.equal(fieldHelp(auto, { spark_enabled: false }), 'Turn on Use Spark to use this.');
  assert.equal(fieldHelp(window, { spark_enabled: false, spark_auto_capture_on_lag: true }), 'Turn on automatic profiles to use this.');
  assert.equal(fieldHelp(window, { spark_enabled: true, spark_auto_capture_on_lag: true }), 'How long each automatic profile runs.');
});

test('panels are the board panels in board order, with Baseline restored', () => {
  assert.deepEqual(panelsFor('general')[0]!.fields.map((f) => f.key), ['hostname', 'dashboard_port', 'lookback_hours', 'host_choice']);
  assert.deepEqual(panelsFor('general').map((p) => p.title), ['This server', 'Dashboard']);
  assert.deepEqual(panelsFor('monitoring').map((p) => p.title), ['What counts as lag', 'How often WatchTower looks', 'Baseline']);
  assert.deepEqual(panelsFor('monitoring')[2]!.fields.map((f) => f.key), ['baseline_auto_capture', 'baseline_regression_threshold_pct']);
  assert.deepEqual(panelsFor('alerts').map((p) => p.title), ['Disk', 'Chunk saving']);
  assert.deepEqual(panelsFor('integrations').map((p) => p.title), ['Modrinth', 'Spark']);
  assert.deepEqual(panelsFor('backups').map((p) => p.title), ['Where backups are', 'When a backup is late']);
  const baseline = FIELDS.find((f) => f.key === 'baseline_regression_threshold_pct')!;
  assert.equal(baseline.unit, '% worse');
  assert.deepEqual([baseline.min, baseline.max], [1, 100]);
});

test('panel notes read live data where the board does', () => {
  const c = { now, zone: 'UTC' };
  assert.equal(groupNote('Disk', { ...c, daysUntilFull: 19.2 }), 'Today about 19 days of space are left at the current rate.');
  assert.equal(groupNote('Disk', { ...c, daysUntilFull: 0.2 }), 'Today about 1 day of space are left at the current rate.');
  assert.equal(groupNote('Disk', c), '');
  assert.equal(groupNote('When a backup is late', { ...c, lastBackupAt: '2026-10-31T03:12:00Z' }), 'The last one finished today at 03:12.');
  assert.equal(groupNote('When a backup is late', { ...c, lastBackupAt: '2026-10-29T03:12:00Z' }).startsWith('The last one finished on '), true);
  assert.equal(groupNote('When a backup is late', c), '');
  assert.equal(groupNote('Spark', { ...c, sparkLoaded: true }), 'Spark is installed. Profiles open on the Spark page.');
  assert.match(groupNote('Spark', { ...c, sparkLoaded: false }), /not loaded/);
  assert.equal(groupNote('Spark', c), '');
  assert.equal(groupNote('What counts as lag', c), 'Over 50 ms a tick, the server cannot keep 20 TPS.');
  assert.equal(groupNote('Where backups are', c), '');
  assert.equal(whenSentence('nope', now, undefined), '');
});

test('the host panel panel names a panel only when one is found', () => {
  assert.match(hostPanelLine('none', 'None'), /No panel was found on this server\.$/);
  assert.match(hostPanelLine('crafty', 'Crafty Controller'), /WatchTower found Crafty Controller\.$/);
  assert.match(hostPanelLine(undefined, undefined), /No panel was found/);
});

test('About facts show what the server sends and leave out what it does not', () => {
  const facts = aboutFacts({ config: { hostname: 'ironvale-mc' } as never, settings: { dashboard_port: 8787, panel: 'none', panel_display_name: 'None', spark_mod_loaded: true } as never, storage: { engine: 'sqlite' } as never });
  assert.deepEqual(facts, [
    { k: 'Server', v: 'ironvale-mc' }, { k: 'Dashboard port', v: '8787' }, { k: 'Host panel', v: 'None found' }, { k: 'Spark', v: 'Installed' },
    { k: 'Records kept in', v: 'Database (SQLite)' }, { k: 'Licence', v: 'GPL-3.0-or-later' },
  ]);
  assert.ok(!facts.some((f) => /Minecraft/.test(f.k)));
  assert.deepEqual(aboutFacts({}).map((f) => f.k), ['Server', 'Dashboard port', 'Host panel', 'Licence']);
});

test('the update line reads as the board when the check is clean', () => {
  assert.equal(updateLine({ enabled: true, update_available: false }, false), 'You have the newest version.');
  assert.equal(updateLine({ enabled: false } as never, false), 'Update checks are off. Turn them on in Internet use.');
  assert.equal(updateLine({ enabled: true } as never, true), "Couldn't reach GitHub or Modrinth. Check again later.");
});

test('no em or en dashes in the copy this page adds', () => {
  const copy = JSON.stringify([tileGroups(base, ctx()), panelsFor('monitoring'), hostPanelLine('none', ''), aboutFacts({})]);
  assert.ok(!copy.includes(String.fromCharCode(0x2013)) && !copy.includes(String.fromCharCode(0x2014)));
});

test('panel=rulebook and panel=rules open About, where the rulebook block lives', () => {
  assert.deepEqual(sectionFromSearch('?tab=settings&panel=rulebook'), { section: 'about' });
  assert.deepEqual(sectionFromSearch('?tab=settings&panel=rules&focus=rulebook'), { section: 'about' });
  assert.deepEqual(sectionFromSearch('?tab=settings&panel=rules'), { section: 'about' });
});

test('every Settings panel has a glyph, and every tile id is one of them', () => {
  const ids = SETTINGS_TILES.flatMap((g) => g.tiles).map((x) => x.id);
  assert.equal(ids.length, 14);
  for (const id of ids) {
    const d = (SETTINGS_GLYPHS as Record<string, string | undefined>)[id];
    assert.ok(typeof d === 'string' && d.startsWith('M'), `glyph for ${id}`);
  }
});

const rowOf = (key: string, label: string, on: boolean) => ({ key, label, on, alsoFor: [], sends: '', hostText: '' });

test('Internet use tile names what is on and counts the rest', () => {
  const rows = [rowOf('A', 'Modrinth lookup', true), rowOf('B', 'Rulebook updates', true), rowOf('C', 'Spark import', false), rowOf('D', 'Player heads', false)];
  assert.equal(internetStateLine(rows), 'Modrinth lookup on, Rulebook updates on, 2 others off.');
  assert.equal(internetStateLine(rows.map((r) => ({ ...r, on: false }))), 'All 4 internet calls are off.');
  assert.equal(internetStateLine(rows.map((r) => ({ ...r, on: true }))), 'All 4 internet calls are on.');
  assert.equal(internetStateLine([rowOf('A', 'Modrinth lookup', true), rowOf('B', 'Rulebook updates', false)]), 'Modrinth lookup on, 1 other off.');
  assert.equal(internetStateLine([]), '');
});

test('the Internet use tile uses the state line when the page has it', () => {
  assert.equal(tile(tileGroups(base, ctx({ internetLine: 'Modrinth lookup on, 2 others off.' })), 'internet').line, 'Modrinth lookup on, 2 others off.');
  assert.match(tile(tileGroups(base, ctx()), 'internet').line, /Which calls to the internet/);
});
