package dev.mcstatus.watchtower.core.live;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import dev.mcstatus.watchtower.core.util.ServerThread;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R51 T4b (D14): code that runs with {@code ServerThread.isCurrent()} true never blocks on the storage writer.
 * The writer is paused, so any call that waits for it would sit until its own timeout.
 */
class ServerThreadNeverWaitsOnWriterTest {

    private static final long LIMIT_MS = 2_000;

    @TempDir
    Path dir;

    private SqliteWriter writer;
    private SqliteMetricsStore store;

    private void open() throws Exception {
        java.sql.Driver driver = SqliteTestSupport.loadRealDriver();
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        writer = new SqliteWriter(c, driver);
        writer.start();
        store = new SqliteMetricsStore(writer);
        store.configureLive(1, 24, 30, dir.resolve("live-history.json"));
        store.configureRollups(dir.resolve("performance-rollups.json"), 90, true);
    }

    @FunctionalInterface
    private interface Call {
        void run() throws Exception;
    }

    /** Runs {@code call} on a bound server thread; returns whether it came back inside the limit. */
    private boolean returnsPromptly(String name, Call call) throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread server = new Thread(() -> {
            ServerThread.bind(Thread.currentThread());
            try {
                call.run();
            } catch (Throwable t) {
                error.set(t);
            } finally {
                ServerThread.unbind();
            }
        }, "Server thread " + name);
        server.setDaemon(true);
        server.start();
        server.join(LIMIT_MS);
        boolean done = !server.isAlive();
        if (!done) {
            StorageTestHooks.resume(writer);
            server.join(15_000);
            StorageTestHooks.pause(writer);
        }
        return done;
    }

    @Test
    void noStorageWaitOnTheServerThread() throws Exception {
        open();
        try {
            StorageTestHooks.pause(writer);
            writer.enqueueLive(1, 1_700_000_000L, 1.0);
            writer.enqueueRollup(rollupRow());

            assertTrue(returnsPromptly("submitAndWait", () -> writer.submitAndWait(30_000)),
                    "submitAndWait waited for the writer on the server thread");
            assertTrue(returnsPromptly("flushLive", store::flushLive),
                    "flushLive waited for the writer on the server thread");
            assertTrue(returnsPromptly("loadLive", store::loadLive),
                    "loadLive waited for the writer on the server thread");
            assertTrue(returnsPromptly("rollupsEmpty", store::rollupsEmpty),
                    "rollupsEmpty waited for the writer on the server thread");
            assertTrue(returnsPromptly("rollupsForHours", () -> store.rollupsForHours(1)),
                    "rollupsForHours waited for the writer on the server thread");
            assertTrue(returnsPromptly("readRollups", () -> writer.readRollups(0, 1_800_000_000L)),
                    "readRollups waited for the writer on the server thread");
            AtomicReference<Throwable> refused = new AtomicReference<>();
            assertTrue(returnsPromptly("runOnWriter", () -> {
                try {
                    writer.runOnWriter(() -> 1, 30_000);
                } catch (Throwable t) {
                    refused.set(t);
                }
            }), "runOnWriter waited for the writer on the server thread");
            assertFalse(refused.get() == null, "runOnWriter should refuse the server thread");
        } finally {
            StorageTestHooks.resume(writer);
            StorageTestHooks.closeWriter(writer);
        }
    }

    private static com.google.gson.JsonObject rollupRow() {
        com.google.gson.JsonObject row = new com.google.gson.JsonObject();
        row.addProperty("ts", java.time.Instant.now().minusSeconds(120).toString());
        return row;
    }
}
