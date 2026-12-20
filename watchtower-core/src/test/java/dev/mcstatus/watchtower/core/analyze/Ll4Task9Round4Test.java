package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import dev.mcstatus.watchtower.core.collect.log.LogFatalCrash;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LL4 task 9, round 4 (blockers B1 to B4 and the minors of the third review). Crash reports go through
 * CrashReportParser and logs through LogFatalCrash, the way the scan does it. The DR twin is the round 4 part of
 * web/dr-viewer/analyze/ll4Task9Loader.test.mjs.
 */
class Ll4Task9Round4Test {

    private static final String BACKUP = "Back up the server first.";

    private static JsonObject parsed(String body) {
        JsonObject row = new JsonObject();
        row.addProperty("file", "crash-sample.txt");
        CrashReportParser.parse("---- Minecraft Crash Report ----\n\nTime: 2026-11-30 10:00:00\n"
                + "Description: Mod loading error has occurred\n\n"
                + "java.lang.Exception: Mod Loading has failed\n\n" + body, List.of()).applyTo(row);
        return row;
    }

    private static String issue(String mod, String lines) {
        return "-- Mod loading issue for: " + mod + " --\nDetails:\n\tMod file: /srv/mods/" + mod + "-1.0.jar\n" + lines
                + "\tMod version: 1.0\n";
    }

    private static CrashClassifier.ClassifyContext boot() {
        return new CrashClassifier.ClassifyContext(null, MixinConfigIndex.empty(), true);
    }

    private static CrashNarrator.Narrative narrate(JsonObject row) {
        return CrashNarrator.narrate(row, new JsonArray(), boot(), null);
    }

    private static CrashClassifier.Classification classify(JsonObject row) {
        return CrashClassifier.classify(row, boot());
    }

    private static List<String> list(JsonArray a) {
        List<String> out = new ArrayList<>();
        a.forEach(e -> out.add(e.getAsString()));
        return out;
    }

    private static JsonObject requires(String mod, String... lines) {
        return parsed(issue(mod, "\tFailure message: " + String.join("\n\t\t", lines) + "\n"));
    }

    // B1: the reason the log gives is quoted

    @Test
    void theFailureMessageIsQuotedAsTheReason() {
        String plain = narrate(parsed(issue("examplemod",
                "\tFailure message: File provided by mod examplemod does not exist!\n"))).plainEnglish();
        assertEquals("examplemod failed to load. The log says: \"File provided by mod examplemod does not exist!\"", plain);
    }

    @Test
    void theFailureDetailIsQuotedAfterTheMessage() {
        String plain = narrate(parsed(issue("examplemod",
                "\tFailure message: Example Mod (examplemod) has failed to load correctly\n"
                        + "\t\tjava.lang.IllegalStateException: no sprockets\n"))).plainEnglish();
        assertEquals("examplemod failed to load. The log says: \"Example Mod (examplemod) has failed to load correctly; "
                + "java.lang.IllegalStateException: no sprockets\"", plain);
    }

    @Test
    void anUnnamedFailureStillQuotesTheReason() {
        String plain = narrate(parsed("-- Mod loading issue --\nDetails:\n\tFailure message: the widget list is empty\n"))
                .plainEnglish();
        assertEquals("A mod failed to load. The log says: \"the widget list is empty\"", plain);
    }

    @Test
    void withNoReasonInTheReportWatchTowerSaysItCannotTell() {
        String plain = narrate(parsed("\tMod file: /srv/mods/examplemod-1.0.jar\n")).plainEnglish();
        assertEquals("examplemod failed to load. WatchTower cannot tell why from this log.", plain);
    }

    private static JsonObject provider(String name) {
        return parsed(issue("examplemod", "\tFailure message: Mod File examplemod-1.0.jar needs language provider "
                + name + " or above to load\n\t\tWe have found 0 language providers\n"));
    }

    @Test
    void aProviderMismatchNamesTheLanguageProvider() {
        JsonObject row = provider("kotlinforforge:4.0.0");
        assertEquals("crash.mod.load-provider-mismatch", CrashClassifier.classifyFull(row, boot()).ruleId());
        assertEquals("examplemod needs the language provider kotlinforforge:4.0.0, and the server does not have one "
                + "that fits.", narrate(row).plainEnglish());
    }

