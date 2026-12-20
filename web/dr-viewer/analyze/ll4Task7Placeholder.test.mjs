import test from 'node:test';
import assert from 'node:assert/strict';
import { sanitizeModId } from './crashClassifier.js';
import { parseCrashReport } from './crashScanner.js';

// LL4 task 7: a loader placeholder or a display name is never a mod id.
const REPORT = [
  '---- Minecraft Crash Report ----', '',
  'Description: Exception ticking world', '',
  'java.lang.NullPointerException: example',
  '\tat TRANSFORMER/examplemod@1.0.0/com.example.Thing.tick(Thing.java:1)', '',
  '-- MOD examplemod --', '\tMod File: NO FILE INFO', '',
].join('\n');

test('placeholder is not a mod file', () => {
  const r = parseCrashReport(REPORT, 'crash-1.txt', '2026-11-30T00:00:00Z', new Set(['examplemod']));
  assert.ok(!r.mod_file, `mod_file was ${r.mod_file}`);
});

test('a real jar is still read as the mod file', () => {
  const r = parseCrashReport(REPORT.replace('NO FILE INFO', 'mods/examplemod-1.0.0.jar'), 'crash-1.txt', '2026-11-30T00:00:00Z', new Set(['examplemod']));
  assert.equal(r.mod_file, 'examplemod-1.0.0.jar');
});

test('placeholder and display names are not ids', () => {
  assert.equal(sanitizeModId('NO FILE INFO'), null);
  assert.equal(sanitizeModId('no file info'), null);
  assert.equal(sanitizeModId('[xx] some-mod'), null);
  assert.equal(sanitizeModId('Some Mod Name'), null);
});

test('real ids and jar names still pass', () => {
  assert.equal(sanitizeModId('examplemod'), 'examplemod');
  assert.equal(sanitizeModId('some-fabric-mod'), 'some-fabric-mod');
  assert.equal(sanitizeModId('examplemod-1.21-2.0.1-neoforge.jar'), 'examplemod');
  assert.equal(sanitizeModId('example_mod.core'), 'example_mod.core');
});

test('an installed id keeps its blame even when its shape is odd', () => {
  assert.equal(sanitizeModId('2fast', new Set(['2fast', 'examplemod'])), '2fast');
  assert.equal(sanitizeModId('2fast', new Set(['examplemod'])), null);
  assert.equal(sanitizeModId('2fast'), null);
  assert.equal(sanitizeModId('NO FILE INFO', new Set(['2fast'])), null);
});

test('a placeholder in an FML issue is not a file', async () => {
  const { parseFmlIssues } = await import('./fmlIssueParser.js');
  const text = '-- Mod loading issue for: examplemod --\nDetails:\n\tMod ID: examplemod\n\tMod File: NO FILE INFO\n\tFailure message: Something failed\n\t\tat X.y\n-- end --\n';
  const issues = parseFmlIssues(text);
  assert.equal(issues.length, 1);
  assert.ok(!issues[0].file, `file was ${issues[0].file}`);
});
