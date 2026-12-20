import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { classifyModErrorLine, useModErrors, isVanillaNamespace } from './modErrorCategory.js';
import { extractPrimaryModId, serverThreadView } from './crashScanner.js';
import { senseCrash, isWatchdog } from './crashClassifier.js';
import { makeCrashDecider } from './crashKindRules.js';
import { fatalCrashRow, useFatalLines } from './logFatalCrash.js';

// LL4 task 7. Most tests here read the lists from the rulebook YAML; the last one reads the shipped bundle.
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../..');
function listItems(file) {
  const text = fs.readFileSync(path.join(root, 'rulebook/lists', file), 'utf8');
  return [...text.matchAll(/^\s+- '(.*)'\s*$/gm)].map((m) => m[1].replace(/''/g, "'"));
}

test('three loggers are tools, not mods; a mod that resembles one keeps its row', async () => {
  const { loadBuiltinBundle } = await import('./rulebook/bundleSource.js');
  const lists = { ...(await loadBuiltinBundle()).lists, 'list.log.vanilla_loggers': listItems('log-vanilla-loggers.yaml') };
  useModErrors(lists);
  const err = (logger) => `[12:00:00] [Server thread/ERROR] [${logger}/]: Something failed in the setup step`;
  for (const logger of ['mixin', 'Embeddium-MixinTaintDetector', 'CrashAssistantJarInJarHelper']) {
    assert.equal(classifyModErrorLine(err(logger)), null, logger);
  }
  for (const logger of ['mixinextras', 'embeddium', 'crashassistant']) {
    const hit = classifyModErrorLine(err(logger));
    assert.ok(hit, logger);
    assert.equal(hit.primaryMod, logger);
  }
});

const MC_FRAME = '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.server.MinecraftServer.tickServer(MinecraftServer.java:1)\n';
const frame = (id) => `\tat TRANSFORMER/${id}@1.0.0/com.example.${id}.Worker.run(Worker.java:5)\n`;
function report(serverFrame, otherFrame) {
  return '---- Minecraft Crash Report ----\n\nTime: 2026-04-21 21:36:03\nDescription: Watching Server\n\n'
    + 'java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds (should be max 0.05)\n'
    + '\tat net.minecraft.server.dedicated.ServerWatchdog.run(ServerWatchdog.java:80)\n\n'
    + '-- Thread Dump --\nDetails:\n\tThreads: "Server thread" Id=30 RUNNABLE\n' + serverFrame
    + '\n\t"Worker-1" Id=60 WAITING\n' + otherFrame + '\n-- System Details --\n';
}

test('watchdog: the primary mod ignores frames of other threads', () => {
  assert.equal(extractPrimaryModId(report(MC_FRAME, frame('c2me_base'))), null);
  // LL4 task 10 round 2: c2me_base is a frame library, which the report path skips now. Was: 'c2me_base'.
  assert.equal(extractPrimaryModId(report(frame('c2me_base'), frame('othermod'))), null);
  assert.equal(extractPrimaryModId(report(frame('examplemod'), frame('othermod'))), 'examplemod');
  assert.ok(!serverThreadView(report(MC_FRAME, frame('othermod'))).includes('othermod'));
});

function crashWith(stack) {
  return {
    exception: 'java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds',
    summary: 'Watching Server',
    description: 'Watching Server',
    light_stack: stack,
  };
}

test('watchdog: a stall mod is named only on the Server thread', () => {
  const off = senseCrash(crashWith(report(MC_FRAME, frame('squaremap'))), { mods: [] });
  assert.equal(off.candidates['crash.watchdog.pregen'], undefined);
  const on = senseCrash(crashWith(report(frame('squaremap'), MC_FRAME)), { mods: [] });
  assert.equal(on.candidates['crash.watchdog.pregen'].stall_mod_id, 'squaremap');
});

test('watchdog: a mention in the text alone names no stall mod', () => {
  const crash = crashWith(report(MC_FRAME, MC_FRAME));
  crash.failure_message = 'the chunky task was running';
  assert.equal(senseCrash(crash, { mods: [] }).candidates['crash.watchdog.pregen'], undefined);
});

