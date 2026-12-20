import assert from 'node:assert/strict';
import test from 'node:test';
import {
  bandWord,
  checkMark,
  clearPicks,
  confidenceBars,
  dependencyPicture,
  pickAllSafe,
  pickedLine,
  riskChip,
  updateDependencyRows,
  updateRowBody,
} from '../src/pages/mods/updatesView';
import {
  beforeYouGo,
  canDismiss,
  cancelLabel,
  groupMutateRows,
  mutateRows,
  mutateTitle,
  progressLine,
  restartLine,
  resultRows,
  resultSummary,
  stepViews,
} from '../src/pages/mods/mutateView';
import { readImpactWhy } from '../src/pages/mods/view';

test('band words', () => {
  assert.equal(bandWord('safe'), 'Safe');
  assert.equal(bandWord('caution'), 'Check first');
  assert.equal(bandWord('unknown'), 'Check first');
  assert.equal(bandWord('breaking'), 'Would break');
});

test('chip says why when the server did, and never overrides Safe', () => {
  assert.deepEqual(riskChip('caution', 'Other mods rely on it'), { label: 'Other mods rely on it', tone: 'needs' });
  assert.deepEqual(riskChip('breaking', 'Needs another mod'), { label: 'Needs another mod', tone: 'serious' });
  assert.equal(riskChip('safe', 'Nothing in the way').label, 'Safe');
  assert.equal(riskChip('caution').label, 'Check first');
  assert.equal(riskChip('breaking', '  ').label, 'Would break');
});

test('check marks and confidence bars', () => {
  assert.equal(checkMark('ok').glyph, '✓');
  assert.equal(checkMark('warn').glyph, '!');
  assert.equal(checkMark('fail').glyph, '✕');
  assert.equal(checkMark('unknown').glyph, '?');
  assert.equal(confidenceBars('high'), 3);
  assert.equal(confidenceBars('Medium'), 2);
  assert.equal(confidenceBars('low'), 1);
  assert.equal(confidenceBars(''), 1);
});

test('A6 fields are read, and an old row reads as empty lists', () => {
  const none = readImpactWhy({ mod_id: 'x' });
  assert.deepEqual(none.checks, []);
  assert.deepEqual(none.inconclusive, []);
  assert.equal(none.reason, undefined);
  const row = readImpactWhy({
    impact_reason: 'could_not_check',
    impact_label: "Couldn't check",
    dependency_state: 'fetch_failed',
    confidence_why: 'Because.',
    impact_checks: [
      { id: 'dep_data', label: 'Dependency data', state: 'unknown', detail: 'No answer.' },
      { id: 'x', label: 'Bad state', state: 'weird', detail: '' },
      { id: '', label: 'No id', state: 'ok', detail: '' },
    ],
    impact_inconclusive: [{ mod_id: 'a', display_name: 'Addon', why: 'its range could not be read' }],
  });
  assert.equal(row.reason, 'could_not_check');
  assert.equal(row.dependencyState, 'fetch_failed');
  assert.equal(row.checks.length, 2);
  assert.equal(row.checks[1]?.state, 'unknown');
  assert.equal(row.inconclusive[0]?.displayName, 'Addon');
  assert.equal(readImpactWhy({ impact_reason: 'nonsense' }).reason, undefined);
});

const card = {
  displayName: 'Create',
  currentVersion: '6.0.0',
  latestCompatible: '6.0.1',
  blockers: [
    { modId: 'flywheel', displayName: 'Flywheel', kind: 'need_install', detail: '' },
    { modId: 'old', displayName: 'Old Lib', kind: 'conflict', detail: '' },
    { modId: 'addon', displayName: 'Addon', kind: 'need_co_update', detail: '' },
  ],
  coUpdates: [],
  dependents: [
    { modId: 'addon', displayName: 'Addon', mandatory: true, range: '[6.0.0,6.0.0]', inRange: 'no' as const },
    { modId: 'ok', displayName: 'Fine', mandatory: true, range: '[6.0,)', inRange: 'yes' as const },
    { modId: 'any', displayName: 'Any', mandatory: true, inRange: 'yes' as const },
    { modId: 'odd', displayName: 'Odd', mandatory: true, range: '??', inRange: 'unknown' as const },
    { modId: 'legacy', displayName: 'Legacy', mandatory: true },
  ],
  relatedPair: 'flywheel',
  relatedPairName: 'Flywheel',
};

