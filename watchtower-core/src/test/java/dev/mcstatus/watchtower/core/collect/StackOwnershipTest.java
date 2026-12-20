package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * LL5 Task 4 (Seam 3a + Patch 4): reflection caller guard, ModLoadingException inner mixin ownership,
 * RegistryDataLoader mixin bystander skip, and caughtOwner mixin resolution across vanilla frames.
 */
class StackOwnershipTest {

    @Test
    void reflectionLookupFrameCoversClassReflectAndScopedMethodHandlesLookup() {
        assertTrue(StackOwnership.isReflectionLookupFrame(
                CrashStack.frameOfLine("\tat java.base/java.lang.Class.getDeclaredMethods(Class.java:2676)")));
        assertTrue(StackOwnership.isReflectionLookupFrame(
                CrashStack.frameOfLine("\tat java.base/java.lang.Class.getMethod(Class.java:2395)")));
        assertTrue(StackOwnership.isReflectionLookupFrame(
                CrashStack.frameOfLine("\tat java.base/java.lang.Class.getDeclaredField(Class.java:2728)")));
        assertTrue(StackOwnership.isReflectionLookupFrame(
                CrashStack.frameOfLine("\tat java.base/java.lang.Class.getFields(Class.java:2362)")));
        assertTrue(StackOwnership.isReflectionLookupFrame(
                CrashStack.frameOfLine("\tat java.base/java.lang.Class.getDeclaredConstructor(Class.java:2808)")));
        assertTrue(StackOwnership.isReflectionLookupFrame(
                CrashStack.frameOfLine("\tat java.base/java.lang.Class.getAnnotations(Class.java:3742)")));
        assertTrue(StackOwnership.isReflectionLookupFrame(
                CrashStack.frameOfLine("\tat java.base/java.lang.Class.forName(Class.java:526)")));
        assertTrue(StackOwnership.isReflectionLookupFrame(
                CrashStack.frameOfLine("\tat java.base/java.lang.reflect.Method.invoke(Method.java:580)")));
        assertTrue(StackOwnership.isReflectionLookupFrame(
                CrashStack.frameOfLine("\tat java.base/java.lang.invoke.MethodHandles$Lookup.findClass(MethodHandles.java:2914)")));
        assertTrue(StackOwnership.isReflectionLookupFrame(
                CrashStack.frameOfLine("\tat java.base/java.lang.invoke.MethodHandles$Lookup.findStatic(MethodHandles.java:1620)")));

        assertFalse(StackOwnership.isReflectionLookupFrame(
                CrashStack.frameOfLine("\tat java.base/java.lang.invoke.MethodHandles$Lookup.lookupClass(MethodHandles.java:1100)")));
        assertFalse(StackOwnership.isReflectionLookupFrame(
                CrashStack.frameOfLine("\tat java.base/java.lang.Class.getName(Class.java:890)")));
        assertFalse(StackOwnership.isReflectionLookupFrame(
                CrashStack.frameOfLine("\tat TRANSFORMER/lithium@0.15.4/net.caffeinemc.mods.lithium.common.util.ReflectionUtil.hasMethodOverride(ReflectionUtil.java:46)")));
        assertFalse(StackOwnership.isReflectionLookupFrame(null));
    }

