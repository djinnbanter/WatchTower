package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import org.junit.jupiter.api.Test;

/**
 * The kind rules read the same scan text the old Java checks read: up to the last 1000 lines, however long.
 * The regex guard still caps each search at 256 KB, so a long scan reaches the rules in parts.
 */
class CrashLongScanTest {

    /** About 348 KB of boot log with one line in the middle that decides the kind. */
    private static String longLog(String keyLine) {
        StringBuilder sb = new StringBuilder();
        String filler = "[08Nov2026 10:00:00.000] [main/INFO] [examplemod/]: loading block models for the example "
                + "pack, nothing to see here, this line only makes the log long enough to pass the regex guard. "
                + "padding padding padding padding padding padding padding padding padding padding padding "
                + "padding padding padding padding padding padding padding padding padding padding padding.";
        for (int i = 0; i < 999; i++) {
            if (i == 500) {
                sb.append(keyLine).append('\n');
            }
            sb.append(filler).append(" #").append(i).append('\n');
        }
        return sb.toString();
    }

    private static CrashClassifier.Classified classify(String log, JsonArray mods) {
        JsonObject crash = new JsonObject();
        crash.addProperty("file", "crash-long.txt");
        crash.addProperty("description", "Mod loading failed");
        crash.addProperty("log_excerpt", log);
        return CrashClassifier.classifyFull(crash,
                new CrashClassifier.ClassifyContext(mods, MixinConfigIndex.fromMods(mods), true));
    }

    @Test
    void aMixinErrorInTheMiddleOfALongLogStillDecidesTheKind() {
        String log = longLog("org.spongepowered.asm.mixin.transformer.throwables.MixinInitialisationError: "
                + "Error initialising mixin config foo.mixins.json");
        assertTrue(log.length() > 340_000, "the log is longer than the 256 KB regex guard: " + log.length());
        CrashClassifier.Classified c = classify(log, new JsonArray());
        assertEquals(CrashClassifier.FK_MOD_LOAD_MIXIN, c.classification().failureKind());
        assertEquals("crash.mod.load-mixin", c.ruleId());
    }

    @Test
    void anEnvLockInTheMiddleOfALongLogStillDecidesTheKind() {
        String log = longLog("java.nio.file.FileSystemException: C:\\srv\\world\\session.lock: The process cannot "
                + "access the file because it is being used by another process");
        CrashClassifier.Classified c = classify(log, new JsonArray());
        assertEquals(CrashClassifier.FK_ENV_LOCK, c.classification().failureKind());
    }
}
