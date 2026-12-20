import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { parseCrashReport, extractPrimaryModId } from './crashScanner.js';
import { FRAME_PREFIXES, useFramePrefixes } from './framePackages.js';

const head = '---- Minecraft Crash Report ----\nDescription: Ticking\n\njava.lang.NullPointerException: x\n';

test('library frames behind a module prefix are skipped, mod frames kept', () => {
  const text = head
    + '\tat MC-BOOTSTRAP/io.netty.common@4.1.97.Final/io.netty.util.concurrent.X.run(X.java:1)\n'
    + '\tat MC-BOOTSTRAP/it.unimi.dsi.fastutil@8.5.12/it.unimi.dsi.fastutil.objects.R.forEach(R.java:9)\n'
    + '\tat java.base@21.0.11/java.lang.Thread.run(Thread.java:1583)\n'
    + '\tat LAYER PLUGIN/netty@4.1/io.netty.channel.X.run(X.java:544)\n'
    + '\tat platform/java.net.http@21.0.11/jdk.internal.net.http.H.run(H.java:1)\n'
    + '\tat TRANSFORMER/create@6.0.8/com.simibubi.create.Foo.tick(Foo.java:2)\n';
  const r = parseCrashReport(text, 'crash.txt', null);
  assert.equal(r.stack_frames.length, 1);
  assert.equal(r.stack_frames[0].mod_id, 'create');
});

test('a LAYER PLUGIN mod frame is read', () => {
  const r = parseCrashReport(head + '\tat LAYER PLUGIN/bluenbt@3.3.0/de.bluecolored.bluenbt.BlueNBT.read(B.java:408)\n', 'c.txt', null);
  assert.equal(r.stack_frames.length, 1);
});

test('hidden-class frames use the class, not the address', () => {
  const text = head
    + '\tat MC-BOOTSTRAP/datafixerupper@8.0.16/com.mojang.serialization.MapDecoder$$Lambda/0x000071e75f9e0450.apply(Unknown Source)\n'
    + '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.server.level.ServerLevel$$Lambda/0x000071e75f9e0450.accept(Unknown Source)\n'
    + '\tat TRANSFORMER/supermartijn642configlib@1.1.8/com.supermartijn642.configlib.toml.TomlConfigFile$$Lambda/0x00007f590d7a4f48.run(Unknown Source)\n';
  const r = parseCrashReport(text, 'c.txt', null);
  assert.equal(r.stack_frames.length, 1);
  assert.equal(r.stack_frames[0].mod_id, 'supermartijn642configlib');
});

test('a library TRANSFORMER frame is not the primary mod', () => {
  assert.equal(extractPrimaryModId('\tat TRANSFORMER/netty@4.1/io.netty.X.run(X.java:1)\n'), null);
  assert.equal(extractPrimaryModId('\tat TRANSFORMER/create@6/com.simibubi.create.Foo.tick(F.java:1)\n'), 'create');
});

test('useFramePrefixes reads the bundle list and falls back to the literal', () => {
  const line = head + '\tat com.acme.thing.Foo.tick(Foo.java:2)\n';
  assert.equal(parseCrashReport(line, 'c.txt', null).stack_frames.length, 1);
  useFramePrefixes({ 'list.frames.framework_prefixes': ['com.acme.'] });
  assert.equal((parseCrashReport(line, 'c.txt', null).stack_frames || []).length, 0);
  useFramePrefixes(null);
  assert.equal(parseCrashReport(line, 'c.txt', null).stack_frames.length, 1);
});

test('the literal equals rulebook/lists/frames-framework.yaml', () => {
  const dir = fileURLToPath(new URL('../../../rulebook/lists/', import.meta.url));
  const text = readFileSync(dir + 'frames-framework.yaml', 'utf8');
  const m = /items:\s*\[([^\]]*)\]/.exec(text);
  const yaml = m[1].split(',').map((x) => x.trim().toLowerCase()).filter(Boolean);
  assert.ok(yaml.length >= 19);
  for (const added of ['org.jline.', 'org.h2.', 'com.lmax.', 'org.xnio.']) assert.ok(yaml.includes(added), added);
  assert.deepEqual([...FRAME_PREFIXES].sort(), [...yaml].sort());
});

