import { test } from 'node:test';
import assert from 'node:assert/strict';
import { useModListLines, installedFromLog } from './logModList.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

// The list comes from the built-in rulebook, never from this file.
const book = await loadBuiltinBundle();
useModListLines(book.lists);

test('reads mod ids from list lines', () => {
  const lines = [
    '     Mod List:',
    '\t\tName Version (Mod Id)',
    '',
    '\t\tAlpha Mod 1.0.0 (alpha)',
    '\t\tBeta Mod 2.1.0+mc1.21 (Beta)',
    '\t\tGamma Mod 0.3.0 (gamma_lib)',
  ];
  assert.deepEqual([...installedFromLog(lines)].sort(), ['alpha', 'beta', 'gamma_lib']);
});

test('no match gives an empty set', () => {
  const lines = ['[28Nov2026 10:00:00.000] [main/INFO] [FMLLoader/]: Loading mods', '\tat com.beta.core.Thing.run(Thing.java:10)'];
  assert.equal(installedFromLog(lines).size, 0);
});

test('Fabric list gives ids and skips the runtime ids', () => {
  const lines = [
    '[28Nov2026 10:00:00.000] [main/INFO]: Loading 5 mods:',
    '\t- examplemod 1.2.0',
    '\t- fabricloader 0.15.11',
    '\t- java 21',
    '\t- minecraft 1.20.1',
    '\t- othermod 0.4.1',
  ];
  assert.deepEqual([...installedFromLog(lines)].sort(), ['examplemod', 'othermod']);
});

// Ruling (MN1 T5): a Fabric jar-in-jar child counts as installed; the loader really loaded it.
test('Fabric nested children count as installed', () => {
  const lines = [
    '\t- examplemod 1.2.0',
    '\t   |-- exampleapi-base 0.4.31',
    '\t   \\-- exampleapi-extra 0.4.31+build.2',
  ];
  assert.deepEqual([...installedFromLog(lines)].sort(), ['exampleapi-base', 'exampleapi-extra', 'examplemod']);
});

// Forge 1.20.1 form chosen: "<file>.jar | <Name> | <mod id> | <version> | <state>" table lines.
test('Forge 1.20.1 list gives ids', () => {
  const lines = [
    '\t\tMod List:',
    '\t\t\texamplemod-1.2.0.jar                |Example Mod  |examplemod  |1.2.0   |DONE      |Manifest: NOSIGNATURE',
    '\t\t\tforge-1.20.1-47.2.0-universal.jar   |Forge        |forge       |47.2.0  |DONE      |Manifest: NOSIGNATURE',
    '\t\t\tforge-1.20.1-47.2.0-client.jar      |Minecraft    |minecraft   |1.20.1  |DONE      |Manifest: a1:d4',
    '\t\t\tother_mod-0.4.1.jar                 |Other Mod    |other_mod   |0.4.1   |DONE      |Manifest: NOSIGNATURE',
  ];
  assert.deepEqual([...installedFromLog(lines)].sort(), ['examplemod', 'other_mod']);
});

test('stack frame lines add no id', () => {
  const lines = [
    '\tat a.b.C.m(SourceFile)',
    '\tat a.b.C.m (SourceFile)',
    '\t\tat a.b.C.m(Unknown Source)',
    '\tat a.b.C.m (Unknown Source)',
    '\tat a.b.C.m (Native Method)',
  ];
  assert.equal(installedFromLog(lines).size, 0);
});

test('Fabric version with an mc prefix counts', () => {
  assert.deepEqual([...installedFromLog(['\t- sodium mc1.20-0.5.3'])], ['sodium']);
});

test('junk indented lines add no id', () => {
  const lines = ['\tCaused by: foo bar (baz)', '\t- Thread-1 12 (foo)', '  Caused by: foo bar 1.0 (baz)'];
  assert.equal(installedFromLog(lines).size, 0);
});

// Ruling (MN1 T5 fix 1): only the last boot's list counts.
test('only the last boot list counts', () => {
  const lines = [
    '[28Nov2026 09:00:00.000] [main/INFO]: Loading 2 mods:', '\t- oldmod 1.0.0', '\t- keepmod 1.0.0',
    '[28Nov2026 09:00:05.000] [main/INFO]: something else',
    '[28Nov2026 10:00:00.000] [main/INFO]: Loading 1 mods:', '\t- keepmod 1.0.0',
  ];
  assert.deepEqual([...installedFromLog(lines)], ['keepmod']);
  const neo = ['\t\tMod List:', '\t\tOld Mod 1.0 (oldmod)', '\t\tMod List:', '\t\tKeep Mod 1.0 (keepmod)'];
  assert.deepEqual([...installedFromLog(neo)], ['keepmod']);
});

test('a bad item is skipped and no list turns the reader off', () => {
  const warn = console.warn;
  console.warn = () => {};
  try {
    useModListLines({ 'list.log.mod_list_lines': ['(unclosed', 'no group here'] });
    assert.equal(installedFromLog(['\t\tAlpha Mod 1.0.0 (alpha)']).size, 0);
    useModListLines(null);
    assert.equal(installedFromLog(['\t\tAlpha Mod 1.0.0 (alpha)']).size, 0);
  } finally {
    console.warn = warn;
    useModListLines(book.lists);
  }
});

// run.js hands the log's own mod list to the fatal-row writer (DR has no jars).
const MIXIN = '[28Nov2026 10:00:02.200] [main/ERROR] [mixin/]: Mixin apply failed examplemod.mixins.json:ExampleMixin from mod othermod -> net.minecraft.Foo';
const LAUNCH = '[28Nov2026 10:00:01.000] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting';
const STOP = '[28Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server';
async function crashMod(listLines) {
  const { runAnalysis } = await import('./run.js');
  const content = ['[28Nov2026 10:00:00.000] [main/INFO]: Loading 2 mods:', ...listLines, LAUNCH, MIXIN, STOP].join('\n') + '\n';
  const result = await runAnalysis({ logs: [{ name: 'latest.log', content }], crashes: [], mods: [], priorFacts: null }, { loader: 'neoforge' });
  return result.facts.minecraft.new_crash_reports[0].primary_mod_id;
}
test('run.js passes the log list to the fatal row', async () => {
  assert.equal(await crashMod(['\t- examplemod 1.2.0']), undefined);
  assert.equal(await crashMod(['\t- examplemod 1.2.0', '\t- othermod 0.4.1']), 'othermod');
});
