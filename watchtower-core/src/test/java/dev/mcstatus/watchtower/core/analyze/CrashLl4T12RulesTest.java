package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import org.junit.jupiter.api.Test;

/** LL4 task 12 (audit #15, #16, #18): each rule owns the row for its text, and its near miss gives another owner. */
class CrashLl4T12RulesTest {

    private static CrashClassifier.Classified run(String description, String text) {
        JsonObject c = new JsonObject();
        if (description != null) {
            c.addProperty("description", description);
        }
        c.addProperty("failure_message", text);
        c.addProperty("log_excerpt", text);
        return CrashClassifier.classifyFull(c, new CrashClassifier.ClassifyContext(new JsonArray(), MixinConfigIndex.empty(), false));
    }

    /** The report's own exception is the GZIP error, as a real report's first exception line is. */
    private static CrashClassifier.Classified runWithException(String description, String exception) {
        JsonObject c = new JsonObject();
        if (description != null) {
            c.addProperty("description", description);
        }
        c.addProperty("exception", exception);
        return CrashClassifier.classifyFull(c, new CrashClassifier.ClassifyContext(new JsonArray(), MixinConfigIndex.empty(), false));
    }

    @Test
    void duplicateRegistryKey() {
        String hit = "java.lang.IllegalStateException: Adding duplicate key 'ResourceKey[create:display_source / create:time_of_day]' to registry";
        CrashClassifier.Classified c = run("Mod loading failures have occurred", hit);
        assertEquals("crash.mod.duplicate-registry-key", c.ruleId());
        assertEquals("mod_runtime", c.classification().failureKind());
        // A different "duplicate key" text is not a registry key.
        assertNotEquals("crash.mod.duplicate-registry-key",
                run("Mod loading failures have occurred", "java.sql.SQLException: Duplicate entry 'a' for key 'PRIMARY'").ruleId());
        assertNotEquals("crash.mod.duplicate-registry-key",
                run(null, "java.lang.IllegalStateException: Adding duplicate key 'x' to map").ruleId());
    }

    @Test
    void unboundValueFromAnyMod() {
        String hit = "java.lang.IllegalStateException: Trying to access unbound value: ResourceKey[minecraft:item / othermod:thing]";
        assertEquals("crash.mod.intdyn-unbound", run(null, hit).ruleId());
        assertNotEquals("crash.mod.intdyn-unbound", run(null, "Trying to access unbound value in a cache").ruleId());
    }

    @Test
    void gzipIsNotARegionFile() {
        // Round 1 (review B1): GZIP is the format of player and level data, not of region chunks. This crash must not
        // get the region-file row and its region advice.
        String gzip = "java.util.zip.ZipException: Not in GZIP format";
        String frame = gzip + "\n\tat net.minecraft.nbt.NbtIo.readCompressed(NbtIo.java:40)";
        assertNotEquals("crash.world.nbt-corrupt", run("Loading NBT data", frame).ruleId());
        assertNotEquals("crash.world.nbt-corrupt", run(null, frame).ruleId());
        // Round 4 (ruling): the rule fires only on description "Loading NBT data" with the GZIP text as the report's own exception.
        CrashClassifier.Classified gz = runWithException("Loading NBT data", gzip);
        assertEquals("crash.world.data-file-corrupt", gz.ruleId());
        assertEquals(null, gz.classification().suspectModId());
        assertEquals(null, gz.classification().primaryModId());
        assertEquals(3, gz.classification().fixHints().size());
        assertEquals("Back up the server first.", gz.classification().fixHints().get(0).getAsString());
        assertEquals(false, gz.classification().fixHints().toString().toLowerCase().contains("rebuild"));
        // Anything else stays unknown: another description, an NbtIo frame alone, or the GZIP text outside the exception.
        assertNotEquals("crash.world.data-file-corrupt", runWithException("Saving NBT data", gzip).ruleId());
        assertNotEquals("crash.world.data-file-corrupt", runWithException("Ticking player", gzip).ruleId());
        assertNotEquals("crash.world.data-file-corrupt", run("Loading NBT data", frame).ruleId());
        assertNotEquals("crash.world.data-file-corrupt", run(null, frame).ruleId());
        String http = gzip + "\n\tat java.base/java.util.zip.GZIPInputStream.readHeader(GZIPInputStream.java:166)\n"
                + "\tat java.net.http/jdk.internal.net.http.HttpClientImpl.send(HttpClientImpl.java:100)";
        assertNotEquals("crash.world.data-file-corrupt", run("Saving NBT data", http).ruleId());
        assertNotEquals("crash.world.data-file-corrupt", runWithException("Saving NBT data", http).ruleId());
        // The ZLIB end-of-stream of a damaged chunk still is a region file.
        String zlib = "java.io.EOFException: Unexpected end of ZLIB input stream\n\tat net.minecraft.nbt.NbtIo.readCompressed(NbtIo.java:40)";
        assertEquals("crash.world.nbt-corrupt", run("Loading NBT data", zlib).ruleId());
    }

