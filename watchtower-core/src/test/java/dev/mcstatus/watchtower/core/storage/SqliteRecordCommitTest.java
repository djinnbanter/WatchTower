package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.ops.SqliteOpsStore;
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
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteRecordCommitTest {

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

    private static List<LogRecord> captureWarnings(Class<?> source, Body body) throws Exception {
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
        Logger logger = Logger.getLogger(source.getName());
        logger.addHandler(handler);
        try {
            body.run();
        } finally {
            logger.removeHandler(handler);
        }
        return records.stream().filter(r -> r.getLevel() == Level.WARNING).toList();
    }

    @FunctionalInterface
    private interface Body {
        void run() throws Exception;
    }

    private static void onServerThread(Body body) throws Exception {
        Throwable[] failure = new Throwable[1];
        Thread t = new Thread(() -> {
            ServerThread.bind(Thread.currentThread());
            try {
                body.run();
            } catch (Throwable e) {
                failure[0] = e;
            } finally {
                ServerThread.unbind();
            }
        }, "Server thread");
        t.start();
        t.join(30_000);
        if (failure[0] != null) {
            throw new AssertionError(failure[0]);
        }
    }

    @Test
    void commitRunsOnWriterAndReturns() throws Exception {
        openWriter();
        String name = SqliteRecordCommit.commit(writer, "run-test", () -> {
            writer.connectionOnWriter();
            return Thread.currentThread().getName();
        });
        assertEquals("watchtower-storage-writer", name);
    }

    @Test
    void commitOnServerThreadWarnsOnce() throws Exception {
        openWriter();
        List<LogRecord> warnings = captureWarnings(SqliteRecordCommit.class, () -> onServerThread(() -> {
            SqliteRecordCommit.commit(writer, "warn-once", () -> 1);
            SqliteRecordCommit.commit(writer, "warn-once", () -> 2);
        }));
        assertEquals(1, warnings.size());
        assertEquals("A warn-once save ran on the server thread. It waits for the database writer there.",
                warnings.get(0).getMessage());
        assertNotNull(warnings.get(0).getThrown());
    }

    @Test
    void knownServerThreadSaveDoesNotWarn() throws Exception {
        openWriter();
        List<LogRecord> warnings = captureWarnings(SqliteRecordCommit.class, () -> onServerThread(() ->
                ServerThreadSaves.run("test", () -> SqliteRecordCommit.commit(writer, "known-save", () -> 1))));
        assertTrue(warnings.isEmpty());
    }

    @Test
    void scopeIsClearedAfterThrow() {
        assertFalse(ServerThreadSaves.allowed());
        assertThrows(IOException.class, () -> ServerThreadSaves.run("test", () -> {
            assertTrue(ServerThreadSaves.allowed());
            throw new IOException("boom");
        }));
        assertFalse(ServerThreadSaves.allowed());
    }

    @Test
    void scopeNestsAndRestoresOuterValue() throws Exception {
        ServerThreadSaves.run("outer", () -> {
            ServerThreadSaves.run("inner", () -> assertTrue(ServerThreadSaves.allowed()));
            assertTrue(ServerThreadSaves.allowed());
        });
        assertFalse(ServerThreadSaves.allowed());
    }

    @Test
    void notStartedJobTimesOutWithBusyMessage() throws Exception {
        openWriter();
        writer.setSubmitTimeoutMs(0);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        writer.submitJob(() -> {
            started.countDown();
            release.await(30, TimeUnit.SECONDS);
            return null;
        });
        assertTrue(started.await(10, TimeUnit.SECONDS));
        try {
            StorageBusyException busy = assertThrows(StorageBusyException.class,
                    () -> SqliteRecordCommit.commit(writer, "busy-test", () -> 1));
            assertEquals(StorageBusyException.MESSAGE, busy.getMessage());
        } finally {
            release.countDown();
        }
    }

    @Test
    void saveFromTheWriterThreadFailsAtOnce() throws Exception {
        openWriter();
        long start = System.nanoTime();
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> writer.runOnWriter(
                () -> SqliteRecordCommit.commit(writer, "self-save", () -> 1), 20_000));
        assertEquals("record save from the writer thread", e.getMessage());
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 5_000);
    }

    @Test
    void opsStoreHonoursScope() throws Exception {
        openWriter();
        SqliteOpsStore store = SqliteOpsStore.open(writer, null);
        List<LogRecord> warnings = captureWarnings(SqliteOpsStore.class, () -> onServerThread(() ->
                ServerThreadSaves.run("test", () -> store.save(s -> s.document().addProperty("scoped", 1)))));
        assertTrue(warnings.isEmpty());
    }
}
