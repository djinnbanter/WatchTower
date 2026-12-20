package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R50 T4e (D8, D21): {@link StateManager#batch} reads once, applies every edit, writes once, under one lock. */
class StateManagerBatchTest {

    @TempDir
    Path dir;

    private Path bound;

    @AfterEach
    void unbind() {
        if (bound != null) {
            StateStores.unbind(bound);
        }
    }

    /** Counts reads and writes and keeps the document in memory. */
    private static final class CountingStore implements StateStore {
        final InMemoryStateStore inner = new InMemoryStateStore();
        final AtomicInteger reads = new AtomicInteger();
        final AtomicInteger writes = new AtomicInteger();

        @Override
        public JsonObject read() throws IOException {
            reads.incrementAndGet();
            return inner.read();
        }

        @Override
        public void write(JsonObject state) throws IOException {
            writes.incrementAndGet();
            inner.write(state);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    @Test
    void oneWritePerBatch() throws Exception {
        Path state = dir.resolve(".watchtower-state.json");
        CountingStore store = new CountingStore();
        StateStores.bind(state, store);
        bound = state;

        StateManager.batch(state, e -> {
            e.setLagBreachStreak(0);
            e.setLagHealthyStreak(0);
            e.setLastLagIncidentAt(1234L);
            e.updateCrashMtimeIndex(Map.of("a.txt", 5L));
        });

        assertEquals(1, store.reads.get(), "one read for the whole batch");
        assertEquals(1, store.writes.get(), "one write for the whole batch");
        JsonObject doc = store.inner.read();
        assertEquals(0, doc.get("lag_breach_streak").getAsInt());
        assertEquals(0, doc.get("lag_healthy_streak").getAsInt());
        assertEquals(1234L, doc.get("last_lag_incident_at").getAsLong());
        assertEquals(5L, doc.getAsJsonObject("crash_mtime_index").get("a.txt").getAsLong());
    }

    @Test
    void jsonBatchKeepsEveryEditAndOtherKeys() throws Exception {
        Path state = dir.resolve(".watchtower-state.json");
        JsonObject start = new JsonObject();
        start.addProperty("keep", "me");
        StateFile.write(state, start);

        StateManager.batch(state, e -> {
            e.setLagBreachStreak(3);
            e.setLagHealthyStreak(2);
        });

        JsonObject doc = StateFile.load(state);
        assertEquals("me", doc.get("keep").getAsString());
        assertEquals(3, StateManager.getLagBreachStreak(state));
        assertEquals(2, StateManager.getLagHealthyStreak(state));
    }

    @Test
    void batchOffsetEditsMatchTheSingleSetters() throws Exception {
        Path viaBatch = dir.resolve("a").resolve("state.json");
        Path viaSetters = dir.resolve("b").resolve("state.json");
        JsonObject offset = new JsonObject();
        offset.addProperty("pos", 77L);
        offset.addProperty("file", "latest.log");
        JsonObject patch = new JsonObject();
        patch.addProperty("pid", 42);
        patch.add("gone", com.google.gson.JsonNull.INSTANCE);

        StateManager.updateExternalKillSession(viaSetters, seed("gone", "x"));
        StateManager.updateExternalKillSession(viaBatch, seed("gone", "x"));
        StateManager.updateOpsLogOffset(viaSetters, offset);
        StateManager.setLastTickLagEventAt(viaSetters, 99L);
        StateManager.updateExternalKillSession(viaSetters, patch);

        StateManager.batch(viaBatch, e -> {
            e.updateOpsLogOffset(offset);
            e.setLastTickLagEventAt(99L);
            e.updateExternalKillSession(patch);
        });

        assertEquals(StateFile.load(viaSetters), StateFile.load(viaBatch));
    }

    private static JsonObject seed(String key, String value) {
        JsonObject o = new JsonObject();
        o.addProperty(key, value);
        return o;
    }

    @Test
    void batchWaitsForTheCrossProcessLockAndDoesNotLockTwice() throws Exception {
        Path state = dir.resolve(".watchtower-state.json");
        CompletableFuture<Void> run;
        try (SafeFiles.Lock held = SafeFiles.lock(state, Duration.ofSeconds(1))) {
            run = CompletableFuture.runAsync(() -> {
                try {
                    StateManager.batch(state, e -> e.setLagBreachStreak(4));
                } catch (IOException ex) {
                    throw new RuntimeException(ex);
                }
            });
            assertThrows(TimeoutException.class, () -> run.get(700, TimeUnit.MILLISECONDS));
            assertFalse(Files.exists(state), "nothing is written while another holder has the lock");
        }
        // Once released the whole cycle finishes well inside the 10 s lock wait: it never waits on its own lock.
        long start = System.nanoTime();
        run.get(5, TimeUnit.SECONDS);
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 5000);
        assertEquals(4, StateManager.getLagBreachStreak(state));
    }

    @Test
    void anEditThatThrowsWritesNothing() throws Exception {
        Path state = dir.resolve(".watchtower-state.json");
        JsonObject start = new JsonObject();
        start.addProperty("lag_breach_streak", 1);
        StateFile.write(state, start);
        assertThrows(IllegalStateException.class, () -> StateManager.batch(state, e -> {
            e.setLagBreachStreak(9);
            throw new IllegalStateException("boom");
        }));
        assertEquals(1, StateManager.getLagBreachStreak(state));
    }

    @Test
    void documentReturnsTheLoadedState() throws Exception {
        Path state = dir.resolve(".watchtower-state.json");
        JsonObject start = new JsonObject();
        start.addProperty("a", 1);
        StateFile.write(state, start);

        StateManager.batch(state, e -> {
            assertEquals(1, e.document().get("a").getAsInt());
            e.document().addProperty("b", 2);
        });

        JsonObject doc = StateFile.load(state);
        assertEquals(1, doc.get("a").getAsInt());
        assertEquals(2, doc.get("b").getAsInt());
    }

    @Test
    void stateWritersAndOpsWriterDoNotDeadlock() throws Exception {
        Path cache = dir.resolve("ops-cache.json");
        Path state = dir.resolve(".watchtower-state.json");
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        java.util.concurrent.ConcurrentLinkedQueue<String> acked = new java.util.concurrent.ConcurrentLinkedQueue<>();
        long end = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        java.util.List<java.util.concurrent.Future<?>> runs = new java.util.ArrayList<>();
        for (int t = 0; t < 2; t++) {
            final int id = t;
            runs.add(pool.submit(() -> {
                int i = 0;
                while (System.nanoTime() < end) {
                    String file = "crash-" + id + "-" + (i++) + ".txt";
                    CrashReviewState.acknowledgeCrash(state, file,
                            java.time.Instant.parse("2026-10-11T12:00:00Z"), "dashboard", null, null);
                    acked.add(file);
                }
                return null;
            }));
        }
        for (int t = 0; t < 2; t++) {
            runs.add(pool.submit(() -> {
                while (System.nanoTime() < end) {
                    dev.mcstatus.watchtower.core.ops.OpsCacheWriter.applyRunningMods(
                            cache, state, new com.google.gson.JsonArray());
                }
                return null;
            }));
        }
        for (java.util.concurrent.Future<?> run : runs) {
            run.get(30, TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        assertTrue(Files.readString(cache).startsWith("{"));
        JsonObject acks = StateFile.load(state).getAsJsonObject("acknowledged_crashes");
        for (String file : acked) {
            assertTrue(acks.has(file), "ack kept: " + file);
        }
    }

    @Test
    void liveOpsCacheWriterWaitsForTheCrossProcessLock() throws Exception {
        Path cache = dir.resolve("ops-cache.json");
        JsonObject doc = new JsonObject();
        doc.addProperty("k", 1);
        CompletableFuture<Void> write;
        try (SafeFiles.Lock held = SafeFiles.lock(cache, Duration.ofSeconds(1))) {
            write = CompletableFuture.runAsync(() -> {
                try {
                    dev.mcstatus.watchtower.core.ops.OpsCacheWriter.writeAtomic(cache, doc);
                } catch (IOException ex) {
                    throw new RuntimeException(ex);
                }
            });
            assertThrows(TimeoutException.class, () -> write.get(700, TimeUnit.MILLISECONDS));
            assertFalse(Files.exists(cache), "nothing is written while another holder has the lock");
        }
        write.get(5, TimeUnit.SECONDS);
        assertTrue(Files.readString(cache).contains("\"k\": 1"));
    }

    @Test
    void skipWriteLeavesTheFileAndItsTimeAlone() throws Exception {
        Path statePath = dir.resolve("skip").resolve("state.json");
        StateManager.batch(statePath, e -> e.document().addProperty("k", 1));
        java.nio.file.attribute.FileTime old = java.nio.file.attribute.FileTime.fromMillis(946_684_800_000L);
        Files.setLastModifiedTime(statePath, old);
        String before = Files.readString(statePath);
        StateManager.batch(statePath, e -> {
            e.document().addProperty("k", 2);
            e.skipWrite();
        });
        assertEquals(old, Files.getLastModifiedTime(statePath), "a skipped batch does not touch the file");
        assertEquals(before, Files.readString(statePath));
    }

    @Test
    void skipWriteOnAMissingFileMakesNoFile() throws Exception {
        Path statePath = dir.resolve("skipnew").resolve("state.json");
        StateManager.batch(statePath, e -> e.skipWrite());
        assertFalse(Files.exists(statePath));
    }
}