test('a mixin that failed names its mod; a missing super class gives a row; the harmless line stays quiet', async () => {
  const { loadBuiltinBundle } = await import('./rulebook/bundleSource.js');
  const lists = {
    ...(await loadBuiltinBundle()).lists,
    'list.log.vanilla_loggers': listItems('log-vanilla-loggers.yaml'),
    'list.log.mod_errors': listItems('log-mod-errors.yaml'),
  };
  useModErrors(lists);
  const failed = classifyModErrorLine('[12:00:00] [Worker-Main-1/ERROR] [mixin/]: Mixin apply for mod examplemod failed examplemod.mixins.json:ServerMixin from mod examplemod -> net.minecraft.server.MinecraftServer: org.spongepowered.asm.mixin.throwables.MixinApplyError');
  assert.ok(failed);
  assert.equal(failed.category.id, 'logger_error');
  assert.equal(failed.primaryMod, 'examplemod');
  const prepare = classifyModErrorLine('[12:00:00] [Worker-Main-1/ERROR] [mixin/]: Mixin prepare for mod othermod failed othermod.mixins.json:Foo');
  assert.equal(prepare.primaryMod, 'othermod');
  const sup = classifyModErrorLine("[12:00:00] [Worker-Main-1/ERROR] [mixin/]: Super class 'com.example.examplemod.Base' of com.example.examplemod.mixin.FooMixin was not found");
  assert.ok(sup);
  assert.equal(sup.category.id, 'logger_error');
  assert.equal(classifyModErrorLine('[12:00:00] [Server thread/ERROR] [mixin/]: Mixin config examplemod.mixins.json does not specify a refmap'), null);
});

test('one shared check keeps vanilla namespaces out of every path that names a mod', async () => {
  const { loadBuiltinBundle } = await import('./rulebook/bundleSource.js');
  useModErrors({ ...(await loadBuiltinBundle()).lists, 'list.log.mod_errors': listItems('log-mod-errors.yaml') });
  for (const ns of ['minecraft', 'c', 'forge', 'neoforge', 'common']) assert.equal(isVanillaNamespace(ns), true, ns);
  assert.equal(isVanillaNamespace('examplemod'), false);
  assert.equal(isVanillaNamespace('commonplace'), false);
  for (const ns of ['minecraft', 'c', 'forge']) {
    const hit = classifyModErrorLine("[12:00:00] [Worker-Main-1/ERROR] [net.minecraft.world/]: Unknown item '" + ns + ":steel_ingot' in recipe");
    assert.ok(hit, ns);
    assert.equal(hit.primaryMod, 'unknown', ns);
  }
  const reg = classifyModErrorLine('[12:00:00] [Server thread/ERROR]: minecraft:stone c:ingots forge:ores examplemod:gem is not found from registry');
  assert.equal(reg.primaryMod, 'examplemod');
  const loot = classifyModErrorLine("[12:00:00] [Server thread/ERROR]: Couldn't parse element ResourceKey[minecraft:loot_table / c:chests/x]:common:chests/x: missing");
  assert.equal(loot.primaryMod, 'unknown');
});

// Fix round 1: the shipped DR bundle itself (not the YAML) carries the new rows and the new rule.
test('the shipped DR bundle names the mod in a failed mixin line and knows datapack-vanilla', async () => {
  const { loadBuiltinBundle } = await import('./rulebook/bundleSource.js');
  const bundle = await loadBuiltinBundle();
  useModErrors(bundle.lists);
  const named = classifyModErrorLine('[12:00:00] [Worker-Main-1/ERROR] [mixin/]: Mixin apply for mod examplemod failed examplemod.mixins.json:ThingMixin from mod examplemod -> net.minecraft.Thing');
  assert.equal(named?.primaryMod, 'examplemod');
  const unnamed = classifyModErrorLine('[12:00:00] [main/ERROR] [mixin/]: Super class net.example.Thing in examplemod.mixins.json:ThingMixin was not found');
  assert.equal(unnamed?.primaryMod, 'unknown');
  assert.equal(classifyModErrorLine('[12:00:00] [main/ERROR] [mixin/]: Something harmless happened in the setup step'), null);
  assert.ok(JSON.stringify(bundle).includes('datapack-vanilla'), 'the rule is in the bundle');
  assert.equal(isVanillaNamespace('minecraft'), true);
  assert.equal(isVanillaNamespace('examplemod'), false);
});

