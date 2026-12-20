import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { classifyMissingDependency, classifyClientOnServer } from './crashClassifier.js';
import { makeCrashDecider } from './crashKindRules.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';
import { installHintText } from './hintText.js';
import { applyModSideScoring } from './modSideScorer.js';

// The Java twin is ClientOnlyDependencyTest and AmpEvidenceTest.defect10_*. The real AMP crash (25 Nov 2026):
// flerovium needs sodium, and sodium is a client-only mod, so the fix is to remove flerovium.
const yaml = readFileSync(fileURLToPath(new URL('../../../rulebook/text/crash.yaml', import.meta.url)), 'utf8');
const text = {};
for (const m of yaml.matchAll(/- name: (text\.crash\.hint\.\S+)\r?\n(?:\s+args:.*\r?\n)?\s+text: "(.*)"/g)) text[m[1]] = m[2];
installHintText(text);

const FLEROVIUM = 'Mod flerovium requires sodium 0.6.9 or above\n\tCurrently, sodium is not installed';

test('a missing client-only dependency says to remove the mod, not to install it', () => {
  const c = classifyMissingDependency(FLEROVIUM, null);
  assert.equal(c.details.client_only, 'dependency');
  assert.equal(c.primary_mod_id, 'flerovium');
  assert.equal(c.fix_hints[0], 'Back up the server first.');
  assert.match(c.fix_hints[1], /flerovium needs sodium, which is a client-only mod\. Remove flerovium from the server's mods folder/);
  assert.ok(!c.fix_hints.join(' ').includes('Install'));
});

test('a client-only failing mod on the list is told to leave the server', () => {
  const c = classifyMissingDependency('Mod iris requires neoforge 21.1.0 or above\n\tCurrently, neoforge is 20.4.1', null);
  assert.equal(c.details.client_only, 'mod');
  assert.equal(c.fix_hints[0], 'Back up the server first.');
  assert.match(c.fix_hints[1], /iris is a client-only mod and does not belong on a server/);
});

test('a failing mod the scorer calls client-only gets the same advice', () => {
  const mods = [{ id: 'decorblocks', version: '1.0', display_name: 'Decor Blocks', description: 'Client rendering for decor' }];
  applyModSideScoring({ mods, client_class_warnings_by_mod: [{ mod_id: 'decorblocks', count: 10 }] });
  assert.equal(mods[0].side_score, 'likely_removable');
  const c = classifyMissingDependency('Mod decorblocks requires foolib 1.0 or above\n\tCurrently, foolib is not installed', null, { mods });
  assert.equal(c.details.client_only, 'mod');
  assert.ok(!c.fix_hints.join(' ').includes('Install'));
});

test('a server mod missing a server dependency keeps the install advice', () => {
  const c = classifyMissingDependency('Mod foo requires bar 1.0 or above\n\tCurrently, bar is not installed', null);
  assert.equal(c.details.client_only, undefined);
  assert.equal(c.fix_hints[0], 'Back up the server first.');
  assert.match(c.fix_hints[1], /Install bar 1\.0 or newer/);
});

// LL3 task 6: a Minecraft client class loaded on the server is its own crash kind. The Java twin is
// CrashClientOnServerTest; both read samples/rulebook-conformance/crash-client-on-server.json.
const shared = JSON.parse(readFileSync(
  fileURLToPath(new URL('../../../samples/rulebook-conformance/crash-client-on-server.json', import.meta.url)), 'utf8'));
const bundle = await loadBuiltinBundle();
const modsOf = (ids) => (ids == null ? null : ids.map((id) => ({ id })));

function checkHints(c, expect, id) {
  const first = c.fix_hints[0];
  const all = JSON.stringify(c.fix_hints);
  for (const s of expect.first_hint_contains ?? []) assert.ok(first.includes(s), `${id}: ${first}`);
  for (const s of expect.first_hint_not_contains ?? []) assert.ok(!first.includes(s), `${id}: ${first}`);
  for (const s of expect.hints_contain ?? []) assert.ok(all.includes(s), `${id}: ${all}`);
  for (const s of expect.hints_not_contain ?? []) assert.ok(!all.includes(s), `${id}: ${all}`);
  if (expect.first_hint_order) {
    const [a, b] = expect.first_hint_order;
    assert.ok(first.includes(a) && first.includes(b) && first.indexOf(a) < first.indexOf(b), `${id}: ${first}`);
  }
}

test('classifyClientOnServer gives the shared answers', () => {
  installHintText(bundle.text);
  for (const k of shared.classify_cases) {
    const c = classifyClientOnServer(k.text, { mods: modsOf(k.installed) }, null);
    if (k.expect.null_result) {
      assert.equal(c, null, k.id);
      continue;
    }
    assert.ok(c, k.id);
    assert.equal(c.failure_kind, 'mod_client_on_server', k.id);
    assert.equal(c.category, 'mod', k.id);
    if (k.expect.primary_mod_id !== undefined) assert.equal(c.primary_mod_id, k.expect.primary_mod_id, k.id);
    if (k.expect.client_only_mods !== undefined) {
      assert.deepEqual(c.details?.client_only_mods ?? null, k.expect.client_only_mods, k.id);
    }
    checkHints(c, k.expect, k.id);
  }
});

test('the kind rules hand a client class on the server the client-on-server kind', () => {
  for (const k of shared.decide_cases) {
    const decide = makeCrashDecider({ bundle, staging: { optional: { mods: modsOf(k.installed) } } });
    const row = { failure_message: k.failure_message, log_excerpt: k.log_excerpt, primary_mod_id: k.row_owner };
    const d = decide(row, '');
    assert.equal(d.classification.failure_kind, k.expect.failure_kind, k.id);
    if (k.expect.rule_id) assert.equal(d.ruleId, k.expect.rule_id, k.id);
    if (k.expect.primary_mod_id) assert.equal(d.classification.primary_mod_id, k.expect.primary_mod_id, k.id);
    if (k.expect.first_hint_contains) checkHints(d.classification, k.expect, k.id);
  }
});

test('the client-on-server kind names the mod of the row when no mod line exists', () => {
  const k = shared.decide_cases.find((x) => x.id === 'headlineNamesFrameMod');
  const decide = makeCrashDecider({ bundle, staging: { optional: { mods: modsOf(k.installed) } } });
  const d = decide({ failure_message: k.failure_message, log_excerpt: k.log_excerpt, primary_mod_id: k.row_owner }, '');
  assert.equal(d.classification.primary_mod_id, k.headline_mod);
});

// LL3 task 12: the client class line shape is the list list.crash.client_class_lines, case-sensitive and per line.
import { clientClassFailingMods, useClientClassLines } from './crashClassifier.js';

test('the client class line comes from the list', async () => {
  const builtin = (await loadBuiltinBundle()).lists;
  const text = 'iris: java.lang.NoClassDefFoundError: net/minecraft/client/Minecraft\nsodium: net.minecraft.client.gui.Gui\nFoo: net/minecraft/client/X';
  try {
    assert.deepEqual(clientClassFailingMods(text), ['iris', 'sodium']);
    useClientClassLines({ 'list.crash.client_class_lines': ['regex-exact ^(zzz): .*net[/.]minecraft[/.]client'] });
    assert.deepEqual(clientClassFailingMods(text), []);
    assert.deepEqual(clientClassFailingMods('zzz: net/minecraft/client/A'), ['zzz']);
    // A bad item is skipped and a list with no usable item leaves nothing to find.
    useClientClassLines({ 'list.crash.client_class_lines': ['regex-exact (unclosed', 'regex-exact no group here', 'regex x'] });
    assert.deepEqual(clientClassFailingMods('zzz: net/minecraft/client/A'), []);
  } finally {
    useClientClassLines(builtin);
  }
});

// MN1 Task 3: one frame that two installed ids point at names no mod.
test('frameWithTwoInstalledMatchesNamesNone', () => {
  const scan = 'Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER\n'
    + '\tat com.examplemod.block.otherexample.X.run(X.java:12)';
  const mods = [{ id: 'examplemod' }, { id: 'otherexample' }];
  assert.equal(classifyClientOnServer(scan, { mods }, null), null);
});