// MN1 Task 3: with an installed set, a frame names the one installed mod it points at. Without one, nothing changes.
test('ioGithubFrameNamesInstalledMod', () => {
  const text = head + '\tat io.github.someauthor.examplemod.Tick.run(Tick.java:5)\n';
  assert.equal(parseCrashReport(text, 'c.txt', null, new Set(['examplemod'])).stack_frames[0].mod_id, 'examplemod');
  assert.equal(parseCrashReport(text, 'c.txt', null).stack_frames[0].mod_id, undefined);
});

test('twoMatchesInFrameNameNone', () => {
  const text = head + '\tat com.examplemod.block.otherexample.X.run(X.java:5)\n';
  const r = parseCrashReport(text, 'c.txt', null, new Set(['examplemod', 'otherexample']));
  assert.equal(r.stack_frames[0].mod_id, undefined);
});

test('StackOwnership reflection, ModLoadingException inner mixin, and RegistryDataLoader mixin bypass', async () => {
  const { blocks, frameOfLine, isReflectionLookupFrame, isRegistryDataLoaderMixin, resolveTopMixinOwnership, thrownOwner } = await import('./crashStack.js');

  assert.equal(isReflectionLookupFrame(frameOfLine('\tat java.base/java.lang.Class.getDeclaredMethods(Class.java:2676)')), true);
  assert.equal(isReflectionLookupFrame(frameOfLine('\tat java.base/java.lang.reflect.Method.invoke(Method.java:580)')), true);
  assert.equal(isReflectionLookupFrame(frameOfLine('\tat java.base/java.lang.invoke.MethodHandles$Lookup.findClass(MethodHandles.java:2914)')), true);
  assert.equal(isReflectionLookupFrame(frameOfLine('\tat java.base/java.lang.invoke.MethodHandles$Lookup.lookupClass(MethodHandles.java:1100)')), false);

  const reflStack = blocks([
    'java.lang.RuntimeException: Attempted to load class net/minecraft/client/gui/GuiGraphics for invalid dist DEDICATED_SERVER',
    '\tat MC-BOOTSTRAP/fml_loader@4.0.45/net.neoforged.fml.common.asm.RuntimeDistCleaner.processClassWithFlags(RuntimeDistCleaner.java:60)',
    '\tat java.base/java.lang.Class.getDeclaredMethods(Class.java:2676)',
    '\tat TRANSFORMER/lithium@0.15.4/net.caffeinemc.mods.lithium.common.util.ReflectionUtil.hasMethodOverride(ReflectionUtil.java:46)',
  ]);
  const reflOwner = thrownOwner(reflStack);
  assert.equal(reflOwner.id, null);
  assert.equal(reflOwner.unclear, true);

  const modLoadingReport = '---- Minecraft Crash Report ----\n'
    + 'Description: Mod loading failures have occurred; consult the issue messages for more details\n\n'
    + 'net.neoforged.fml.ModLoadingException: Loading errors encountered:\n'
    + '\t- FTB Quests (ftbquests) has failed to load correctly\n'
    + '\tat TRANSFORMER/ftbquests@2101.1.36/dev.ftb.mods.ftbquests.net.FTBQuestsNetHandler.init(FTBQuestsNetHandler.java:61)\n'
    + 'Caused by: java.lang.ExceptionInInitializerError\n'
    + '\tat TRANSFORMER/ftblibrary@2101.1.37/dev.ftb.mods.ftblibrary.icon.Icon.cqa$getEntityIconOrFallback(Icon.java:530)\n'
    + '\tat TRANSFORMER/ftblibrary@2101.1.37/dev.ftb.mods.ftblibrary.icon.Icon.handler$edm000$certain_questing_additions$cqa$getEntityIcon(Icon.java:518)\n'
    + '\tat TRANSFORMER/ftbquests@2101.1.36/dev.ftb.mods.ftbquests.quest.QuestObjectBase.<clinit>(QuestObjectBase.java:47)\n'
    + '-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n';
  assert.equal(extractPrimaryModId(modLoadingReport, new Set(['ftbquests', 'ftblibrary', 'certain_questing_additions'])), 'certain_questing_additions');

  const rdlStack = blocks([
    'com.google.gson.JsonParseException: Error parsing element',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.resources.RegistryDataLoader.handler$zza000$somemod$onLoad(RegistryDataLoader.java:512)',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.resources.RegistryDataLoader.load(RegistryDataLoader.java:105)',
  ]);
  assert.equal(isRegistryDataLoaderMixin(rdlStack[0].frames[0], rdlStack[0].frames), true);
  assert.equal(isRegistryDataLoaderMixin(rdlStack[0].frames[1], rdlStack[0].frames), false);
  assert.deepEqual(thrownOwner(rdlStack), { id: null, unclear: false });

  const wrapTop = blocks([
    'java.lang.NullPointerException: boom',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.server.level.ServerLevel.tick(ServerLevel.java:10)',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.Level.wrapOperation$abc000$alphamod$wrapTick(Level.java:99)',
  ]);
  assert.equal(resolveTopMixinOwnership(wrapTop).id, 'alphamod');

  const wrapPass = blocks([
    'java.lang.NullPointerException: boom',
    '\tat TRANSFORMER/betamod@1.0/com.example.betamod.TickHook.run(TickHook.java:12)',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.Level.redirect$abc000$alphamod$redirectTick(Level.java:99)',
  ]);
  assert.equal(resolveTopMixinOwnership(wrapPass).id, null);
});