    @Test
    void reflectionGetDeclaredMethodsDoesNotBlameLithiumAndMarksUnclear() {
        List<String> lines = List.of(
                "java.lang.RuntimeException: Attempted to load class net/minecraft/client/gui/GuiGraphics for invalid dist DEDICATED_SERVER",
                "\tat MC-BOOTSTRAP/fml_loader@4.0.45/net.neoforged.fml.common.asm.RuntimeDistCleaner.processClassWithFlags(RuntimeDistCleaner.java:60)",
                "\tat java.base/java.lang.Class.getDeclaredMethods0(Native Method)",
                "\tat java.base/java.lang.Class.privateGetDeclaredMethods(Class.java:3578)",
                "\tat java.base/java.lang.Class.getDeclaredMethods(Class.java:2676)",
                "\tat TRANSFORMER/lithium@0.15.4+mc1.21.1/net.caffeinemc.mods.lithium.common.util.ReflectionUtil.hasMethodOverride(ReflectionUtil.java:46)",
                "\tat ... 12 more"
        );
        CrashStack.Stack stack = CrashStack.read(lines);
        CrashStack.Owner owner = CrashStack.thrownOwner(stack);
        assertNull(owner.id());
        assertTrue(owner.unclear(), "reflection probe caller should be marked UNCLEAR rather than blaming lithium");

        // LogKnownIssues client-on-server must also stop at Class.getDeclaredMethods rather than blaming lithium (5972014654).
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(Set.of("lithium"));
        List<LogKnownIssues.Hit> hits = new java.util.ArrayList<>();
        hits.addAll(scan.line("[19:46:42] [Server thread/ERROR] [ne.ne.fm.co.as.RuntimeDistCleaner/DISTXFORM]: Attempted to load class net/minecraft/client/gui/GuiGraphics for invalid dist DEDICATED_SERVER"));
        hits.addAll(scan.line("\tat MC-BOOTSTRAP/fml_loader@4.0.45/net.neoforged.fml.common.asm.RuntimeDistCleaner.processClassWithFlags(RuntimeDistCleaner.java:60)"));
        hits.addAll(scan.line("\tat java.base/java.lang.Class.getDeclaredMethods(Class.java:2676)"));
        hits.addAll(scan.line("\tat TRANSFORMER/lithium@0.15.4+mc1.21.1/net.caffeinemc.mods.lithium.common.util.ReflectionUtil.hasMethodOverride(ReflectionUtil.java:46)"));
        hits.addAll(scan.finish());
        assertTrue(hits.stream().noneMatch(h -> "lithium".equals(h.mod())), "should not blame lithium: " + hits);
    }

    @Test
    void modLoadingExceptionInspectsInnerCausedByMixinAndBlamesCertainQuestingAdditions() {
        List<String> lines = List.of(
                "net.neoforged.fml.ModLoadingException: Loading errors encountered:",
                "\t- FTB Quests (ftbquests) has failed to load correctly",
                "\tat TRANSFORMER/ftbquests@2101.1.36/dev.ftb.mods.ftbquests.net.FTBQuestsNetHandler.init(FTBQuestsNetHandler.java:61)",
                "Caused by: java.lang.ExceptionInInitializerError",
                "\tat TRANSFORMER/ftblibrary@2101.1.37/dev.ftb.mods.ftblibrary.icon.Icon.cqa$getEntityIconOrFallback(Icon.java:530)",
                "\tat TRANSFORMER/ftblibrary@2101.1.37/dev.ftb.mods.ftblibrary.icon.Icon.handler$edm000$certain_questing_additions$cqa$getEntityIcon(Icon.java:518)",
                "\tat TRANSFORMER/ftbquests@2101.1.36/dev.ftb.mods.ftbquests.quest.QuestObjectBase.<clinit>(QuestObjectBase.java:47)"
        );
        CrashStack.Stack stack = CrashStack.read(lines);
        CrashStack.Owner topMixin = StackOwnership.resolveTopMixinOwnership(stack.blocks());
        assertEquals("certain_questing_additions", topMixin.id());
        assertFalse(topMixin.unclear());

        String report = "---- Minecraft Crash Report ----\n"
                + "Description: Mod loading failures have occurred; consult the issue messages for more details\n\n"
                + String.join("\n", lines) + "\n\n"
                + "-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(report, List.of("ftbquests", "ftblibrary", "certain_questing_additions"));
        assertEquals("certain_questing_additions", parsed.primaryModId());
    }

