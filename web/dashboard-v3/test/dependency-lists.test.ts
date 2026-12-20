import assert from 'node:assert/strict';
import { test } from 'node:test';
import { buildDependencyLists, depStateWord, type DepRow } from '../src/pages/mods/dependencyLists';

const NAMES = [
  'Aeronautics', 'Bits n Bobs', 'Confectionery', 'Encased', 'Propulsion', 'QoL', 'CC Better Recipes', 'Colored Connections',
  'Connected', 'Copycats+', 'Enchantment Industry', 'Escalated', 'Flight Control', 'New Age', 'Numismatics', 'Pocket Sized',
  'Power Grid', "Steam 'n' Rails", 'Sophisticated Backpacks Integration',
];
const neededBy: DepRow[] = NAMES.map((name, i) => ({ id: `m${i}`, name, required: i < 17 }));
const needs: DepRow[] = [
  { id: 'ponder', name: 'Ponder', required: true },
  { id: 'flywheel', name: 'Flywheel', version: '1.0.1', required: true },
];

test('19 needed-by shows 8 and counts 11 hidden', () => {
  const l = buildDependencyLists({ modName: 'Create', needs, neededBy });
  assert.equal(l.neededBy.length, 8);
  assert.equal(l.hiddenNeededBy, 11);
  assert.equal(l.showSearch, true);
  assert.equal(l.needs.length, 2);
  assert.equal(l.hiddenNeeds, 0);
});

test('expanded shows all 19', () => {
  const l = buildDependencyLists({ modName: 'Create', needs, neededBy, expanded: true });
  assert.equal(l.neededBy.length, 19);
  assert.equal(l.hiddenNeededBy, 0);
});

test('required rows come first, then by name', () => {
  const l = buildDependencyLists({ modName: 'Create', needs, neededBy, expanded: true });
  assert.ok(l.neededBy.slice(0, 17).every((r) => r.required));
  assert.ok(l.neededBy.slice(17).every((r) => !r.required));
  assert.equal(l.needs[0]?.name, 'Flywheel');
  const reqNames = l.neededBy.slice(0, 17).map((r) => r.name);
  assert.deepEqual(reqNames, [...reqNames].sort((a, b) => a.localeCompare(b, undefined, { sensitivity: 'base' })));
});

test('query "rail" keeps only Steam n Rails', () => {
  const l = buildDependencyLists({ modName: 'Create', needs, neededBy, query: 'rail' });
  assert.deepEqual(l.neededBy.map((r) => r.name), ["Steam 'n' Rails"]);
  assert.equal(l.hiddenNeededBy, 0);
});

test('headlines', () => {
  assert.equal(
    buildDependencyLists({ modName: 'Create', needs, neededBy: NAMES.map((name, i) => ({ id: `r${i}`, name, required: true })) }).headline,
    'Turning Create off stops 19 mods from loading.',
  );
  assert.equal(buildDependencyLists({ modName: 'Create', needs, neededBy: [] }).headline, 'No other mod needs Create.');
  assert.equal(
    buildDependencyLists({ modName: 'Create', needs, neededBy: neededBy.slice(0, 3).map((r) => ({ ...r, required: false })) }).headline,
    "3 mods work better with Create but don't need it.",
  );
  assert.equal(
    buildDependencyLists({ modName: 'Create', needs, neededBy: [{ id: 'a', name: 'A', required: true }] }).headline,
    'Turning Create off stops 1 mod from loading.',
  );
});

test('search shows only past 12 rows in a list', () => {
  const few = buildDependencyLists({ modName: 'X', needs, neededBy: neededBy.slice(0, 12) });
  assert.equal(few.showSearch, false);
  assert.equal(few.hiddenNeededBy, 4);
});

test('state words are plain', () => {
  assert.equal(depStateWord('ok'), 'Fits');
  assert.equal(depStateWord('out_of_range'), 'Wrong version');
  assert.equal(depStateWord('not_checked'), 'Not checked');
  assert.equal(depStateWord('missing'), 'Not installed');
});
