package dev.mcstatus.watchtower.core.ops;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What is specific to the file adapter. */
class JsonOpsStoreTest {

    @TempDir
    Path temp;

    Path ops;
    Path state;

    @BeforeEach
    void paths() {
        ops = temp.resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        state = temp.resolve(WatchtowerFiles.STATE_FILENAME);
    }

    @Test
    void fileIsPrettyPrintedWithOneTrailingPlatformSeparator() throws Exception {
        JsonOpsStore store = new JsonOpsStore(ops, state);
        JsonObject saved = store.save(s -> {
            JsonObject section = new JsonObject();
            section.addProperty("x", 1);
            JsonArray list = new JsonArray();
            list.add("a");
            list.add(2);
            section.add("list", list);
            s.document().add("section", section);
        });
        String expected = new GsonBuilder().setPrettyPrinting().create().toJson(saved) + System.lineSeparator();
        assertEquals(expected, Files.readString(ops, StandardCharsets.UTF_8));
    }

    @Test
    void noTempFileIsLeftBehind() throws Exception {
        new JsonOpsStore(ops, state).save(s -> s.document().addProperty("x", 1));
        assertTrue(Files.exists(ops));
        assertFalse(Files.exists(temp.resolve("ops-cache.json.tmp")));
    }

    @Test
    void missingFileReadsAsEmpty() throws Exception {
        JsonObject expected = new JsonObject();
        expected.addProperty("schema_version", 3);
        assertEquals(expected, new JsonOpsStore(ops, state).readDocument());
    }

