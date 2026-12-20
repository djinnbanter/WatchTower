package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import dev.mcstatus.watchtower.core.collect.log.LogFatalCrash;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LL4 task 9 review fixes. The loader guard is tested through the real parsing path (CrashReportParser and the
 * log reader), not through hand-set facts. A shared missing dependency keeps its proven answer; a list of mods that
 * each fail on their own names none.
 */
class Ll4Task9ReviewTest {

    private static final String LAUNCHER_FRAMES =
            "\tat cpw.mods.modlauncher.Launcher.run(Launcher.java:108)\n"
                    + "\tat cpw.mods.bootstraplauncher.BootstrapLauncher.main(BootstrapLauncher.java:141)\n";

    private static JsonObject parsed(String report, String... installed) {
        JsonObject row = new JsonObject();
        row.addProperty("file", "crash-sample.txt");
        CrashReportParser.parse(report, List.of(installed)).applyTo(row);
        return row;
    }

    private static String ruleId(JsonObject row) {
        return CrashClassifier.classifyFull(row, CrashClassifier.ClassifyContext.empty()).ruleId();
    }

    private static String report(String exceptionLine, String frames) {
        return "---- Minecraft Crash Report ----\n// Sample\n\nTime: 2026-11-30 10:00:00\n"
                + "Description: Exception\n\n" + exceptionLine + "\n" + frames + "\n";
    }

    // C1: frames of a parsed crash report

    @Test
    void parsedReportWithAnUnknownModFrameIsNotALoaderFailure() {
        JsonObject row = parsed(report(
                "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: no launch target",
                "\tat com.examplevendor.unknownx.Widget.tick(Widget.java:41)\n" + LAUNCHER_FRAMES), "unknownx");
        assertTrue(row.has("stack_frames"), row.toString());
        assertNotEquals("crash.loader.failed", ruleId(row));
    }

    @Test
    void parsedReportWithOnlyLauncherFramesIsStillALoaderFailure() {
        JsonObject row = parsed(report(
                "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: no launch target", LAUNCHER_FRAMES));
        assertEquals("crash.loader.failed", ruleId(row));
    }

    @Test
    void aStackFramesRowWithAModIdIsAModFrame() {
        JsonObject row = new JsonObject();
        row.addProperty("exception", "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: no launch target");
        JsonArray frames = new JsonArray();
        JsonObject f = new JsonObject();
        f.addProperty("method", "com.examplevendor.examplemod.Widget.tick");
        f.addProperty("mod_id", "examplemod");
        frames.add(f);
        row.add("stack_frames", frames);
        assertNotEquals("crash.loader.failed", ruleId(row));
    }

    @Test
    void aStackFramesRowOfFrameworkClassesOnlyIsNotAModFrame() {
        JsonObject row = new JsonObject();
        row.addProperty("exception", "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: no launch target");
        JsonArray frames = new JsonArray();
        JsonObject f = new JsonObject();
        f.addProperty("method", "cpw.mods.modlauncher.Launcher.run");
        frames.add(f);
        row.add("stack_frames", frames);
        assertEquals("crash.loader.failed", ruleId(row));
    }

    @Test
    void layerPluginFrameNamesAModFrame() {
        JsonObject row = new JsonObject();
        row.addProperty("exception", "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: no launch target");
        row.addProperty("log_excerpt",
                "\tat LAYER PLUGIN/alpha@4/com.examplevendor.alpha.Widget.tick(Widget.java:41)\n" + LAUNCHER_FRAMES);
        assertNotEquals("crash.loader.failed", ruleId(row));
    }

    @Test
    void proseThatLooksLikeAFrameIsNotAModFrame() {
        JsonObject row = new JsonObject();
        row.addProperty("exception", "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: no launch target");
        row.addProperty("log_excerpt", "waiting at startup(foo) for the launcher\n" + LAUNCHER_FRAMES);
        assertEquals("crash.loader.failed", ruleId(row));
    }