    @Test
    void wrappingInjectorIsCulpableWhenTopmostNonVanillaAndPassThroughBelowDirectModFrame() {
        CrashStack.Stack topWrap = CrashStack.read(List.of(
                "java.lang.NullPointerException: boom",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.server.level.ServerLevel.tick(ServerLevel.java:10)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.Level.wrapOperation$abc000$alphamod$wrapTick(Level.java:99)"
        ));
        assertEquals("alphamod", StackOwnership.resolveTopMixinOwnership(topWrap.blocks()).id());

        CrashStack.Stack passThrough = CrashStack.read(List.of(
                "java.lang.NullPointerException: boom",
                "\tat TRANSFORMER/betamod@1.0/com.example.betamod.TickHook.run(TickHook.java:12)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.Level.redirect$abc000$alphamod$redirectTick(Level.java:99)"
        ));
        assertNull(StackOwnership.resolveTopMixinOwnership(passThrough.blocks()).id());
    }

    @Test
    void registryDataLoaderMixinIsSkippedAsBystanderSoElementParsingOwnsError() {
        List<String> lines = List.of(
                "com.google.gson.JsonParseException: Error parsing element",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.resources.RegistryDataLoader.handler$zza000$somemod$onLoad(RegistryDataLoader.java:512)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.resources.RegistryDataLoader.load(RegistryDataLoader.java:105)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.server.MinecraftServer.reloadResources(MinecraftServer.java:800)"
        );
        CrashStack.Stack stack = CrashStack.read(lines);
        List<CrashStack.Frame> frames = stack.blocks().get(0).frames();
        assertTrue(StackOwnership.isRegistryDataLoaderMixin(frames.get(0), frames));
        assertFalse(StackOwnership.isRegistryDataLoaderMixin(frames.get(1), frames));

        CrashStack.Owner owner = CrashStack.thrownOwner(stack);
        assertNull(owner.id());
        assertFalse(owner.unclear());

        List<CrashStack.Frame> mixinClassFrames = List.of(
                CrashStack.frameOfLine("\tat TRANSFORMER/somemod@1.0/com.example.somemod.mixin.RegistryDataLoaderMixin.onLoad(RegistryDataLoaderMixin.java:25)"),
                CrashStack.frameOfLine("\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.resources.RegistryDataLoader.load(RegistryDataLoader.java:105)")
        );
        assertTrue(StackOwnership.isRegistryDataLoaderMixin(mixinClassFrames.get(0), mixinClassFrames));
    }

    @Test
    void caughtOwnerResolvesCableFacadesAcrossThreeVanillaFrames() {
        List<String> lines = List.of(
                "[21:11:53] [Server thread/ERROR] [minecraft/ServerPacketListener]: Failed to handle packet net.minecraft.network.protocol.game.ServerboundUseItemOnPacket@2f13567a, suppressing error",
                "java.lang.RuntimeException: Attempted to load class com/mojang/blaze3d/vertex/VertexConsumer for invalid dist DEDICATED_SERVER",
                "\tat MC-BOOTSTRAP/fml_loader@4.0.42/net.neoforged.fml.common.asm.RuntimeDistCleaner.processClassWithFlags(RuntimeDistCleaner.java:60)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase.getShape(BlockBehaviour.java:600)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.BlockGetter.clip(BlockGetter.java:100)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.item.BlockItem.useOn(BlockItem.java:60)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.Level.handler$bpm000$cable_facades$checkFacadeOcclusion(Level.java:900)",
                "\tat TRANSFORMER/malum@1.6.5/com.sammy.malum.common.block.curiosities.totem.anchor.RiteAnchorBlock.getStateForPlacement(RiteAnchorBlock.java:40)",
                "\tat java.base/java.lang.Thread.run(Thread.java:1583)",
                "[21:11:54] [Server thread/INFO] [minecraft/MinecraftServer]: Done"
        );
        CrashStack.Caught caught = CrashStack.caughtOwner(lines.subList(1, 9), false, Set.of("cable_facades", "malum"));
        assertNotNull(caught);
        assertEquals("cable_facades", caught.id());

        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(Set.of("cable_facades", "malum"));
        List<LogKnownIssues.Hit> hits = new java.util.ArrayList<>();
        for (String line : lines) {
            hits.addAll(scan.line(line));
        }
        hits.addAll(scan.finish());
        assertTrue(hits.stream().anyMatch(h -> "handler-error".equals(h.id()) && "cable_facades".equals(h.mod())),
                "Expected handler-error for cable_facades, got: " + hits);
    }

