package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LL4 task 9, part 2: a mod, a cause or a fix is stated only when the log proves it. Otherwise the text says
 * WatchTower cannot tell, and gives checks that are safe on any server.
 */
class Ll4Task9CannotTellTest {

    private static CrashNarrator.Narrative narrate(JsonObject crash) {
        return CrashNarrator.narrate(crash, new JsonArray());
    }

    @Test
    void loaderFailureDoesNotGuessACause() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: modlauncher failed");
        CrashNarrator.Narrative n = narrate(crash);
        assertTrue(n.plainEnglish().contains("cannot tell the cause"), n.plainEnglish());
        assertFalse(n.plainEnglish().contains("corrupt mod jars"), n.plainEnglish());
    }

    @Test
    void loaderHintsAreSafeChecksAndBackUpFirst() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: modlauncher failed");
        String hints = narrate(crash).fixHints().toString();
        assertTrue(hints.contains("lines just above the crash in latest.log"), hints);
        assertTrue(hints.contains("Back up the server first."), hints);
    }

    @Test
    void unnamedModLoadSaysWatchTowerCannotTellWhichMod() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "net.neoforged.fml.ModLoadingException: loading stopped");
        CrashNarrator.Narrative n = narrate(crash);
        assertTrue(n.plainEnglish().contains("cannot tell which one, or why"), n.plainEnglish());
        assertFalse(n.plainEnglish().contains("often a version mismatch"), n.plainEnglish());
    }

    @Test
    void namedModLoadStillNamesTheMod() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "net.neoforged.fml.ModLoadingException: Mod foo failed");
        crash.addProperty("mod_file", "sable-1.0.jar");
        CrashNarrator.Narrative n = narrate(crash);
        assertTrue(n.plainEnglish().contains("sable"), n.plainEnglish());
        assertFalse(n.plainEnglish().contains("cannot tell which one, or why"), n.plainEnglish());
    }

    @Test
    void launcherWordsInTheDescriptionAreNotAModCrash() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.IllegalStateException: odd");
        crash.addProperty("description", "at cpw.mods.modlauncher.Launcher.run");
        assertNotEquals("crash.mod.runtime",
                CrashClassifier.classifyFull(crash, CrashClassifier.ClassifyContext.empty()).ruleId());
    }

    @Test
    void aModWordInTheDescriptionStillCounts() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.IllegalStateException: odd");
        crash.addProperty("description", "Exception ticking a mod block");
        assertEquals("crash.mod.runtime",
                CrashClassifier.classifyFull(crash, CrashClassifier.ClassifyContext.empty()).ruleId());
    }

    @Test
    void twoModsInOneBulletListNameNoSingleModAndListBoth() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "net.neoforged.fml.ModLoadingException: Mod loading has failed");
        crash.addProperty("failure_message",
                "- Mod alphamod requires libshared 2.0 or above\n- Mod betamod requires libshared 2.0 or above");
        CrashClassifier.Classification c =
                CrashClassifier.classify(crash, CrashClassifier.ClassifyContext.empty());
        assertNull(c.suspectModId(), String.valueOf(c.suspectModId()));
        assertNull(c.primaryModId(), String.valueOf(c.primaryModId()));
        String plain = narrate(crash).plainEnglish();
        assertTrue(plain.contains("alphamod") && plain.contains("betamod"), plain);
    }
}