    @Test
    void aLoaderLanguageProviderIsNeverInstalled() {
        JsonObject row = provider("javafml:47");
        assertTrue(narrate(row).plainEnglish().contains("language provider javafml:47"), narrate(row).plainEnglish());
        List<String> hints = list(classify(row).fixHints());
        assertEquals(BACKUP, hints.get(0));
        assertFalse(hints.toString().toLowerCase().contains("install"), hints.toString());
        assertTrue(hints.get(1).contains("version of examplemod"), hints.toString());
    }

    // B2: one requirer keeps its name

    @Test
    void oneModThatMissesTwoDependenciesKeepsItsName() {
        CrashClassifier.Classification c = classify(requires("alphamod",
                "Mod alphamod requires liba 2.0 or above", "Mod alphamod requires libb 3.0 or above"));
        assertEquals("alphamod", c.suspectModId());
        assertEquals("alphamod", c.primaryModId());
        assertEquals(2, c.details().getAsJsonArray("dependency_pairs").size());
    }

    @Test
    void theSameModAndDependencyAtTwoVersionsListsBoth() {
        JsonObject row = requires("alphamod",
                "Mod alphamod requires liba 2.0 or above", "Mod alphamod requires liba 3.0 or above");
        CrashClassifier.Classification c = classify(row);
        assertEquals("alphamod", c.primaryModId());
        // LL4 task 10 round 2 (M5): each mod is named once. Was: "alphamod: 2.0, alphamod: 3.0".
        assertTrue(list(c.fixHints()).toString().contains("alphamod: 2.0 and 3.0"), list(c.fixHints()).toString());
        String plain = narrate(row).plainEnglish();
        assertTrue(plain.contains("liba 2.0") && plain.contains("liba 3.0"), plain);
    }

    // B3: platform ids and mods that leave

    @Test
    void aPlatformIsNeverInstalledAsAModInThePairsList() {
        for (String[] p : new String[][] {{"minecraft", "Minecraft"}, {"neoforge", "NeoForge"}, {"forge", "Forge"},
                {"java", "Java"}, {"fabricloader", "Fabric Loader"}}) {
            JsonObject row = requires("alphamod", "Mod alphamod requires " + p[0] + " 9.1 or above",
                    "Mod betamod requires " + p[0] + " 9.1 or above");
            List<String> hints = list(classify(row).fixHints());
            assertEquals(BACKUP, hints.get(0));
            assertTrue(hints.toString().contains("alphamod and betamod need " + p[1] + " 9.1 or newer."), hints.toString());
            assertFalse(hints.toString().contains("Install"), hints.toString());
            assertFalse(hints.toString().contains("mods/"), hints.toString());
            assertTrue(narrate(row).plainEnglish().contains("alphamod needs " + p[1] + " 9.1 or newer"),
                    narrate(row).plainEnglish());
        }
    }

    @Test
    void aPlatformIsNeverInstalledAsAModForOneMod() {
        for (String state : new String[] {"", "\n\t\tCurrently, minecraft is not installed", "\n\t\tCurrently, minecraft is 1.21.1"}) {
            JsonObject row = requires("alphamod", "Mod alphamod requires minecraft 1.21.4 or above" + state);
            List<String> hints = list(classify(row).fixHints());
            assertEquals(BACKUP, hints.get(0));
            assertTrue(hints.get(1).startsWith("alphamod needs Minecraft 1.21.4 or newer."), hints.toString());
            assertFalse(hints.toString().contains("Install"), hints.toString());
            assertFalse(hints.toString().contains("mods/"), hints.toString());
            assertTrue(narrate(row).plainEnglish().startsWith("alphamod needs Minecraft 1.21.4 or newer"),
                    narrate(row).plainEnglish());
        }
    }

    @Test
    void aModThatLeavesGetsNoInstallStepForItsOtherNeeds() {
        for (String[] order : new String[][] {
                {"Mod irisaddon requires sodium 0.6 or above", "Mod irisaddon requires libb 3.0 or above"},
                {"Mod irisaddon requires libb 3.0 or above", "Mod irisaddon requires sodium 0.6 or above"}}) {
            List<String> hints = list(classify(requires("irisaddon", order)).fixHints());
            assertTrue(hints.toString().contains("Remove irisaddon"), hints.toString());
            assertFalse(hints.toString().contains("libb"), hints.toString());
            assertFalse(hints.toString().contains("put back"), hints.toString());
        }
    }

