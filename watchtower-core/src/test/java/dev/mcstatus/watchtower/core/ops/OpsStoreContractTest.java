package dev.mcstatus.watchtower.core.ops;


import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rules every {@link OpsStore} adapter must keep. Each test runs once per adapter. */
class OpsStoreContractTest {

    record Adapter(String name, OpsStore store, IntSupplier seq) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static final List<Path> TEMP_DIRS = new ArrayList<>();

    @AfterAll
    static void deleteTempDirs() {
        synchronized (TEMP_DIRS) {
            for (Path dir : TEMP_DIRS) {
                if (!Files.exists(dir)) {
                    continue;
                }
                try (Stream<Path> walk = Files.walk(dir)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // A file Windows will not release must not fail the class; the OS clears temp later.
                        }
                    });
                } catch (IOException ignored) {
                    // Same: clean-up is best effort.
                }
            }
            TEMP_DIRS.clear();
        }
    }

    /** Each call builds both adapters on fresh state, so no test shares anything with another. */
    static Stream<Adapter> adapters() throws IOException {
        Path dir = Files.createTempDirectory("ops-store-contract");
        synchronized (TEMP_DIRS) {
            TEMP_DIRS.add(dir);
        }
        Path ops = dir.resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        Path state = dir.resolve(WatchtowerFiles.STATE_FILENAME);
        Adapter json = new Adapter("json", new JsonOpsStore(ops, state), () -> {
            try {
                if (!Files.exists(state)) {
                    return 0;
                }
                JsonObject s = StateManager.loadStateObject(state);
                return s.has("ops_cache_seq") ? s.get("ops_cache_seq").getAsInt() : 0;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        InMemoryOpsStore mem = new InMemoryOpsStore();
        Adapter memory = new Adapter("in-memory", mem, mem::seq);
        return Stream.of(json, memory, sqliteAdapter(dir));
    }

    private static final List<SqliteWriter> WRITERS = new ArrayList<>();

    @AfterAll
    static void closeWriters() throws Exception {
        synchronized (WRITERS) {
            for (SqliteWriter w : WRITERS) {
                try {
                    StorageTestHooks.closeWriter(w);
                } catch (Exception ignored) {
                    // One writer that will not close must not leak the rest.
                }
            }
            WRITERS.clear();
        }
    }

    private static Adapter sqliteAdapter(Path dir) throws IOException {
        try {
            Connection c = SqliteTestSupport.openFile(dir.resolve("ops.db"));
            SqliteSchema.createVersion1(c);
            SqliteWriter w = new SqliteWriter(c, SqliteTestSupport.loadRealDriver());
            w.start();
            synchronized (WRITERS) {
                WRITERS.add(w);
            }
            Path state = dir.resolve("sqlite-" + WatchtowerFiles.STATE_FILENAME);
            SqliteOpsStore store = SqliteOpsStore.open(w, state);
            return new Adapter("sqlite", store, () -> {
                try {
                    if (!Files.exists(state)) {
                        return 0;
                    }
                    JsonObject s = StateManager.loadStateObject(state);
                    return s.has("ops_cache_seq") ? s.get("ops_cache_seq").getAsInt() : 0;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    private static List<String> keys(JsonObject o) {
        return new ArrayList<>(o.keySet());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void emptyStoreReadsSchemaVersionOnly(Adapter a) throws IOException {
        JsonObject expected = new JsonObject();
        expected.addProperty("schema_version", 3);
        assertEquals(expected, a.store().readDocument());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void saveThenReadSeesTheChange(Adapter a) throws IOException {
        a.store().save(s -> {
            JsonObject block = new JsonObject();
            block.addProperty("x", 1);
            s.document().add("disk_jump", block);
        });
        JsonObject expected = new JsonObject();
        expected.addProperty("x", 1);
        assertEquals(expected, a.store().readDocument().get("disk_jump"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void saveReturnsTheSavedDocument(Adapter a) throws IOException {
        JsonObject saved = a.store().save(s -> s.document().addProperty("added", "yes"));
        assertTrue(saved.has("added"));
        assertEquals("yes", saved.get("added").getAsString());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void saveReturnsAPrivateCopy(Adapter a) throws IOException {
        JsonObject saved = a.store().save(s -> s.document().addProperty("added", "yes"));
        saved.addProperty("late", true);
        assertFalse(a.store().readDocument().has("late"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void readDocumentReturnsAPrivateCopy(Adapter a) throws IOException {
        a.store().save(s -> s.document().addProperty("added", "yes"));
        JsonObject read = a.store().readDocument();
        read.addProperty("late", true);
        assertFalse(a.store().readDocument().has("late"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void keyOrderIsInsertionOrderAcrossSaves(Adapter a) throws IOException {
        a.store().save(s -> {
            s.document().addProperty("b", 1);
            s.document().addProperty("a", 2);
        });
        a.store().save(s -> {
            s.document().addProperty("c", 3);
            s.document().addProperty("b", 4);
        });
        assertEquals(List.of("schema_version", "b", "a", "c"), keys(a.store().readDocument()));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void unknownSectionOfAnyTypeSurvives(Adapter a) throws IOException {
        JsonObject obj = new JsonObject();
        obj.addProperty("k", "v");
        JsonArray arr = new JsonArray();
        arr.add(1);
        arr.add("two");
        a.store().save(s -> {
            s.document().add("made_up_object", obj);
            s.document().add("made_up_array", arr);
            s.document().addProperty("made_up_string", "text");
            s.document().addProperty("made_up_number", 42);
            s.document().addProperty("made_up_bool", true);
        });
        JsonObject read = a.store().readDocument();
        assertEquals(obj, read.get("made_up_object"));
        assertEquals(arr, read.get("made_up_array"));
        assertEquals("text", read.get("made_up_string").getAsString());
        assertEquals(42, read.get("made_up_number").getAsInt());
        assertTrue(read.get("made_up_bool").getAsBoolean());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void nullMembersAreNotStored(Adapter a) throws IOException {
        JsonObject saved = a.store().save(s -> {
            s.document().add("a", JsonNull.INSTANCE);
            JsonObject section = new JsonObject();
            section.addProperty("keep", 1);
            section.add("b", JsonNull.INSTANCE);
            s.document().add("section", section);
        });
        assertTrue(saved.has("a"));
        assertTrue(saved.getAsJsonObject("section").has("b"));

        JsonObject read = a.store().readDocument();
        assertFalse(read.has("a"));
        assertTrue(read.has("section"));
        assertFalse(read.getAsJsonObject("section").has("b"));
        assertEquals(1, read.getAsJsonObject("section").get("keep").getAsInt());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void bumpSeqAddsOneAndReturnsIt(Adapter a) throws IOException {
        int[] first = new int[1];
        a.store().save(s -> first[0] = s.bumpSeq());
        assertEquals(1, first[0]);
        assertEquals(1, a.seq().getAsInt());

        int[] second = new int[1];
        a.store().save(s -> second[0] = s.bumpSeq());
        assertEquals(2, second[0]);
        assertEquals(2, a.seq().getAsInt());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void saveWithoutBumpLeavesTheCounter(Adapter a) throws IOException {
        a.store().save(s -> s.document().addProperty("x", 1));
        assertEquals(0, a.seq().getAsInt());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void secondBumpInOneSaveThrows(Adapter a) {
        assertThrows(IllegalStateException.class, () -> a.store().save(s -> {
            s.bumpSeq();
            s.bumpSeq();
        }));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void skipWriteLeavesTheStoreUnchanged(Adapter a) throws IOException {
        int before = a.seq().getAsInt();
        JsonObject returned = a.store().save(s -> {
            s.document().addProperty("ghost", 1);
            s.skipWrite();
        });
        assertTrue(returned.has("ghost"));
        assertFalse(a.store().readDocument().has("ghost"));
        assertEquals(before, a.seq().getAsInt());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void skipWriteAfterBumpThrows(Adapter a) {
        assertThrows(IllegalStateException.class, () -> a.store().save(s -> {
            s.bumpSeq();
            s.skipWrite();
        }));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void bumpAfterSkipWriteThrows(Adapter a) throws IOException {
        int before = a.seq().getAsInt();
        JsonObject documentBefore = a.store().readDocument();
        assertThrows(IllegalStateException.class, () -> a.store().save(s -> {
            s.document().addProperty("ghost", 1);
            s.skipWrite();
            s.bumpSeq();
        }));
        assertEquals(before, a.seq().getAsInt());
        assertEquals(documentBefore, a.store().readDocument());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void throwingChangeLeavesTheStoreUnchangedButKeepsTheBump(Adapter a) {
        IOException boom = new IOException("boom");
        IOException thrown = assertThrows(IOException.class, () -> a.store().save(s -> {
            s.bumpSeq();
            s.document().addProperty("ghost", 1);
            throw boom;
        }));
        assertSame(boom, thrown);
        assertDoesNotThrow(() -> assertFalse(a.store().readDocument().has("ghost")));
        assertEquals(1, a.seq().getAsInt());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void readSectionReturnsObjectArrayScalarOrNull(Adapter a) throws IOException {
        JsonObject obj = new JsonObject();
        obj.addProperty("k", "v");
        JsonArray arr = new JsonArray();
        arr.add(1);
        arr.add(2);
        a.store().save(s -> {
            s.document().add("an_object", obj);
            s.document().add("an_array", arr);
            s.document().addProperty("a_number", 7);
        });
        assertEquals(obj, a.store().readSection("an_object"));
        assertEquals(arr, a.store().readSection("an_array"));
        JsonElement number = a.store().readSection("a_number");
        assertEquals(7, number.getAsInt());
        assertNull(a.store().readSection("not_there"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void concurrentSavesDoNotInterleave(Adapter a) throws Exception {
        int threads = 8;
        int perThread = 25;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                final int thread = t;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < perThread; i++) {
                        final int n = i;
                        a.store().save(s -> {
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
        JsonObject read = a.store().readDocument();
        int found = 0;
        for (String key : read.keySet()) {
            if (key.startsWith("k-")) {
                found++;
            }
        }
        assertEquals(200, found);
        assertEquals(200, a.seq().getAsInt());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void readDuringASaveReturnsTheLastSavedDocumentWithoutWaiting(Adapter a) throws Exception {
        a.store().save(s -> s.document().addProperty("a", 1));
        CountDownLatch bodyEntered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> saving = pool.submit(() -> {
                a.store().save(s -> {
                    s.document().addProperty("b", 2);
                    bodyEntered.countDown();
                    try {
                        if (!release.await(30, TimeUnit.SECONDS)) {
                            throw new IOException("release latch was never counted down");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("interrupted while holding the save open", e);
                    }
                });
                return null;
            });
            try {
                assertTrue(bodyEntered.await(10, TimeUnit.SECONDS), "the save body never started");

                JsonObject during = pool.submit(() -> a.store().readDocument()).get(2, TimeUnit.SECONDS);
                assertTrue(during.has("a"));
                assertFalse(during.has("b"));

                JsonElement section = pool.submit(() -> a.store().readSection("a")).get(2, TimeUnit.SECONDS);
                assertEquals(1, section.getAsInt());
            } finally {
                release.countDown();
            }
            saving.get(10, TimeUnit.SECONDS); // rethrows anything the saving thread threw
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertEquals(2, a.store().readDocument().get("b").getAsInt());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void readSectionReturnsAPrivateCopy(Adapter a) throws IOException {
        JsonObject section = new JsonObject();
        section.addProperty("k", "v");
        a.store().save(s -> s.document().add("a_section", section));
        JsonObject read = a.store().readSection("a_section").getAsJsonObject();
        read.addProperty("late", true);
        assertEquals(section, a.store().readSection("a_section"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void flushAndCloseDoNothing(Adapter a) throws IOException {
        a.store().save(s -> s.document().addProperty("x", 1));
        assertDoesNotThrow(() -> a.store().flush());
        assertDoesNotThrow(() -> a.store().close());
        assertEquals(1, a.store().readDocument().get("x").getAsInt());
    }
}
