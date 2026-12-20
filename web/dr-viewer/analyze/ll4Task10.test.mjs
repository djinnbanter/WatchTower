import { test } from 'node:test';
import assert from 'node:assert/strict';
import { runAnalysis } from './run.js';
import { parseCrashReport } from './crashScanner.js';
import { classifyMixinInjection, senseCrash } from './crashClassifier.js';
import { narrateCrash } from './crashNarrator.js';
import { installHintText } from './hintText.js';
import { useNamespaces } from './modResolver.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

// LL4 task 10, twin of Ll4Task10Test.java. Names are made up (examplemod and friends).
const HEAD = '---- Minecraft Crash Report ----\n\nTime: 2026-11-30 10:00:00\nDescription: ';

async function rowFor(body, mods = []) {
  const result = await runAnalysis(
    { logs: [], crashes: [{ name: 'crash-2026-11-30_10.00.00-server.txt', content: HEAD + body, mtime: 1796032800 }], mods, priorFacts: null },
    { loader: 'neoforge', lookbackHours: 1e7 },
  );
  return result.facts.optional.crash_summaries[0];
}

// Part 1, #20: a masked version in the frame

function ticking(version) {
  return 'Ticking entity\n\n'
    + 'java.lang.NullPointerException: Cannot invoke "Object.hashCode()" because "x" is null\n'
    + `\tat TRANSFORMER/examplemod@${version}/com.example.mod.Widget.tick(Widget.java:10)\n`
    + '\tat net.minecraft.world.entity.Entity.baseTick(Entity.java:1)\n';
}

test('a masked version still names the mod', async () => {
  assert.equal((await rowFor(ticking('**.**.**.**'))).primary_mod_id, 'examplemod');
  assert.equal((await rowFor(ticking('1.2.3'))).primary_mod_id, 'examplemod');
});

test('the version part ends at the first slash and a frame with no version is not a mod frame', async () => {
  assert.equal((await rowFor('x\n\njava.lang.Exception: x\n\tat TRANSFORMER/examplemod@1.0/com.example.mod.A.run(A.java:1)\n')).primary_mod_id, 'examplemod');
  assert.ok(!(await rowFor('x\n\njava.lang.Exception: x\n\tat TRANSFORMER/examplemod/com.example.mod.A.run(A.java:1)\n')).primary_mod_id);
});

test('a vanilla id with a masked version stays unnamed', async () => {
  const row = await rowFor('x\n\njava.lang.Exception: x\n\tat TRANSFORMER/minecraft@**.**.**/net.minecraft.A.run(A.java:1)\n');
  assert.ok(!row.primary_mod_id, String(row.primary_mod_id));
});

// Part 1, #20: a throw inside a library module with no caller in the frames

const INSIDE = '\tat TRANSFORMER/fabric_screen_api_v1@2.0.25+4228281319/net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.remove(ScreenEvents.java:111)\n';

test('a throw inside a library module says the caller is not known', async () => {
  const row = await rowFor('Unexpected error\n\njava.lang.NullPointerException: Screen cannot be null\n' + INSIDE
    + '\tat net.minecraft.client.Minecraft.setScreen(Minecraft.java:1)\n');
  assert.ok(!row.primary_mod_id, String(row.primary_mod_id));
  assert.match(row.plain_english, /inside fabric_screen_api_v1, caller not known/);
});

test('a caller in the frames is named, not the library', async () => {
  const row = await rowFor('Unexpected error\n\njava.lang.NullPointerException: Screen cannot be null\n' + INSIDE
    + '\tat TRANSFORMER/examplemod@1.0/com.example.mod.Gui.close(Gui.java:5)\n');
  assert.equal(row.primary_mod_id, 'examplemod');
  assert.doesNotMatch(row.plain_english, /caller not known/);
});

test('a vanilla frame is not a library module', async () => {
  const row = await rowFor('Unexpected error\n\njava.lang.NullPointerException: x\n'
    + '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.client.Minecraft.setScreen(Minecraft.java:1)\n');
  assert.doesNotMatch(row.plain_english ?? '', /caller not known/);
});

test('the parser says which library the throw was inside, and keeps no frame for it', () => {
  const report = parseCrashReport(HEAD + 'Unexpected error\n\njava.lang.NullPointerException: x\n' + INSIDE, 'crash-x.txt', '2026-11-30T10:00:00.000Z', null);
  // Round 2, I1 and M1: the row says it in a field of its own. Was: one kept frame without a mod id, wherever it stood in the stack.
  assert.deepEqual(report.stack_frames ?? [], []);
  assert.equal(report.inside_library, 'fabric_screen_api_v1');
});