// Fix round 2: a mixin owner that is not installed is not named when a list exists; a shared namespace is no mod.
test('a mixin owner outside the installed list is not named; no list keeps the log words', async () => {
  const { loadBuiltinBundle } = await import('./rulebook/bundleSource.js');
  useModErrors((await loadBuiltinBundle()).lists);
  const line = '[12:00:00] [Worker-Main-1/ERROR] [mixin/]: Mixin apply for mod examplemod failed examplemod.mixins.json:ThingMixin from mod examplemod -> net.minecraft.Thing';
  assert.equal(classifyModErrorLine(line, new Set(['realmod']))?.primaryMod, 'unknown');
  assert.equal(classifyModErrorLine(line, new Set(['examplemod', 'realmod']))?.primaryMod, 'examplemod');
  assert.equal(classifyModErrorLine(line, null)?.primaryMod, 'examplemod');
  assert.equal(classifyModErrorLine('[12:00:00] [Server thread/ERROR] [common/]: Something failed in the setup step'), null);
});

const WD_BOOT_START = '[28Nov2026 10:00:00.000] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting: java version 21';
const WD_DONE = '[28Nov2026 10:00:20.000] [Server thread/INFO] [minecraft/DedicatedServer]: Done (12.3s)! For help, type "help"';

test('LL5 Task 3: post-Done stackless ServerWatchdog hang emits crash.watchdog.fired and tags shutdown_hang', async () => {
  const { loadBuiltinBundle } = await import('./rulebook/bundleSource.js');
  const bundle = await loadBuiltinBundle();
  useFatalLines(bundle.lists);
  const decide = makeCrashDecider({ bundle, staging: { optional: {} } });

  const row = fatalCrashRow([
    WD_BOOT_START,
    WD_DONE,
    '[28Nov2026 10:01:21.240] [Server Watchdog/ERROR] [minecraft/ServerWatchdog]: A single server tick took 61.24 seconds (should be max 0.05)',
  ], false);
  assert.ok(row, 'post-Done stackless ServerWatchdog hang should emit a row');
  assert.equal(row.shutdown_hang, undefined);
  const d = decide(row, '');
  assert.equal(d.ruleId, 'crash.watchdog.fired');
  assert.equal(d.classification.failure_kind, 'watchdog');

  const shutdownRow = fatalCrashRow([
    WD_BOOT_START,
    WD_DONE,
    '[28Nov2026 10:01:00.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server',
    '[28Nov2026 10:02:01.000] [Server Watchdog/ERROR] [minecraft/ServerWatchdog]: A single server tick took 61.24 seconds (should be max 0.05)',
  ], false);
  assert.ok(shutdownRow);
  assert.equal(shutdownRow.shutdown_hang, true);
  const sd = decide(shutdownRow, '');
  assert.equal(sd.ruleId, 'crash.watchdog.fired');
  assert.equal(sd.classification.details?.shutdown_hang, true);
});

test('LL5 Task 3: ERROR] announcement on abbreviated logger proves stopEntry and Render thread is rejected', async () => {
  const { loadBuiltinBundle } = await import('./rulebook/bundleSource.js');
  const bundle = await loadBuiltinBundle();
  useFatalLines(bundle.lists);

  const row = fatalCrashRow([
    WD_BOOT_START,
    WD_DONE,
    '[28Nov2026 10:05:00.000] [Server thread/ERROR] [minecraft/MinecraftServer]: Encountered an unexpected exception',
    'java.lang.NullPointerException: tick crash',
    '\tat TRANSFORMER/examplemod@1.0/com.ex.examplemod.A.run(A.java:1)',
    '[28Nov2026 10:05:00.100] [Server thread/ERROR] [n.n.n.c.NeoForgeMod/]: Preparing crash report with UUID 00000000-0000-0000-0000-000000000000',
    '[28Nov2026 10:05:00.200] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server',
  ], false);
  assert.ok(row);
  assert.equal(row.primary_mod_id, 'examplemod');

  const savedRow = fatalCrashRow([
    WD_BOOT_START,
    WD_DONE,
    '[28Nov2026 10:05:00.000] [Server thread/ERROR] [minecraft/MinecraftServer]: Encountered an unexpected exception',
    'java.lang.NullPointerException: tick crash',
    '\tat TRANSFORMER/examplemod@1.0/com.ex.examplemod.A.run(A.java:1)',
    '[28Nov2026 10:05:00.200] [Server thread/ERROR] [minecraft/MinecraftServer]: This crash report has been saved to: crash-reports/crash.txt',
    '[28Nov2026 10:05:00.300] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server',
  ], false);
  assert.ok(savedRow);
  assert.equal(savedRow.primary_mod_id, 'examplemod');

  assert.equal(fatalCrashRow([
    WD_BOOT_START,
    '[28Nov2026 10:00:02.000] [Render thread/FATAL] [minecraft/Minecraft]: Unreported exception thrown!',
    'java.lang.NullPointerException: client error',
    '[28Nov2026 10:00:02.100] [Render thread/FATAL] [minecraft/Minecraft]: Preparing crash report with UUID 00000000-0000-0000-0000-000000000000',
  ], false), null);
});