    @Test
    void linkageTargetModResolvesYigdAndAppfluxOnAbstractMethodError() {
        // 3136474892: Missing implementation of abstract class (no "Receiver class " prefix) + same-vendor subpackage
        String yigdReport = "---- Minecraft Crash Report ----\n"
                + "Description: Exception in server tick loop\n\n"
                + "java.lang.AbstractMethodError: Missing implementation of resolved method 'abstract net.minecraft.core.NonNullList getAsGraveItemList()' of abstract class com.b1n_ry.yigd.compat.CompatComponent.\n"
                + "\tat TRANSFORMER/yigd@2.0.11/com.b1n_ry.yigd.compat.CompatComponent.dropItems(CompatComponent.java:73)\n"
                + "\tat TRANSFORMER/yigd@2.0.11/com.b1n_ry.yigd.components.InventoryComponent.dropAll(InventoryComponent.java:288)\n"
                + "\n-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n";
        assertEquals("yigd", CrashReportParser.parse(yigdReport, List.of("yigd")).primaryModId());

        // Receiver class inside shared package vendor prefix with TRANSFORMER/<id>@
        assertEquals("yigd", StackOwnership.resolveLinkageTargetMod(
                "java.lang.AbstractMethodError: Receiver class com.b1n_ry.yigd.compat.CompatComponentImpl does not define or inherit an implementation of the resolved method 'x()' of abstract class com.b1n_ry.yigd.compat.CompatComponent.\n"
                        + "\tat TRANSFORMER/yigd@2.0.11/com.b1n_ry.yigd.compat.CompatComponent.dropItems(CompatComponent.java:73)"));

        // 5094151049: appeng receiver + appeng interface (same root mod package), called directly by appflux
        String appfluxReport = "---- Minecraft Crash Report ----\n"
                + "Description: Exception ticking world\n\n"
                + "java.lang.AbstractMethodError: Receiver class appeng.blockentity.crafting.PatternProviderBlockEntity does not define or inherit an implementation of the resolved method 'boolean isUpgradedWith(net.minecraft.world.level.ItemLike)' of interface appeng.api.upgrades.IUpgradeableObject.\n"
                + "\tat TRANSFORMER/appflux@1.21-2.1.5-neoforge/com.glodblock.github.appflux.util.AFUtil.shouldTryCast(AFUtil.java:32)\n"
                + "\tat TRANSFORMER/appflux@1.21-2.1.5-neoforge/com.glodblock.github.appflux.AppFlux.lambda$new$1(AppFlux.java:64)\n"
                + "\tat TRANSFORMER/enderio@8.2.11-beta/com.enderio.enderio.content.conduits.bundle.ConduitBundleBlockEntity.onLoad(ConduitBundleBlockEntity.java:210)\n"
                + "\n-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n";
        assertEquals("appflux", CrashReportParser.parse(appfluxReport, List.of("ae2", "appflux", "enderio")).primaryModId());

        // Distinct sibling mods sharing a generic 2-segment vendor prefix must NOT collapse into sameRootModPackage
        assertFalse(StackOwnership.sameRootModPackage("com.example.implmod.Impl", "com.example.libmod.api.Thing"));
        assertFalse(StackOwnership.sameRootModPackage("net.example.implmod.Impl", "net.example.libmod.api.Thing"));
        assertTrue(StackOwnership.sameRootModPackage("appeng.blockentity.crafting.PatternProviderBlockEntity", "appeng.api.upgrades.IUpgradeableObject"));
        assertTrue(StackOwnership.sameRootModPackage("com.b1n_ry.yigd.compat.CompatComponentImpl", "com.b1n_ry.yigd.compat.CompatComponent"));

        String siblingText = "java.lang.AbstractMethodError: Receiver class com.example.implmod.Impl does not define or inherit an implementation of the resolved method 'void x()' of interface com.example.libmod.api.Thing.\n"
                + "\tat TRANSFORMER/callermod@1.0/org.other.callermod.Hook.run(Hook.java:12)\n";
        var siblingLink = CrashStack.linkError(CrashStack.read(List.of(siblingText.split("\n"))), siblingText, Set.of("implmod", "libmod", "callermod"));
        assertFalse(siblingLink.has("caller"), "sibling 2-segment vendor prefixes must not trigger sameRootModPackage caller fallback");

        String frameworkText = "java.lang.AbstractMethodError: Receiver class net.minecraft.server.level.ServerLevel does not define or inherit an implementation of the resolved method 'void x()' of interface net.minecraft.world.level.LevelReader.\n"
                + "\tat TRANSFORMER/callermod@1.0/org.other.callermod.Hook.run(Hook.java:12)\n";
        var frameworkLink = CrashStack.linkError(CrashStack.read(List.of(frameworkText.split("\n"))), frameworkText, Set.of("callermod"));
        assertFalse(frameworkLink.has("caller"), "framework impl/api classes must not trigger sameRootModPackage caller fallback");
    }