// Part 1, #20: Kotlin for Forge could not find its Kotlin library

const KOTLIN = 'java.lang.NoClassDefFoundError: kotlin/jvm/internal/Intrinsics\n'
  + '\tat thedarkcolour.kotlinforforge.neoforge.KotlinLanguageLoader.loadMod(KotlinLanguageLoader.java:20)\n';

test('Kotlin for Forge names itself and says reinstall', async () => {
  const row = await rowFor('Mod loading error\n\n' + KOTLIN, [{ id: 'othermod' }]);
  assert.equal(row.rule_id, 'crash.mod.kotlin-missing-library');
});

test('a missing kotlin class without the Kotlin loader is not Kotlin for Forge', async () => {
  const row = await rowFor('Mod loading error\n\njava.lang.NoClassDefFoundError: kotlin/jvm/internal/Intrinsics\n'
    + '\tat com.example.othermod.Thing.run(Thing.java:12)\n', [{ id: 'othermod' }]);
  assert.notEqual(row.rule_id, 'crash.mod.kotlin-missing-library');
});

// Part 3, #4: a mixin could not attach to the code it expects (twin of the Java tests)

const inject = (frame, cause) => 'Initializing game\n\njava.lang.RuntimeException: Mixin transformation of net.minecraft.world.level.Level failed\n'
  + `Caused by: org.spongepowered.asm.mixin.injection.throwables.InjectionError: ${cause}\n${frame}`;
const FROM_MOD = 'Critical injection failure: @Inject annotation on onTick could not find any targets in examplemod.mixins.json:LevelMixin from mod examplemod';
const CTX = { mixinIndex: { resolve: () => null } };
const owner = (text, ...ids) => classifyMixinInjection(text, CTX, new Set(ids), null)?.suspect_mod_id ?? null;

test('an injection failure is its own kind and says what to do', async () => {
  const row = await rowFor(inject('', FROM_MOD));
  assert.equal(row.rule_id, 'crash.mod.mixin-injection-failed');
  assert.match(row.fix_hints[0], /Back up the server first/);
});

test('the owner comes from "from mod X"', () => {
  assert.equal(owner(FROM_MOD, 'examplemod', 'othermod'), 'examplemod');
});

test('the bracket id names the mod for application failures', () => {
  assert.equal(owner('Mixin application of examplemod.mixins.json:LevelMixin from Example Mod (examplemod) has failed', 'examplemod'), 'examplemod');
});

test('a config name alone needs an installed prefix', () => {
  const cause = '@Inject(...) in examplemod.mixins.json:LevelMixin failed injection check, (0/1) succeeded';
  assert.equal(owner(cause, 'examplemod'), 'examplemod');
  assert.equal(owner(cause, 'othermod'), null);
});

test('a cut-off id that is not installed is not taken', () => {
  // Round 2, B5: a config counts only as config.json:Class. Was: a config name on its own named its prefix.
  assert.equal(owner('Critical injection failure in examplemod.mixins.json:LevelMixin from mod examp', 'examplemod'), 'examplemod');
  assert.equal(owner('Critical injection failure in examplemod.mixins.json from mod examp', 'examplemod'), null);
  assert.equal(owner('Critical injection failure from mod examp', 'examplemod'), null);
});

test('two different owners name none', () => {
  assert.equal(owner('Critical injection failure in a.mixins.json:A from mod examplemod and b.mixins.json:B from mod othermod', 'examplemod', 'othermod'), null);
});

test('when Mixin threw, the row and the sentence name the mod of the text', () => {
  // Round 4: was primary othermod with a sentence about examplemod, so one row named two mods.
  const c = classifyMixinInjection(FROM_MOD, CTX, new Set(['examplemod', 'othermod']), 'othermod', true);
  assert.equal(c.primary_mod_id, 'examplemod');
  assert.equal(c.suspect_mod_id, 'examplemod');
});

test('a soft mixin text is not an injection failure', async () => {
  const row = await rowFor(inject('', 'An injection check passed for examplemod, application queued'));
  assert.notEqual(row.rule_id, 'crash.mod.mixin-injection-failed');
  assert.equal(classifyMixinInjection('An injection check passed', CTX, null, null), null);
});

// Part 4, #5: blame order (twin of the Java tests)

const xf = (id, cls) => `\tat TRANSFORMER/${id}@1.0/${cls}.run(A.java:1)\n`;
const blame = (...frames) => 'Ticking entity\n\njava.lang.NullPointerException: x\n' + frames.join('');
const HANDLER = '\tat net.minecraft.client.gui.Font.localvar$ckn000$examplemod$exampleFont(Font.java:10)\n';
const primaryOf = (text, installed) => parseCrashReport(HEAD + text, 'crash-x.txt', '2026-11-30T10:00:00.000Z', installed).primary_mod_id ?? null;