test('dependency picture: left is what to install, right is who relies on it', () => {
  const p = dependencyPicture(card);
  assert.equal(p.center.name, 'Create');
  assert.deepEqual(p.left.map((n) => [n.name, n.badge]), [['Flywheel', 'Install'], ['Old Lib', 'Clashes']]);
  assert.deepEqual(p.right.map((n) => n.badge), ['Out of range', 'In range', 'Any version', 'Not checked', 'Not checked']);
  assert.equal(p.right[0]?.tone, 'serious');
  assert.equal(p.right[1]?.tone, 'good');
});

test('dependency picture caps each side and counts what it hides', () => {
  const many = Array.from({ length: 8 }, (_, i) => ({ modId: `m${i}`, displayName: `M${i}`, mandatory: true, inRange: 'yes' as const }));
  const p = dependencyPicture({ ...card, blockers: [], relatedPair: undefined, dependents: many });
  assert.equal(p.right.length, 5);
  assert.equal(p.hiddenRight, 3);
  assert.equal(p.left.length, 0);
});

test('batch bar helpers', () => {
  assert.equal(pickedLine(3, 12), '3 of 12 picked');
  const rows = [
    { modId: 'a', band: 'safe' as const, versionId: 'v' },
    { modId: 'b', band: 'caution' as const, versionId: 'v' },
    { modId: 'c', band: 'safe' as const, versionId: '' },
  ];
  assert.deepEqual(pickAllSafe(rows), { a: true, b: false, c: false });
  assert.deepEqual(clearPicks(rows), { a: false, b: false, c: false });
});

test('popup titles count the mods', () => {
  const three = [{ label: 'A' }, { label: 'B' }, { label: 'C' }];
  assert.equal(mutateTitle('batch', three), 'Update 3 mods');
  assert.equal(mutateTitle('batch', [{ label: 'A' }]), 'Update 1 mod');
  assert.equal(mutateTitle('swap', [{ label: 'Create' }]), 'Update Create');
  assert.equal(mutateTitle('disable', [{ label: 'Create' }]), 'Turn off Create');
  assert.equal(mutateTitle('undo', [{ label: 'Create' }]), 'Undo the change to Create');
});

