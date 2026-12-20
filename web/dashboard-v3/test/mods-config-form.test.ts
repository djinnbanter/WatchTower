import assert from 'node:assert/strict';
import test from 'node:test';
import { parseNotes, parseRange } from '../src/pages/mods/tomlComments';
import {
  buildSections,
  changedPaths,
  controlFor,
  defaultValue,
  differsFromDefault,
  filterSections,
  notDefaultPaths,
  rangeError,
  readableName,
  resetToDefault,
  sectionTitle,
  selectOptions,
} from '../src/pages/mods/configForm';
import {
  applyTomlValues,
  coerceFields,
  flattenLeaves,
  parseTomlForm,
  setFieldValueByPath,
} from '../src/pages/mods/tomlForm';

// Shapes copied from a real NeoForge/Create server config.
const CREATE = [
  '#.',
  "#Packmakers' control panel for internal recipe compat",
  '[recipes]',
  '\t#.',
  '\t#Allow the Mechanical Press to process entire stacks at a time.',
  '\tbulkPressing = false',
  '\t#.',
  '\t#The Maximum amount of ingredients that can be used to craft Firework Rockets',
  '\t#using Mechanical Crafters.',
  '\t# Default: 9',
  '\t# Range: > 1',
  '\tmaxFireworkIngredientsInCrafter = 9 # keep',
  '',
  '#.',
  "#Parameters and abilities of Create's kinetic mechanisms",
  '[kinetics]',
  '\t#.',
  '\t#How blocks behave when a contraption moves through them.',
  '\t#Allowed Values: ALL, CREEPERS, NONE',
  '\tcreeperDamage = "ALL"',
  '\t#.',
  '\t#[in Revolutions per Minute]',
  '\t#Minimum speed of rotation to be considered fast',
  '\t# Default: 100.0',
  '\t# Range: 0.0 ~ 65535.0',
  '\tfastSpeed = 100.0',
  '\t#Blocks never moved by a contraption.',
  '\t# Default: ["minecraft:bedrock"]',
  '\tfixedBlocks = ["minecraft:bedrock", "minecraft:barrier"]',
  '\tgreeting = "hello" # no notes',
  '',
].join('\n');

function leaf(fields: ReturnType<typeof parseTomlForm>['fields'], path: string) {
  const f = flattenLeaves(fields).find((l) => l.path === path);
  assert.ok(f, path);
  return f;
}

test('notes: description, default, range and allowed values are split', () => {
  const n = parseNotes(['.', 'First line.', 'Second line.', 'Default: 9', 'Range: > 1', 'Allowed Values: A, B , C']);
  assert.equal(n.comment, 'First line.\nSecond line.');
  assert.equal(n.default, '9');
  assert.deepEqual(n.allowed, ['A', 'B', 'C']);
  assert.deepEqual(n.range, { text: '> 1', min: '1', min_open: true });
  assert.equal(n.hint, 'Default: 9 | Range: > 1');
  assert.deepEqual(parseRange('0.0 ~ 65535.0'), { text: '0.0 ~ 65535.0', min: '0.0', max: '65535.0' });
  assert.deepEqual(parseRange('<= 5'), { text: '<= 5', max: '5' });
  assert.deepEqual(parseRange('-1.5 ~ 2'), { text: '-1.5 ~ 2', min: '-1.5', max: '2' });
});

test('parse keeps comments, defaults, ranges, allowed values and section comments', () => {
  const parsed = parseTomlForm(CREATE);
  assert.equal(parsed.formOk, true);
  const firework = leaf(parsed.fields, 'recipes.maxFireworkIngredientsInCrafter');
  assert.equal(
    firework.comment,
    'The Maximum amount of ingredients that can be used to craft Firework Rockets\nusing Mechanical Crafters.',
  );
  assert.equal(firework.default, '9');
  assert.equal(firework.range?.min_open, true);
  assert.deepEqual(leaf(parsed.fields, 'kinetics.creeperDamage').allowed, ['ALL', 'CREEPERS', 'NONE']);
  assert.equal(leaf(parsed.fields, 'kinetics.fastSpeed').comment?.startsWith('[in Revolutions per Minute]'), true);
  assert.equal(leaf(parsed.fields, 'kinetics.greeting').comment, undefined);
  assert.equal(parsed.fields[0]?.comment, "Packmakers' control panel for internal recipe compat");
  assert.equal(parsed.fields[1]?.comment, "Parameters and abilities of Create's kinetic mechanisms");
});

test('coerceFields carries the server notes through', () => {
  const out = coerceFields([
    {
      kind: 'table', key: 's', path: 's', section: '', comment: 'About s',
      children: [{
        kind: 'integer', key: 'a', path: 's.a', section: 's', value: 1, comment: 'About a', default: '1',
        range: { text: '0 ~ 5', min: '0', max: '5' }, allowed: ['1', '2'],
      }],
    },
  ]);
  assert.equal(out[0]?.comment, 'About s');
  const a = out[0]!.children![0]!;
  assert.equal(a.comment, 'About a');
  assert.equal(a.default, '1');
  assert.equal(a.range?.max, '5');
  assert.deepEqual(a.allowed, ['1', '2']);
});