test('LL5 Task 3: isWatchdog and earlier NoSuchMethodError preservation', async () => {
  const { loadBuiltinBundle } = await import('./rulebook/bundleSource.js');
  const bundle = await loadBuiltinBundle();
  useFatalLines(bundle.lists);
  const decide = makeCrashDecider({ bundle, staging: { optional: {} } });

  const crash = {
    source: 'latest_log',
    exception: "java.lang.NoSuchMethodError: 'void bagu_chan.bagus_lib.entity.brain.behaviors.AttackWithAnimation.<init>(int, int, int, double)'",
    description: "java.lang.NoSuchMethodError: 'void bagu_chan.bagus_lib.entity.brain.behaviors.AttackWithAnimation.<init>(int, int, int, double)'",
    primary_mod_id: 'bagusmob',
    log_excerpt: "java.lang.NoSuchMethodError: 'void bagu_chan.bagus_lib.entity.brain.behaviors.AttackWithAnimation.<init>(int, int, int, double)'\n"
      + '\tat TRANSFORMER/bagusmob@1.21.1-8.0.0/baguchan.bagusmob.entity.brain.RudeHogAi.initFightActivity(RudeHogAi.java:112)\n'
      + '[06Apr2026 03:08:34.602] [Server Watchdog/ERROR] [net.minecraft.server.dedicated.ServerWatchdog/FATAL]: A single server tick took 60.00 seconds (should be max 0.05)',
  };
  assert.equal(isWatchdog(crash), false);
  const d = decide(crash, '');
  assert.notEqual(d.ruleId, 'crash.watchdog.fired');
  assert.equal(d.classification.failure_kind, 'mod_runtime');
  assert.equal(d.classification.primary_mod_id, 'bagusmob');

  assert.equal(isWatchdog({
    log_excerpt: '[Server Watchdog/ERROR] [minecraft/ServerWatchdog]: A single server tick took 61.24 seconds',
  }), true);

  const logRow = fatalCrashRow([
    '[06Apr2026 03:07:34.000] [Server thread/ERROR] [minecraft/MinecraftServer]: Encountered an unexpected exception',
    "java.lang.NoSuchMethodError: 'void bagu_chan.bagus_lib.entity.brain.behaviors.AttackWithAnimation.<init>(int, int, int, double)'",
    '\tat TRANSFORMER/bagusmob@1.21.1-8.0.0/baguchan.bagusmob.entity.brain.RudeHogAi.initFightActivity(RudeHogAi.java:112)',
    '[06Apr2026 03:08:34.602] [Server Watchdog/ERROR] [net.minecraft.server.dedicated.ServerWatchdog/FATAL]: A single server tick took 60.00 seconds (should be max 0.05)',
    '[06Apr2026 03:08:35.094] [Server Watchdog/FATAL] [n.n.n.c.NeoForgeMod/]: Preparing crash report with UUID fdd6a56e-dbd2-4789-abee-1d330fe9895d',
  ], false);
  assert.ok(logRow);
  assert.equal(logRow.primary_mod_id, 'bagusmob');
  assert.match(logRow.exception, /NoSuchMethodError/);
});