    @Test
    void aTruncatedTraceWithAModFrameStaysAModCrash() {
        JsonObject row = new JsonObject();
        row.addProperty("exception", "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: no launch target");
        row.addProperty("log_excerpt",
                "\tat com.examplevendor.unknownx.Widget.tick(Widget.java:41)\n\t... 12 more\n");
        assertNotEquals("crash.loader.failed", ruleId(row));
    }

    @Test
    void aTruncatedTraceOfLauncherFramesKeepsTheLoaderAnswer() {
        // The fatal line itself is a launcher line, so the answer does not depend on the cut frames.
        JsonObject row = new JsonObject();
        row.addProperty("exception", "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: no launch target");
        row.addProperty("log_excerpt", LAUNCHER_FRAMES + "\t... 12 more\n");
        assertEquals("crash.loader.failed", ruleId(row));
    }

    // I4: launcher words inside an ordinary message

    @Test
    void classLoaderMessageNamingTheLauncherIsNotALoaderFailure() {
        JsonObject row = new JsonObject();
        row.addProperty("exception", "java.lang.LinkageError: loader constraint violation: loader 'TRANSFORMER' @5 "
                + "(instance of cpw.mods.modlauncher.TransformingClassLoader, child of 'app') wants to load class "
                + "com.examplevendor.Foo");
        row.addProperty("log_excerpt", "\tat net.minecraft.server.MinecraftServer.tickServer(MinecraftServer.java:1)\n");
        assertNotEquals("crash.loader.failed", ruleId(row));
    }

    @Test
    void ordinaryMessageMentioningModlauncherIsNotALoaderFailure() {
        JsonObject row = new JsonObject();
        row.addProperty("exception", "java.lang.IllegalStateException: see modlauncher log");
        row.addProperty("log_excerpt", "\tat net.minecraft.server.MinecraftServer.tickServer(MinecraftServer.java:1)\n");
        assertNotEquals("crash.loader.failed", ruleId(row));
    }

    @Test
    void loaderFailureDuringStartupSaysStartingOnlyWhenTheBootFailed() {
        JsonObject row = new JsonObject();
        row.addProperty("exception",
                "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: no launch target");
        row.addProperty("log_excerpt", LAUNCHER_FRAMES);
        CrashNarrator.Narrative live = CrashNarrator.narrate(row, new JsonArray());
        assertFalse(live.plainEnglish().contains("was starting"), live.plainEnglish());
        assertTrue(live.plainEnglish().contains("cannot tell the cause"), live.plainEnglish());
        CrashClassifier.ClassifyContext boot = new CrashClassifier.ClassifyContext(
                null, CrashClassifier.ClassifyContext.empty().mixinIndex(), true, null);
        CrashNarrator.Narrative booting = CrashNarrator.narrate(row, new JsonArray(), boot, null);
        assertTrue(booting.plainEnglish().contains("was starting"), booting.plainEnglish());
    }

    // Round 3: dependency failures are a list of pairs, never merged

    private static final String BACKUP = "Back up the server first.";

    private static List<String> hintList(CrashClassifier.Classification c) {
        List<String> out = new java.util.ArrayList<>();
        c.fixHints().forEach(e -> out.add(e.getAsString()));
        return out;
    }

    private static final String SODIUM_TWO =
            "Mod irisaddon requires sodium 0.6 or above\nCurrently, sodium is not installed\n"
                    + "Mod sodiumextra requires sodium 0.6 or above\nCurrently, sodium is not installed\n";

    @Test
    void twoClientOnlyRequirersOfOneClientOnlyDependencyGetTheManyStepWithBackup() {
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(SODIUM_TWO, null);
        assertNull(c.suspectModId());
        assertNull(c.primaryModId());
        assertFalse(c.details().has("client_only"));
        List<String> hints = hintList(c);
        assertEquals(BACKUP, hints.get(0));
        String many = hints.stream().filter(h -> h.contains("irisaddon and sodiumextra need sodium")).findFirst().orElse("");
        assertEquals("irisaddon and sodiumextra need sodium, which is a client-only mod. Remove those mods from the "
                + "server's mods folder, then restart.", many);
        assertEquals(1, hints.stream().filter(h -> h.contains(BACKUP)).count(), hints.toString());
        assertFalse(hints.toString().contains("all need"), hints.toString());
    }