test('readable names split camelCase, snake_case and kebab-case', () => {
  assert.equal(readableName('maxFireworkIngredientsInCrafter'), 'Max firework ingredients in crafter');
  assert.equal(readableName('tickrateSyncTimer'), 'Tickrate sync timer');
  assert.equal(readableName('allow_brewing_in_mixer'), 'Allow brewing in mixer');
  assert.equal(readableName('enable-cheat-mode'), 'Enable cheat mode');
  assert.equal(readableName('allowTNTDamage'), 'Allow TNT damage');
  assert.equal(readableName('fastSpeed'), 'Fast speed');
  assert.equal(readableName('x'), 'X');
  assert.equal(sectionTitle(''), 'General');
  assert.equal(sectionTitle('kinetics.stats'), 'Kinetics / Stats');
});

test('control type follows the kind and the allowed values', () => {
  const p = parseTomlForm(CREATE);
  assert.equal(controlFor(leaf(p.fields, 'recipes.bulkPressing')), 'toggle');
  assert.equal(controlFor(leaf(p.fields, 'recipes.maxFireworkIngredientsInCrafter')), 'number');
  assert.equal(controlFor(leaf(p.fields, 'kinetics.fastSpeed')), 'number');
  assert.equal(controlFor(leaf(p.fields, 'kinetics.creeperDamage')), 'select');
  assert.equal(controlFor(leaf(p.fields, 'kinetics.fixedBlocks')), 'list');
  assert.equal(controlFor(leaf(p.fields, 'kinetics.greeting')), 'text');
  assert.deepEqual(selectOptions(leaf(p.fields, 'kinetics.creeperDamage')), ['ALL', 'CREEPERS', 'NONE']);
  assert.deepEqual(
    selectOptions({ kind: 'string', key: 'k', path: 'k', section: '', value: 'a', allowed: ['"a"', "'b'"] }),
    ['a', 'b'],
  );
  // numbers only get a dropdown when every option is a number
  assert.equal(controlFor({ kind: 'integer', key: 'k', path: 'k', section: '', value: 1, allowed: ['1', '2'] }), 'select');
  assert.equal(controlFor({ kind: 'integer', key: 'k', path: 'k', section: '', value: 1, allowed: ['one', '2'] }), 'number');
});

test('range check says what is allowed', () => {
  const p = parseTomlForm(CREATE);
  const firework = leaf(p.fields, 'recipes.maxFireworkIngredientsInCrafter');
  assert.equal(rangeError(firework, '9'), null);
  assert.equal(rangeError(firework, '2'), null);
  assert.equal(rangeError(firework, '1'), 'Must be more than 1.');
  assert.equal(rangeError(firework, '-4'), 'Must be more than 1.');
  const fast = leaf(p.fields, 'kinetics.fastSpeed');
  assert.equal(rangeError(fast, '70000'), 'Use a value from 0.0 to 65535.0.');
  assert.equal(rangeError(fast, '-1'), 'Use a value from 0.0 to 65535.0.');
  assert.equal(rangeError(fast, '0.0'), null);
  assert.equal(rangeError(fast, 'abc'), null); // bad text is the number check's job
  assert.equal(rangeError({ kind: 'integer', key: 'k', path: 'k', section: '', value: 1, range: { text: '>= 3', min: '3' } }, '2'), 'Must be at least 3.');
  assert.equal(rangeError({ kind: 'integer', key: 'k', path: 'k', section: '', value: 1, range: { text: '<= 3', max: '3' } }, '4'), 'Must be at most 3.');
  assert.equal(rangeError({ kind: 'integer', key: 'k', path: 'k', section: '', value: 1, range: { text: '< 3', max: '3', max_open: true } }, '3'), 'Must be less than 3.');
});

test('default chip: differs, reset, and quoted or list defaults', () => {
  const p = parseTomlForm(CREATE);
  const firework = leaf(p.fields, 'recipes.maxFireworkIngredientsInCrafter');
  assert.equal(differsFromDefault(firework), false);
  const edited = setFieldValueByPath(p.fields, firework.path, 12, '12');
  assert.equal(differsFromDefault(leaf(edited, firework.path)), true);
  const reset = resetToDefault(edited, firework.path);
  assert.equal(leaf(reset, firework.path).value, 9);
  assert.equal(differsFromDefault(leaf(reset, firework.path)), false);

  // a float default keeps its text
  const fast = setFieldValueByPath(p.fields, 'kinetics.fastSpeed', 250, '250');
  const fastReset = resetToDefault(fast, 'kinetics.fastSpeed');
  assert.deepEqual(defaultValue(leaf(fastReset, 'kinetics.fastSpeed')), { value: 100, raw: '100.0' });
  assert.equal(leaf(fastReset, 'kinetics.fastSpeed').raw, '100.0');

  // list default
  const blocks = leaf(p.fields, 'kinetics.fixedBlocks');
  assert.equal(differsFromDefault(blocks), true);
  assert.deepEqual(resetToDefault(p.fields, blocks.path).length, p.fields.length);
  assert.deepEqual(leaf(resetToDefault(p.fields, blocks.path), blocks.path).value, ['minecraft:bedrock']);

  // no default or unreadable default: no chip
  assert.equal(differsFromDefault(leaf(p.fields, 'kinetics.greeting')), false);
  assert.equal(defaultValue({ kind: 'integer', key: 'k', path: 'k', section: '', value: 1, default: 'lots' }), null);
  assert.deepEqual(defaultValue({ kind: 'string', key: 'k', path: 'k', section: '', value: 'x', default: '"Hello"' }), { value: 'Hello' });
  assert.deepEqual(defaultValue({ kind: 'bool', key: 'k', path: 'k', section: '', value: false, default: 'true' }), { value: true });
});

