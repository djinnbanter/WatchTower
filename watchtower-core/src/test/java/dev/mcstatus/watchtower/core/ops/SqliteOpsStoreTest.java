package dev.mcstatus.watchtower.core.ops;


import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.SqliteOpsDao;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageBusyException;
import dev.mcstatus.watchtower.core.util.ServerThread;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteOpsStoreTest {

    @TempDir
    Path dir;

    private SqliteWriter writer;

    private SqliteWriter openWriter() throws Exception {
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        writer = new SqliteWriter(c, SqliteTestSupport.loadRealDriver());
        writer.start();
        return writer;
    }

    @AfterEach
    void closeWriter() throws Exception {
        if (writer != null) {
            StorageTestHooks.closeWriter(writer);
        }
    }

    private SqliteOpsStore open() throws Exception {
        if (writer == null) {
            openWriter();
        }
        return SqliteOpsStore.open(writer, dir.resolve("state.json"));
    }

    private static List<String> keys(JsonObject o) {
        return new ArrayList<>(o.keySet());
    }

    /** Occupies the writer thread until the returned latch is counted down. */
    private CountDownLatch blockWriter() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        writer.submitJob(() -> {
            started.countDown();
            release.await(30, TimeUnit.SECONDS);
            return null;
        });
        assertTrue(started.await(10, TimeUnit.SECONDS));
        return release;
    }

    private static void put(OpsStore store, String key, int value) throws IOException {
        store.save(s -> {
            JsonObject o = new JsonObject();
            o.addProperty("v", value);
            s.document().add(key, o);
        });
    }

    @Test
    void reopenedStoreReadsSameDocument() throws Exception {
        SqliteOpsStore first = open();
        put(first, "zeta", 1);
        put(first, "alpha", 2);
        first.save(s -> s.document().addProperty("scalar", "yes"));
        JsonObject expected = first.readDocument();
        first.close();

        SqliteOpsStore second = open();
        JsonObject read = second.readDocument();
        assertEquals(expected, read);
        assertEquals(keys(expected), keys(read));
    }

    @Test
    void readsNeverTouchDatabase() throws Exception {
        SqliteOpsStore store = open();
        put(store, "a", 1);
        CountDownLatch release = blockWriter();
        try {
            long start = System.nanoTime();
            assertTrue(store.readDocument().has("a"));
            assertEquals(1, store.readSection("a").getAsJsonObject().get("v").getAsInt());
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1000);
        } finally {
            release.countDown();
        }
    }

    @Test
    void failedSaveLeavesMemoryAndDatabaseUnchanged() throws Exception {
        SqliteOpsStore store = open();
        put(store, "a", 1);
        JsonObject before = store.readDocument();
        store.setSubmitTimeoutMs(100);
        CountDownLatch release = blockWriter();
        try {
            StorageBusyException busy = assertThrows(StorageBusyException.class, () -> put(store, "b", 2));
            assertEquals("WatchTower is busy saving. Try again.", busy.getMessage());
        } finally {
            release.countDown();
        }
        writer.submitJob(() -> null).done().get(10, TimeUnit.SECONDS);
        assertEquals(before, store.readDocument());
        assertEquals(before, SqliteOpsStore.open(writer, null).readDocument());
    }

    @Test
    void lateCommitIsSeenByNextSave() throws Exception {
        SqliteOpsStore store = open();
        store.setSubmitTimeoutMs(3000);
        store.setStartedGraceMsForTest(100);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        store.setBeforeApplyForTest(() -> {
            started.countDown();
            release.await(30, TimeUnit.SECONDS);
        });
        AtomicReference<Throwable> firstFailure = new AtomicReference<>();
        Thread first = new Thread(() -> {
            try {
                put(store, "first", 1);
            } catch (Throwable t) {
                firstFailure.set(t);
            }
        });
        first.start();
        assertTrue(started.await(10, TimeUnit.SECONDS));
        first.join(30_000);
        assertTrue(firstFailure.get() instanceof StorageBusyException);
        assertFalse(store.readDocument().has("first"));

        store.setBeforeApplyForTest(null);
        store.setSubmitTimeoutMs(10_000);
        store.setStartedGraceMsForTest(10_000);
        AtomicInteger seenInBody = new AtomicInteger(-1);
        Thread second = new Thread(() -> {
            try {
                store.save(s -> {
                    seenInBody.set(s.document().has("first") ? 1 : 0);
                    s.document().add("second", new JsonObject());
                });
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        second.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (second.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertEquals(Thread.State.TIMED_WAITING, second.getState());
        assertEquals(-1, seenInBody.get());
        release.countDown();
        second.join(30_000);
        assertEquals(1, seenInBody.get());

        JsonObject reopened = SqliteOpsStore.open(writer, null).readDocument();
        assertTrue(reopened.has("first"));
        assertTrue(reopened.has("second"));
    }

    @Test
    void startedJobThatFailsLeavesMemoryAndNextSaveProceeds() throws Exception {
        SqliteOpsStore store = open();
        put(store, "a", 1);
        JsonObject before = store.readDocument();
        AtomicInteger calls = new AtomicInteger();
        store.setBeforeApplyForTest(() -> {
            if (calls.getAndIncrement() == 0) {
                throw new java.sql.SQLException("disk full");
            }
        });
        assertThrows(IOException.class, () -> put(store, "b", 2));
        assertEquals(before, store.readDocument());
        assertEquals(before, SqliteOpsStore.open(writer, null).readDocument());

        put(store, "b", 3);
        assertEquals(3, store.readSection("b").getAsJsonObject().get("v").getAsInt());
        assertEquals(3, SqliteOpsStore.open(writer, null).readSection("b").getAsJsonObject().get("v").getAsInt());
    }

    @Test
    void runtimeFailureInSaveJobReachesCallerAsIOException() throws Exception {
        SqliteOpsStore store = open();
        put(store, "a", 1);
        JsonObject before = store.readDocument();
        store.setBeforeApplyForTest(() -> {
            throw new IllegalStateException("bug");
        });
        IOException e = assertThrows(IOException.class, () -> put(store, "b", 2));
        assertTrue(e.getCause() instanceof IllegalStateException);
        assertEquals(before, store.readDocument());
    }

    @Test
    void firstSaveStoresSchemaVersion() throws Exception {
        SqliteOpsStore store = open();
        put(store, "alpha", 1);
        SqliteOpsDao.OpsLoad loaded = writer.submitJob(() -> SqliteOpsDao.load(writer.connectionOnWriter()))
                .done().get(10, TimeUnit.SECONDS);
        assertTrue(loaded.document().has("schema_version"));
        assertEquals(keys(store.readDocument()), keys(loaded.document()));
        assertEquals(store.readDocument(), SqliteOpsStore.open(writer, null).readDocument());
    }

    @Test
    void emptyDocumentOnEmptyDatabaseWritesNothing() throws Exception {
        SqliteOpsStore store = open();
        store.save(s -> {
        });
        assertFalse(rowsExist());
    }

    @Test
    void saveAfterCloseFails() throws Exception {
        SqliteOpsStore store = open();
        put(store, "a", 1);
        store.close();
        IOException e = assertThrows(IOException.class, () -> put(store, "b", 2));
        assertEquals("storage is closed", e.getMessage());
        assertTrue(store.readDocument().has("a"));
        store.flush();
    }

    @Test
    void withoutCounterIsUnsequencedAndSharesData() throws Exception {
        SqliteOpsStore store = open();
        OpsStore view = store.withoutCounter();
        view.save(s -> assertFalse(s.sequenced()));
        store.save(s -> assertTrue(s.sequenced()));
        put(view, "viaView", 7);
        assertEquals(7, store.readSection("viaView").getAsJsonObject().get("v").getAsInt());
        put(store, "viaStore", 8);
        assertTrue(view.readDocument().has("viaStore"));
    }

    @Test
    void storeWithoutStatePathIsUnsequenced() throws Exception {
        openWriter();
        SqliteOpsStore store = SqliteOpsStore.open(writer, null);
        store.save(s -> {
            assertFalse(s.sequenced());
            assertThrows(IllegalStateException.class, s::bumpSeq);
        });
    }

    @Test
    void skipWriteAndThrowingBodyWriteNothing() throws Exception {
        SqliteOpsStore store = open();
        AtomicInteger jobs = new AtomicInteger();
        store.setBeforeApplyForTest(jobs::incrementAndGet);
        store.save(s -> {
            s.document().addProperty("ignored", 1);
            s.skipWrite();
        });
        assertThrows(IOException.class, () -> store.save(s -> {
            s.document().addProperty("ignored", 2);
            throw new IOException("boom");
        }));
        store.save(s -> {
        });
        assertEquals(0, jobs.get());
        assertFalse(rowsExist());
    }

    @Test
    void unchangedDocumentSubmitsNoJob() throws Exception {
        SqliteOpsStore store = open();
        put(store, "a", 1);
        AtomicInteger jobs = new AtomicInteger();
        store.setBeforeApplyForTest(jobs::incrementAndGet);
        put(store, "a", 1);
        assertEquals(0, jobs.get());
        put(store, "a", 2);
        assertEquals(1, jobs.get());
    }

    @Test
    void savedIssuesLiveArrayAndScalarsRoundTrip() throws Exception {
        SqliteOpsStore store = open();
        store.save(s -> {
            JsonArray issues = new JsonArray();
            JsonObject issue = new JsonObject();
            issue.addProperty("key", "disk");
            issues.add(issue);
            s.document().add("issues_live", issues);
            s.document().addProperty("flag", true);
        });
        store.close();
        JsonObject read = SqliteOpsStore.open(writer, null).readDocument();
        assertEquals(1, read.getAsJsonArray("issues_live").size());
        assertTrue(read.get("flag").getAsBoolean());
    }

    @Test
    void serverThreadSaveWarnsOnce() throws Exception {
        SqliteOpsStore store = open();
        List<LogRecord> records = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                records.add(r);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger logger = Logger.getLogger(SqliteOpsStore.class.getName());
        logger.addHandler(handler);
        try {
            Thread server = new Thread(() -> {
                ServerThread.bind(Thread.currentThread());
                try {
                    put(store, "a", 1);
                    put(store, "a", 2);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                } finally {
                    ServerThread.unbind();
                }
            }, "Server thread");
            server.start();
            server.join(30_000);
        } finally {
            logger.removeHandler(handler);
        }
        List<LogRecord> warnings = records.stream()
                .filter(r -> r.getLevel() == Level.WARNING && r.getThrown() != null).toList();
        assertEquals(1, warnings.size());
    }

    private boolean rowsExist() throws Exception {
        return writer.submitJob(() -> SqliteOpsDao.hasOpsRows(writer.connectionOnWriter()))
                .done().get(10, TimeUnit.SECONDS);
    }

    @Test
    void toMemoryCopiesWhatReadsReturn() throws Exception {
        SqliteOpsStore store = open();
        put(store, "zeta", 1);
        put(store, "alpha", 2);
        InMemoryOpsStore copy = store.toMemory();
        assertEquals(store.readDocument(), copy.readDocument());
        assertEquals(keys(store.readDocument()), keys(copy.readDocument()));
        assertEquals(store.readSection("zeta"), copy.readSection("zeta"));
        assertEquals(store.readSection("alpha"), copy.readSection("alpha"));
        assertEquals(store.readSection("missing"), copy.readSection("missing"));
        put(copy, "later", 3);
        assertEquals(null, store.readSection("later"));
    }
}