    @Test
    void aModThatStaysKeepsItsStepForTheSameDependency() {
        List<String> hints = list(classify(requires("irisaddon", "Mod irisaddon requires sodium 0.6 or above",
                "Mod irisaddon requires libb 3.0 or above", "Mod betamod requires libb 2.0 or above")).fixHints());
        assertTrue(hints.toString().contains("Install or update libb to 2.0 or newer"), hints.toString());
        assertFalse(hints.toString().contains("3.0"), hints.toString());
    }

    @Test
    void aModThatNeedsAModThatLeavesIsNotToldToInstallIt() {
        List<String> hints = list(classify(requires("betamod", "Mod betamod requires irisaddon 1.0 or above",
                "Mod irisaddon requires sodium 0.6 or above", "Mod betamod requires libb 3.0 or above")).fixHints());
        assertTrue(hints.toString().contains("Install or update libb to 3.0 or newer"), hints.toString());
        assertTrue(hints.toString().contains("Remove irisaddon"), hints.toString());
        assertFalse(hints.toString().contains("update irisaddon"), hints.toString());
        assertFalse(hints.toString().contains("Remove betamod"), hints.toString());
    }

    @Test
    void onlyTheModThatNeedsTheClientOnlyModLeaves() {
        List<String> hints = list(classify(requires("gammamod", "Mod gammamod requires alphamod 2.0 or above",
                "Currently, alphamod is 1.0", "Mod alphamod requires sodium 0.6 or above", "Currently, sodium is not installed",
                "Mod deltamod requires gammamod 5 or above")).fixHints());
        assertTrue(hints.toString().contains("Remove alphamod"), hints.toString());
        assertFalse(hints.toString().contains("Remove gammamod"), hints.toString());
        assertFalse(hints.toString().contains("Remove deltamod"), hints.toString());
        assertFalse(hints.toString().contains("pdate alphamod"), hints.toString());
        assertTrue(hints.toString().contains("Install or update gammamod to 5 or newer"), hints.toString());
    }

    @Test
    void aScoreNeverRemovesTheModThatNeedsTheScoredMod() {
        JsonObject quirky = new JsonObject();
        quirky.addProperty("mod_id", "quirky");
        quirky.addProperty("side_score", "likely_removable");
        JsonArray mods = new JsonArray();
        mods.add(quirky);
        List<String> hints = list(CrashClassifier.classify(requires("servermod", "Mod servermod requires quirky 2.0 or above",
                "Currently, quirky is 1.0", "Mod quirky requires libx 1.0 or above"),
                new CrashClassifier.ClassifyContext(mods, MixinConfigIndex.empty(), true)).fixHints());
        assertTrue(hints.toString().contains("Remove quirky") || hints.toString().contains("quirky"), hints.toString());
        assertFalse(hints.toString().contains("servermod"), hints.toString());
    }

    // Round 5 minors

    private static CrashClassifier.ClassifyContext noBoot() {
        return new CrashClassifier.ClassifyContext(null, MixinConfigIndex.empty(), false);
    }

    @Test
    void theQuotedReasonIsMasked() {
        String plain = narrate(parsed(issue("examplemod", "\tFailure message: could not reach 203.0.113.7 while reading "
                + "C:/Users/SomeOwner/server/options.txt and /home/someowner/server/options.txt today\n"))).plainEnglish();
        assertTrue(plain.startsWith("examplemod failed to load. The log says: "), plain);
        assertFalse(plain.contains("203.0.113.7"), plain);
        assertFalse(plain.toLowerCase().contains("someowner"), plain);
        String many = narrate(logRow(issue("examplemod", "\tFailure message: no file in /home/someowner/a/b today\n"),
                issue("thirdmod", "\tFailure message: could not reach 203.0.113.7 today\n"))).plainEnglish();
        assertFalse(many.contains("someowner") || many.contains("203.0.113.7"), many);
    }

    @Test
    void aProviderMismatchInARealReportNamesTheProvider() {
        for (String[] p : new String[][] {{"kotlinforforge:4.0.0", "true"}, {"javafml:47", "false"}}) {
            JsonObject row = provider(p[0]);
            CrashClassifier.Classification c = CrashClassifier.classify(row, noBoot());
            CrashNarrator.Narrative n = CrashNarrator.narrate(row, new JsonArray(), noBoot(), null);
            assertEquals("examplemod needs the language provider " + p[0] + ", and the server does not have one that fits.",
                    n.plainEnglish());
            List<String> hints = list(c.fixHints());
            assertEquals(BACKUP, hints.get(0));
            assertFalse(hints.toString().contains("temporarily remove"), hints.toString());
            assertEquals(p[1], String.valueOf(hints.toString().toLowerCase().contains("install")), hints.toString());
        }
    }