test('StackOwnership Seam 3b: AbstractMethodError yigd/appflux, thread detector, overflow cycle, ModConfigSpec', async () => {
  const {
    blocks,
    frameOfLine,
    linkError,
    sameRootModPackage,
    thrownOwner,
    resolveLinkageTargetMod,
    detectOverflowCycleMods,
    resolveModConfigSpecOwner,
    hasForeignThreadDetector,
    useThreadDetectors,
  } = await import('./crashStack.js');
  const { fatalCrashRow, useFatalLines } = await import('./logFatalCrash.js');
  const { loadBuiltinBundle } = await import('./rulebook/bundleSource.js');
  const book = await loadBuiltinBundle();

  assert.equal(sameRootModPackage('com.example.implmod.Impl', 'com.example.libmod.api.Thing'), false);
  assert.equal(sameRootModPackage('net.example.implmod.Impl', 'net.example.libmod.api.Thing'), false);
  assert.equal(sameRootModPackage('appeng.blockentity.crafting.PatternProviderBlockEntity', 'appeng.api.upgrades.IUpgradeableObject'), true);
  assert.equal(sameRootModPackage('com.b1n_ry.yigd.compat.CompatComponentImpl', 'com.b1n_ry.yigd.compat.CompatComponent'), true);

  const siblingText = "java.lang.AbstractMethodError: Receiver class com.example.implmod.Impl does not define or inherit an implementation of the resolved method 'void x()' of interface com.example.libmod.api.Thing.\n"
    + '\tat TRANSFORMER/callermod@1.0/org.other.callermod.Hook.run(Hook.java:12)\n';
  const siblingLink = linkError(blocks(siblingText.trim().split('\n')), siblingText, new Set(['implmod', 'libmod', 'callermod']));
  assert.equal(siblingLink.caller, undefined);

  const frameworkText = "java.lang.AbstractMethodError: Receiver class net.minecraft.server.level.ServerLevel does not define or inherit an implementation of the resolved method 'void x()' of interface net.minecraft.world.level.LevelReader.\n"
    + '\tat TRANSFORMER/callermod@1.0/org.other.callermod.Hook.run(Hook.java:12)\n';
  const frameworkLink = linkError(blocks(frameworkText.trim().split('\n')), frameworkText, new Set(['callermod']));
  assert.equal(frameworkLink.caller, undefined);

  const yigdReport = '---- Minecraft Crash Report ----\n'
    + 'Description: Exception in server tick loop\n\n'
    + "java.lang.AbstractMethodError: Missing implementation of resolved method 'abstract net.minecraft.core.NonNullList getAsGraveItemList()' of abstract class com.b1n_ry.yigd.compat.CompatComponent.\n"
    + '\tat TRANSFORMER/yigd@2.0.11/com.b1n_ry.yigd.compat.CompatComponent.dropItems(CompatComponent.java:73)\n'
    + '\n-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n';
  assert.equal(extractPrimaryModId(yigdReport, new Set(['yigd'])), 'yigd');

  assert.equal(resolveLinkageTargetMod(
    "java.lang.AbstractMethodError: Receiver class com.b1n_ry.yigd.compat.CompatComponentImpl does not define or inherit an implementation of the resolved method 'x()' of abstract class com.b1n_ry.yigd.compat.CompatComponent.\n"
    + '\tat TRANSFORMER/yigd@2.0.11/com.b1n_ry.yigd.compat.CompatComponent.dropItems(CompatComponent.java:73)'
  ), 'yigd');

  const appfluxReport = '---- Minecraft Crash Report ----\n'
    + 'Description: Exception ticking world\n\n'
    + "java.lang.AbstractMethodError: Receiver class appeng.blockentity.crafting.PatternProviderBlockEntity does not define or inherit an implementation of the resolved method 'boolean isUpgradedWith(net.minecraft.world.level.ItemLike)' of interface appeng.api.upgrades.IUpgradeableObject.\n"
    + '\tat TRANSFORMER/appflux@1.21-2.1.5-neoforge/com.glodblock.github.appflux.util.AFUtil.shouldTryCast(AFUtil.java:32)\n'
    + '\tat TRANSFORMER/enderio@8.2.11-beta/com.enderio.enderio.content.conduits.bundle.ConduitBundleBlockEntity.onLoad(ConduitBundleBlockEntity.java:210)\n'
    + '\n-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n';
  assert.equal(extractPrimaryModId(appfluxReport, new Set(['ae2', 'appflux', 'enderio'])), 'appflux');

  useThreadDetectors({ 'list.mods.thread_detector': ['CheckedThreadLocalRandom'] });
  try {
    const tdStack = blocks([
      'java.util.ConcurrentModificationException: ThreadLocalRandom accessed from a different thread (owner: Server thread, current: sleepwarp_worker)',
      '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.levelgen.CheckedThreadLocalRandom.nextInt(CheckedThreadLocalRandom.java:25)',
      '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.biome.Biome.getMobSettings(Biome.java:140)',
      '\tat TRANSFORMER/yungscavebiomes@1.21.1/com.yungnickyoung.minecraft.yungscavebiomes.world.feature.CaveFeature.place(CaveFeature.java:42)',
    ]);
    assert.equal(hasForeignThreadDetector(tdStack[0].head, tdStack[0].frames), true);
    assert.deepEqual(thrownOwner(tdStack, new Set(['yungscavebiomes', 'sleepwarp'])), { id: null, unclear: true });
    assert.equal(hasForeignThreadDetector(
      'java.util.ConcurrentModificationException: CheckedThreadLocalRandom (owner: Server thread, current: Server thread)',
      tdStack[0].frames
    ), false);
    useThreadDetectors(null);
    assert.equal(hasForeignThreadDetector(tdStack[0].head, tdStack[0].frames), false);
  } finally {
    useThreadDetectors(book.lists);
  }

  const twoModSoe = blocks([
    'java.lang.StackOverflowError: Ticking entity',
    '\tat TRANSFORMER/mod_a@1.0/com.example.moda.A.step(A.java:10)',
    '\tat TRANSFORMER/mod_b@1.0/com.example.modb.B.step(B.java:20)',
    '\tat TRANSFORMER/mod_a@1.0/com.example.moda.A.step(A.java:10)',
    '\tat TRANSFORMER/mod_b@1.0/com.example.modb.B.step(B.java:20)',
  ]);
  assert.deepEqual(detectOverflowCycleMods(twoModSoe[0].frames), ['mod_a', 'mod_b']);
  assert.deepEqual(thrownOwner(twoModSoe, new Set(['mod_a', 'mod_b'])), { id: null, unclear: true });

  const cfgFrames = [
    frameOfLine('\tat MC-BOOTSTRAP/com.google.common@32.1.2-jre/com.google.common.base.Preconditions.checkState(Preconditions.java:512)'),
    frameOfLine('\tat TRANSFORMER/neoforge@21.1.234/net.neoforged.neoforge.common.ModConfigSpec$ConfigValue.getRaw(ModConfigSpec.java:1235)'),
    frameOfLine('\tat TRANSFORMER/neoforge@21.1.234/net.neoforged.neoforge.common.ModConfigSpec$ConfigValue.get(ModConfigSpec.java:1222)'),
    frameOfLine('\tat TRANSFORMER/caverns_and_chasms@3.0.0/com.teamabnormals.caverns_and_chasms.core.other.CCCreativeTabs.lambda$static$2(CCCreativeTabs.java:33)'),
    frameOfLine('\tat TRANSFORMER/theoneprobe@12.0.5/mcjty.theoneprobe.TheOneProbe.processIMC(TheOneProbe.java:88)'),
  ];
  assert.equal(resolveModConfigSpecOwner(cfgFrames), 'caverns_and_chasms');

  const fourGame = blocks([
    'java.lang.NullPointerException: boom',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.server.level.ServerLevel.tick(ServerLevel.java:10)',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.Level.tickBlockEntities(Level.java:20)',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.chunk.LevelChunk.tick(LevelChunk.java:30)',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.entity.Entity.tick(Entity.java:40)',
    '\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.Level.handler$abc000$alphamod$onTick(Level.java:50)',
  ]);
  assert.equal(thrownOwner(fourGame, new Set(['alphamod'])).id, 'alphamod');

  useFatalLines(book.lists);
  for (const [primary, primaryCls, secondary, secondaryCls] of [
    ['tombstone', 'ovh.corail.tombstone.helper.DeathHandler.onDeath', 'other_mod', 'com.example.other.Listener.handle'],
    ['refinedstorage', 'com.refinedmods.refinedstorage.common.support.AbstractBaseContainerMenu.clicked', 'other_mod', 'com.example.other.ScreenHook.onClick'],
    ['nohostilesaroundcampfire', 'com.natamus.nohostilesaroundcampfire.events.MobEvent.onSpawn', 'collective', 'com.natamus.collective.services.ForgeEventHandler.handle'],
  ]) {
    const row = fatalCrashRow([
      '[30Nov2026 10:00:00.000] [main/INFO] [cp.mo.mo.Launcher/MODLAUNCHER]: ModLauncher running',
      '[30Nov2026 10:00:02.000] [Server thread/ERROR] [net.minecraft.server.MinecraftServer/]: Encountered an unexpected exception',
      'java.lang.RuntimeException: outer',
      `\tat TRANSFORMER/${secondary}@1.0/${secondaryCls}(B.java:20)`,
      'Caused by: java.lang.NullPointerException: inner',
      `\tat TRANSFORMER/${primary}@1.0/${primaryCls}(A.java:10)`,
      `\tat TRANSFORMER/${secondary}@1.0/${secondaryCls}(B.java:20)`,
      '[30Nov2026 10:00:04.000] [Server thread/FATAL] [net.neoforged.neoforge.common.NeoForgeMod/]: Preparing crash report with UUID 11111111-1111-1111-1111-111111111111',
      '[30Nov2026 10:00:05.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server',
    ], false, { installed: new Set([primary, secondary]) });
    assert.equal(row?.primary_mod_id, primary);
  }
});
