import assert from 'node:assert/strict';
import test from 'node:test';
import {
  autoIncludeReasons,
  buildGroupedUpdateDisplay,
  checkLines,
  notesPreview,
  openRowView,
  pickAllSafe,
  updateCallouts,
  groupUpdates,
  isUpdateTicked,
  lockedHint,
  safeExternalUrl,
  updateGroupOf,
  modrinthTabView,
  notFoundNames,
  riskChip,
  sortUpdatesForList,
  updatesSummaryLine,
} from '../src/pages/mods/updatesView';
import type { ModUpdatePlan } from '../src/pages/mods/modsTypes';

test('risk chip folds four bands into three words', () => {
  assert.equal(riskChip('safe').label, 'Safe');
  assert.equal(riskChip('caution').label, 'Check first');
  assert.equal(riskChip('unknown').label, 'Check first');
  assert.equal(riskChip('breaking').label, 'Would break');
});

test('summary line', () => {
  const b = (band: 'safe' | 'caution' | 'breaking') => ({ band });
  assert.equal(updatesSummaryLine([]), 'No updates waiting.');
  assert.equal(updatesSummaryLine([b('safe'), b('safe'), b('caution')]), '3 updates: 2 safe, 1 needs a look.');
  assert.equal(updatesSummaryLine([b('safe')]), '1 update: all safe.');
  assert.equal(updatesSummaryLine([b('breaking'), b('caution')]), '2 updates: 2 need a look.');
});

test('safe rows sort first, then by name', () => {
  const rows = [
    { band: 'caution' as const, displayName: 'A' },
    { band: 'safe' as const, displayName: 'Z' },
    { band: 'safe' as const, displayName: 'B' },
  ];
  assert.deepEqual(sortUpdatesForList(rows).map((r) => r.displayName), ['B', 'Z', 'A']);
});

test('safe rows start ticked, others clear, clicks override', () => {
  const safe = { modId: 's', band: 'safe' as const, versionId: 'v' };
  const risky = { modId: 'r', band: 'caution' as const, versionId: 'v' };
  assert.equal(isUpdateTicked(safe, {}, false), true);
  assert.equal(isUpdateTicked(safe, { s: false }, false), false);
  assert.equal(isUpdateTicked(risky, {}, true), false);
  assert.equal(isUpdateTicked(risky, { r: true }, true), true);
  assert.equal(isUpdateTicked(risky, { r: true }, false), false);
  assert.equal(isUpdateTicked({ ...safe, versionId: '' }, {}, false), false);
});

test('modrinth tab view uses only sent fields', () => {
  const v = modrinthTabView({
    enabled: true,
    running: false,
    stage_bands: { compat: '', hash: '', impact: '', lookup: '' }, success: false,
    last_run: { finished_at: '2026-12-14T10:00:00Z' },
    stats: { matched: 104, unresolved: 17, outdated: 9, api_requests: 4, cache_hits: 100, minecraft_version: '1.21.1' },
  });
  assert.deepEqual(v.headline.map((s) => s.value), ['104', '17', '9']);
  assert.ok(v.details.some((s) => s.label === 'Requests made' && s.value === '4'));
  assert.equal(v.progress, null);
  assert.equal(v.lastScanIso, '2026-12-14T10:00:00Z');
});

test('modrinth tab view while running shows progress and off state', () => {
  const run = modrinthTabView({
    enabled: true,
    running: true,
    stage_bands: { compat: '', hash: '', impact: '', lookup: '' }, success: false,
    progress: { done: 73, total: 146 },
    eta_seconds: 6,
  });
  assert.equal(run.progress?.pct, 50);
  assert.equal(run.etaText, 'About 6s left');
  assert.equal(modrinthTabView({ enabled: false, running: false, stage_bands: { compat: '', hash: '', impact: '', lookup: '' }, success: false }).enabled, false);
});

test('not found names are sorted', () => {
  assert.deepEqual(
    notFoundNames([
      { displayName: 'b', isOnModrinth: false },
      { displayName: 'c', isOnModrinth: true },
      { displayName: 'A', isOnModrinth: false },
    ]),
    ['A', 'b'],
  );
});

// ---- beta.5 drafts ----