    @Test
    void aLongPairListKeepsEveryStep() {
        List<String> lines = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            lines.add("Mod needer" + i + " requires lib" + i + "x " + i + ".0 or above");
        }
        JsonObject row = requires("needer1", lines.toArray(String[]::new));
        CrashClassifier.Classification c = classify(row);
        row.addProperty("failure_kind", "mod_load_dependency");
        row.add("fix_hints", c.fixHints());
        for (boolean withTarget : new boolean[] {false, true}) {
            if (withTarget) {
                JsonObject fix = new JsonObject();
                fix.addProperty("mod_id", "needer1");
                fix.addProperty("modrinth_compatible_version_number", "9.9");
                row.add("mod_fix", fix);
            }
            List<String> steps = CrashFixWords.fixSteps(row);
            assertEquals("Back up the server first", steps.get(0), steps.toString());
            JsonObject served = row.deepCopy();
            JsonArray arr = new JsonArray();
            steps.forEach(arr::add);
            served.add("fix_steps", arr);
            List<String> plan = list(CrashFixPlan.build(served, new JsonArray(), java.util.Map.of()).getAsJsonArray("steps"));
            for (List<String> got : List.of(steps, plan)) {
                for (int i = 1; i <= 8; i++) {
                    String dep = "lib" + i + "x";
                    assertTrue(got.stream().anyMatch(s -> s.contains(dep)), dep + " in " + got);
                }
                assertTrue(got.stream().anyMatch(s -> s.startsWith("Or put back the versions")), got.toString());
                assertTrue(got.get(got.size() - 1).contains("eviewed"), got.toString());
            }
        }
    }

    // Minors of the pairs list

    @Test
    void thePairsListKeepsTheInstalledStateAndThePutBackStep() {
        JsonObject row = requires("alphamod", "Mod alphamod requires liba 2.0 or above", "Currently, liba is 1.5",
                "Mod betamod requires libb 3.0 or above", "Currently, libb is not installed");
        List<String> hints = list(classify(row).fixHints());
        assertTrue(hints.contains("Update liba to 2.0 or newer (the server has 1.5), then restart."), hints.toString());
        assertTrue(hints.contains("Install libb 3.0 or newer in mods/, then restart."), hints.toString());
        assertTrue(hints.contains("Or put back the versions of alphamod and betamod that worked before."), hints.toString());
        assertEquals("These mods are missing what they need: alphamod needs liba 2.0 or newer (the server has 1.5); "
                + "betamod needs libb 3.0 or newer (not installed).", narrate(row).plainEnglish());
    }

    @Test
    void theBackupLineIsThereOnceAndFirst() {
        for (JsonObject row : List.of(
                requires("alphamod", "Mod alphamod requires liba 2.0 or above"),
                requires("irisaddon", "Mod irisaddon requires sodium 0.6 or above"),
                requires("iris", "Mod iris requires liba 2.0 or above"),
                requires("irisaddon", "Mod irisaddon requires sodium 0.6 or above", "Mod sodiumextra requires sodium 0.6 or above"),
                requires("alphamod", "Mod alphamod requires liba 2.0 or above", "Mod betamod requires libb 2.0 or above"))) {
            List<String> hints = list(classify(row).fixHints());
            assertEquals(BACKUP, hints.get(0), hints.toString());
            assertEquals(1, hints.stream().filter(h -> h.contains(BACKUP)).count(), hints.toString());
        }
    }

    @Test
    void theBackupStepStaysInFrontOfTheModFixSteps() {
        JsonObject row = new JsonObject();
        row.addProperty("failure_kind", "mod_load_dependency");
        JsonObject fix = new JsonObject();
        fix.addProperty("fix", "Install liba 2.0 or newer in mods/.");
        row.add("mod_fix", fix);
        row.add("fix_hints", classify(requires("alphamod", "Mod alphamod requires liba 2.0 or above")).fixHints());
        assertEquals("Back up the server first", CrashFixWords.fixSteps(row).get(0), CrashFixWords.fixSteps(row).toString());
    }

    // B4: the level of the line decides

    private static final String FATAL_A = "[30Nov2026 10:00:01.100] [main/ERROR] [mixin/]: "
            + "Mixin apply failed alpha.mixins.json:FooMixin from mod alphamod -> com.x.Foo";
    private static final String STOP = "[30Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server";

    private static String mixinB(String level) {
        return "[30Nov2026 10:00:01.200] [main/" + level + "] [mixin/]: "
                + "Mixin apply failed beta.mixins.json:BarMixin from mod betamod -> com.x.Bar";
    }

    private static JsonObject logCrash(String... lines) {
        Optional<JsonObject> rec = LogFatalCrash.builtin().fromBootWindow(List.of(lines), false, false);
        assertTrue(rec.isPresent());
        return rec.get();
    }

    private static String owner(String... lines) {
        JsonObject rec = logCrash(lines);
        return rec.has("primary_mod_id") ? rec.get("primary_mod_id").getAsString() : null;
    }

    @Test
    void aNonFatalLevelNeverClearsTheOwnerWhateverItsText() {
        for (String level : List.of("WARN", "INFO", "DEBUG", "TRACE")) {
            assertEquals("alphamod", owner(FATAL_A, mixinB(level), STOP), level);
        }
        assertEquals("alphamod", owner(FATAL_A, "[mixin/WARN] Mixin apply failed beta.mixins.json from mod betamod", STOP));
    }

    @Test
    void aLineUnderAWarningBelongsToTheWarning() {
        assertEquals("alphamod", owner(FATAL_A,
                "[30Nov2026 10:00:01.200] [main/WARN] [mixin/]: Error loading an optional config",
                "org.spongepowered.asm.mixin.transformer.throwables.InvalidMixinException: Mixin apply failed from mod betamod",
                STOP));
    }

    @Test
    void aBareLineUnderAnInfoEntryNeverClearsTheOwner() {
        assertEquals("alphamod", owner(FATAL_A, "[30Nov2026 10:00:01.200] [main/INFO] [mixin/]: Checking the optional mods",
                "Mixin apply failed beta.mixins.json from mod betamod", STOP));
    }

    @Test
    void twoBareLinesUnderOneInfoEntryStillNameNone() {
        assertNull(owner("[30Nov2026 10:00:01.200] [main/INFO] [mixin/]: Loading the mods",
                "Mixin apply failed alpha.mixins.json from mod alphamod",
                "Mixin apply failed beta.mixins.json from mod betamod", STOP));
    }

    @Test
    void aWarningBeforeTheFatalLineNeverOwnsTheFailure() {
        JsonObject rec = logCrash(mixinB("WARN"), FATAL_A, STOP);
        assertEquals("alphamod", rec.get("primary_mod_id").getAsString());
        assertTrue(rec.get("exception").getAsString().contains("alphamod"), rec.toString());
        assertNull(owner(mixinB("WARN"), STOP));
    }

    @Test
    void twoFatalOwnersStillNameNone() {
        assertNull(owner(FATAL_A, mixinB("ERROR"), STOP));
    }

    // A log that holds named failure blocks

    private static JsonObject logRow(String... blocks) {
        List<String> lines = new ArrayList<>();
        lines.add("[30Nov2026 10:00:01.100] [main/ERROR] [net.neoforged.fml.ModLoader/]: Mod loading has failed");
        for (String b : blocks) {
            lines.addAll(List.of(b.split("\n")));
        }
        lines.add("[30Nov2026 10:00:03.000] [main/FATAL] [net.neoforged.fml.ModLoader/]: Aborting server start");
        return LogFatalCrash.builtin().fromBootWindow(lines, false, false).orElseThrow();
    }

    @Test
    void aLogWithNamedFailureBlocksListsThem() {
        CrashNarrator.Narrative n = narrate(logRow(issue("examplemod", "\tFailure message: the widget list is empty\n"),
                issue("thirdmod", "\tFailure message: File provided by mod thirdmod does not exist!\n")));
        assertEquals("These mods failed to load: examplemod: the widget list is empty; "
                + "thirdmod: File provided by mod thirdmod does not exist!", n.plainEnglish());
        assertFalse(list(n.fixHints()).toString().contains("Once the report names a mod"), list(n.fixHints()).toString());
        assertTrue(list(n.fixHints()).get(0).startsWith(BACKUP), list(n.fixHints()).toString());
    }

    @Test
    void aLogWithOneNamedFailureBlockNamesIt() {
        assertEquals("examplemod failed to load. The log says: \"the widget list is empty\"",
                narrate(logRow(issue("examplemod", "\tFailure message: the widget list is empty\n"))).plainEnglish());
    }
}
