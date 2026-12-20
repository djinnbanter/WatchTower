package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.ServerThread;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R51 T4: what the server tick hands to storage is a queue push. It never runs SQL and never waits. */
class TickNoJdbcTest {

    @TempDir
    Path dir;

    private static JsonObject rollup(int n) {
        JsonObject row = new JsonObject();
        row.addProperty("ts", Instant.parse("2026-11-01T00:00:00Z").plusSeconds(n * 60L).toString());
        row.addProperty("n", n);
        return row;
    }

    private static Throwable onServerThread(Runnable r) throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread server = new Thread(() -> {
            ServerThread.bind(Thread.currentThread());
            try {
                r.run();
            } catch (Throwable t) {
                error.set(t);
            } finally {
                ServerThread.unbind();
            }
        }, "Server thread");
        server.start();
        server.join(10_000);
        return error.get();
    }

    @Test
    void tickWriteDoesNotBlock() throws Exception {
        SqliteStoreFixture fx = SqliteStoreFixture.open(dir);
        try {
            SqliteWriter writer = fx.writer();
            // Another connection holds the database exclusively. Any SQL from the tick would sit in busy-wait.
            try (Connection locker = fx.readConnection(); Statement s = locker.createStatement()) {
                s.execute("BEGIN EXCLUSIVE");
                long[] tookMs = new long[1];
                Throwable t = onServerThread(() -> {
                    long start = System.nanoTime();
                    for (int i = 0; i < 2_000; i++) {
                        writer.enqueueLive(1, 1_700_000_000L + i, i);
                    }
                    for (int i = 0; i < 50; i++) {
                        writer.enqueueRollup(rollup(i));
                    }
                    tookMs[0] = (System.nanoTime() - start) / 1_000_000;
                });
                assertNull(t);
                assertTrue(tookMs[0] < 1_000, "the tick pushes took " + tookMs[0] + " ms with the database locked");
                s.execute("ROLLBACK");
            }
        } finally {
            fx.close();
        }
    }

    @Test
    void overflowCountedDropsOldest() throws Exception {
        SqliteStoreFixture fx = SqliteStoreFixture.open(dir);
        try {
            SqliteWriter writer = fx.writer();
            StorageTestHooks.pause(writer);
            StorageTestHooks.setRollupQueueCap(writer, 3);
            for (int i = 1; i <= 5; i++) {
                writer.enqueueRollup(rollup(i));
            }
            assertEquals(2, writer.droppedRollups(), "two rows fell off a queue of three");
            List<JsonObject> kept = writer.queuedRollups();
            assertEquals(3, kept.size());
            assertEquals(3, kept.get(0).get("n").getAsInt(), "the oldest rows are the ones dropped");
            assertEquals(5, kept.get(2).get("n").getAsInt());
            StorageTestHooks.resume(writer);
        } finally {
            fx.close();
        }
    }
}