test('sections: one card per table, a General card for loose keys', () => {
  const withRoot = parseTomlForm('top = 1\n\n#About a\n[a]\nx = 1\n\n[a.b]\ny = 2\n');
  const cards = buildSections(withRoot.fields);
  assert.deepEqual(cards.map((c) => c.title), ['General', 'A', 'A / B']);
  assert.equal(cards[1]?.comment, 'About a');
  assert.deepEqual(cards[2]?.rows.map((r) => r.path), ['a.b.y']);
  const create = buildSections(parseTomlForm(CREATE).fields);
  assert.deepEqual(create.map((c) => c.path), ['recipes', 'kinetics']);
  assert.equal(create[0]?.rows.length, 2);
});

test('changed set counts unsaved edits', () => {
  const p = parseTomlForm(CREATE);
  assert.equal(changedPaths(p.fields, p.fields).size, 0);
  let edited = setFieldValueByPath(p.fields, 'recipes.bulkPressing', true);
  edited = setFieldValueByPath(edited, 'kinetics.greeting', 'hi');
  assert.deepEqual([...changedPaths(edited, p.fields)].sort(), ['kinetics.greeting', 'recipes.bulkPressing']);
});

test('Not default filter keeps settings whose value differs from the documented default', () => {
  const p = parseTomlForm(CREATE);
  const leaves = flattenLeaves(p.fields).filter((l) => differsFromDefault(l));
  const expected = new Set(leaves.map((l) => l.path));
  assert.deepEqual(notDefaultPaths(p.fields), expected);
  const cards = buildSections(p.fields);
  const only = filterSections(cards, { query: '', notDefaultOnly: true, notDefault: expected });
  assert.deepEqual(only.flatMap((c) => c.rows.map((r) => r.path)).sort(), [...expected].sort());
  // editing a value back to its default drops it from the set
  let edited = p.fields;
  for (const path of expected) edited = resetToDefault(edited, path);
  assert.equal(notDefaultPaths(edited).size, 0);
  assert.equal(filterSections(cards, { query: '', notDefaultOnly: false, notDefault: expected }).length, 2);
});

test('search matches name, raw key, description and section', () => {
  const cards = buildSections(parseTomlForm(CREATE).fields);
  const none = new Set<string>();
  const paths = (q: string) => filterSections(cards, { query: q, notDefaultOnly: false, notDefault: none }).flatMap((c) => c.rows.map((r) => r.path));
  assert.deepEqual(paths('firework'), ['recipes.maxFireworkIngredientsInCrafter']);
  assert.deepEqual(paths('BULK PRESSING'), ['recipes.bulkPressing']);
  assert.deepEqual(paths('revolutions'), ['kinetics.fastSpeed']);
  assert.deepEqual(paths('fast_speed'), ['kinetics.fastSpeed']);
  assert.equal(paths('kinetic').length, 4); // section name and comment match: whole card
  assert.deepEqual(paths('zzz'), []);
});

test('saving rewrites only the value tokens: comments and layout stay', () => {
  const p = parseTomlForm(CREATE);
  let f = setFieldValueByPath(p.fields, 'recipes.maxFireworkIngredientsInCrafter', 20, '20');
  f = setFieldValueByPath(f, 'kinetics.creeperDamage', 'NONE');
  f = setFieldValueByPath(f, 'recipes.bulkPressing', true);
  const out = applyTomlValues(CREATE, f);
  const expected = CREATE
    .replace('maxFireworkIngredientsInCrafter = 9 # keep', 'maxFireworkIngredientsInCrafter = 20 # keep')
    .replace('creeperDamage = "ALL"', 'creeperDamage = "NONE"')
    .replace('bulkPressing = false', 'bulkPressing = true');
  assert.equal(out, expected);
  // reset writes the default back and leaves the file as it was
  const back = resetToDefault(f, 'recipes.maxFireworkIngredientsInCrafter');
  assert.match(applyTomlValues(CREATE, back), /maxFireworkIngredientsInCrafter = 9 # keep/);
  assert.equal(applyTomlValues(CREATE, p.fields), CREATE);
});
