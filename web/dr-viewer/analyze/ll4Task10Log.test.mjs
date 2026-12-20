import { test } from 'node:test';
import assert from 'node:assert/strict';
import { useFatalLines, fatalCrashRow } from './logFatalCrash.js';
import { useModListLines } from './logModList.js';
import { isLibrary } from './modResolver.js';
import { useNamespaces } from './modResolver.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

// LL4 task 10, part 2 (#1), twin of Ll4Task10LogTest.java. Names are made up (examplemod and friends).
const FATAL = '[30Nov2026 10:00:02.000] [main/ERROR] [net.neoforged.fml.loading.ModLoader/]: Mod loading has failed';
const STOP = '[30Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server';

const book = await loadBuiltinBundle();
useFatalLines(book.lists);
useModListLines(book.lists);
useNamespaces(book.lists);

const bullet = (name, id) => `\t- ${name} (${id}) has failed to load correctly`;
const frame = (id, cls) => `\tat TRANSFORMER/${id}@1.0/${cls}.run(A.java:1)`;
const mod = (body) => {
  const row = fatalCrashRow([FATAL, ...body, STOP], false);
  assert.ok(row);
  return row.primary_mod_id ?? null;
};

test('one bullet names the mod', () => {
  assert.equal(mod([bullet('Example Mod', 'examplemod')]), 'examplemod');
});

test('two bullets with different mods name none', () => {
  assert.equal(mod([bullet('Example Mod', 'examplemod'), bullet('Other Mod', 'othermod')]), null);
});

test('two bullets for the same mod name it', () => {
  assert.equal(mod([bullet('Example Mod', 'examplemod'), bullet('Example Mod', 'examplemod')]), 'examplemod');
});

test('a weak bullet counts only when no other bullet exists', () => {
  const weak = '\t\tjava.lang.IllegalStateException at ModConfigEvent$Unloading';
  assert.equal(mod([bullet('Example Mod', 'examplemod'), bullet('Other Mod', 'othermod'), weak]), 'examplemod');
  assert.equal(mod([bullet('Other Mod', 'othermod'), weak]), 'othermod');
  assert.equal(mod([bullet('Example Mod', 'examplemod'), weak, bullet('Other Mod', 'othermod'), '\t\tModConfigEvent$Reloading']), null);
});

test('a library the loader names as failed is still named', () => {
  assert.equal(mod([bullet('Puzzles Lib', 'puzzleslib')]), 'puzzleslib');
  assert.equal(mod([bullet('Lithium', 'lithium')]), 'lithium');
});

test('the loader cannot blame the game or itself', () => {
  assert.equal(mod([bullet('Minecraft', 'minecraft')]), null);
  assert.equal(mod([bullet('NeoForge', 'neoforge')]), null);
});

test('failed to create mod instance names the mod', () => {
  assert.equal(mod(['Failed to create mod instance. ModID: examplemod, class com.example.mod.ExampleMod']), 'examplemod');
  assert.equal(mod(['Registered ModID: examplemod']), null);
});

test('an explicit transformer id names the mod with no mod list', () => {
  assert.equal(mod([frame('examplemod', 'com.example.mod.A')]), 'examplemod');
  assert.equal(mod(['\tat TRANSFORMER/examplemod@**.**.**/com.example.mod.A.run(A.java:1)']), 'examplemod');
});

test('a guessed word names nothing with no mod list', () => {
  assert.equal(mod(['\tat com.example.mod.A.run(A.java:1)']), null);
  assert.equal(mod(['\tat TRANSFORMER/examplemod/com.example.mod.A.run(A.java:1)']), null);
});

test('the game, the loader and library modules never name the mod', () => {
  assert.equal(mod([frame('minecraft', 'net.minecraft.server.Main')]), null);
  assert.equal(mod([frame('neoforge', 'net.neoforged.fml.A')]), null);
  assert.equal(mod([frame('fabric_screen_api_v1', 'net.fabricmc.fabric.api.client.screen.v1.ScreenEvents')]), null);
  assert.equal(mod([frame('minecraft', 'net.minecraft.server.Main'), frame('examplemod', 'com.example.mod.A')]), 'examplemod');
});

test('each frame library is skipped in frames', () => {
  for (const id of ['sodium', 'lithium', 'zeta', 'curios', 'blueprint', 'lithostitched', 'libjf', 'azurelib', 'c2me_base']) {
    assert.ok(isLibrary(id), id);
    assert.equal(mod([frame(id, 'com.example.lib.Core')]), null, id);
    assert.equal(mod([frame(id, 'com.example.lib.Core'), frame('examplemod', 'com.example.mod.A')]), 'examplemod', id);
  }
  assert.equal(mod([frame('othermod', 'com.example.other.A')]), 'othermod');
});

test('a named mod is never overridden', () => {
  const named = '[30Nov2026 10:00:02.100] [main/ERROR] [mixin/]: Mixin apply failed x.mixins.json:M from mod namedmod -> net.minecraft.Foo';
  const row = fatalCrashRow([named, frame('examplemod', 'com.example.mod.A'), bullet('Other Mod', 'othermod'), STOP], false);
  assert.ok(row);
  assert.equal(row.primary_mod_id, 'namedmod');
});
