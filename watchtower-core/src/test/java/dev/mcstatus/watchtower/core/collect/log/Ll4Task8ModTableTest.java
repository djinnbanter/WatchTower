package dev.mcstatus.watchtower.core.collect.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.analyze.ModErrorCategory;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** LL4 Task 8: the mod table is read in full; a cut-off table is no list; three small carries. */
class Ll4Task8ModTableTest {

    private static final String BOOT = "[30Nov2026 10:00:00.000] [main/INFO] [x/LOADING]: ";

    private static LogModList.Result read(String... lines) {
        return LogModList.builtin().read(List.of(lines));
    }

    @Test
    void rowWhoseFirstCellIsACutNameIsRead() {
        LogModList.Result r = read("\t\tMod List:",
                "\t\t\tvery-long-example-mod-file-na...|Example Mod|examplemod|1.2.0|Manifest: NOSIGNATURE",
                "\t\t\tminecraft.jar|Minecraft|minecraft|1.21.1|Manifest: a1:d4");
        assertEquals(Set.of("examplemod"), r.ids());
        assertTrue(r.complete());
    }

    @Test
    void rowWithTheNameFirstIsRead() {
        LogModList.Result r = read("\t\tMod List:",
                "\t\t\tExample Mod|examplemod|1.2.0|Manifest: NOSIGNATURE");
        assertEquals(Set.of("examplemod"), r.ids());
    }

    @Test
    void idsThatStartWithADigitAreRead() {
        assertEquals(Set.of("3dexample"), read("\t\tMod List:",
                "\t\t\tfile-3d.jar|Three D|3dexample|1.0|Manifest: NOSIGNATURE").ids());
        assertEquals(Set.of("3dexample"), read("\t\tMod List:", "\t\tThree D 1.0.0 (3dexample)").ids());
        assertEquals(Set.of("3dexample"), read(BOOT + "Loading 1 mods:", "\t- 3dexample 1.0.0").ids());
    }

    @Test
    void aCutOffRowMakesTheListIncomplete() {
        LogModList.Result r = read("\t\tMod List:",
                "\t\t\talpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE",
                "\t\t\tbeta-2.0.jar|Beta|beta|2.");
        assertFalse(r.complete());
        assertTrue(LogModList.builtin().installed(List.of("\t\tMod List:",
                "\t\t\talpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE",
                "\t\t\tbeta-2.0.jar|Beta|beta|2.")).isEmpty(), "an incomplete list is no list");
        assertFalse(read("\t\tMod List:", "\t\tAlpha Mod 1.0.0 (alpha)", "\t\tBeta Mod 2.0 (be").complete());
        assertFalse(read(BOOT + "Loading 3 mods:", "\t- alpha 1.0.0", "\t- beta").complete());
    }

    @Test
    void aListThatEndsCleanlyIsComplete() {
        LogModList.Result r = read("\t\tMod List:",
                "\t\t\talpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE",
                "",
                BOOT + "next record");
        assertTrue(r.complete());
        assertEquals(Set.of("alpha"), LogModList.builtin().installed(List.of("\t\tMod List:",
                "\t\t\talpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE")));
    }

    @Test
    void nearMissLinesAddNoIdAndNoIncomplete() {
        // pipes outside a mod list, a row with no Manifest cell after a finished list, a table header
        LogModList.Result r = read("\t\tMod List:",
                "\t\t\tName|File|Mod Id|Version|Manifest",
                "\t\t\talpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE",
                BOOT + "later",
                "\tcol one | col two | stuff");
        assertEquals(Set.of("alpha"), r.ids());
        assertTrue(r.complete());
        assertTrue(read("\tsome | table | of | numbers | 12").ids().isEmpty());
    }

    @Test
    void aLaterCompleteListWinsOverAnEarlierCutOffOne() {
        LogModList.Result r = read("\t\tMod List:", "\t\tOld Mod 1.0 (ol",
                BOOT + "restart", "\t\tMod List:", "\t\tKeep Mod 1.0 (keepmod)");
        assertTrue(r.complete());
        assertEquals(Set.of("keepmod"), r.ids());
    }