    @Test
    void sameDependencyAndVersionIsOneInstallStepWithBothRequirersListed() {
        String text = "Mod alphamod requires libshared 2.0 or above\nCurrently, libshared is not installed\n"
                + "Mod betamod requires libshared 2.0 or above\nCurrently, libshared is not installed\n";
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(text, "alphamod");
        assertNull(c.suspectModId());
        assertNull(c.primaryModId());
        assertEquals(2, c.details().getAsJsonArray("dependency_pairs").size());
        List<String> hints = hintList(c);
        assertEquals(BACKUP, hints.get(0));
        assertEquals(1, hints.stream().filter(h -> h.contains("libshared")).count(), hints.toString());
        assertEquals("Install libshared 2.0 or newer in mods/, then restart.", hints.get(1));
        CrashNarrator.Narrative n = narrateDependency(c);
        assertTrue(n.plainEnglish().contains("alphamod needs libshared 2.0"), n.plainEnglish());
        assertTrue(n.plainEnglish().contains("betamod needs libshared 2.0"), n.plainEnglish());
        assertFalse(n.plainEnglish().contains("cannot tell"), n.plainEnglish());
    }

    @Test
    void oneDependencyAtDifferentVersionsKeepsEachRequirersVersion() {
        String text = "Mod alphamod requires libshared 2.0 or above\nMod betamod requires libshared 3.0 or above\n";
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(text, null);
        assertTrue(hintList(c).toString().contains(
                "satisfies every mod listed (alphamod: 2.0, betamod: 3.0)"), hintList(c).toString());
        assertEquals(BACKUP, hintList(c).get(0));
        CrashNarrator.Narrative n = narrateDependency(c);
        assertTrue(n.plainEnglish().contains("alphamod needs libshared 2.0"), n.plainEnglish());
        assertTrue(n.plainEnglish().contains("betamod needs libshared 3.0"), n.plainEnglish());
    }

    @Test
    void differentDependenciesListEveryPairWithItsOwnStep() {
        String text = "Mod alphamod requires libone 2.0 or above\nMod betamod requires libtwo 3.0 or above\n";
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(text, "alphamod");
        assertNull(c.suspectModId());
        assertNull(c.primaryModId());
        assertFalse(c.details().has("missing_mod_id"));
        assertEquals(2, c.details().getAsJsonArray("dependency_pairs").size());
        List<String> hints = hintList(c);
        assertEquals(BACKUP, hints.get(0));
        assertTrue(hints.stream().anyMatch(h -> h.contains("libone to 2.0")), hints.toString());
        assertTrue(hints.stream().anyMatch(h -> h.contains("libtwo to 3.0")), hints.toString());
    }

    @Test
    void aClientOnlyPairIsRemovedAndItsNormalNeighbourIsInstalledWithFabricHintKept() {
        String text = "Mod irisaddon requires sodium 0.6 or above\nMod betamod requires libtwo 3.0 or above\n"
                + "other.jar is a Fabric mod and cannot be loaded\n";
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(text, null);
        List<String> hints = hintList(c);
        assertEquals(BACKUP, hints.get(0));
        assertTrue(hints.stream().anyMatch(h -> h.contains("irisaddon needs sodium, which is a client-only mod")), hints.toString());
        assertTrue(hints.stream().anyMatch(h -> h.contains("Install or update libtwo to 3.0")), hints.toString());
        assertFalse(hints.stream().anyMatch(h -> h.contains("Remove betamod")), hints.toString());
        assertFalse(hints.stream().anyMatch(h -> h.contains("sodium to 0.6")), hints.toString());
        assertTrue(hints.stream().anyMatch(h -> h.contains("other.jar")), hints.toString());
        assertFalse(c.details().has("client_only"));
    }