type Band = 'safe' | 'caution' | 'breaking' | 'unknown';
const row = (displayName: string, band: Band, extra: Partial<{ currentVersion: string; latestCompatible: string; reasonLabel: string; dependents: unknown[] }> = {}) => ({
  displayName,
  band,
  currentVersion: extra.currentVersion ?? '1.0.0',
  latestCompatible: extra.latestCompatible ?? '1.0.1',
  ...(extra.reasonLabel ? { reasonLabel: extra.reasonLabel } : {}),
  dependents: extra.dependents ?? [],
});

test('bands fold into the three groups', () => {
  assert.equal(updateGroupOf('safe'), 'safe');
  assert.equal(updateGroupOf('caution'), 'look');
  assert.equal(updateGroupOf('breaking'), 'look');
  assert.equal(updateGroupOf('unknown'), 'unchecked');
});

test('groups come Safe, Needs a look, Cannot check, by name, empty ones left out', () => {
  const groups = groupUpdates([row('Pym user', 'breaking'), row('Jade', 'safe'), row('Architectury', 'caution'), row('curios', 'safe')]);
  assert.deepEqual(
    groups.map((g) => [g.title, g.rows.map((r) => r.displayName)]),
    [
      ['Safe', ['curios', 'Jade']],
      ['Needs a look', ['Architectury', 'Pym user']],
    ],
  );
  const all = groupUpdates([row('A', 'unknown'), row('B', 'safe'), row('C', 'caution')]);
  assert.deepEqual(all.map((g) => g.title), ['Safe', 'Needs a look', "Can't check yet"]);
  assert.deepEqual(groupUpdates([]), []);
});

test('the locked hint shows once, only while rows not marked Safe cannot be ticked', () => {
  const rows = [row('A', 'safe'), row('B', 'caution'), row('C', 'unknown')];
  assert.equal(
    lockedHint(rows, false),
    '2 updates are not marked Safe and stay unticked. Tick "Also let me pick updates not marked Safe" to include them.',
  );
  assert.equal(lockedHint([row('B', 'breaking')], false), '1 update is not marked Safe and stays unticked. Tick "Also let me pick updates not marked Safe" to include it.');
  assert.equal(lockedHint(rows, true), null);
  assert.equal(lockedHint([row('A', 'safe')], false), null);
});

test('only http and https links pass', () => {
  assert.equal(safeExternalUrl('https://modrinth.com/mod/jei'), 'https://modrinth.com/mod/jei');
  assert.equal(safeExternalUrl('javascript:alert(1)'), null);
  assert.equal(safeExternalUrl(' '), null);
  assert.equal(safeExternalUrl(42), null);
});

// ---- opened row: lead sentence and facts panel ----

const chk = (id: string, state: 'ok' | 'warn' | 'fail' | 'unknown', detail = '') => ({ id, label: `Label ${id}`, state, detail });
type Card = Parameters<typeof openRowView>[0];
const card = (over: Partial<Card> = {}): Card => ({
  modId: 'amendments',
  displayName: 'Amendments',
  currentVersion: '1.21-2.1.1',
  latestCompatible: '1.21-2.1.3',
  band: 'safe',
  impactVerdict: 'safe',
  impactSummary: 'Every check had an answer and nothing in the pack stands in the way.',
  confidence: 'high',
  versionId: 'mv_1',
  impactFingerprint: 'ifp',
  blockers: [],
  coUpdates: [],
  dependents: [],
  checks: [chk('a', 'ok', 'Everything it needs is here.'), chk('b', 'ok'), chk('c', 'ok'), chk('d', 'ok'), chk('e', 'ok')],
  inconclusive: [],
  ...over,
});
const fact = (v: ReturnType<typeof openRowView>, key: string) => v.facts.find((f) => f.key === key);

test('a safe row keeps the plain verdict and no callouts', () => {
  const v = openRowView(card());
  assert.deepEqual(v.lead, { text: 'Every check had an answer and nothing in the pack stands in the way.', tone: 'body' });
  assert.deepEqual(v.callouts, []);
  assert.deepEqual(
    v.facts.map((f) => [f.label, f.value, f.tone]),
    [
      ['Confidence', 'High', undefined],
      ['Checks', '5 of 5 passed', 'good'],
      ['Needs', 'Nothing new', undefined],
      ['Relied on by', 'No mods', undefined],
    ],
  );
});

