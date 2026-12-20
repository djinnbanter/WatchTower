package dev.mcstatus.watchtower.core.collect.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** LL3 Task 2: the installed mod ids come from the mod list lines of latest.log. */
class LogModListTest {

    @Test
    void readsModIdsFromListLines() {
        List<String> lines = List.of(
                "     Mod List:",
                "\t\tName Version (Mod Id)",
                "",
                "\t\tAlpha Mod 1.0.0 (alpha)",
                "\t\tBeta Mod 2.1.0+mc1.21 (Beta)",
                "\t\tGamma Mod 0.3.0 (gamma_lib)");
        assertEquals(Set.of("alpha", "beta", "gamma_lib"), LogModList.builtin().installed(lines));
    }

    @Test
    void noMatchGivesEmpty() {
        List<String> lines = List.of(
                "[28Nov2026 10:00:00.000] [main/INFO] [FMLLoader/]: Loading mods",
                "\tat com.beta.core.Thing.run(Thing.java:10)");
        assertTrue(LogModList.builtin().installed(lines).isEmpty());
        assertTrue(LogModList.of(null).installed(lines).isEmpty());
    }

    @Test
    void badItemIsAProblem() {
        assertFalse(LogModList.problems(List.of("(unclosed")).isEmpty());
        assertFalse(LogModList.problems(List.of("no group here")).isEmpty());
        assertFalse(LogModList.problems(null).isEmpty());
        assertTrue(LogModList.problems(List.of("^\\s+(\\w+)$")).isEmpty());
        assertTrue(LogModList.of(List.of("(unclosed")).installed(List.of("x")).isEmpty());
    }

    @Test
    void fabricListGivesIds() {
        List<String> lines = List.of(
                "[28Nov2026 10:00:00.000] [main/INFO]: Loading 5 mods:",
                "\t- examplemod 1.2.0",
                "\t- fabricloader 0.15.11",
                "\t- java 21",
                "\t- minecraft 1.20.1",
                "\t- othermod 0.4.1");
        assertEquals(Set.of("examplemod", "othermod"), LogModList.builtin().installed(lines));
    }

    // Ruling (MN1 T5): a Fabric jar-in-jar child counts as installed; the loader really loaded it.
    @Test
    void fabricNestedChildrenCountAsInstalled() {
        List<String> lines = List.of(
                "[28Nov2026 10:00:00.000] [main/INFO]: Loading 2 mods:",
                "\t- examplemod 1.2.0",
                "\t   |-- exampleapi-base 0.4.31",
                "\t   \\-- exampleapi-extra 0.4.31+build.2");
        assertEquals(Set.of("examplemod", "exampleapi-base", "exampleapi-extra"),
                LogModList.builtin().installed(lines));
    }

    // Forge 1.20.1 form chosen: the "<file>.jar | <Name> | <mod id> | <version> | <state>" table lines.
    @Test
    void forge1201ListGivesIds() {
        List<String> lines = List.of(
                "\t\tMod List:",
                "\t\t\texamplemod-1.2.0.jar                |Example Mod  |examplemod  |1.2.0   |DONE      |Manifest: NOSIGNATURE",
                "\t\t\tforge-1.20.1-47.2.0-universal.jar   |Forge        |forge       |47.2.0  |DONE      |Manifest: NOSIGNATURE",
                "\t\t\tforge-1.20.1-47.2.0-client.jar      |Minecraft    |minecraft   |1.20.1  |DONE      |Manifest: a1:d4",
                "\t\t\tother_mod-0.4.1.jar                 |Other Mod    |other_mod   |0.4.1   |DONE      |Manifest: NOSIGNATURE");
        assertEquals(Set.of("examplemod", "other_mod"), LogModList.builtin().installed(lines));
    }

    @Test
    void stackFrameLinesAddNoId() {
        List<String> lines = List.of(
                "\tat a.b.C.m(SourceFile)",
                "\tat a.b.C.m (SourceFile)",
                "\t\tat a.b.C.m(Unknown Source)",
                "\tat a.b.C.m (Unknown Source)",
                "\tat a.b.C.m (Native Method)");
        assertTrue(LogModList.builtin().installed(lines).isEmpty());
    }

    @Test
    void fabricVersionWithMcPrefixCounts() {
        assertEquals(Set.of("sodium"), LogModList.builtin().installed(List.of("\t- sodium mc1.20-0.5.3")));
    }

    @Test
    void junkIndentedLinesAddNoId() {
        List<String> lines = List.of(
                "\tCaused by: foo bar (baz)",
                "\t- Thread-1 12 (foo)",
                "  Caused by: foo bar 1.0 (baz)");
        assertTrue(LogModList.builtin().installed(lines).isEmpty());
    }

    // Ruling (MN1 T5 fix 1): only the last boot's list counts; a mod removed between boots is not installed.
    @Test
    void onlyTheLastBootsListCounts() {
        List<String> lines = List.of(
                "[28Nov2026 09:00:00.000] [main/INFO]: Loading 2 mods:",
                "\t- oldmod 1.0.0", "\t- keepmod 1.0.0",
                "[28Nov2026 09:00:05.000] [main/INFO]: something else",
                "[28Nov2026 10:00:00.000] [main/INFO]: Loading 1 mods:",
                "\t- keepmod 1.0.0");
        assertEquals(Set.of("keepmod"), LogModList.builtin().installed(lines));
        List<String> neo = List.of("\t\tMod List:", "\t\tOld Mod 1.0 (oldmod)", "\t\tMod List:",
                "\t\tKeep Mod 1.0 (keepmod)");
        assertEquals(Set.of("keepmod"), LogModList.builtin().installed(neo));
    }

    @Test
    void builtinListHasNoProblems() {
        assertTrue(LogModList.problems(
                dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook().lists().get(LogModList.LIST))
                .isEmpty());
    }
}