    @Test
    void foreignThreadDetectorPreventsBlamingInnocentBiomeMod() {
        List<String> lines = List.of(
                "java.util.ConcurrentModificationException: ThreadLocalRandom accessed from a different thread (owner: Server thread, current: sleepwarp_worker)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.levelgen.CheckedThreadLocalRandom.nextInt(CheckedThreadLocalRandom.java:25)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.biome.Biome.getMobSettings(Biome.java:140)",
                "\tat TRANSFORMER/yungscavebiomes@1.21.1-NeoForge-3.1.1/com.yungnickyoung.minecraft.yungscavebiomes.world.feature.CaveFeature.place(CaveFeature.java:42)"
        );
        CrashStack.Stack stack = CrashStack.read(lines);
        assertTrue(StackOwnership.hasForeignThreadDetector(stack.blocks().get(0).head(), stack.blocks().get(0).frames()));
        CrashStack.Owner owner = CrashStack.thrownOwner(stack, Set.of("yungscavebiomes", "sleepwarp"), false);
        assertNull(owner.id());
        assertTrue(owner.unclear(), "foreign thread detector should prevent blaming innocent biome mod");

        // On Server thread itself, CheckedThreadLocalRandom is not a foreign thread
        assertFalse(StackOwnership.hasForeignThreadDetector(
                "java.util.ConcurrentModificationException: CheckedThreadLocalRandom accessed (owner: Server thread, current: Server thread)",
                stack.blocks().get(0).frames()));
    }

    @Test
    void overflowCycleModsDetectsSelfLoopAndTwoModConflictPair() {
        List<CrashStack.Frame> selfLoop = List.of(
                CrashStack.frameOfLine("\tat TRANSFORMER/cataclysm@3.07/com.github.L_Ender.cataclysm.entity.Ignis_Entity.tick(Ignis_Entity.java:100)"),
                CrashStack.frameOfLine("\tat TRANSFORMER/cataclysm@3.07/com.github.L_Ender.cataclysm.entity.Ignis_Entity.tick(Ignis_Entity.java:100)"),
                CrashStack.frameOfLine("\tat TRANSFORMER/cataclysm@3.07/com.github.L_Ender.cataclysm.entity.Ignis_Entity.tick(Ignis_Entity.java:100)")
        );
        assertEquals(List.of("cataclysm"), StackOwnership.detectOverflowCycleMods(selfLoop));

        CrashStack.Stack twoModStack = CrashStack.read(List.of(
                "java.lang.StackOverflowError: Ticking entity",
                "\tat TRANSFORMER/mod_a@1.0/com.example.moda.A.step(A.java:10)",
                "\tat TRANSFORMER/mod_b@1.0/com.example.modb.B.step(B.java:20)",
                "\tat TRANSFORMER/mod_a@1.0/com.example.moda.A.step(A.java:10)",
                "\tat TRANSFORMER/mod_b@1.0/com.example.modb.B.step(B.java:20)",
                "\tat TRANSFORMER/mod_a@1.0/com.example.moda.A.step(A.java:10)",
                "\tat TRANSFORMER/mod_b@1.0/com.example.modb.B.step(B.java:20)"
        ));
        assertEquals(List.of("mod_a", "mod_b"), StackOwnership.detectOverflowCycleMods(twoModStack.blocks().get(0).frames()));
        CrashStack.Owner twoModOwner = CrashStack.thrownOwner(twoModStack, Set.of("mod_a", "mod_b"), false);
        assertNull(twoModOwner.id());
        assertTrue(twoModOwner.unclear());
    }