test('a mod others rely on gets a warning callout instead of the lead, and the checks row counts it', () => {
  const v = openRowView(
    card({
      modId: 'architectury',
      displayName: 'Architectury',
      latestCompatible: '13.0.9',
      band: 'caution',
      dependents: [{ modId: 'croptopia', displayName: 'Croptopia', mandatory: true, inRange: 'yes' }],
      checks: [chk('a', 'ok'), chk('b', 'ok'), chk('dependents', 'warn', 'Croptopia needs it. Test after the update.'), chk('d', 'ok'), chk('e', 'ok')],
    }),
  );
  assert.equal(v.lead, null);
  assert.deepEqual(v.callouts, [
    {
      id: 'dependents',
      tone: 'needs',
      mark: '!',
      title: 'Test after updating',
      text: 'Croptopia relies on this mod. Its version range allows 13.0.9, so restart and check Croptopia still works.',
    },
  ]);
  assert.deepEqual(fact(v, 'checks'), { key: 'checks', label: 'Checks', value: '4 passed', extra: { text: '1 to look at', tone: 'needs' } });
  assert.equal(v.flagged, 1);
  assert.deepEqual(v.passed.map((c) => c.id), ['a', 'b', 'd', 'e']);
});

test('a missing mod is a red callout with the install link, and the panel still lists it under Needs', () => {
  const v = openRowView(
    card({
      displayName: "Create: Dreams n' Desires",
      latestCompatible: '2.4-BETA',
      band: 'breaking',
      blockers: [{ modId: 'pym', displayName: 'Pym', kind: 'need_install', detail: 'not installed' }],
      checks: [chk('deps_installed', 'fail', 'Missing: Pym.'), chk('b', 'ok'), chk('c', 'ok'), chk('d', 'ok'), chk('e', 'ok')],
    }),
  );
  assert.deepEqual(v.callouts, [
    {
      id: 'deps_installed',
      tone: 'serious',
      mark: '×',
      title: 'Install Pym first',
      text: "Create: Dreams n' Desires 2.4-BETA needs Pym, which isn't installed.",
      install: [{ modId: 'pym', name: 'Pym' }],
    },
  ]);
  assert.deepEqual(fact(v, 'needs'), { key: 'needs', label: 'Needs', value: 'Pym (not installed)', tone: 'serious' });
  assert.deepEqual(fact(v, 'checks')?.extra, { text: '1 to look at', tone: 'serious' });
});

test('several callouts come worst first, and two missing mods read as one sentence', () => {
  const b = (id: string, name: string) => ({ modId: id, displayName: name, kind: 'need_install', detail: '' });
  const out = updateCallouts(
    card({
      displayName: 'Steam',
      latestCompatible: '2',
      blockers: [b('a', 'Pym'), b('r', 'Registrate')],
      checks: [chk('dep_data', 'unknown', 'Modrinth did not list dependencies.'), chk('deps_installed', 'fail', 'Missing.'), chk('conflicts', 'warn', 'Marked as clashing with Embeddium.')],
    }),
  );
  assert.deepEqual(out.map((c) => [c.id, c.mark]), [['deps_installed', '×'], ['conflicts', '!'], ['dep_data', '!']]);
  assert.equal(out[0].text, "Steam 2 needs Pym and Registrate, which aren't installed.");
  assert.equal(out[1].title, 'Label conflicts');
  assert.equal(out[1].text, 'Marked as clashing with Embeddium.');
});

test('a range that refuses the new version names the mods that refuse it', () => {
  const out = updateCallouts(
    card({
      latestCompatible: '6.0.1',
      dependents: [
        { modId: 'cc', displayName: 'Create: Connected', mandatory: true, inRange: 'no' },
        { modId: 'ok', displayName: 'Fine', mandatory: true, inRange: 'yes' },
      ],
      checks: [chk('versions_in_range', 'fail', 'x')],
    }),
  );
  assert.deepEqual(out.map((c) => [c.title, c.text]), [["Create: Connected won't accept it", "Create: Connected doesn't accept 6.0.1. Update it first, or leave this one as it is."]]);
});

test('relied on by names up to two mods, then counts', () => {
  const dep = (id: string, inRange: 'yes' | 'no') => ({ modId: id, displayName: id.toUpperCase(), mandatory: true, inRange });
  assert.equal(fact(openRowView(card({ dependents: [dep('croptopia', 'yes')] })), 'relied')?.value, 'CROPTOPIA');
  assert.equal(fact(openRowView(card({ dependents: [dep('a', 'yes'), dep('b', 'yes')] })), 'relied')?.value, 'A and B');
  const three = openRowView(card({ dependents: [dep('a', 'yes'), dep('b', 'no'), dep('c', 'yes')] }));
  assert.deepEqual(fact(three, 'relied'), { key: 'relied', label: 'Relied on by', value: '3 mods', tone: 'serious' });
  assert.deepEqual(three.reliedBy.map((r) => r.fit), ['fits', "doesn't fit", 'fits']);
});