test('a wrapper frame is never blamed while another mod is in the frames', () => {
  for (const wrapper of ['architectury', 'connector', 'neruina']) {
    assert.equal(primaryOf(blame(xf(wrapper, 'com.example.wrap.Hook'), xf('examplemod', 'com.example.mod.A'))), 'examplemod', wrapper);
  }
});

test('a wrapper alone in the frames names none', () => {
  assert.equal(primaryOf(blame(xf('architectury', 'com.example.wrap.Hook'))), null);
  assert.equal(primaryOf(blame(xf('neruina', 'com.example.wrap.Hook')), new Set(['neruina'])), null);
});

test('a handler name fills when no mod frame names one', () => {
  assert.equal(primaryOf(blame(HANDLER)), 'examplemod');
  assert.equal(primaryOf(blame(HANDLER), new Set(['examplemod', 'othermod'])), 'examplemod');
  assert.equal(primaryOf(blame(HANDLER), new Set(['othermod'])), null);
});

test('the handler on top is named before the mod frame under it', () => {
  // LL4 final review B2: the handler on top is the code that threw. Was: othermod, the mod of the frame under it.
  assert.equal(primaryOf(blame(HANDLER, xf('othermod', 'com.example.other.A')), new Set(['examplemod', 'othermod'])), 'examplemod');
  assert.equal(primaryOf(blame(HANDLER, xf('architectury', 'com.example.wrap.Hook'))), 'examplemod');
});

test('the handler that threw is named over one below it, and the game never owns one', () => {
  const other = '\tat net.minecraft.client.gui.Font.redirect$zjb000$othermod$thing(Font.java:11)\n';
  // Round 2, B6: only the top handler threw. Was: null, because any second handler in the stack hid the first.
  assert.equal(primaryOf(blame(HANDLER, other)), 'examplemod');
  assert.equal(primaryOf(blame(other, HANDLER)), 'othermod');
  assert.equal(primaryOf(blame('\tat net.minecraft.A.handler$zzc000$minecraft$x(A.java:1)\n')), null);
});

test('a plain dollar in a frame is not a handler name', () => {
  assert.equal(primaryOf(blame('\tat net.minecraft.A.lambda$run$0(A.java:1)\n')), null);
});

// Part 7, G7: a watchdog stall is not pinned on a mod from a vanilla stack (twin of the Java tests)

const watchdog = (serverFrames, dumpFrames) => 'Watching Server\n\njava.lang.Error: Server Watchdog detected that a single server tick took 60.00 seconds (should be max 0.05)\n'
  + '\tat net.minecraft.server.dedicated.ServerWatchdog.run(ServerWatchdog.java:52)\n'
  + '\n-- Thread Dump --\nDetails:\n\tThreads: "Server thread" prio=8 Id=1 RUNNABLE\n' + serverFrames
  + '\t"Worker-1" daemon prio=5 Id=40 WAITING\n' + dumpFrames;

test('a watchdog on a vanilla stack is not pinned on a handler name', () => {
  assert.equal(primaryOf(watchdog(HANDLER, ''), new Set(['examplemod'])), null);
  assert.equal(primaryOf(blame(HANDLER), new Set(['examplemod'])), 'examplemod');
});

test('a watchdog with a mod frame on the server thread still names it', () => {
  assert.equal(primaryOf(watchdog(xf('examplemod', 'com.example.mod.A'), ''), new Set(['examplemod'])), 'examplemod');
});

test('a mod seen only on another thread is neither named nor in the frames', () => {
  const row = parseCrashReport(HEAD + watchdog('\tat net.minecraft.server.MinecraftServer.tickServer(MinecraftServer.java:1)\n', xf('examplemod', 'com.example.mod.A')),
    'crash-x.txt', '2026-11-30T10:00:00.000Z', new Set(['examplemod']));
  assert.equal(row.primary_mod_id ?? null, null);
  assert.equal((row.stack_frames || []).some((f) => f.mod_id === 'examplemod'), false);
});

// Part 5, G3: a missing method, field or implementation between two mods (twin of the Java tests)

const BOOK = await loadBuiltinBundle();
useNamespaces(BOOK.lists);
installHintText(BOOK.text);

// Round 2, B7: the owner of the called class is proven by a frame of libmod in the same package, and the two mods do not
// share their first two package words. Was: com.example.mod against com.example.libmod, owned by a word of the package.
const CALLER_FRAME = '\tat TRANSFORMER/examplemod@1.0/org.caller.mod.Widget.tick(Widget.java:10)\n'
  + '\tat TRANSFORMER/libmod@1.0/com.example.libmod.api.Other.run(Other.java:3)\n'
  + '\tat net.minecraft.world.entity.Entity.baseTick(Entity.java:1)\n';

