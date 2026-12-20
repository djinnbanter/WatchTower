package dev.mcstatus.watchtower.core.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.analyze.CrashNarrator;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import dev.mcstatus.watchtower.core.collect.LogKnownIssues;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DynamicCrashKindRulesTest {

    @Test
    void nativeLibraryWinsAsHostResourceOverVictimMods() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "java.lang.UnsatisfiedLinkError: /usr/lib/jvm/java-21/lib/libawt_xawt.so: libXrender.so.1: cannot open shared object file");
        crash.addProperty("log_excerpt", crash.get("exception").getAsString()
                + "\nTrying to access unbound value: ResourceKey[minecraft:item / functionalstorage:oak_drawer]");

        CrashClassifier.Classified out = CrashClassifier.classifyFull(crash, CrashClassifier.ClassifyContext.empty());
        assertEquals("host_resource", out.classification().category());
        assertEquals("host_resource", out.classification().failureKind());
        assertEquals("crash.host.native-library", out.ruleId());
        assertNull(out.classification().primaryModId());
        assertFalse(out.classification().fixHints().isEmpty());

        CrashNarrator.Narrative narrative = CrashNarrator.narrate(crash, null, CrashClassifier.ClassifyContext.empty(),
                out.classification());
        assertTrue(narrative.plainEnglish().contains("native library"), narrative.plainEnglish());
        assertFalse(narrative.fixHints().isEmpty());
    }

    @Test
    void unrecognizedDynamicCategoryFallsBackSafelyToUnknown() {
        assertEquals("unknown", CrashKindRules.sanitizeCategory("invented_family_xyz"));
        assertEquals("unknown", CrashKindRules.sanitizeCategory(null));
        assertEquals("host_resource", CrashKindRules.sanitizeCategory("host_resource"));
        assertEquals("mod", CrashKindRules.sanitizeCategory("mod"));
        assertEquals("loader", CrashKindRules.sanitizeCategory("loader"));
        assertEquals("unknown", CrashKindRules.sanitizeCategory("unknown"));
    }

    @Test
    void benignNativeFallbackLibfliteSkippedWhileRealMissingLibraryFires() {
        LogKnownIssues engine = LogKnownIssues.builtin();

        LogKnownIssues.Scan benign = engine.newScan();
        List<LogKnownIssues.Hit> benignHits = new ArrayList<>();
        benignHits.addAll(benign.line(
                "[12:00:11] [Server thread/WARN] [mojang/NarratorLinux]: Exception in thread \"Server thread\" "
                        + "java.lang.UnsatisfiedLinkError: /usr/lib/libflite.so: libflite.so: cannot open shared object file: No such file or directory"));
        benignHits.addAll(benign.finish());
        assertFalse(benignHits.stream().anyMatch(h -> "missing-system-library".equals(h.id())));

        LogKnownIssues.Scan real = engine.newScan();
        List<LogKnownIssues.Hit> realHits = new ArrayList<>();
        realHits.addAll(real.line(
                "[12:00:11] [Server thread/ERROR] [net.minecraft.server.Main/]: Exception in thread \"Server thread\" "
                        + "java.lang.UnsatisfiedLinkError: /usr/lib/jvm/java-21/lib/libawt_xawt.so: libXrender.so.1: cannot open shared object file: No such file or directory"));
        realHits.addAll(real.finish());
        assertTrue(realHits.stream().anyMatch(h -> "missing-system-library".equals(h.id())));
    }

    @Test
    void portInUseWinsAsHostResourceAtPriority966WithoutModBlame() {
        CrashRuleRegistry registry = CrashRuleRegistry.load(null, true);
        CrashRuleModels.CrashRule rule = registry.packs().stream()
                .flatMap(p -> p.rules().stream())
                .filter(r -> "crash.host.port-in-use".equals(r.id()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("crash.host.port-in-use missing from registry"));
        assertEquals(966, rule.priority());

        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.IllegalStateException: Failed to initialize server");
        crash.addProperty("log_excerpt",
                "[12:00:00] [Server thread/WARN] [minecraft/DedicatedServer]: **** FAILED TO BIND TO PORT!\n"
                        + "[12:00:00] [Server thread/WARN] [minecraft/DedicatedServer]: The exception was: io.netty.channel.unix.Errors$NativeIoException: bind(..) failed: Address already in use\n"
                        + "[12:00:00] [Server thread/ERROR] [minecraft/MinecraftServer]: Encountered an unexpected exception\n"
                        + "java.lang.IllegalStateException: Failed to initialize server\n"
                        + "\tat TRANSFORMER/sable@1.0.0/com.example.sable.ServerHook.onInit(ServerHook.java:10)");
        crash.addProperty("primary_mod_id", "sable");

        CrashClassifier.Classified out = CrashClassifier.classifyFull(crash, CrashClassifier.ClassifyContext.empty());
        assertEquals("crash.host.port-in-use", out.ruleId());
        assertEquals("host_resource", out.classification().category());
        assertEquals("host_resource", out.classification().failureKind());
        assertNull(out.classification().primaryModId());
        assertFalse(out.classification().fixHints().isEmpty());

        CrashNarrator.Narrative narrative = CrashNarrator.narrate(crash, null, CrashClassifier.ClassifyContext.empty(),
                out.classification());
        assertTrue(narrative.plainEnglish().toLowerCase().contains("port"), narrative.plainEnglish());
        assertFalse(narrative.fixHints().isEmpty());

        JsonObject nearMiss = new JsonObject();
        nearMiss.addProperty("exception", "java.net.BindException: Address already in use");
        CrashClassifier.Classified nearOut = CrashClassifier.classifyFull(nearMiss, CrashClassifier.ClassifyContext.empty());
        assertFalse("crash.host.port-in-use".equals(nearOut.ruleId()));
    }

    @Test
    void modConfigSpecEarlyAccessAttributesDirectInnerFrameWithoutCorruptTomlNarration() {
        String report = "---- Minecraft Crash Report ----\n"
                + "Description: Exception in server tick loop\n\n"
                + "java.lang.IllegalStateException: Cannot get config value before config is loaded.\n"
                + "\tat MC-BOOTSTRAP/com.google.common@32.1.2-jre/com.google.common.base.Preconditions.checkState(Preconditions.java:512)\n"
                + "\tat TRANSFORMER/neoforge@21.1.234/net.neoforged.neoforge.common.ModConfigSpec$ConfigValue.getRaw(ModConfigSpec.java:1235)\n"
                + "\tat TRANSFORMER/neoforge@21.1.234/net.neoforged.neoforge.common.ModConfigSpec$ConfigValue.get(ModConfigSpec.java:1222)\n"
                + "\tat TRANSFORMER/caverns_and_chasms@3.0.0/com.teamabnormals.caverns_and_chasms.core.other.CCCreativeTabs.lambda$static$2(CCCreativeTabs.java:33)\n"
                + "\tat TRANSFORMER/theoneprobe@12.0.5/mcjty.theoneprobe.TheOneProbe.processIMC(TheOneProbe.java:88)\n\n"
                + "-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n";
        JsonObject crash = new JsonObject();
        CrashReportParser.parse(report, List.of("caverns_and_chasms", "theoneprobe")).applyTo(crash);
        JsonArray mods = new JsonArray();
        for (String id : List.of("caverns_and_chasms", "theoneprobe")) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id);
            mods.add(m);
        }
        CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(mods, MixinConfigIndex.empty(), false);

        CrashClassifier.Classified out = CrashClassifier.classifyFull(crash, ctx);
        assertEquals("crash.mod.load-config", out.ruleId());
        assertEquals("mod", out.classification().category());
        assertEquals("mod_load_config", out.classification().failureKind());
        assertEquals("caverns_and_chasms", out.classification().primaryModId());

        CrashNarrator.Narrative earlyNarrative = CrashNarrator.narrate(crash, mods, ctx, out.classification());
        assertTrue(earlyNarrative.plainEnglish().contains("ModConfigSpec")
                || earlyNarrative.plainEnglish().toLowerCase().contains("before its config"),
                earlyNarrative.plainEnglish());
        assertFalse(earlyNarrative.plainEnglish().toLowerCase().contains("corrupt"), earlyNarrative.plainEnglish());
        assertFalse(earlyNarrative.plainEnglish().contains(".toml"), earlyNarrative.plainEnglish());
        assertFalse(earlyNarrative.fixHints().toString().contains("ParsingException"),
                earlyNarrative.fixHints().toString());
        assertFalse(earlyNarrative.fixHints().isEmpty());

        // Corrupt .toml ParsingException continues to narrate as corrupt SERVER config
        JsonObject corrupt = new JsonObject();
        corrupt.addProperty("exception",
                "ConfigLoadingException: Failed loading config file examplemod-server.toml of type SERVER for modid examplemod\n"
                        + "Caused by: ParsingException: Not enough data available (com.electronwill.nightconfig)");
        CrashClassifier.Classified corruptOut = CrashClassifier.classifyFull(corrupt, CrashClassifier.ClassifyContext.empty());
        assertEquals("crash.mod.load-config", corruptOut.ruleId());
        CrashNarrator.Narrative corruptNarrative = CrashNarrator.narrate(corrupt, null,
                CrashClassifier.ClassifyContext.empty(), corruptOut.classification());
        assertTrue(corruptNarrative.plainEnglish().contains(".toml"), corruptNarrative.plainEnglish());
    }

    @Test
    void loadErrorSurfacesUnboundDetailKeys() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "net.neoforged.fml.ModLoadingException: Loading errors encountered:");
        crash.addProperty("failure_message", "Example Mod (examplemod) has failed to load correctly");
        crash.addProperty("failure_detail",
                "examplemod: Trying to access unbound value: ResourceKey[minecraft:item / minecraft:stone]");
        crash.addProperty("primary_mod_id", "examplemod");

        CrashClassifier.Classified out = CrashClassifier.classifyFull(crash, CrashClassifier.ClassifyContext.empty());
        assertEquals("crash.mod.load-error", out.ruleId());
        CrashNarrator.Narrative narrative = CrashNarrator.narrate(crash, null, CrashClassifier.ClassifyContext.empty(),
                out.classification());
        assertTrue(narrative.plainEnglish().contains("Trying to access unbound value"), narrative.plainEnglish());
    }

    // LL5 Task 8 (Patch 12, 2554192960): a "> " quoted JPMS split-package boot failure names the clash, not Java.
    @Test
    void markdownQuotedJpmsSplitPackageIsLoaderCrashNarratedFromYaml() {
        List<String> lines = List.of(
                "[28Sept.2024 14:18:26.247] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher running: args [--launchTarget, forgeserver]",
                "",
                "> [14:18:28.380] [main/INFO] [loading.FMLServiceProvider/CORE]: Loading coremod script-engine for [examplemod]",
                "> Exception in thread \"main\" java.lang.module.ResolutionException: Modules com.example.shadedjson and examplelib "
                        + "export package com.example.shadedjson.impl to module examplemod",
                ">         at java.base/java.lang.module.Resolver.resolveFail(Unknown Source)",
                ">         at java.base/java.lang.module.Resolver.failTwoSuppliers(Unknown Source)",
                ">         at java.base/java.lang.module.Configuration.resolveAndBind(Unknown Source)",
                ">         at MC-BOOTSTRAP/cpw.mods.modlauncher@11.0.4/cpw.mods.modlauncher.ModuleLayerHandler.buildLayer(ModuleLayerHandler.java:75)",
                ">         at cpw.mods.bootstraplauncher@2.0.2/cpw.mods.bootstraplauncher.BootstrapLauncher.main(BootstrapLauncher.java:69)");
        java.util.Optional<JsonObject> rec = dev.mcstatus.watchtower.core.collect.log.LogFatalCrash.builtin()
                .fromBootWindow(lines, false, false);
        assertTrue(rec.isPresent());
        CrashClassifier.Classified out = CrashClassifier.classifyFull(rec.get(), CrashClassifier.ClassifyContext.empty());
        assertEquals("crash.platform.jpms-split-package", out.ruleId());
        assertEquals("loader", out.classification().category());
        assertEquals("platform_mismatch", out.classification().failureKind());
        assertFalse(out.classification().fixHints().isEmpty());

        CrashNarrator.Narrative narrative = CrashNarrator.narrate(rec.get(), null, CrashClassifier.ClassifyContext.empty(),
                out.classification());
        assertTrue(narrative.likelyCause().contains("conflicting copies of the same Java library"), narrative.likelyCause());
        assertFalse(narrative.plainEnglish().toLowerCase().contains("newer java"), narrative.plainEnglish());
        assertFalse(narrative.plainEnglish().toLowerCase().contains("java version"), narrative.plainEnglish());
    }

    // LL5 Task 10 (Patch 5, 3656055220 / 3208934801): an unquoted unbound value is a cascade of an earlier load error.
    @Test
    void unquotedUnboundValueIsIntdynCascadeWithEarlierErrorGuidance() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "java.lang.NullPointerException: Trying to access unbound value: ResourceKey[minecraft:item / cyclic:item]");
        crash.addProperty("description", "Mod loading failures have occurred; consult the issue messages for more details");
        CrashClassifier.Classified out = CrashClassifier.classifyFull(crash, CrashClassifier.ClassifyContext.empty());
        assertEquals("crash.mod.intdyn-unbound", out.ruleId());
        assertNull(out.classification().primaryModId());
        CrashNarrator.Narrative narrative = CrashNarrator.narrate(crash, null, CrashClassifier.ClassifyContext.empty(),
                out.classification());
        String hints = narrative.fixHints().toString();
        assertTrue(hints.contains("earlier") || hints.contains("first error"), hints);
        assertTrue(hints.contains("ModernFix"), hints);
    }

    // LL5 Task 10 (Patch 5, 3607257230): a quoted FeatureSorter unbound placed feature is a worldgen data problem,
    // and the dimension mod whose chunk generator called FeatureSorter is not blamed.
    @Test
    void quotedFeatureSorterUnboundPlacedFeatureIsWorldgenFeatureCycle() {
        String report = "---- Minecraft Crash Report ----\n"
                + "Description: Exception generating new chunk\n\n"
                + "java.lang.IllegalStateException: Trying to access unbound value 'ResourceKey[minecraft:worldgen/placed_feature / "
                + "examplemod:deepslate_ore_generator]' from registry net.minecraft.core.MappedRegistry$1@337899b7\n"
                + "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.core.Holder$Reference.value(Holder.java:213)\n"
                + "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.biome.FeatureSorter.buildFeaturesPerStep(FeatureSorter.java:54)\n"
                + "\tat TRANSFORMER/dimensionmod@1.0/com.example.dimensionmod.world.ExampleChunkGenerator.applyBiomeDecoration(ExampleChunkGenerator.java:80)\n\n"
                + "-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n";
        JsonObject crash = new JsonObject();
        CrashReportParser.parse(report, List.of("examplemod", "dimensionmod")).applyTo(crash);
        JsonArray mods = new JsonArray();
        for (String id : List.of("examplemod", "dimensionmod")) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id);
            mods.add(m);
        }
        CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(mods, MixinConfigIndex.empty(), false);
        CrashClassifier.Classified out = CrashClassifier.classifyFull(crash, ctx);
        assertEquals("crash.mod.worldgen-feature-cycle", out.ruleId());
        assertEquals("mod", out.classification().category());
        assertEquals("mod_load_worldgen", out.classification().failureKind());
        assertNull(out.classification().primaryModId());
        assertNull(out.classification().suspectModId());
        CrashNarrator.Narrative narrative = CrashNarrator.narrate(crash, mods, ctx, out.classification());
        assertEquals("A biome references a missing worldgen feature", narrative.likelyCause());
        assertFalse(narrative.plainEnglish().contains("dimensionmod"), narrative.plainEnglish());
        assertFalse(narrative.fixHints().isEmpty());
    }
}
