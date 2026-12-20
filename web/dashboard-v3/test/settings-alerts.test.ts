import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { WireRulebookRules } from '../src/api/wire.gen';
import { ISSUE_RULES_MOCK } from '../scripts/mock-issue-rules';
import { AREA_ORDER, alertChecks, alertsCount, alertsView, areaOf, areaState, plainTitle } from '../src/pages/settings/alertsView';

const row = (id: string, title: string, over: Record<string, unknown> = {}) => ({
  id, title, source: 'builtin', version: '2026.10.2', shows_on: 'issues', on: true, needs_newer: false, waiting_for_data: false, replaced_by: null, note: '', last_matched_at: null, ...over,
});
const doc = (rules: unknown[]) => ({ rules, groups: { detector_checks: [], pack_switches: [] }, unknown_switches: [] }) as unknown as WireRulebookRules;

test('the area comes from the rule id prefix; an unknown prefix is Other', () => {
  assert.equal(areaOf('issue.backup.stale'), 'Backups');
  assert.equal(areaOf('issue.join.missing-mod'), 'Joining');
  assert.equal(areaOf('issue.pregen.chunky-stall'), 'World');
  assert.equal(areaOf('issue.gc.pressure'), 'Performance');
  assert.equal(areaOf('issue.known.port-in-use'), 'Known errors');
  assert.equal(areaOf('issue.brand-new.thing'), 'Other');
  assert.equal(areaOf('crash.mod.load-failed'), 'Other');
});

test('placeholders in a title are worn smooth', () => {
  assert.equal(plainTitle('{silent_fail.count:plural:tag:tags} could not load', 'x'), 'Tags could not load');
  assert.equal(plainTitle('KubeJS skipped {silent_fail.count:plural:recipe:recipes}', 'x'), 'KubeJS skipped recipes');
  assert.equal(plainTitle('', 'issue.some.id'), 'issue.some.id');
  assert.equal(plainTitle('Disk almost full', 'x'), 'Disk almost full');
});

test('only issue rules are listed, grouped in area order, sorted by title', () => {
  const v = alertsView(doc([
    row('issue.world.mob-spike', 'Mob spike'),
    row('issue.backup.stale', 'Backup is out of date'),
    row('issue.backup.not-found', 'No backup found'),
    row('crash.mod.load-mixin-conflict', 'Two mods patch the same code', { shows_on: 'crashes' }),
  ]));
  assert.deepEqual(v.areas.map((a) => a.name), ['Backups', 'World']);
  assert.deepEqual(v.areas[0]!.rows.map((r) => r.title), ['Backup is out of date', 'No backup found']);
  assert.equal(v.total, 3);
  assert.equal(v.shown, 3);
});

test('search matches the title or the area name, never the raw id', () => {
  const d = doc([row('issue.backup.stale', 'Backup is out of date'), row('issue.disk.high', 'Disk almost full'), row('issue.mod.corrupt-jar', 'Corrupt mod jar')]);
  assert.deepEqual(alertsView(d, 'almost').areas.map((a) => a.name), ['Disk']);
  assert.deepEqual(alertsView(d, 'MODS').areas.map((a) => a.name), ['Mods']);
  assert.equal(alertsView(d, 'issue.disk').shown, 0);
  assert.equal(alertsView(d, '  ').shown, 3);
  assert.equal(alertsView(d, 'almost').total, 3);
});

test('Show only turned off keeps off rules and rules that need a newer WatchTower', () => {
  const d = doc([
    row('issue.disk.high', 'Disk almost full', { on: false }),
    row('issue.disk.jump', 'Free disk space dropped suddenly'),
    row('issue.mod.log', 'Mod problem in the log', { needs_newer: true, on: true }),
  ]);
  const v = alertsView(d, '', true);
  assert.deepEqual(v.areas.flatMap((a) => a.rows.map((r) => r.id)), ['issue.disk.high', 'issue.mod.log']);
  assert.equal(v.off, 2);
  const locked = v.areas.find((a) => a.name === 'Mods')!.rows[0]!;
  assert.equal(locked.locked, true);
  assert.equal(locked.on, false);
  assert.equal(locked.note, 'Needs a newer WatchTower');
  assert.equal(v.areas.find((a) => a.name === 'Disk')!.onCount, 1);
});

test('the six checks follow the same search and filter', () => {
  const checks = [
    { key: 'WORLD_PRESSURE_ENABLED', name: 'Overloaded world', enabled: true },
    { key: 'CLIENT_ON_SERVER_ISSUES_ENABLED', name: 'Client mod on the server', enabled: false },
    { key: 'JOIN_CLINIC_ENABLED', name: 'Players cannot join', enabled: true },
  ];
  assert.equal(alertChecks(checks).rows.length, 3);
  assert.deepEqual(alertChecks(checks, '', true).rows.map((c) => c.key), ['CLIENT_ON_SERVER_ISSUES_ENABLED']);
  assert.deepEqual(alertChecks(checks, 'join').rows.map((c) => c.key), ['JOIN_CLINIC_ENABLED']);
  assert.equal(alertChecks(checks, 'join').total, 3);
  assert.equal(alertChecks(checks, 'join').onCount, 2);
  assert.equal(alertChecks(undefined).rows.length, 0);
});

test('count and area wording', () => {
  assert.equal(alertsCount(129, 129), 'Showing all 129 alerts');
  assert.equal(alertsCount(4, 129), 'Showing 4 of 129 alerts');
  assert.equal(alertsCount(1, 1), 'Showing all 1 alert');
  assert.equal(areaState(4, 4), 'All 4 on');
  assert.equal(areaState(3, 4), '3 of 4 on');
});

test('every title in the list is different, and none shows a placeholder', () => {
  const v = alertsView(doc(ISSUE_RULES_MOCK.map((r) => row(r.id, r.title))));
  const titles = v.areas.flatMap((a) => a.rows.map((r) => r.title));
  assert.equal(titles.length, ISSUE_RULES_MOCK.length);
  const dupes = titles.filter((t, i) => titles.indexOf(t) !== i);
  assert.deepEqual(dupes, []);
  assert.ok(titles.every((t) => !/[{}]/.test(t)));
  assert.ok(titles.includes('Tick lag detected (critical)') && titles.includes('Tick lag detected (warning)'));
  assert.ok(titles.includes('Tags could not load') || titles.some((t) => /could not load/.test(t)));
});

test('the mock rule list covers every issue rule, each with a plain title and a mapped area', () => {
  assert.ok(ISSUE_RULES_MOCK.length >= 120);
  const v = alertsView(doc(ISSUE_RULES_MOCK.map((r) => row(r.id, r.title))));
  assert.equal(v.total, ISSUE_RULES_MOCK.length);
  assert.ok(!v.areas.some((a) => a.name === 'Other'), 'no rule falls through to Other');
  assert.deepEqual(v.areas.map((a) => a.name), AREA_ORDER.filter((n) => v.areas.some((a) => a.name === n)));
  for (const a of v.areas) for (const r of a.rows) {
    assert.ok(!/[{}]/.test(r.title), r.id);
    assert.ok(!r.title.startsWith('issue.'), r.id);
  }
});