    @Test
    void unboundVanillaValueIsNotBlamedOnAModLoadError() {
        // Round 1 (M4): a minecraft: value is not "the mod named in the line".
        assertNotEquals("crash.mod.intdyn-unbound", run(null,
                "java.lang.IllegalStateException: Trying to access unbound value: ResourceKey[minecraft:item / minecraft:stone]").ruleId());
    }

    private static CrashClassifier.Classified heap(String memoryLine) {
        JsonObject c = new JsonObject();
        c.addProperty("description", "Exception in server tick loop");
        c.addProperty("exception", "java.lang.OutOfMemoryError: Java heap space");
        if (memoryLine != null) {
            c.addProperty("memory_line", memoryLine);
        }
        return CrashClassifier.classifyFull(c, new CrashClassifier.ClassifyContext(new JsonArray(), MixinConfigIndex.empty(), false));
    }

    @Test
    void heapCrashWithRoomLeftDoesNotSayRaiseXmx() {
        String hints = heap("512 MB / 1024 MB up to 8192 MB").classification().fixHints().toString();
        org.junit.jupiter.api.Assertions.assertTrue(hints.contains("about 512 MB of 8192 MB heap in use"), hints);
        org.junit.jupiter.api.Assertions.assertTrue(hints.contains("latest.log"), hints);
        assertEquals(false, hints.toLowerCase().contains("not full"));
        assertEquals(false, hints.contains("Increase Java heap"));
    }

    @Test
    void heapCrashNearTheLimitKeepsTheRaiseAdvice() {
        assertEquals(true, heap("8000 MB / 8192 MB up to 8192 MB").classification().fixHints().toString().contains("Increase Java heap"));
        assertEquals(true, heap(null).classification().fixHints().toString().contains("Increase Java heap"));
        // The real report shape: bytes with the readable figure in brackets.
        String real = "1342177280 bytes (1280 MiB) / 21474836480 bytes (20480 MiB) up to 21474836480 bytes (20480 MiB)";
        assertEquals(true, heap(real).classification().fixHints().toString().contains("about 1280 MiB of 20480 MiB"));
    }

    private static CrashNarrator.Narrative narrated(String description, String text) {
        JsonObject c = new JsonObject();
        c.addProperty("description", description);
        c.addProperty("failure_message", text);
        c.addProperty("log_excerpt", text);
        return CrashNarrator.narrate(c, new JsonArray());
    }

    @Test
    void narratorSaysWhatOnlyTheRuleProves() {
        CrashNarrator.Narrative dup = narrated("Mod loading failures have occurred",
                "java.lang.IllegalStateException: Adding duplicate key 'ResourceKey[create:display_source / create:time_of_day]' to registry");
        org.junit.jupiter.api.Assertions.assertTrue(dup.plainEnglish().startsWith("A registry key was registered twice."), dup.plainEnglish());
        assertEquals("low", dup.confidence());
        CrashNarrator.Narrative unb = narrated("Mod loading failures have occurred",
                "java.lang.IllegalStateException: Trying to access unbound value: ResourceKey[minecraft:item / someaddon:thing]");
        org.junit.jupiter.api.Assertions.assertTrue(unb.plainEnglish().startsWith("A registry value was used before it was registered."), unb.plainEnglish());
        // Any other row keeps the old wording.
        org.junit.jupiter.api.Assertions.assertTrue(narrated("x", "nothing known").plainEnglish().startsWith("We could not determine"));
        JsonObject g = new JsonObject();
        g.addProperty("description", "Loading NBT data");
        g.addProperty("exception", "java.util.zip.ZipException: Not in GZIP format");
        CrashNarrator.Narrative gz = CrashNarrator.narrate(g, new JsonArray());
        org.junit.jupiter.api.Assertions.assertTrue(gz.plainEnglish().startsWith("A compressed data file"), gz.plainEnglish());
        org.junit.jupiter.api.Assertions.assertFalse(narrated("Saving NBT data",
                "java.util.zip.ZipException: Not in GZIP format").plainEnglish().startsWith("A compressed data file"));
    }
}