    @Test
    void modConfigSpecOwnerBlamesDirectModFrameBelowGetOrGetRaw() {
        List<CrashStack.Frame> directFrames = List.of(
                CrashStack.frameOfLine("\tat MC-BOOTSTRAP/com.google.common@32.1.2-jre/com.google.common.base.Preconditions.checkState(Preconditions.java:512)"),
                CrashStack.frameOfLine("\tat TRANSFORMER/neoforge@21.1.234/net.neoforged.neoforge.common.ModConfigSpec$ConfigValue.getRaw(ModConfigSpec.java:1235)"),
                CrashStack.frameOfLine("\tat TRANSFORMER/neoforge@21.1.234/net.neoforged.neoforge.common.ModConfigSpec$ConfigValue.get(ModConfigSpec.java:1222)"),
                CrashStack.frameOfLine("\tat TRANSFORMER/caverns_and_chasms@3.0.0/com.teamabnormals.caverns_and_chasms.core.other.CCCreativeTabs.lambda$static$2(CCCreativeTabs.java:33)"),
                CrashStack.frameOfLine("\tat TRANSFORMER/theoneprobe@12.0.5/mcjty.theoneprobe.TheOneProbe.processIMC(TheOneProbe.java:88)")
        );
        assertEquals("caverns_and_chasms", StackOwnership.resolveModConfigSpecOwner(directFrames));

        // Even when the direct caller below get/getRaw is a wrapping Mixin injector (6388711459)
        CrashStack.Stack mixinConfigStack = CrashStack.read(List.of(
                "java.lang.IllegalStateException: Cannot get config value before config is loaded.",
                "\tat MC-BOOTSTRAP/com.google.common@32.1.2-jre/com.google.common.base.Preconditions.checkState(Preconditions.java:512)",
                "\tat TRANSFORMER/neoforge@21.1.265/net.neoforged.neoforge.common.ModConfigSpec$ConfigValue.getRaw(ModConfigSpec.java:1235)",
                "\tat TRANSFORMER/neoforge@21.1.265/net.neoforged.neoforge.common.ModConfigSpec$ConfigValue.get(ModConfigSpec.java:1222)",
                "\tat TRANSFORMER/touhou_little_maid@1.5.3/com.github.tartaricacid.touhoulittlemaid.inventory.container.AbstractMaidContainer.redirect$dla000$fairymoon3_maid_list$maidList$remoteMaidContainer(AbstractMaidContainer.java:90)"
        ));
        assertEquals("fairymoon3_maid_list", StackOwnership.resolveModConfigSpecOwner(mixinConfigStack.blocks().get(0).frames()));
        assertEquals("fairymoon3_maid_list", CrashStack.thrownOwner(mixinConfigStack, Set.of("touhou_little_maid", "fairymoon3_maid_list"), false).id());
    }

    @Test
    void maxHelpersFourCoversFourPureGameFramesAboveMixinHandler() {
        CrashStack.Stack fourGame = CrashStack.read(List.of(
                "java.lang.NullPointerException: boom",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.server.level.ServerLevel.tick(ServerLevel.java:10)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.Level.tickBlockEntities(Level.java:20)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.chunk.LevelChunk.tick(LevelChunk.java:30)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.entity.Entity.tick(Entity.java:40)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.Level.handler$abc000$alphamod$onTick(Level.java:50)"
        ));
        assertEquals("alphamod", CrashStack.thrownOwner(fourGame, Set.of("alphamod"), false).id());

        CrashStack.Stack fiveGame = CrashStack.read(List.of(
                "java.lang.NullPointerException: boom",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.server.level.ServerLevel.tick(ServerLevel.java:10)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.Level.tickBlockEntities(Level.java:20)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.chunk.LevelChunk.tick(LevelChunk.java:30)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.entity.Entity.tick(Entity.java:40)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.entity.LivingEntity.tick(LivingEntity.java:45)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.Level.handler$abc000$alphamod$onTick(Level.java:50)"
        ));
        assertNull(CrashStack.thrownOwner(fiveGame, Set.of("alphamod"), false).id());
    }