test('low confidence, no checks and no file show in the panel', () => {
  const v = openRowView(card({ confidence: '', checks: [], versionId: '' }));
  assert.deepEqual(fact(v, 'confidence'), { key: 'confidence', label: 'Confidence', value: 'Low', tone: 'needs' });
  assert.equal(fact(v, 'checks')?.value, 'None ran');
  assert.deepEqual(fact(v, 'tick'), { key: 'tick', label: "Can't tick", value: 'Modrinth gave no file', tone: 'needs' });
});

test('check lines use the short label and fall back to blockers on old rows', () => {
  assert.deepEqual(
    checkLines({ checks: [chk('a', 'ok', 'Here.'), { id: 'b', label: '', state: 'warn', detail: 'Only detail.' }], inconclusive: [{ modId: 'x', displayName: 'Xaero', why: 'no range' }], blockers: [], coUpdates: [] }).map((c) => c.text),
    ['Label a', 'Only detail.', 'Xaero: no range.'],
  );
  assert.deepEqual(
    checkLines({ checks: [], inconclusive: [], blockers: [{ modId: 'r', displayName: 'Registrate', kind: 'need_install', detail: 'not installed' }], coUpdates: [] }).map((c) => [c.state, c.text]),
    [['fail', 'Registrate']],
  );
});

test('release notes show four lines, the rest behind Show all', () => {
  assert.deepEqual(notesPreview(['a', 'b']), { shown: ['a', 'b'], more: 0 });
  assert.deepEqual(notesPreview(['a', 'b', 'c', 'd', 'e', 'f']), { shown: ['a', 'b', 'c', 'd'], more: 2 });
});

test('Update together groups dependent mods with required library updates and Select all safe brings them along', () => {
  const moon = card({
    modId: 'moonlight',
    displayName: 'Moonlight',
    band: 'caution',
    reason: 'others_rely',
    reasonLabel: 'Other mods rely on it',
    versionId: 'v-moon-3.9',
  });
  const supp = card({
    modId: 'supplementaries',
    displayName: 'Supplementaries',
    band: 'caution',
    reason: 'update_together',
    reasonLabel: 'Update together',
    versionId: 'v-supp-4.1.7',
    coUpdates: [{
      modId: 'moonlight',
      displayName: 'Moonlight',
      reason: 'needed_by_new_version',
      requiredRange: '[1.21.1-3.9.0,)',
      detail: 'Supplementaries needs Moonlight 3.9.0 or newer.',
    }],
  });
  const amd = card({
    modId: 'amendments',
    displayName: 'Amendments',
    band: 'caution',
    reason: 'update_together',
    reasonLabel: 'Update together',
    versionId: 'v-amd-2.3.6',
    coUpdates: [{
      modId: 'moonlight',
      displayName: 'Moonlight',
      reason: 'needed_by_new_version',
      requiredRange: '[1.21.1-3.8.7,)',
      detail: 'Amendments needs Moonlight 3.8.7 or newer.',
    }],
  });
  const jei = card({ modId: 'jei', displayName: 'JEI', band: 'safe', versionId: 'v-jei' });
  const list = [jei, supp, amd, moon];

  const groups = groupUpdates(list);
  assert.deepEqual(
    groups.map((g) => [g.title, g.rows.map((r) => r.displayName)]),
    [
      ['Safe', ['JEI']],
      ['Update together', ['Amendments', 'Moonlight', 'Supplementaries']],
    ],
  );
  assert.equal(lockedHint(list, false), null);

  const picked = pickAllSafe(list);
  assert.deepEqual(picked, { jei: true, supplementaries: true, amendments: true, moonlight: true });
  assert.equal(isUpdateTicked(moon, picked, false, list), true);
  assert.equal(isUpdateTicked(supp, picked, false, list), true);

  const singleReasons = autoIncludeReasons([supp, moon]);
  assert.equal(singleReasons.get('moonlight'), 'Also updates Moonlight: Supplementaries needs it');

  const multiReasons = autoIncludeReasons([supp, amd, moon]);
  assert.equal(multiReasons.get('moonlight'), 'Also updates Moonlight: Supplementaries and Amendments need it');
});

