import { test } from 'node:test';
import assert from 'node:assert/strict';
import { applyModSideScoring } from './modSideScorer.js';
import { jarRegistersContent, MAX_CONTENT_ENTRIES } from './modJarReader.js';

/** Same mod as ModSideScorerTest.decorOptional: client words plus ten client-class warnings. */
function decorOptional(extra = {}) {
  return {
    mods: [{ id: 'decorblocks', version: '1.0', display_name: 'Decor Blocks', description: 'Client rendering for decor', ...extra }],
    client_class_warnings_by_mod: [{ mod_id: 'decorblocks', count: 10 }],
  };
}

const bucket = (o) => o.client_only_mods.find((m) => m.mod_id === 'decorblocks').bucket;

test('contentModCappedAtUncertain', () => {
  const o = applyModSideScoring(decorOptional({ registers_content: true }));
  assert.equal(bucket(o), 'uncertain');
  assert.equal(o.mods[0].side_score, 'uncertain');
  assert.equal(o.mods[0].side_signals.includes('registers_content'), true);
  assert.equal(o.client_only_mods[0].registers_content, true);
});

test('a mod with no content flag is still likely removable', () => {
  assert.equal(bucket(applyModSideScoring(decorOptional())), 'likely_removable');
  assert.equal(bucket(applyModSideScoring(decorOptional({ registers_content: false }))), 'likely_removable');
});

test('jarRegistersContent reads block and item resources and nothing else', () => {
  for (const n of [
    'assets/decor/blockstates/chair.json', 'assets/decor/models/block/chair.json',
    'assets/decor/models/item/chair.json', 'data/decor/loot_table/blocks/chair.json',
    'data/decor/loot_tables/blocks/chair.json',
  ]) assert.equal(jarRegistersContent([n]), true, n);
  assert.equal(jarRegistersContent(['META-INF/neoforge.mods.toml', 'com/x/Ui.class', 'assets/ui/lang/en_us.json',
    'assets/ui/models/gui/panel.json']), false);
  assert.equal(jarRegistersContent([]), false);
  assert.equal(jarRegistersContent(null), false);
});

test('jarRegistersContent stops at the entry limit', () => {
  const names = Array.from({ length: MAX_CONTENT_ENTRIES }, (_, i) => `com/x/C${i}.class`);
  names.push('assets/decor/blockstates/late.json');
  assert.equal(jarRegistersContent(names), false);
});

// Fix round 2: client_warning_count adds the totals of every client-only row, named or not.
test('clientWarningCountSumsNoiseAndNamedClientRows', () => {
  const o = applyModSideScoring({
    mods: [{ id: 'decorblocks', version: '1.0', display_name: 'Decor Blocks', description: 'Client rendering for decor' }],
    client_class_warnings_by_mod: [{ mod_id: 'decorblocks', count: 10 }],
    mod_log_errors: [
      { mod_id: 'client_noise', total: 3 },
      { mod_id: 'examplemod', total: 4, by_category: { client_on_server: 4 } },
      { mod_id: 'othermod', total: 9, by_category: { client_on_server: 1, logger_error: 8 } },
    ],
  });
  assert.equal(o.client_only_mods_summary?.client_warning_count, 7);
});

// LL4 task 16: a client-only mod that loads fine needs no fix, so the advice is an optional tip.
test('the advice on a client-only mod is optional and says to back up first', () => {
  const advice = applyModSideScoring(decorOptional()).client_only_mods[0].removal_advice;
  assert.equal(advice, 'A client-only mod that loads fine can stay. Optional: if no other mod needs it, back up the server first, then remove its jar from the server mods/ folder.');
});
