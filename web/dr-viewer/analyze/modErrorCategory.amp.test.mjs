// AMP pack, 25 Nov 2026. Twin of AmpLogCountTest (loot owner) and AmpModVersionMismatchTest (classification).
import test from 'node:test';
import assert from 'node:assert/strict';
import { classifyModErrorLine, ModErrorCategory } from './modErrorCategory.js';

const LOOT = '[25Nov2026 23:48:40.400] [Worker-Main-1/ERROR] [net.minecraft.world.level.storage.loot.LootDataType/]: '
  + "Couldn't parse element ResourceKey[minecraft:root / minecraft:loot_table]:railways:blocks/track_tfc_birch_wide - "
  + 'Unknown registry key in ResourceKey[minecraft:root / minecraft:item]: railways:track_tfc_birch_wide';

const AT_LINE = '[25Nov2026 23:48:16.815] [main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: '
  + 'Access transformer file META-INF/accesstransformer.cfg provided by mod thirstcanteen does not exist!';

test('a loot table error is credited to the mod in the line, not to minecraft', () => {
  const hit = classifyModErrorLine(LOOT);
  assert.equal(hit.category, ModErrorCategory.LOOT_PARSE);
  assert.equal(hit.primaryMod, 'railways');
});

test('a missing access transformer is a version mismatch, not a corrupt jar', () => {
  const hit = classifyModErrorLine(AT_LINE);
  assert.equal(hit.category, ModErrorCategory.MOD_VERSION_MISMATCH);
  assert.equal(hit.primaryMod, 'thirstcanteen');
});

test('another missing file stays a corrupt jar', () => {
  const hit = classifyModErrorLine('[x] [main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: '
    + 'Mod file META-INF/neoforge.mods.toml provided by mod somemod does not exist!');
  assert.equal(hit.category, ModErrorCategory.MOD_CORRUPT);
});

// LL4 #3: the integration folder word is not a mod, and a related mod must be installed when the set is known.
const COMPAT_LINE = '[12:00:00] [Worker-Main-1/ERROR] [minecraft/RecipeManager]: '
  + 'Parsing error loading recipe examplemod:recipes/compat/gear';
const PAIR_LINE = '[12:00:00] [Worker-Main-1/ERROR] [minecraft/RecipeManager]: '
  + 'Parsing error loading recipe examplemod:recipes/otherpart/compat/gear';

test('the compat folder word is not a related mod', () => {
  const hit = classifyModErrorLine(COMPAT_LINE);
  assert.equal(hit.relatedMod, null);
  assert.equal(hit.category, ModErrorCategory.RECIPE_FORMAT);
});

test('a related mod must be installed when the installed set is known', () => {
  assert.equal(classifyModErrorLine(PAIR_LINE, new Set(['examplemod'])).relatedMod, null);
  const present = classifyModErrorLine(PAIR_LINE, new Set(['examplemod', 'otherpart']));
  assert.equal(present.relatedMod, 'otherpart');
  assert.equal(present.category, ModErrorCategory.RECIPE_COMPAT);
  assert.equal(classifyModErrorLine(PAIR_LINE).relatedMod, 'otherpart');
});

// T6 bug: the folder word is skipped and the next folder is the mod; a file name right after it is not a mod.
const folderLine = (id) => `[12:00:00] [Worker-Main-1/ERROR] [minecraft/RecipeManager]: Parsing error loading recipe ${id}`;

test('integration folder then a mod takes the mod', () => {
  const hit = classifyModErrorLine(folderLine('connector:recipes/integration/emi/test_recipe'));
  assert.equal(hit.relatedMod, 'emi');
  assert.equal(hit.category, ModErrorCategory.RECIPE_COMPAT);
});

test('compat folder then a mod takes the mod', () => {
  assert.equal(classifyModErrorLine(folderLine('connector:recipes/compat/emi/test_recipe')).relatedMod, 'emi');
});

test('a folder word followed only by a file name is not a mod', () => {
  assert.equal(classifyModErrorLine(folderLine('connector:recipes/integration/test_recipe')).relatedMod, null);
  assert.equal(classifyModErrorLine(folderLine('connector:recipes/compat/test_recipe')).relatedMod, null);
});

test('the mod after the folder word must be installed when the set is known', () => {
  const id = 'connector:recipes/integration/emi/test_recipe';
  assert.equal(classifyModErrorLine(folderLine(id), new Set(['connector'])).relatedMod, null);
  assert.equal(classifyModErrorLine(folderLine(id), new Set(['connector', 'emi'])).relatedMod, 'emi');
});