    @Test
    void twoClientOnlyRequirersOfOneNormalDependencyAreEachRemoved() {
        String text = "Mod iris requires libshared 2.0 or above\nMod sodiumextra requires libshared 2.0 or above\n"
                + "Mod betamod requires libshared 2.0 or above\n";
        String hints = hintList(CrashClassifier.classifyMissingDependency(text, null)).toString();
        assertTrue(hints.contains("iris is a client-only mod"), hints);
        assertTrue(hints.contains("sodiumextra is a client-only mod"), hints);
        assertTrue(hints.contains("Install or update libshared to 2.0"), hints);
    }

    @Test
    void oneRequirerKeepsItsNamedAnswer() {
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(
                "Mod alphamod requires libshared 2.0 or above\nCurrently, libshared is not installed\n", null);
        assertEquals("alphamod", c.suspectModId());
    }

    private static CrashNarrator.Narrative narrateDependency(CrashClassifier.Classification c) {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "net.neoforged.fml.ModLoadingException: dependency");
        return CrashNarrator.narrate(crash, new JsonArray(), CrashClassifier.ClassifyContext.empty(), c);
    }

    // I1: a log-only bullet list of two different mods names none

    private static final String LOG_A = "[30Nov2026 10:00:01.100] [main/ERROR] [FMLLoader/]: "
            + "- Mod alphamod requires libshared 2.0 or above";
    private static final String LOG_B = "[30Nov2026 10:00:01.101] [main/ERROR] [FMLLoader/]: "
            + "- Mod betamod requires libshared 2.0 or above";
    private static final String LOG_STOP = "[30Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: "
            + "Stopping server";

    @Test
    void logOnlyListOfTwoModsNamesNoPrimary() {
        Optional<JsonObject> rec = LogFatalCrash.builtin().fromBootWindow(List.of(LOG_A, LOG_B, LOG_STOP), false, false);
        assertTrue(rec.isPresent());
        assertFalse(rec.get().has("primary_mod_id"), rec.get().toString());
        CrashClassifier.Classification c = CrashClassifier.classify(rec.get());
        assertNull(c.primaryModId());
        assertNull(c.suspectModId());
    }

    @Test
    void logOnlyListOfOneModStillNamesIt() {
        Optional<JsonObject> rec = LogFatalCrash.builtin().fromBootWindow(List.of(LOG_A, LOG_STOP), false, false);
        assertTrue(rec.isPresent());
        assertEquals("alphamod", rec.get().get("primary_mod_id").getAsString());
    }

    // Round 3: two texts only. A parsed owner is named with no cause. Otherwise one neutral sentence.

    private static final String NEUTRAL = "A mod failed to load. WatchTower cannot tell which one, or why, from this log.";

    @Test
    void aParsedOwnerIsNamedWithNoCauseBeyondTheLogLine() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "net.neoforged.fml.ModLoadingException: Failed to load mod examplemod");
        crash.addProperty("mod_file", "examplemod-1.0.jar");
        CrashNarrator.Narrative n = CrashNarrator.narrate(crash, new JsonArray());
        assertTrue(n.plainEnglish().startsWith("examplemod failed to load."), n.plainEnglish());
        assertFalse(n.plainEnglish().toLowerCase().contains("often"), n.plainEnglish());
        assertFalse(n.plainEnglish().contains("mismatch"), n.plainEnglish());
    }

    @Test
    void aLogWordAJarNameOrTheInstalledListNeverNamesAMod() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "net.neoforged.fml.ModLoadingException: Mod loading has failed");
        crash.addProperty("failure_message", "Mod File thirdmod-1.0.jar needs language provider javafml:47");
        crash.addProperty("description", "ModLoadingException: Mod loading has failed\n\tat examplemod startup");
        JsonArray mods = new JsonArray();
        JsonObject m = new JsonObject();
        m.addProperty("id", "examplemod");
        mods.add(m);
        String quoted = "A mod failed to load. The log says: "
                + "\"Mod File thirdmod-1.0.jar needs language provider javafml:47\"";
        assertEquals(quoted, CrashNarrator.narrate(crash, mods).plainEnglish());
        assertEquals(quoted, CrashNarrator.narrate(crash, new JsonArray()).plainEnglish());
    }

    @Test
    void unnamedModLoadHasNoSuspectStepAndBacksUpFirst() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "net.neoforged.fml.ModLoadingException: loading stopped");
        CrashNarrator.Narrative n = CrashNarrator.narrate(crash, new JsonArray());
        assertEquals(NEUTRAL, n.plainEnglish());
        String hints = n.fixHints().toString();
        assertFalse(hints.contains("suspected mod"), hints);
        assertTrue(hints.contains(BACKUP), hints);
    }

    @Test
    void theTextFilesHoldNoGuessAboutACause() {
        for (String id : List.of("mod_load_dependency", "mod_load_generic", "mod_load_unnamed")) {
            String v = dev.mcstatus.watchtower.core.rulebook.RulebookText.say(
                    "text.crash.narrator." + id, dev.mcstatus.watchtower.core.rulebook.RulebookText.values("mod", "x"));
            assertFalse(v.matches("(?is).*(often|mismatch|missing dependency|missing language).*"), id + ": " + v);
        }
    }

    // Round 3 C: the fatal line decides; a mixin WARN naming another mod never replaces it

    private static final String MIX_A = "[30Nov2026 10:00:01.100] [main/ERROR] [mixin/]: "
            + "Mixin apply failed alpha.mixins.json from mod alphamod";
    private static final String MIX_B = "[30Nov2026 10:00:01.200] [main/ERROR] [mixin/]: "
            + "Mixin apply failed beta.mixins.json from mod betamod";
    private static final String MIX_WARN = "[30Nov2026 10:00:01.200] [main/WARN] [mixin/WARN]: "
            + "Mixin config beta.mixins.json from mod betamod overrides something";

    @Test
    void aMixinWarnNamingAnotherModNeverReplacesTheFatalOwner() {
        Optional<JsonObject> rec = LogFatalCrash.builtin().fromBootWindow(List.of(MIX_A, MIX_WARN, LOG_STOP), false, false);
        assertTrue(rec.isPresent());
        assertEquals("alphamod", rec.get().get("primary_mod_id").getAsString(), rec.get().toString());
    }

    @Test
    void twoDifferentFatalMixinOwnersNameNone() {
        Optional<JsonObject> rec = LogFatalCrash.builtin().fromBootWindow(List.of(MIX_A, MIX_B, LOG_STOP), false, false);
        assertTrue(rec.isPresent());
        assertFalse(rec.get().has("primary_mod_id"), rec.get().toString());
    }

    @Test
    void layerPluginFrameThroughTheParsedReportIsAModFrameAndLauncherLayerIsNot() {
        JsonObject row = parsed(report(
                "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: no launch target",
                "\tat LAYER PLUGIN/unknownx@3.3.0/com.examplevendor.unknownx.Widget.tick(Widget.java:41)\n"
                        + LAUNCHER_FRAMES));
        assertNotEquals("crash.loader.failed", ruleId(row));
    }

    @Test
    void classifierHintsWithNoSuspectHaveNoSuspectStep() {
        JsonArray hints = CrashClassifier.hintsMod(null, "", new JsonObject(), null, "");
        assertFalse(hints.toString().contains("suspected mod"), hints.toString());
        assertTrue(hints.toString().contains("Back up the server first."), hints.toString());
    }

    @Test
    void removeRecentModsStepBacksUpFirst() {
        String step = dev.mcstatus.watchtower.core.rulebook.RulebookText.say(
                "text.crash.narrator.hint_mod_remove_recent", dev.mcstatus.watchtower.core.rulebook.RulebookText.values());
        int backup = step.indexOf("Back up the server first.");
        int remove = step.indexOf("recently added mods");
        assertTrue(backup >= 0 && remove > backup, step);
    }
}
