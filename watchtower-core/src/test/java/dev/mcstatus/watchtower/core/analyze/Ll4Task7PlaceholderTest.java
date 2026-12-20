package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.collect.CrashDetails;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** LL4 task 7: a loader placeholder or a display name is never a mod id. */
class Ll4Task7PlaceholderTest {

    private static final String REPORT = "---- Minecraft Crash Report ----\n\n"
            + "Description: Exception ticking world\n\n"
            + "java.lang.NullPointerException: example\n"
            + "\tat TRANSFORMER/examplemod@1.0.0/com.example.Thing.tick(Thing.java:1)\n\n"
            + "-- MOD examplemod --\n\tMod File: NO FILE INFO\n";

    @Test
    void placeholderIsNotAModFile() {
        assertEquals("", CrashReportParser.parse(REPORT, List.of("examplemod")).modFile());
        assertEquals("", CrashDetails.parse(REPORT).modFile());
    }

    @Test
    void placeholderAndDisplayNamesAreNotIds() {
        assertNull(CrashClassifier.sanitizeModId("NO FILE INFO"));
        assertNull(CrashClassifier.sanitizeModId("no file info"));
        assertNull(CrashClassifier.sanitizeModId("[xx] some-mod"));
        assertNull(CrashClassifier.sanitizeModId("Some Mod Name"));
    }

    @Test
    void realIdsAndJarNamesStillPass() {
        assertEquals("examplemod", CrashClassifier.sanitizeModId("examplemod"));
        assertEquals("some-fabric-mod", CrashClassifier.sanitizeModId("some-fabric-mod"));
        assertEquals("examplemod", CrashClassifier.sanitizeModId("examplemod-1.21-2.0.1-neoforge.jar"));
        assertEquals("example_mod.core", CrashClassifier.sanitizeModId("example_mod.core"));
    }

    @Test
    void realJarStillReadAsModFile() {
        String text = REPORT.replace("NO FILE INFO", "mods/examplemod-1.0.0.jar");
        assertEquals("examplemod", CrashReportParser.parse(text, List.of("examplemod")).modFile());
    }

    @Test
    void anInstalledIdKeepsItsBlameEvenWhenItsShapeIsOdd() {
        java.util.Set<String> installed = java.util.Set.of("2fast", "examplemod");
        assertEquals("2fast", CrashClassifier.sanitizeModId("2fast", installed));
        assertNull(CrashClassifier.sanitizeModId("2fast", java.util.Set.of("examplemod")));
        assertNull(CrashClassifier.sanitizeModId("2fast", null));
        assertNull(CrashClassifier.sanitizeModId("NO FILE INFO", installed));
    }

    @Test
    void placeholderInALogIsNotAnInstalledMod(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path log = dir.resolve("latest.log");
        java.nio.file.Files.writeString(log, "[12:00:00] [main/INFO]: loading\n"
                + "\tMod File: NO FILE INFO\n"
                + "\tMod File: <No mod information provided>\n"
                + "\tMod File: mods/realmod-1.2.0.jar\n");
        var mods = dev.mcstatus.watchtower.core.report.dr.DrModListFromLogParser.parse(log, "latest.log").mods();
        assertEquals(java.util.Set.of("realmod"), mods.keySet());
    }

    @Test
    void placeholderInAnFmlIssueIsNotAFile() {
        String text = "-- Mod loading issue for: examplemod --\nDetails:\n\tMod ID: examplemod\n\tMod File: NO FILE INFO\n"
                + "\tFailure message: Something failed\n\t\tat X.y\n-- end --\n";
        var issues = dev.mcstatus.watchtower.core.collect.FmlIssueParser.parse(text);
        assertEquals(1, issues.size());
        assertEquals(false, issues.get(0).getAsJsonObject().has("file"), issues.toString());
    }

    @Test
    void aThreadNameIsNeverAMod(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path log = dir.resolve("latest.log");
        java.nio.file.Files.writeString(log, "[12:00:00] [main/INFO]: a\n"
                + "[12:00:00] [Server thread/INFO]: b\n"
                + "[12:00:00] [pool_1/INFO]: c\n"
                + "[12:00:00] [Worker-Main-3/INFO]: d\n"
                + "[12:00:00] [main/INFO] [examplemod/]: a real logger field\n");
        var mods = dev.mcstatus.watchtower.core.report.dr.DrModListFromLogParser.parse(log, "latest.log").mods();
        assertEquals(java.util.Set.of("examplemod"), mods.keySet());
    }
}