    @Test
    void corruptFileReadsAsEmptyAndNextSaveReplacesIt() throws Exception {
        Files.writeString(ops, "{\"crashes\": {", StandardCharsets.UTF_8);
        JsonOpsStore store = new JsonOpsStore(ops, state);
        assertEquals(OpsCacheReader.empty(), store.readDocument());

        store.save(s -> s.document().addProperty("x", 1));
        JsonObject parsed = JsonParser.parseString(Files.readString(ops, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(1, parsed.get("x").getAsInt());
        assertFalse(parsed.has("crashes"));
    }

    @Test
    void fileWithoutSchemaVersionGetsItAppended() throws Exception {
        Files.writeString(ops, "{\"a\":1}", StandardCharsets.UTF_8);
        List<String> keys = new ArrayList<>(new JsonOpsStore(ops, state).readDocument().keySet());
        assertEquals(List.of("a", "schema_version"), keys);
    }

    @Test
    void bumpWritesTheStateFile() throws Exception {
        Files.writeString(state, "{\"other_key\":\"keep me\"}", StandardCharsets.UTF_8);
        int[] bumped = new int[1];
        new JsonOpsStore(ops, state).save(s -> bumped[0] = s.bumpSeq());
        assertEquals(1, bumped[0]);
        JsonObject stateDoc = StateManager.loadStateObject(state);
        assertEquals(1, stateDoc.get("ops_cache_seq").getAsInt());
        assertEquals("keep me", stateDoc.get("other_key").getAsString());
    }

    @Test
    void nullStatePathIsUnsequenced() throws Exception {
        JsonOpsStore store = new JsonOpsStore(ops, null);
        boolean[] sequenced = {true};
        store.save(s -> sequenced[0] = s.sequenced());
        assertFalse(sequenced[0]);
        assertThrows(IllegalStateException.class, () -> store.save(OpsSave::bumpSeq));
    }

    @Test
    void nullOpsPathReadsEmptyAndWritesNothing() throws Exception {
        // The state path points into the temp directory, so the store could create files there.
        // A body that does not bump must leave the directory empty: no ops file, no .tmp, no state file.
        JsonOpsStore store = new JsonOpsStore(null, state);
        assertEquals(OpsCacheReader.empty(), store.readDocument());
        JsonObject saved = store.save(s -> s.document().addProperty("x", 1));
        assertEquals(1, saved.get("x").getAsInt());
        assertEquals(OpsCacheReader.empty(), store.readDocument());
        try (Stream<Path> files = Files.list(temp)) {
            assertEquals(0, files.count());
        }
        assertFalse(Files.exists(state));
        assertFalse(Files.exists(ops));
    }

    @Test
    void twoInstancesForOnePathDoNotLoseUpdates() throws Exception {
        JsonOpsStore first = new JsonOpsStore(ops, state);
        JsonOpsStore second = new JsonOpsStore(ops, state);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final int thread = t;
                final JsonOpsStore store = t < 4 ? first : second;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 25; i++) {
                        final int n = i;
                        store.save(s -> {
                            s.bumpSeq();
                            s.document().addProperty("k-" + thread + "-" + n, n);
                        });
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS); // rethrows anything a worker threw
            }
        } finally {
            pool.shutdownNow();
        }
        JsonObject read = first.readDocument();
        int found = 0;
        for (String key : read.keySet()) {
            if (key.startsWith("k-")) {
                found++;
            }
        }
        assertEquals(200, found);
        assertEquals(200, StateManager.loadStateObject(state).get("ops_cache_seq").getAsInt());
    }

    @Test
    void existingPathFormAndStoreSeeEachOther() throws Exception {
        JsonObject block = new JsonObject();
        block.addProperty("x", 1);
        OpsCacheWriter.applyDiskJump(ops, state, block);

        JsonObject read = new JsonOpsStore(ops, state).readDocument();
        assertTrue(read.has("disk_jump"));
        assertEquals(1, StateManager.loadStateObject(state).get("ops_cache_seq").getAsInt());
    }

    private List<String> brokenCopies() throws Exception {
        try (Stream<Path> s = Files.list(temp)) {
            return s.map(p -> p.getFileName().toString()).filter(n -> n.matches("ops-cache\\.broken-.+\\.json")).toList();
        }
    }

    private String drainedWarnings() {
        JsonObject staging = new JsonObject();
        CollectionWarnings.drainInto(staging);
        return staging.has("collection_warnings") ? staging.get("collection_warnings").toString() : "";
    }

    @Test
    void corruptOpsCacheIsMovedAsideNotOverwritten() throws Exception {
        CollectionWarnings.drainInto(new JsonObject());
        Files.writeString(ops, "{not json", StandardCharsets.UTF_8);
        new JsonOpsStore(ops, state).save(s -> s.document().addProperty("x", 1));
        List<String> kept = brokenCopies();
        assertEquals(1, kept.size(), kept.toString());
        assertEquals("{not json", Files.readString(temp.resolve(kept.get(0)), StandardCharsets.UTF_8));
        JsonObject parsed = JsonParser.parseString(Files.readString(ops, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(1, parsed.get("x").getAsInt());
        assertTrue(drainedWarnings().contains("ops-cache.json could not be read"));
    }

    @Test
    void unmovedCorruptFileIsNeverWritten() throws Exception {
        CollectionWarnings.drainInto(new JsonObject());
        String bad = "{not json";
        Files.writeString(ops, bad, StandardCharsets.UTF_8);
        OpsCacheReader.Mover real = OpsCacheReader.mover;
        OpsCacheReader.mover = (from, to) -> {
            throw new java.io.IOException("locked");
        };
        try {
            assertThrows(java.io.IOException.class,
                    () -> new JsonOpsStore(ops, state).save(s -> s.document().addProperty("x", 1)));
        } finally {
            OpsCacheReader.mover = real;
        }
        assertEquals(bad, Files.readString(ops, StandardCharsets.UTF_8));
        assertTrue(drainedWarnings().contains("could not be moved aside"));
        Files.writeString(ops, "{\"b\":2}", StandardCharsets.UTF_8);
        new JsonOpsStore(ops, state).save(s -> s.document().addProperty("x", 1));
        assertEquals(1, JsonParser.parseString(Files.readString(ops, StandardCharsets.UTF_8)).getAsJsonObject().get("x").getAsInt());
    }

    @Test
    void blankOpsCacheIsNotMoved() throws Exception {
        Files.writeString(ops, "  \n", StandardCharsets.UTF_8);
        new JsonOpsStore(ops, state).save(s -> s.document().addProperty("x", 1));
        assertEquals(0, brokenCopies().size());
        assertEquals(1, JsonParser.parseString(Files.readString(ops, StandardCharsets.UTF_8)).getAsJsonObject().get("x").getAsInt());
    }

    @Test
    void readOnlyLoadLeavesTheFile() throws Exception {
        Files.writeString(ops, "{not json", StandardCharsets.UTF_8);
        assertEquals(OpsCacheReader.empty(), OpsCacheReader.load(ops));
        assertEquals("{not json", Files.readString(ops, StandardCharsets.UTF_8));
        assertEquals(0, brokenCopies().size());
    }

    @Test
    void aSecondQuarantineInTheSameMillisecondGetsASuffix() throws Exception {
        java.time.Clock real = OpsCacheReader.clock;
        OpsCacheReader.clock = java.time.Clock.fixed(java.time.Instant.parse("2026-11-22T10:00:00Z"), java.time.ZoneOffset.UTC);
        try {
            Files.writeString(ops, "{first", StandardCharsets.UTF_8);
            new JsonOpsStore(ops, state).save(s -> s.document().addProperty("x", 1));
            Files.writeString(ops, "{second", StandardCharsets.UTF_8);
            new JsonOpsStore(ops, state).save(s -> s.document().addProperty("x", 2));
        } finally {
            OpsCacheReader.clock = real;
        }
        List<String> kept = brokenCopies();
        assertEquals(2, kept.size(), kept.toString());
        String plain = kept.stream().filter(n -> !n.endsWith("-2.json")).findFirst().orElseThrow();
        String suffixed = kept.stream().filter(n -> n.endsWith("-2.json")).findFirst().orElseThrow();
        assertEquals("{first", Files.readString(temp.resolve(plain), StandardCharsets.UTF_8), "the older copy is not replaced");
        assertEquals("{second", Files.readString(temp.resolve(suffixed), StandardCharsets.UTF_8));
    }

    @Test
    void aKeptDamagedCopyIsStillNamedAfterTheNextGoodSave() throws Exception {
        drainedWarnings();
        Files.writeString(temp.resolve("ops-cache.broken-20260101-000000000.json"), "{old", StandardCharsets.UTF_8);
        new JsonOpsStore(ops, state).save(s -> s.document().addProperty("x", 1));
        String warnings = drainedWarnings();
        assertTrue(warnings.contains("ops-cache.broken-20260101-000000000.json"), warnings);
    }

    @Test
    void aCacheWithAnInvalidByteIsMovedAsideAndNamedInAWarning() throws Exception {
        drainedWarnings();
        Files.write(ops, new byte[] {'{', '"', 'a', '"', ':', '"', (byte) 0xC3, '"', '}'});
        new JsonOpsStore(ops, state).save(s -> s.document().addProperty("x", 1));
        assertEquals(1, brokenCopies().size(), brokenCopies().toString());
        assertTrue(drainedWarnings().contains("ops-cache.json"));
        assertEquals(1, new JsonOpsStore(ops, state).readDocument().get("x").getAsInt());
    }
}
