package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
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

class SqliteWriterFailureTest {

    @TempDir
    Path dir;

    private SqliteStoreFixture fixture;
    private SqliteWriter writer;

    @BeforeEach
    void open() throws Exception {
        fixture = SqliteStoreFixture.open(dir);
        writer = fixture.writer();
    }

    @AfterEach
    void close() throws Exception {
        if (fixture != null) {
            fixture.close();
        }
    }

    private static JsonObject rollup(String ts) {
        JsonObject row = new JsonObject();
        if (ts != null) {
            row.addProperty("ts", ts);
        }
        row.addProperty("world_save_pulse", false);
        row.addProperty("low_tps_flag", false);
        return row;
    }

    /** The background writer may drain the queue first, so wait for the commit instead of reading at once. */
    private int savedRollupRows(int expected) throws Exception {
        Connection c = fixture.readConnection();
        long deadline = System.currentTimeMillis() + 5000;
        int rows = SqliteRollupDao.rowsBetween(c, 0, Long.MAX_VALUE / 2).size();
        while (rows < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            rows = SqliteRollupDao.rowsBetween(c, 0, Long.MAX_VALUE / 2).size();
        }
        Thread.sleep(100);
        return SqliteRollupDao.rowsBetween(c, 0, Long.MAX_VALUE / 2).size();
    }

    @Test
    void rollupWithoutTsIsDroppedAndWriterKeepsRunning() throws Exception {
        List<LogRecord> logs = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                logs.add(r);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger log = Logger.getLogger(SqliteWriter.class.getName());
        log.addHandler(handler);
        try {
            long[] now = {1_000_000L};
            StorageTestHooks.setClock(writer, () -> now[0]);
            StorageTestHooks.pause(writer);
            writer.enqueueRollup(rollup(null));
            writer.enqueueRollup(rollup("nope"));
            writer.enqueueRollup(rollup("2026-10-19T14:02:00Z"));

            assertEquals(1, writer.queuedRollups().size());
            assertEquals("2026-10-19T14:02:00Z", writer.queuedRollups().get(0).get("ts").getAsString());
            assertEquals(1, warnings(logs, "WatchTower skipped 1 chart summary rows with no valid time."));
            assertEquals(1, warnings(logs, "WatchTower skipped"));

            now[0] += 30;
            writer.enqueueRollup(rollup(null));
            assertEquals(1, warnings(logs, "WatchTower skipped"));

            now[0] += 31;
            writer.enqueueRollup(rollup(null));
            assertEquals(1, warnings(logs, "WatchTower skipped 3 chart summary rows with no valid time."));

            StorageTestHooks.resume(writer);
            StorageTestHooks.flush(writer);
            assertTrue(writer.failure().isEmpty());
            assertTrue(StorageTestHooks.writerThreadAlive(writer));
            assertEquals(1, savedRollupRows(1));
        } finally {
            log.removeHandler(handler);
        }
    }

    private static long warnings(List<LogRecord> logs, String prefix) {
        return logs.stream()
                .filter(r -> r.getLevel() == Level.WARNING && r.getMessage().startsWith(prefix))
                .count();
    }

    @Test
    void rollupQueueIsBounded() {
        StorageTestHooks.pause(writer);
        int total = SqliteWriter.BUFFER_CAP + 5;
        for (int i = 0; i < total; i++) {
            writer.enqueueRollup(rollup(Instant.ofEpochSecond(1_000_000L + i * 60L).toString()));
        }
        List<JsonObject> queued = writer.queuedRollups();
        assertEquals(SqliteWriter.BUFFER_CAP, queued.size());
        assertEquals(Instant.ofEpochSecond(1_000_000L + 5 * 60L).toString(), queued.get(0).get("ts").getAsString());
    }

    @Test
    void throwableInWriterLoopSetsFailureAndCallsListener() throws Exception {
        AtomicReference<Throwable> seen = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch called = new CountDownLatch(1);
        writer.setFailureListener(t -> {
            seen.set(t);
            calls.incrementAndGet();
            called.countDown();
        });
        Error boom = new Error("boom");
        StorageTestHooks.throwOnceInWriteRollups(writer, boom);
        writer.enqueueRollup(rollup("2026-10-19T14:02:00Z"));
        StorageTestHooks.wake(writer);

        assertTrue(called.await(5, TimeUnit.SECONDS));
        assertTrue(writer.failure().isPresent());
        assertEquals(1, calls.get());
        assertEquals(boom, seen.get());
    }

