package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkWritePressureAnalyzerTest {

    @Test
    void pregenOutrunningDiskAfterSustained() throws Exception {
        JsonObject fixture = load("pregen-outrunning-disk.json");
        JsonObject signals = fixture.getAsJsonObject("signals");
        JsonObject block = emptyWpBlock();
        JsonObject prev = new JsonObject();
        for (int i = 0; i < 2; i++) {
            ChunkWritePressureAnalyzer.enrich(block, signals, prev, 50);
            prev = wrapWp(block);
            assertFalse(hasKind(block, ChunkWritePressureAnalyzer.KIND_PREGEN_DISK),
                    "scan " + (i + 1) + " should not emit yet");
        }
        ChunkWritePressureAnalyzer.enrich(block, signals, prev, 50);
        assertTrue(hasKind(block, ChunkWritePressureAnalyzer.KIND_PREGEN_DISK));
        assertTrue(block.has("meters"));
        assertTrue(block.getAsJsonObject("meters").get("pregen_active").getAsBoolean());
    }

    /** R11 final M5: a missing world limit falls back to its shipped number; it does not switch the check off. */
    @Test
    void missingWorldLimitsFallBackToTheShippedNumbers() throws Exception {
        JsonObject fixture = load("pregen-outrunning-disk.json");
        JsonObject signals = fixture.getAsJsonObject("signals");
        LimitResolver none = WorldPressureAnalyzerTest.noWorldLimits();
        JsonObject block = emptyWpBlock();
        JsonObject prev = new JsonObject();
        for (int i = 0; i < 3; i++) {
            ChunkWritePressureAnalyzer.enrich(block, signals, prev, 50, none);
            prev = wrapWp(block);
        }
        assertTrue(hasKind(block, ChunkWritePressureAnalyzer.KIND_PREGEN_DISK));
    }

    @Test
    void saveBacklogWithoutPregen() throws Exception {
        JsonObject fixture = load("chunk-save-backlog.json");
        JsonObject signals = fixture.getAsJsonObject("signals");
        JsonObject block = emptyWpBlock();
        JsonObject prev = new JsonObject();
        for (int i = 0; i < 2; i++) {
            ChunkWritePressureAnalyzer.enrich(block, signals, prev, 50);
            prev = wrapWp(block);
            assertFalse(hasKind(block, ChunkWritePressureAnalyzer.KIND_SAVE_BACKLOG));
        }
        ChunkWritePressureAnalyzer.enrich(block, signals, prev, 50);
        assertTrue(hasKind(block, ChunkWritePressureAnalyzer.KIND_SAVE_BACKLOG));
        assertFalse(hasKind(block, ChunkWritePressureAnalyzer.KIND_PREGEN_DISK));
    }

    @Test
    void heavyGenRequiresPlayersAndGrowth() throws Exception {
        JsonObject fixture = load("heavy-chunk-gen-players.json");
        JsonObject signals = fixture.getAsJsonObject("signals").deepCopy();
        long base = fixture.get("prev_loaded_chunks").getAsLong();
        JsonObject block = emptyWpBlock();
        JsonObject prev = new JsonObject();
        JsonObject prevWp = new JsonObject();
        JsonObject meters = new JsonObject();
        meters.addProperty("prev_loaded_chunks", base);
        prevWp.add("meters", meters);
        prev.add("world_pressure", prevWp);

        for (int i = 0; i < 2; i++) {
            long chunks = base + 50L * (i + 1);
            setLoadedChunks(signals, chunks);
            ChunkWritePressureAnalyzer.enrich(block, signals, prev, 50);
            prev = wrapWp(block);
            assertFalse(hasKind(block, ChunkWritePressureAnalyzer.KIND_HEAVY_GEN),
                    "scan " + (i + 1) + " should not emit yet");
        }
        setLoadedChunks(signals, base + 150);
        ChunkWritePressureAnalyzer.enrich(block, signals, prev, 50);
        assertTrue(hasKind(block, ChunkWritePressureAnalyzer.KIND_HEAVY_GEN));
        assertFalse(hasKind(block, ChunkWritePressureAnalyzer.KIND_SAVE_BACKLOG));
    }

    @Test
    void quietDoesNotEmitButFillsMeters() throws Exception {
        JsonObject fixture = load("chunk-write-quiet.json");
        JsonObject signals = fixture.getAsJsonObject("signals");
        JsonObject block = emptyWpBlock();
        JsonObject prev = new JsonObject();
        JsonObject prevWp = new JsonObject();
        JsonObject meters = new JsonObject();
        meters.addProperty("prev_loaded_chunks", fixture.get("prev_loaded_chunks").getAsLong());
        prevWp.add("meters", meters);
        prev.add("world_pressure", prevWp);

        for (int i = 0; i < 3; i++) {
            ChunkWritePressureAnalyzer.enrich(block, signals, prev, 50);
            prev = wrapWp(block);
        }
        assertFalse(hasKind(block, ChunkWritePressureAnalyzer.KIND_PREGEN_DISK));
        assertFalse(hasKind(block, ChunkWritePressureAnalyzer.KIND_SAVE_BACKLOG));
        assertFalse(hasKind(block, ChunkWritePressureAnalyzer.KIND_HEAVY_GEN));
        assertTrue(block.has("meters"));
        assertFalse(block.getAsJsonObject("meters").get("pregen_active").getAsBoolean());
    }

    /** R15b T17 (D7): chunk-write classifiers carry no severity either; the world rules own it. */
    @Test
    void classifierHasNoSeverity() throws Exception {
        for (String name : new String[] {"pregen-outrunning-disk.json", "chunk-save-backlog.json"}) {
            JsonObject signals = load(name).getAsJsonObject("signals");
            JsonObject block = emptyWpBlock();
            JsonObject prev = new JsonObject();
            for (int i = 0; i < 3; i++) {
                ChunkWritePressureAnalyzer.enrich(block, signals, prev, 50);
                prev = wrapWp(block);
            }
            JsonArray classifiers = block.getAsJsonArray("classifiers");
            assertTrue(classifiers.size() >= 1, name + " must raise a classifier");
            for (JsonElement el : classifiers) {
                assertFalse(el.getAsJsonObject().has("severity"), name + " still has severity: " + el);
            }
        }
    }

    /** R15b T17 (D1): the three headlines are the rule titles, read from the book. The bytes do not change. */
    @Test
    void headlinesComeFromRuleTitles() throws Exception {
        // Lane 4 made the rule titles unique by adding a short qualifier; the headline is the rule title.
        assertEquals("Pregen is outrunning the disk (writes slow)", ChunkWritePressureAnalyzer.headline(
                ChunkWritePressureAnalyzer.KIND_PREGEN_DISK));
        assertEquals("Chunk save backlog (writes slow)", ChunkWritePressureAnalyzer.headline(
                ChunkWritePressureAnalyzer.KIND_SAVE_BACKLOG));
        assertEquals("Heavy chunk generation while players are online", ChunkWritePressureAnalyzer.headline(
                ChunkWritePressureAnalyzer.KIND_HEAVY_GEN));
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/core/analyze/ChunkWritePressureAnalyzer.java");
        if (!Files.isRegularFile(src)) {
            src = Path.of("watchtower-core").resolve(src);
        }
        String code = Files.readString(src);
        for (String sentence : new String[] {"Pregen is outrunning the disk", "Chunk save backlog",
                "Heavy chunk generation while players are online"}) {
            assertFalse(code.contains("\"" + sentence + "\""), "Java still holds the sentence: " + sentence);
        }
    }

    @Test
    void neverBlamesModInCopy() throws Exception {
        JsonObject fixture = load("pregen-outrunning-disk.json");
        JsonObject signals = fixture.getAsJsonObject("signals");
        JsonObject block = emptyWpBlock();
        JsonObject prev = new JsonObject();
        for (int i = 0; i < 3; i++) {
            ChunkWritePressureAnalyzer.enrich(block, signals, prev, 50);
            prev = wrapWp(block);
        }
        JsonArray classifiers = block.getAsJsonArray("classifiers");
        for (JsonElement el : classifiers) {
            JsonObject c = el.getAsJsonObject();
            String blob = (str(c, "headline") + " " + str(c, "detail") + " " + c.get("next_steps"))
                    .toLowerCase(Locale.ROOT);
            assertFalse(blob.contains("create-"), "should not invent mod blame");
            assertFalse(blob.contains("modid:"), "should not invent mod blame");
        }
    }

    private static JsonObject emptyWpBlock() {
        JsonObject block = new JsonObject();
        block.add("classifiers", new JsonArray());
        block.add("streaks", new JsonObject());
        return block;
    }

    private static JsonObject wrapWp(JsonObject block) {
        JsonObject root = new JsonObject();
        root.add("world_pressure", block.deepCopy());
        return root;
    }

    private static boolean hasKind(JsonObject block, String kind) {
        if (!block.has("classifiers") || !block.get("classifiers").isJsonArray()) {
            return false;
        }
        for (JsonElement el : block.getAsJsonArray("classifiers")) {
            if (el.isJsonObject() && kind.equals(str(el.getAsJsonObject(), "kind"))) {
                return true;
            }
        }
        return false;
    }

    private static void setLoadedChunks(JsonObject signals, long chunks) {
        JsonObject census = signals.getAsJsonObject("census");
        JsonArray dims = census.getAsJsonArray("dimensions");
        dims.get(0).getAsJsonObject().addProperty("loaded_chunks", chunks);
    }

    private static String str(JsonObject o, String k) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) {
            return "";
        }
        try {
            return o.get(k).getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static JsonObject load(String name) throws Exception {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path p : new Path[] {
                cwd.resolve("samples/fixtures/world-pressure").resolve(name),
                cwd.resolve("../samples/fixtures/world-pressure").resolve(name),
                cwd.resolve("../../samples/fixtures/world-pressure").resolve(name)
        }) {
            if (Files.isRegularFile(p)) {
                return JsonParser.parseString(Files.readString(p)).getAsJsonObject();
            }
        }
        throw new IllegalStateException("missing fixture world-pressure/" + name);
    }
}