    @Test
    void loadedFramesStayApartFromTableIds() {
        List<String> lines = List.of("\t\tMod List:", "\t\tAlpha Mod 1.0 (alpha)",
                "\tat TRANSFORMER/gammamod@1.0.0/com.example.gamma.Thing.run(Thing.java:10)",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.X.y(X.java:1)");
        LogModList.Result r = LogModList.builtin().read(lines);
        assertEquals(Set.of("alpha"), r.ids());
        assertEquals(Set.of("gammamod"), r.loaded());
    }

    // Carry a: [STDOUT/] and a package name in the logger field are never a mod.
    @Test
    void stdoutAndPackageLoggersAreNotMods() {
        assertNull(StartupWarnings.guessModId("[12:00:00] [main/WARN] [STDOUT/]: Some warning here"));
        assertNull(StartupWarnings.guessModId("[12:00:00] [main/WARN] [stderr/]: Some warning here"));
        assertNull(StartupWarnings.guessModId("[12:00:00] [main/WARN] [net.minecraft.server.Foo/]: Some warning here"));
        assertEquals("examplemod", StartupWarnings.guessModId("[12:00:00] [main/WARN] [examplemod/]: Some warning here"));
    }

    // Carry b: a file named compat or integration is not a folder word.
    @Test
    void aFileNamedCompatIsNotAFolder() {
        String line = "[12:00:00] [Worker-Main-1/ERROR] [minecraft/RecipeManager]: Parsing error loading recipe ";
        assertNull(ModErrorCategory.classify(line + "connector:recipes/emi/compat").relatedMod());
        assertNull(ModErrorCategory.classify(line + "connector:recipes/emi/integration").relatedMod());
        assertEquals("emi", ModErrorCategory.classify(line + "connector:recipes/integration/emi/test_recipe").relatedMod());
    }

    // Carry c: the installed set reaches the narrator fallback. The banner reader has no installed set in the
    // light crash path, so it has no overload.
    @Test
    void narratorKeepsAnInstalledModFileWithADigitId() {
        com.google.gson.JsonObject crash = new com.google.gson.JsonObject();
        crash.addProperty("description", "Exception in server tick loop");
        crash.addProperty("exception", "net.neoforged.fml.ModLoadingException: example failed");
        crash.addProperty("mod_file", "3dexample");
        com.google.gson.JsonArray mods = new com.google.gson.JsonArray();
        com.google.gson.JsonObject m = new com.google.gson.JsonObject();
        m.addProperty("id", "3dexample");
        mods.add(m);
        String with = dev.mcstatus.watchtower.core.analyze.CrashNarrator.narrate(crash, mods).plainEnglish();
        String without = dev.mcstatus.watchtower.core.analyze.CrashNarrator
                .narrate(crash, new com.google.gson.JsonArray()).plainEnglish();
        assertTrue(with.contains("3dexample"), with);
        assertFalse(without.contains("3dexample"), without);
    }
    // Fix round 1, M1: a report printed after the table must not spoil it.
    @Test
    void linesAfterTheTableDoNotSpoilIt() {
        for (String after : new String[] {"		OpenGL | x | y", "	JEI: a | b", "		- extra", "	Caused by: foo (bar"}) {
            LogModList.Result r = read("		Mod List:",
                    "			alpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE", after);
            assertTrue(r.complete(), after);
            assertEquals(Set.of("alpha"), r.ids(), after);
        }
    }

    @Test
    void aCutRowStillCountsRightAfterTheRows() {
        assertFalse(read("		Mod List:",
                "			alpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE",
                "			beta-2.0.jar|Beta|beta|2.").complete());
    }

    // L1: a long first cell, a dotted or hyphenated id, a Manifest row that gives no id.
    @Test
    void longFirstCellAndDashedIdAreRead() {
        String longName = "n".repeat(150) + ".jar";
        LogModList.Result r = read("		Mod List:",
                "			" + longName + "|Long|longmod|1.0|Manifest: NOSIGNATURE",
                "			gam-ma.jar|Gamma|gam-ma|1.0|Manifest: NOSIGNATURE");
        assertEquals(Set.of("longmod", "gam-ma"), r.ids());
        assertTrue(r.complete());
    }

    @Test
    void aManifestRowWithNoIdMakesTheListIncomplete() {
        assertFalse(read("		Mod List:",
                "			alpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE",
                "			x.jar|X|!!|1.0|Manifest: NOSIGNATURE").complete());
        assertTrue(read("		Mod List:",
                "			minecraft.jar|Minecraft|minecraft|1.21.1|Manifest: a1:d4",
                "			alpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE").complete());
    }

    // L2: a head that is cut while the list is still open is no list.
    @Test
    void aCutHeadWithAnOpenListIsIncomplete() {
        List<String> lines = List.of("		Mod List:", "			alpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE");
        assertFalse(LogModList.builtin().read(lines, true).complete());
        assertTrue(LogModList.builtin().read(lines, false).complete());
        assertTrue(LogModList.builtin().installed(lines, true).isEmpty());
        List<String> closed = List.of("		Mod List:", "			alpha-1.0.jar|Alpha|alpha|1.0|Manifest: NOSIGNATURE",
                BOOT + "next");
        assertTrue(LogModList.builtin().read(closed, true).complete());
    }
}