    @Test
    void failCompletesTheStartedJobAtOnce() throws Exception {
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            WriterJob<Object> hung = writer.submitJob(() -> {
                running.countDown();
                release.await();
                return null;
            });
            assertTrue(running.await(5, TimeUnit.SECONDS), "the job started");

            StorageTestHooks.fail(writer, new Error("hung"));

            long start = System.nanoTime();
            java.util.concurrent.ExecutionException e = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> hung.done().get(1, TimeUnit.SECONDS));
            assertTrue(e.getCause() instanceof StorageStoppedException, String.valueOf(e.getCause()));
            long ms = (System.nanoTime() - start) / 1_000_000;
            assertTrue(ms < 100, "took " + ms + " ms");
        } finally {
            release.countDown();
        }
    }

    @Test
    void submitAfterFailureFailsAtOnce() {
        StorageTestHooks.fail(writer, new IllegalStateException("x"));
        long start = System.nanoTime();
        assertThrows(StorageStoppedException.class, () -> writer.runOnWriter(() -> 1, 5000));
        assertThrows(StorageStoppedException.class, () -> writer.submitAndWait(5000));
        long ms = (System.nanoTime() - start) / 1_000_000;
        assertTrue(ms < 100, "took " + ms + " ms");
    }

    @Test
    void stoppedDetailIsSimpleClassNameAndMessageCutTo200() {
        String longMessage = "y".repeat(300);
        StorageTestHooks.fail(writer, new IllegalStateException(longMessage));
        StorageStoppedException e = assertThrows(StorageStoppedException.class,
                () -> writer.runOnWriter(() -> 1, 5000));
        String expected = ("IllegalStateException: " + longMessage).substring(0, 200);
        assertEquals(expected, e.detail());
    }

    @Test
    void stoppedDetailWithoutMessageIsTheSimpleClassName() {
        StorageTestHooks.fail(writer, new Error());
        StorageStoppedException e = assertThrows(StorageStoppedException.class,
                () -> writer.runOnWriter(() -> 1, 5000));
        assertEquals("Error", e.detail());
    }

    @Test
    void queuedJobsFailWhenWriterFails() throws Exception {
        StorageTestHooks.pause(writer);
        AtomicInteger ran = new AtomicInteger();
        List<WriterJob<Integer>> jobs = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            jobs.add(writer.submitJob(() -> ran.incrementAndGet()));
        }
        StorageTestHooks.fail(writer, new IllegalStateException("x"));
        for (WriterJob<Integer> job : jobs) {
            assertThrows(StorageStoppedException.class, () -> job.await(2000, 0));
        }
        StorageTestHooks.resume(writer);
        Thread.sleep(100);
        assertEquals(0, ran.get());
    }

    @Test
    void runOnWriterTimeoutCancelsQueuedJob() throws Exception {
        StorageTestHooks.pause(writer);
        AtomicInteger ran = new AtomicInteger();
        assertThrows(IOException.class, () -> writer.runOnWriter(() -> ran.incrementAndGet(), 200));
        StorageTestHooks.resume(writer);
        StorageTestHooks.flush(writer);
        assertEquals(0, ran.get());
    }

    @Test
    void runtimeExceptionInOneRollupRowDoesNotCommitHalfABatch() throws Exception {
        // Paused, so the background writer cannot drain row 0 alone and make row 1 index 0 of its own batch.
        StorageTestHooks.pause(writer);
        StorageTestHooks.throwOnRollupRow(writer, 1);
        writer.enqueueRollup(rollup("2026-10-19T14:02:00Z"));
        writer.enqueueRollup(rollup("2026-10-19T14:03:00Z"));
        StorageTestHooks.flush(writer);
        StorageTestHooks.resume(writer);

        assertTrue(writer.failure().isEmpty());
        assertTrue(StorageTestHooks.writerThreadAlive(writer));
        assertEquals(1, savedRollupRows(1));
    }
    @Test
    void watchdogMarksJobPastLimitAsHung() throws Exception {
        StorageTestHooks.setHungLimitMs(writer, 300);
        StorageTestHooks.setWatchdogPeriodMs(writer, 50);
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch called = new CountDownLatch(1);
        writer.setFailureListener(t -> {
            calls.incrementAndGet();
            called.countDown();
        });
        writer.submitJob(() -> {
            Thread.sleep(2000);
            return 1;
        });
        long deadline = System.currentTimeMillis() + 1000;
        while (writer.failure().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(called.await(1, TimeUnit.SECONDS));
        assertTrue(writer.failure().isPresent());
        assertEquals("writer busy for more than 60 s", writer.failure().get().getMessage());
        assertEquals(1, calls.get());
    }

    @Test
    void finishPastLimitFailsUnstartedJobsAndReturnsWithHungJob() throws Exception {
        CountDownLatch hold = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        AtomicInteger ran = new AtomicInteger();
        try {
            writer.submitJob(() -> {
                started.countDown();
                hold.await();
                return 0;
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));
            WriterJob<Integer> a = writer.submitJob(() -> ran.incrementAndGet());
            WriterJob<Integer> b = writer.submitJob(() -> ran.incrementAndGet());
            List<String> warnings = new ArrayList<>();
            Handler handler = new Handler() {
                @Override
                public void publish(LogRecord r) {
                    if (r.getLevel() == Level.WARNING) {
                        warnings.add(r.getMessage());
                    }
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            };
            Logger log = Logger.getLogger(SqliteWriter.class.getName());
            log.addHandler(handler);
            long start = System.nanoTime();
            boolean clean;
            try {
                clean = writer.finish(500);
            } finally {
                log.removeHandler(handler);
            }
            long ms = (System.nanoTime() - start) / 1_000_000;
            assertEquals(1, warnings.stream().filter(SqliteWriter.STUCK_WRITER_LOG::equals).count());
            assertEquals("The WatchTower database writer is stuck. WatchTower stopped without waiting for it. This stop is not marked clean.",
                    SqliteWriter.STUCK_WRITER_LOG);
            assertFalse(clean);
            assertTrue(ms < 500 + 5_000 + 1_000, "took " + ms + " ms");
            assertThrows(StorageStoppedException.class, () -> a.await(1000, 0));
            assertThrows(StorageStoppedException.class, () -> b.await(1000, 0));
            assertEquals(0, ran.get());
            assertTrue(writer.writerAlive());
        } finally {
            hold.countDown();
        }
    }

    @Test
    void writerRunsNoSqlAfterWatchdogFailureOnceHungJobReturns() throws Exception {
        StorageTestHooks.setHungLimitMs(writer, 200);
        StorageTestHooks.setWatchdogPeriodMs(writer, 50);
        CountDownLatch hold = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        writer.submitJob(() -> {
            started.countDown();
            hold.await();
            return 0;
        });
        assertTrue(started.await(2, TimeUnit.SECONDS));
        long deadline = System.currentTimeMillis() + 2000;
        while (writer.failure().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(writer.failure().isPresent());
        writer.enqueueLive(1, 1_700_000_000L, 1.5);
        writer.enqueueRollup(rollup("2026-10-19T14:02:00Z"));
        hold.countDown();
        deadline = System.currentTimeMillis() + 2000;
        while (writer.writerAlive() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertFalse(writer.writerAlive());
        Connection c = fixture.readConnection();
        assertEquals(0, SqliteLiveDao.points(c, 1, 0, Long.MAX_VALUE / 2).size());
        assertEquals(0, SqliteRollupDao.rowsBetween(c, 0, Long.MAX_VALUE / 2).size());
    }

    @Test
    void shortJobsInsideOneFlushCycleDoNotTripTheWatchdog() throws Exception {
        StorageTestHooks.setHungLimitMs(writer, 300);
        StorageTestHooks.setWatchdogPeriodMs(writer, 50);
        StorageTestHooks.pause(writer);
        for (int i = 0; i < 10; i++) {
            writer.submitJob(() -> {
                Thread.sleep(60);
                return 1;
            });
        }
        writer.enqueueLive(1, 1_700_000_000L, 1.5);
        StorageTestHooks.armPauseAfterBatchDrain(writer);
        Thread flusher = new Thread(() -> StorageTestHooks.flush(writer));
        flusher.start();
        StorageTestHooks.awaitBatchDrained(writer);
        Thread.sleep(150);
        boolean tripped = writer.failure().isPresent();
        StorageTestHooks.resumeBatchWrite(writer);
        flusher.join(5000);
        StorageTestHooks.resume(writer);
        assertFalse(tripped);
    }
}
