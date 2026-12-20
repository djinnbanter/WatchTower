import { test } from 'node:test';
import assert from 'node:assert/strict';
import { useModListLines, installedFromLog, readModList, loadedFromLog } from './logModList.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';
import { classifyModErrorLine } from './modErrorCategory.js';
import { narrateCrash } from './crashNarrator.js';

// LL4 Task 8, twin of Ll4Task8ModTableTest.java. The list comes from the built-in rulebook.
const book = await loadBuiltinBundle();
useModListLines(book.lists);

const BOOT = '[30Nov2026 10:00:00.000] [main/INFO] [x/LOADING]: ';
const ids = (lines) => [...readModList(lines).ids].sort();

test('a row whose first cell is a cut name is read', () => {
  const r = readModList(['\t\tMod List:',
    '\t\t\tvery-long-example-mod-file-na...|Example Mod|examplemod|1.2.0|Manifest: NOSIGNATURE',
    '\t\t\tminecraft.jar|Minecraft|minecraft|1.21.1|Manifest: a1:d4']);
  assert.deepEqual([...r.ids], ['examplemod']);
  assert.equal(r.complete, true);
});

test('a row with the name first is read', () => {
  assert.deepEqual(ids(['\t\tMod List:', '\t\t\tExample Mod|examplemod|1.2.0|Manifest: NOSIGNATURE']), ['examplemod']);
});

test('ids that start with a digit are read', () => {
  assert.deepEqual(ids(['\t\tMod List:', '\t\t\tfile-3d.jar|Three D|3dexample|1.0|Manifest: NOSIGNATURE']), ['3dexample']);
  assert.deepEqual(ids(['\t\tMod List:', '\t\tThree D 1.0.0 (3dexample)']), ['3dexample']);
  assert.deepEqual(ids([`${BOOT}Loading 1 mods:`, '\t- 3dexample 1.0.0']), ['3dexample']);
});

test('a cut-off row makes the list incomplete and gives no list', () => {
  const cutTable = ['\t\tMod List:', '\t\t\talpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE', '\t\t\tbeta-2.0.jar|Beta|beta|2.'];
  assert.equal(readModList(cutTable).complete, false);
  assert.equal(installedFromLog(cutTable).size, 0);
  assert.equal(readModList(['\t\tMod List:', '\t\tAlpha Mod 1.0.0 (alpha)', '\t\tBeta Mod 2.0 (be']).complete, false);
  assert.equal(readModList([`${BOOT}Loading 3 mods:`, '\t- alpha 1.0.0', '\t- beta']).complete, false);
});

test('a list that ends cleanly is complete', () => {
  const lines = ['\t\tMod List:', '\t\t\talpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE', '', `${BOOT}next record`];
  assert.equal(readModList(lines).complete, true);
  assert.deepEqual([...installedFromLog(lines)], ['alpha']);
});

test('near-miss lines add no id and no incomplete mark', () => {
  const r = readModList(['\t\tMod List:', '\t\t\tName|File|Mod Id|Version|Manifest',
    '\t\t\talpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE', `${BOOT}later`, '\tcol one | col two | stuff']);
  assert.deepEqual([...r.ids], ['alpha']);
  assert.equal(r.complete, true);
  assert.equal(readModList(['\tsome | table | of | numbers | 12']).ids.size, 0);
});

test('a later complete list wins over an earlier cut-off one', () => {
  const r = readModList(['\t\tMod List:', '\t\tOld Mod 1.0 (ol', `${BOOT}restart`, '\t\tMod List:', '\t\tKeep Mod 1.0 (keepmod)']);
  assert.equal(r.complete, true);
  assert.deepEqual([...r.ids], ['keepmod']);
});

test('loaded frames stay apart from table ids', () => {
  const lines = ['\t\tMod List:', '\t\tAlpha Mod 1.0 (alpha)',
    '\tat TRANSFORMER/gammamod@1.0.0/com.example.gamma.Thing.run(Thing.java:10)',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.X.y(X.java:1)'];
  assert.deepEqual([...readModList(lines).ids], ['alpha']);
  assert.deepEqual([...loadedFromLog(lines)], ['gammamod']);
});

test('a file named compat or integration is not a folder', () => {
  const line = (id) => `[12:00:00] [Worker-Main-1/ERROR] [minecraft/RecipeManager]: Parsing error loading recipe ${id}`;
  assert.equal(classifyModErrorLine(line('connector:recipes/emi/compat')).relatedMod, null);
  assert.equal(classifyModErrorLine(line('connector:recipes/emi/integration')).relatedMod, null);
  assert.equal(classifyModErrorLine(line('connector:recipes/integration/emi/test_recipe')).relatedMod, 'emi');
});

test('the narrator keeps an installed mod file with a digit id', () => {
  const crash = { description: 'Exception in server tick loop', exception: 'net.neoforged.fml.ModLoadingException: example failed', mod_file: '3dexample' };
  const cls = { category: 'mod', failure_kind: 'mod_load_other', details: {}, fix_hints: [] };
  const text = { 'text.crash.narrator.mod_load_generic': 'load failed {mod}' };
  const withMods = narrateCrash(crash, { ...cls }, text, [{ id: '3dexample' }]);
  const without = narrateCrash(crash, { ...cls }, text, null);
  assert.ok(JSON.stringify(withMods).includes('3dexample'), JSON.stringify(withMods));
  assert.ok(!JSON.stringify(without).includes('3dexample'), JSON.stringify(without));
});

// Fix round 1 (twins of the Java tests).
test('lines after the table do not spoil it', () => {
  for (const after of ['\t\tOpenGL | x | y', '\tJEI: a | b', '\t\t- extra', '\tCaused by: foo (bar']) {
    const r = readModList(['\t\tMod List:', '\t\t\talpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE', after]);
    assert.equal(r.complete, true, after);
    assert.deepEqual([...r.ids], ['alpha'], after);
  }
});

test('a cut row still counts right after the rows', () => {
  assert.equal(readModList(['\t\tMod List:', '\t\t\talpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE',
    '\t\t\tbeta-2.0.jar|Beta|beta|2.']).complete, false);
});

test('a long first cell and a dashed id are read', () => {
  const r = readModList(['\t\tMod List:', `\t\t\t${'n'.repeat(150)}.jar|Long|longmod|1.0|Manifest: NOSIGNATURE`,
    '\t\t\tgam-ma.jar|Gamma|gam-ma|1.0|Manifest: NOSIGNATURE']);
  assert.deepEqual([...r.ids].sort(), ['gam-ma', 'longmod']);
  assert.equal(r.complete, true);
});

test('a Manifest row with no id makes the list incomplete; a core id row does not', () => {
  assert.equal(readModList(['\t\tMod List:', '\t\t\talpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE',
    '\t\t\tx.jar|X|!!|1.0|Manifest: NOSIGNATURE']).complete, false);
  assert.equal(readModList(['\t\tMod List:', '\t\t\tminecraft.jar|Minecraft|minecraft|1.21.1|Manifest: a1:d4',
    '\t\t\talpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE']).complete, true);
});

test('a cut head with an open list is incomplete', () => {
  const lines = ['\t\tMod List:', '\t\t\talpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE'];
  assert.equal(readModList(lines, true).complete, false);
  assert.equal(readModList(lines, false).complete, true);
  assert.equal(installedFromLog(lines, true).size, 0);
  assert.equal(readModList([...lines, `${BOOT}next`], true).complete, true);
});