test('buildGroupedUpdateDisplay collapses ready groups into one row, keeps blocked groups separate, and pickAllSafe skips blocked groups', () => {
  const supp = card({ modId: 'supplementaries', displayName: 'Supplementaries', band: 'caution', reason: 'update_together', versionId: 'v-supp', planGroupId: 'grp-ml', planStatus: 'ready' });
  const amd = card({ modId: 'amendments', displayName: 'Amendments', band: 'caution', reason: 'update_together', versionId: 'v-amd', planGroupId: 'grp-ml', planStatus: 'ready' });
  const moon = card({ modId: 'moonlight', displayName: 'Moonlight Lib', band: 'caution', reason: 'update_together', versionId: 'v-moon', planGroupId: 'grp-ml', planStatus: 'ready' });
  const jei = card({ modId: 'jei', displayName: 'JEI', band: 'safe', versionId: 'v-jei', planGroupId: 'safe-jei', planStatus: 'ready' });
  const blocked = card({ modId: 'dndesires', displayName: "Create: Dreams n' Desires", band: 'caution', versionId: 'v-dn', planGroupId: 'blocked-dndesires', planStatus: 'blocked', planReason: "Needs Pym 1.2.0 or newer, which is not installed." });
  const updatePlan: ModUpdatePlan = {
    groups: [
      {
        id: 'grp-ml',
        status: 'ready',
        label: 'Supplementaries + Amendments + Moonlight Lib: update together',
        seed_mod_ids: ['supplementaries', 'amendments', 'moonlight'],
        steps: [
          { mod_id: 'supplementaries', display_name: 'Supplementaries', why: 'You selected this update.' },
          { mod_id: 'amendments', display_name: 'Amendments', why: 'You selected this update.' },
          { mod_id: 'moonlight', display_name: 'Moonlight Lib', added_automatically: true, why: 'Supplementaries and Amendments need it' },
        ],
      },
      {
        id: 'blocked-dndesires',
        status: 'blocked',
        label: "Create: Dreams n' Desires",
        seed_mod_ids: ['dndesires'],
        steps: [],
        reason: "Needs Pym 1.2.0 or newer, which is not installed.",
      },
    ],
  };

  const list = [jei, supp, amd, moon, blocked];
  const display = buildGroupedUpdateDisplay(list, updatePlan);
  assert.deepEqual(display.map((s) => s.title), ['Safe', 'Update together', "Can't update yet"]);
  const togetherSec = display.find((s) => s.id === 'together')!;
  assert.equal(togetherSec.entries.length, 1);
  assert.equal(togetherSec.entries[0]?.kind, 'group');
  if (togetherSec.entries[0]?.kind === 'group') {
    assert.equal(togetherSec.entries[0].title, 'Supplementaries + Amendments + Moonlight Lib: update together');
    assert.equal(togetherSec.entries[0].whyByModId.get('moonlight'), 'Supplementaries and Amendments need it');
  }
  const picked = pickAllSafe(list, updatePlan);
  assert.deepEqual(picked, { jei: true, supplementaries: true, amendments: true, moonlight: true, dndesires: false });
});

test('bundled jar-in-jar deps add Included in jar fact and plain note in openRowView', () => {
  const v = openRowView(card({ bundledDeps: ['constants_manager 1.1.0'] }));
  assert.deepEqual(fact(v, 'bundled'), {
    key: 'bundled',
    label: 'Included in jar',
    value: 'constants_manager 1.1.0',
    tone: 'good',
  });
  assert.equal(
    v.bundledNote,
    'Comes with constants_manager 1.1.0 bundled inside this update jar, so nothing extra needs installing.',
  );
});

test('dependents callout explains when a relying mod updates together in the same group', () => {
  const out = updateCallouts(
    card({
      latestCompatible: '1.3.0',
      reason: 'update_together',
      dependents: [{ modId: 'extra_gauges', displayName: 'Create: Extra Gauges', mandatory: true, inRange: 'yes' }],
      coUpdates: [{ modId: 'extra_gauges', displayName: 'Create: Extra Gauges', detail: 'Needs to update with Deployer', reason: 'updated_with_plan' }],
      checks: [chk('dependents', 'warn', 'Test after updating.')],
    }),
  );
  assert.equal(
    out[0]?.text,
    'Create: Extra Gauges relies on this mod. It updates together with this one here, so restart and check everything still works after the update.',
  );
});