    @Test
    void logFatalCrashModFromStacksPreservesSoleProvenThrownOwnerAcrossMultiModStacks() {
        var fatal = dev.mcstatus.watchtower.core.collect.log.LogFatalCrash.active();
        String bootStart = "[30Nov2026 10:00:00.000] [main/INFO] [cp.mo.mo.Launcher/MODLAUNCHER]: ModLauncher running";
        String fatalLine = "[30Nov2026 10:00:02.000] [Server thread/ERROR] [net.minecraft.server.MinecraftServer/]: Encountered an unexpected exception";
        String announceLine = "[30Nov2026 10:00:04.000] [Server thread/FATAL] [net.neoforged.neoforge.common.NeoForgeMod/]: Preparing crash report with UUID 11111111-1111-1111-1111-111111111111";
        String stopLine = "[30Nov2026 10:00:05.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server";

        for (String[] pair : new String[][] {
                {"tombstone", "ovh.corail.tombstone.helper.DeathHandler.onDeath", "other_mod", "com.example.other.Listener.handle"},
                {"refinedstorage", "com.refinedmods.refinedstorage.common.support.AbstractBaseContainerMenu.clicked", "other_mod", "com.example.other.ScreenHook.onClick"},
                {"nohostilesaroundcampfire", "com.natamus.nohostilesaroundcampfire.events.MobEvent.onSpawn", "collective", "com.natamus.collective.services.ForgeEventHandler.handle"}
        }) {
            String primary = pair[0];
            String primaryCls = pair[1];
            String secondary = pair[2];
            String secondaryCls = pair[3];
            List<String> lines = List.of(
                    bootStart,
                    fatalLine,
                    "java.lang.RuntimeException: outer",
                    "\tat TRANSFORMER/" + secondary + "@1.0/" + secondaryCls + "(B.java:20)",
                    "Caused by: java.lang.NullPointerException: inner",
                    "\tat TRANSFORMER/" + primary + "@1.0/" + primaryCls + "(A.java:10)",
                    "\tat TRANSFORMER/" + secondary + "@1.0/" + secondaryCls + "(B.java:20)",
                    announceLine,
                    stopLine
            );
            var row = fatal.fromBootWindow(lines, false, false, Set.of(primary, secondary)).orElseThrow();
            assertEquals(primary, row.get("primary_mod_id").getAsString(), "expected sole thrownOwner preserved for " + primary);
        }
    }

    /** LL5 Patch 14: a hybrid server's bridge (Arclight) only passes a plugin's call on. It is not the cause. */
    @Test
    void hybridBridgeAbovePluginIsNotBlamed() {
        List<String> lines = List.of(
                "java.lang.NullPointerException: Cannot invoke \"String.length()\" because \"name\" is null",
                "\tat TRANSFORMER/arclight@1.0.2/io.izzel.arclight.common.mod.util.ArclightCaptures.getName(ArclightCaptures.java:12)",
                "\tat org.xlduels.PluginMain.onEnable(PluginMain.java:40)",
                "\tat org.bukkit.plugin.java.JavaPlugin.setEnabled(JavaPlugin.java:281)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.server.MinecraftServer.runServer(MinecraftServer.java:700)");
        CrashStack.Stack stack = CrashStack.read(lines);
        CrashStack.Owner owner = CrashStack.thrownOwner(stack, Set.of("arclight", "examplemod"), false);
        assertFalse("arclight".equals(owner.id()), String.valueOf(owner.id()));
    }
}