test('restart line names the fact once', () => {
  assert.match(restartLine(true), /next restart/);
  assert.match(restartLine(true), /won't restart the server/);
  assert.doesNotMatch(restartLine(false), /restart it/);
});

test('rows carry a version pill and a band word; non-safe rows group apart with their reason', () => {
  const rows = mutateRows([
    { modId: 'a', label: 'A', fromVersion: '1.0', toVersion: '1.1', band: 'safe' },
    { modId: 'b', label: 'B', fromVersion: '2.0', toVersion: '2.1', band: 'caution', reasonLabel: 'Update together', reasonText: 'Addon only takes 2.0.' },
    { modId: 'c', label: 'C', band: 'breaking', reasonLabel: 'Needs another mod' },
  ]);
  assert.equal(rows[0]?.versionPill, '1.0 → 1.1');
  assert.equal(rows[2]?.versionPill, null);
  assert.equal(rows[1]?.bandWord, 'Check first');
  assert.equal(rows[1]?.chipLabel, 'Update together');
  assert.equal(rows[1]?.reasonText, 'Addon only takes 2.0.');
  assert.equal(rows[2]?.reasonText, 'Needs another mod');
  assert.equal(rows[0]?.reasonText, '');
  const g = groupMutateRows(rows);
  assert.deepEqual(g.safe.map((r) => r.modId), ['a']);
  assert.deepEqual(g.other.map((r) => r.modId), ['b', 'c']);
});

test('Before you go only shows when there is something to know', () => {
  assert.equal(beforeYouGo({ kind: 'batch', items: [{ modId: 'a', label: 'A', band: 'safe' }], worldRiskReasons: [] }), null);
  const risky = beforeYouGo({
    kind: 'batch',
    items: [{ modId: 'b', label: 'B', band: 'caution', reasonText: 'Addon relies on it.' }],
    worldRiskReasons: [],
  });
  assert.deepEqual(risky?.blockers, ['B: Addon relies on it.']);
  const off = beforeYouGo({
    kind: 'disable',
    items: [{ modId: 'c', label: 'C', dependents: ['X', 'Y', 'X'] }],
    worldRiskReasons: ['Adds blocks to the world'],
  });
  assert.deepEqual(off?.relyOn, ['X', 'Y']);
  assert.deepEqual(off?.worldRisk, ['Adds blocks to the world']);
});

test('step checklist fills in live', () => {
  assert.deepEqual(stepViews('swap', 'confirm', undefined).map((s) => s.state), ['pending', 'pending', 'pending', 'pending', 'pending']);
  assert.equal(stepViews('swap', 'confirm', undefined)[2]?.label, 'Check what each new version needs');
  assert.deepEqual(stepViews('swap', 'running', 'verifying').map((s) => s.state), ['done', 'active', 'pending', 'pending', 'pending']);
  assert.deepEqual(stepViews('swap', 'running', 'checking').map((s) => s.state), ['done', 'done', 'active', 'pending', 'pending']);
  assert.deepEqual(stepViews('swap', 'running', undefined).map((s) => s.state), ['active', 'pending', 'pending', 'pending', 'pending']);
  assert.deepEqual(stepViews('swap', 'done', 'done').map((s) => s.state), ['done', 'done', 'done', 'done', 'done']);
  assert.deepEqual(stepViews('swap', 'failed', 'failed', 'backing_up').map((s) => s.state), ['done', 'done', 'done', 'failed', 'pending']);
  assert.deepEqual(stepViews('disable', 'running', undefined).map((s) => s.state), ['active']);
});

test('progress line', () => {
  const job = { state: 'fetching', steps: [{ state: 'done' }, { state: 'fetching' }, { state: 'queued' }] };
  assert.equal(progressLine('batch', 'running', job, 3), 'Downloading 2 of 3');
  assert.equal(progressLine('batch', 'running', { state: 'applying', steps: [{ state: 'done' }, { state: 'done' }, { state: 'applying' }] }, 3), 'Swapping in 3 of 3');
  assert.equal(progressLine('swap', 'running', { state: 'verifying' }, 1), 'Checking…');
  assert.equal(progressLine('batch', 'confirm', job, 3), '');
});

test('result rows: updated, failed, skipped', () => {
  const items = [{ modId: 'a', label: 'A' }, { modId: 'b', label: 'B' }, { modId: 'c', label: 'C' }];
  const rows = resultRows(
    'batch',
    items,
    { state: 'failed', error: 'x', steps: [{ mod_id: 'a', state: 'done' }, { mod_id: 'b', state: 'failed', error: 'Hash did not match.' }, { mod_id: 'c', state: 'queued' }] },
    'failed',
  );
  assert.deepEqual(rows.map((r) => r.outcome), ['updated', 'failed', 'skipped']);
  assert.equal(rows[1]?.why, 'Hash did not match.');
  assert.match(rows[2]?.why ?? '', /earlier update failed/);
  assert.equal(resultSummary(rows), '1 updated, 1 skipped, 1 failed');
  assert.deepEqual(resultRows('swap', [items[0]!], { state: 'done', steps: [] }, 'done').map((r) => r.outcome), ['updated']);
});

test('no dismissing mid-run, and Cancel reads Running', () => {
  assert.equal(canDismiss('running'), false);
  assert.equal(canDismiss('confirm'), true);
  assert.equal(canDismiss('done'), true);
  assert.equal(cancelLabel('running'), 'Running…');
  assert.equal(cancelLabel('confirm'), 'Cancel');
});

test('dependency lists for an update row keep the same words as the picture, with the fit from the server as state', () => {
  const rows = updateDependencyRows(card);
  assert.deepEqual(rows.needs.map((n) => [n.name, n.badge?.label]), [['Flywheel', 'Install'], ['Old Lib', 'Clashes']]);
  assert.deepEqual(rows.neededBy.map((n) => n.state), ['out_of_range', 'ok', 'ok', 'not_checked', 'not_checked']);
});

test('update row body has one verdict and folds the five checks', () => {
  const checks = ['deps_installed', 'versions_in_range', 'dependents', 'conflicts', 'dep_data'].map((id) => ({ id, label: id, state: 'ok' as const, detail: '' }));
  const body = updateRowBody({ ...card, impactSummary: 'Woodworks relies on this mod.', confidence: 'low', confidenceWhy: 'Only the installed mods were compared.', checks, changelog: '- Fix a crash' } as never);
  assert.equal(body.verdict, 'Woodworks relies on this mod.');
  assert.equal(body.checks.length, 5);
  assert.equal(body.checksFolded, true);
  assert.equal(body.checksLabel, 'Show the 5 checks');
  assert.deepEqual(body.sure, { word: 'Low', bars: 1, why: 'Only the installed mods were compared.' });
  assert.deepEqual(body.notes, ['• Fix a crash']);
});

test('a row saved before beta.3 has no checks to fold', () => {
  const body = updateRowBody({ ...card, confidence: 'low', checks: [] } as never);
  assert.equal(body.checksFolded, false);
});