function apiRun(error, frames, ...ids) {
  const text = HEAD + 'Ticking entity\n\n' + error + '\n' + frames;
  const row = parseCrashReport(text, 'crash-x.txt', '2026-11-30T10:00:00.000Z', new Set(ids));
  const mods = ids.map((id) => ({ id }));
  const c = senseCrash(row, { mods, bootFailed: false }).candidates['crash.mod.runtime'];
  const plain = narrateCrash(row, c, BOOK.text, mods, false).plain_english ?? narrateCrash(row, c, BOOK.text, mods, false).plain;
  return { c, plain };
}
const hasApi = (r) => r.c.details?.api_called != null;

test('a missing method of another mod names the caller and the called', () => {
  const err = "java.lang.NoSuchMethodError: 'void com.example.libmod.api.Thing.run(int)'";
  const r = apiRun(err, CALLER_FRAME, 'examplemod', 'libmod');
  assert.equal(r.c.primary_mod_id, 'examplemod');
  assert.equal(r.c.details.api_called, 'libmod');
  assert.match(r.plain, /examplemod calls code that the installed libmod does not have/);
  assert.match(JSON.stringify(r.c.fix_hints), /Back up the server first\./);
});

test('an older method form also names the called', () => {
  const r = apiRun('java.lang.NoSuchMethodError: com.example.libmod.api.Thing.run(I)V', CALLER_FRAME, 'examplemod', 'libmod');
  assert.equal(r.c.details.api_called, 'libmod');
});

test('an abstract method error names the mod whose class lacks the method', () => {
  // Round 2, B7: was api_called libmod with the frame owner as the caller, whatever mod the receiver class is in.
  const err = 'java.lang.AbstractMethodError: Receiver class org.caller.mod.Impl does not define or inherit an implementation'
    + " of the resolved method 'abstract void run()' of interface com.example.libmod.api.Thing.";
  const r = apiRun(err, CALLER_FRAME, 'examplemod', 'libmod');
  assert.equal(r.c.details.api_lacks, 'examplemod');
  assert.equal(r.c.details.api_expects, 'libmod');
  assert.equal(r.c.primary_mod_id, 'examplemod');
});

test('a missing field names no owner so no claim', () => {
  const r = apiRun('java.lang.NoSuchFieldError: counter', CALLER_FRAME, 'examplemod', 'libmod');
  assert.equal(hasApi(r), false);
  assert.doesNotMatch(r.plain, /does not have/);
});

test('a minecraft or loader class is not a mod to mod mismatch', () => {
  for (const cls of ['net.minecraft.world.level.Level', 'net.neoforged.neoforge.common.Thing']) {
    const r = apiRun(`java.lang.NoSuchMethodError: 'void ${cls}.thing(int)'`, CALLER_FRAME, 'examplemod', 'libmod');
    assert.equal(hasApi(r), false, cls);
    assert.equal(r.c.primary_mod_id, 'examplemod');
    assert.doesNotMatch(r.plain, /does not have/);
  }
});

test('a missing method in the callers own class is a plain bug', () => {
  assert.equal(hasApi(apiRun("java.lang.NoSuchMethodError: 'void org.caller.mod.Helper.run(int)'", CALLER_FRAME, 'examplemod', 'libmod')), false);
});

test('a library class is not a mod', () => {
  assert.equal(hasApi(apiRun("java.lang.NoSuchMethodError: 'void com.google.common.collect.Thing.run(int)'", CALLER_FRAME, 'examplemod', 'libmod')), false);
});

test('a called mod that is not installed makes no claim', () => {
  const err = "java.lang.NoSuchMethodError: 'void com.example.libmod.api.Thing.run(int)'";
  assert.equal(hasApi(apiRun(err, CALLER_FRAME.replace(/^.*libmod.*\n/m, ''), 'examplemod')), false);
});

test('no mod frame means no caller', () => {
  const err = "java.lang.NoSuchMethodError: 'void com.example.libmod.api.Thing.run(int)'";
  assert.equal(hasApi(apiRun(err, '\tat net.minecraft.world.entity.Entity.baseTick(Entity.java:1)\n', 'examplemod', 'libmod')), false);
});

test('another error type that mentions the class is not an api mismatch', () => {
  const err = 'java.lang.IllegalStateException: Cannot use com.example.libmod.api.Thing.run(int) here';
  assert.equal(hasApi(apiRun(err, CALLER_FRAME, 'examplemod', 'libmod')), false);
});
