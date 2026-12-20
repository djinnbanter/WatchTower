package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.LiveSeriesRetention;
import dev.mcstatus.watchtower.core.live.PerformanceRollupAccumulator;
import dev.mcstatus.watchtower.core.util.ServerThread;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteWriterTest {

    @TempDir
    Path dir;

    private SqliteWriter openWriter() throws Exception {
        java.sql.Driver driver = SqliteTestSupport.loadRealDriver();
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        SqliteLiveDao.putMeta(c, "clean_stop", "0");
        return new SqliteWriter(c, driver);
    }

    @Test
    void serverThreadCanEnqueueAndCannotWrite() throws Exception {
        SqliteWriter writer = openWriter();
        try {
        AtomicReference<Throwable> enqueueError = new AtomicReference<>();
        Thread server = new Thread(
                () -> {
                    ServerThread.bind(Thread.currentThread());
                    try {
                        writer.enqueueLive(1, 1_700_000_000L, 1.5);
                    } catch (Throwable t) {
                        enqueueError.set(t);
                    } finally {
                        ServerThread.unbind();
                    }
                },
                "Server thread");
        server.start();
        server.join();
        assertEquals(null, enqueueError.get());

        AtomicReference<Throwable> flushError = new AtomicReference<>();
        Thread flushOnServer = new Thread(
                () -> {
                    ServerThread.bind(Thread.currentThread());
                    try {
                        StorageTestHooks.flush(writer);
                    } catch (Throwable t) {
                        flushError.set(t);
                    } finally {
                        ServerThread.unbind();
                    }
                },
                "Server thread");
        flushOnServer.start();
        flushOnServer.join();
        assertTrue(flushError.get() instanceof IllegalStateException);

        try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
            assertTrue(SqliteLiveDao.points(c, 1, 1_700_000_000L, 1_700_000_000L).isEmpty());
        }

        StorageTestHooks.flush(writer);

        try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
            assertEquals(1.5, SqliteLiveDao.points(c, 1, 1_700_000_000L, 1_700_000_000L).get(0).value());
        }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void fullBufferDropsTheOldestLivePoint() throws Exception {
        SqliteWriter writer = openWriter();
        try {
        for (long epoch = 1; epoch <= 20_001; epoch++) {
            writer.enqueueLive(1, epoch, epoch);
        }
        assertEquals(1, writer.droppedPoints());
        StorageTestHooks.flush(writer);
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
            assertTrue(SqliteLiveDao.points(c, 1, 1, 1).isEmpty());
            assertEquals(20_001.0, SqliteLiveDao.points(c, 1, 20_001, 20_001).get(0).value());
        }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void newerSampleDuringFlushWins() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            writer.enqueueLive(1, 200L, 1.0);
            StorageTestHooks.armPauseAfterBatchDrain(writer);
            Thread flusher = new Thread(() -> StorageTestHooks.flush(writer));
            flusher.start();
            StorageTestHooks.awaitBatchDrained(writer);
            writer.enqueueLive(1, 200L, 2.0);
            StorageTestHooks.resumeBatchWrite(writer);
            flusher.join();
            StorageTestHooks.flush(writer);
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertEquals(2.0, SqliteLiveDao.points(c, 1, 200L, 200L).get(0).value());
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void failedWriteRequeuePutsStaleAtHeadDuringWriteAtTail() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            for (long epoch = 1; epoch <= SqliteWriter.BUFFER_CAP; epoch++) {
                writer.enqueueLive(1, epoch, epoch);
            }
            StorageTestHooks.armPauseAfterBatchDrain(writer);
            StorageTestHooks.throwOnceInWriteBatch(writer);
            Thread flusher = new Thread(() -> StorageTestHooks.flush(writer));
            flusher.start();
            StorageTestHooks.awaitBatchDrained(writer);
            long duringWriteEpoch = 900_000L;
            writer.enqueueLive(2, duringWriteEpoch, 99.0);
            StorageTestHooks.resumeBatchWrite(writer);
            flusher.join();
            writer.enqueueLive(2, duringWriteEpoch + 1, 100.0);
            StorageTestHooks.flush(writer);
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertTrue(SqliteLiveDao.points(c, 1, 1L, 1L).isEmpty());
                assertEquals(99.0, SqliteLiveDao.points(c, 2, duringWriteEpoch, duringWriteEpoch).get(0).value());
                assertEquals(
                        100.0,
                        SqliteLiveDao.points(c, 2, duringWriteEpoch + 1, duringWriteEpoch + 1)
                                .get(0)
                                .value());
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void secondSampleReplaces() throws Exception {
        SqliteWriter writer = openWriter();
        try {
        writer.enqueueLive(1, 100L, 1.0);
        writer.enqueueLive(1, 100L, 2.0);
        StorageTestHooks.flush(writer);
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
            var pts = SqliteLiveDao.points(c, 1, 100L, 100L);
            assertEquals(1, pts.size());
            assertEquals(2.0, pts.get(0).value());
        }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void failedWriteStaysQueued() throws Exception {
        SqliteWriter writer = openWriter();
        try {
        writer.enqueueLive(1, 50L, 9.0);
        StorageTestHooks.failNextWrite(writer);
        StorageTestHooks.flush(writer);
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
            assertTrue(SqliteLiveDao.points(c, 1, 50L, 50L).isEmpty());
        }
        StorageTestHooks.flush(writer);
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
            assertEquals(9.0, SqliteLiveDao.points(c, 1, 50L, 50L).get(0).value());
        }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void blockedWriteDoesNotBlockEnqueue() throws Exception {
        SqliteWriter writer = openWriter();
        try {
        writer.start();
        StorageTestHooks.pause(writer);
        writer.enqueueLive(1, 77L, 3.0);
        StorageTestHooks.resume(writer);
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (writer.flushCount() < 1 && System.nanoTime() < deadline) {
            StorageTestHooks.wake(writer);
            Thread.sleep(50);
        }
        assertTrue(writer.flushCount() >= 1);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void dropWarningAtMostOnceAMinute() throws Exception {
        SqliteWriter writer = openWriter();
        try {
        long[] clock = {1_700_000_000L};
        StorageTestHooks.setClock(writer, () -> clock[0]);

        Logger log = Logger.getLogger(SqliteWriter.class.getName());
        boolean parent = log.getUseParentHandlers();
        List<LogRecord> seen = new ArrayList<>();
        Handler h = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel() == Level.WARNING) {
                    seen.add(r);
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        log.addHandler(h);
        log.setUseParentHandlers(false);
        try {
            for (long epoch = 1; epoch <= 20_001; epoch++) {
                writer.enqueueLive(1, epoch, 1.0);
            }
            StorageTestHooks.flush(writer);
            for (long epoch = 20_002; epoch <= 40_002; epoch++) {
                writer.enqueueLive(1, epoch, 1.0);
            }
            StorageTestHooks.flush(writer);

            List<String> dropWarnings = seen.stream()
                    .map(LogRecord::getMessage)
                    .filter(m -> m.startsWith("WatchTower dropped chart points because the save buffer was full."))
                    .toList();
            assertEquals(1, dropWarnings.size());
            assertTrue(dropWarnings.get(0).contains("Total dropped:"));

            clock[0] += 60;
            StorageTestHooks.flush(writer);
            dropWarnings = seen.stream()
                    .map(LogRecord::getMessage)
                    .filter(m -> m.startsWith("WatchTower dropped chart points because the save buffer was full."))
                    .toList();
            assertEquals(2, dropWarnings.size());
        } finally {
            log.setUseParentHandlers(parent);
            log.removeHandler(h);
        }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void saveFailureWarningAtMostOnceAMinute() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            long[] clock = {1_700_000_000L};
            StorageTestHooks.setClock(writer, () -> clock[0]);

            Logger log = Logger.getLogger(SqliteWriter.class.getName());
            boolean parent = log.getUseParentHandlers();
            List<LogRecord> saveFailureWarnings = new ArrayList<>();
            Handler h = new Handler() {
                @Override
                public void publish(LogRecord r) {
                    if (SqliteWriter.SAVE_FAILURE_WARNING.equals(r.getMessage())) {
                        saveFailureWarnings.add(r);
                    }
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            };
            log.addHandler(h);
            log.setUseParentHandlers(false);
            try {
                writer.enqueueLive(1, 50L, 9.0);
                StorageTestHooks.throwOnceInWriteBatch(writer);
                StorageTestHooks.flush(writer);
                assertEquals(1, saveFailureWarnings.size());
                assertEquals(null, saveFailureWarnings.get(0).getThrown());

                StorageTestHooks.throwOnceInWriteBatch(writer);
                StorageTestHooks.flush(writer);
                assertEquals(1, saveFailureWarnings.size());

                PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
                acc.addSample(20.0, 40.0, 3, 4.0, 8.0, 50.0, 15.0);
                writer.enqueueRollup(acc.finalizeRow(clock[0]));
                StorageTestHooks.throwOnceInWriteRollups(writer);
                StorageTestHooks.flush(writer);
                assertEquals(1, saveFailureWarnings.size());

                clock[0] += 60;
                StorageTestHooks.throwOnceInWriteRollups(writer);
                StorageTestHooks.flush(writer);
                assertEquals(2, saveFailureWarnings.size());
                assertEquals(null, saveFailureWarnings.get(1).getThrown());
            } finally {
                log.setUseParentHandlers(parent);
                log.removeHandler(h);
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void rollupQueueIsNotDropped() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            for (long epoch = 1; epoch <= 20_001; epoch++) {
                writer.enqueueLive(1, epoch, epoch);
            }
            assertEquals(1, writer.droppedPoints());
            PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
            acc.addSample(20.0, 40.0, 3, 4.0, 8.0, 50.0, 15.0);
            JsonObject row = acc.finalizeRow(1_700_000_100L);
            writer.enqueueRollup(row);
            assertEquals(1, writer.queuedRollups().size());
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void rollupRoundTripKeepsBooleansAndOmitsNulls() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            for (long epoch = 1; epoch <= 20_001; epoch++) {
                writer.enqueueLive(1, epoch, epoch);
            }
            long minute = 1_700_000_200L;
            PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
            acc.addSample(20.0, 40.0, 3, 4.0, 8.0, 50.0, 15.0);
            writer.enqueueRollup(acc.finalizeRow(minute));
            StorageTestHooks.flush(writer);
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                List<JsonObject> rows = SqliteRollupDao.rowsForHours(c, 24, minute + 60);
                assertEquals(1, rows.size());
                JsonObject stored = rows.get(0);
                assertTrue(stored.get("world_save_pulse").getAsJsonPrimitive().isBoolean());
                assertTrue(stored.get("low_tps_flag").getAsJsonPrimitive().isBoolean());
                assertFalse(stored.has("disk_use_pct_avg"));
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void thinForTestMatchesDownsample() throws Exception {
        long now = 1_700_000_000L;
        long midEpoch = now - 25L * 3600;
        SqliteWriter writer = openWriter();
        try {
            writer.enqueueLive(1, midEpoch, 2.0);
            writer.enqueueLive(1, midEpoch + 10, 4.0);
            writer.enqueueLive(1, now - 1800, 7.0);
            StorageTestHooks.flush(writer);

            PerformanceRollupAccumulator oldAcc = new PerformanceRollupAccumulator();
            oldAcc.addSample(20.0, 40.0, 3, 4.0, 8.0, 50.0, 15.0);
            long oldMinute = now - 91L * 86400;
            writer.enqueueRollup(oldAcc.finalizeRow(oldMinute));
            PerformanceRollupAccumulator todayAcc = new PerformanceRollupAccumulator();
            todayAcc.addSample(18.0, 35.0, 2, 3.0, 7.0, 45.0, 12.0);
            long todayMinute = now - 120;
            JsonObject todayRow = todayAcc.finalizeRow(todayMinute);
            writer.enqueueRollup(todayRow);
            StorageTestHooks.flush(writer);

            StorageTestHooks.thin(writer, now, 24, 2160, 90);

            List<LiveSeriesRetention.Point> input = List.of(
                    new LiveSeriesRetention.Point(midEpoch, 2.0),
                    new LiveSeriesRetention.Point(midEpoch + 10, 4.0),
                    new LiveSeriesRetention.Point(now - 1800, 7.0));
            List<LiveSeriesRetention.Point> expected =
                    LiveSeriesRetention.downsample(input, now, 24);

            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                List<SqliteLiveDao.LivePointRow> stored =
                        SqliteLiveDao.points(c, 1, 0, now + 1);
                assertEquals(expected.size(), stored.size());
                for (int i = 0; i < expected.size(); i++) {
                    assertEquals(expected.get(i).epochSec(), stored.get(i).epochSec());
                    assertEquals(expected.get(i).value(), stored.get(i).value(), 1e-9);
                }
                assertTrue(SqliteRollupDao.rowsForHours(c, 24 * 365, now).stream()
                        .noneMatch(r -> Instant.parse(r.get("ts").getAsString()).getEpochSecond() == oldMinute));
                List<JsonObject> recent = SqliteRollupDao.rowsForHours(c, 24, now);
                assertEquals(1, recent.size());
                assertEquals(todayRow.get("ts").getAsString(), recent.get(0).get("ts").getAsString());
                assertEquals(
                        todayRow.get("mspt_avg").getAsDouble(),
                        recent.get(0).get("mspt_avg").getAsDouble(),
                        1e-9);
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void rawWindowIsNotCutAt150000() throws Exception {
        long now = 1_700_000_000L;
        SqliteWriter writer = openWriter();
        try {
            long base = now - 48L * 3600;
            for (int i = 0; i <= 150_000; i++) {
                writer.enqueueLive(1, base + i, i);
                if ((i + 1) % 20_000 == 0) {
                    StorageTestHooks.flush(writer);
                }
            }
            StorageTestHooks.flush(writer);
            StorageTestHooks.thin(writer, now, 336, 2160, 90);
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertEquals(150_001, SqliteLiveDao.countPoints(c, 1));
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void hourlyWakeThinsOnce() throws Exception {
        long now = 1_700_000_000L;
        long[] clock = {now};
        SqliteWriter writer = openWriter();
        try {
            StorageTestHooks.setClock(writer, () -> clock[0]);
            long oldEpoch = now - 25L * 3600;
            writer.enqueueLive(1, oldEpoch, 6.0);
            writer.enqueueLive(1, oldEpoch + 5, 8.0);
            StorageTestHooks.flush(writer);
            writer.start();

            awaitWriterFlushAfter(writer, writer.flushCount());
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertEquals(2, SqliteLiveDao.points(c, 1, oldEpoch, oldEpoch + 5).size());
            }

            clock[0] += 3600;
            awaitWriterFlushAfter(writer, writer.flushCount());

            List<LiveSeriesRetention.Point> expected = LiveSeriesRetention.downsample(
                    List.of(
                            new LiveSeriesRetention.Point(oldEpoch, 6.0),
                            new LiveSeriesRetention.Point(oldEpoch + 5, 8.0)),
                    clock[0],
                    24);
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                List<SqliteLiveDao.LivePointRow> stored =
                        SqliteLiveDao.allPointsForSeries(c, 1);
                assertEquals(expected.size(), stored.size());
                assertEquals(expected.get(0).epochSec(), stored.get(0).epochSec());
                assertEquals(expected.get(0).value(), stored.get(0).value(), 1e-9);
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void hourlyPassThinsOneSeriesPerFlush() throws Exception {
        long now = 1_700_000_000L;
        long[] clock = {now};
        long oldEpoch = now - 25L * 3600;
        SqliteWriter writer = openWriter();
        try {
            StorageTestHooks.setClock(writer, () -> clock[0]);
            writer.enqueueLive(1, oldEpoch, 1.0);
            writer.enqueueLive(1, oldEpoch + 5, 3.0);
            writer.enqueueLive(2, oldEpoch + 10, 2.0);
            writer.enqueueLive(2, oldEpoch + 15, 4.0);
            StorageTestHooks.flush(writer);
            writer.start();

            awaitWriterFlushAfter(writer, writer.flushCount());
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertEquals(2, SqliteLiveDao.countPoints(c, 1));
                assertEquals(2, SqliteLiveDao.countPoints(c, 2));
            }

            clock[0] += 3600;
            awaitWriterFlushAfter(writer, writer.flushCount());
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertEquals(1, SqliteLiveDao.countPoints(c, 1));
                assertEquals(2, SqliteLiveDao.countPoints(c, 2));
            }

            awaitWriterFlushAfter(writer, writer.flushCount());
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertEquals(1, SqliteLiveDao.countPoints(c, 1));
                assertEquals(1, SqliteLiveDao.countPoints(c, 2));
            }

            awaitWriterFlushAfter(writer, writer.flushCount());
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertEquals(1, SqliteLiveDao.countPoints(c, 1));
                assertEquals(1, SqliteLiveDao.countPoints(c, 2));
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    private static void awaitWriterFlushAfter(SqliteWriter writer, int afterCount) {
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (writer.flushCount() <= afterCount && System.nanoTime() < deadline) {
            StorageTestHooks.wake(writer);
        }
        assertTrue(writer.flushCount() > afterCount);
    }

    @Test
    void drainTimeoutLeavesCleanStopAtZero() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            writer.start();
            StorageTestHooks.pause(writer);
            writer.enqueueLive(1, 100L, 1.0);
            assertFalse(StorageTestHooks.finishWithin(writer, 10));
            assertFalse(StorageTestHooks.writerThreadAlive(writer));
            assertEquals("0", writer.readMeta("clean_stop"));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void finishWritesTheCleanMarker() throws Exception {
        SqliteWriter writer = openWriter();
        Path db = dir.resolve("w.db");
        try {
            writer.start();
            assertTrue(StorageTestHooks.finishWithin(writer, 10_000));
            assertEquals("1", writer.readMeta("clean_stop"));
            assertNotNull(writer.readMeta("last_clean_stop_at"));
            assertFalse(Files.exists(db.resolveSibling(db.getFileName() + "-wal")));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    private static WriterJob<Integer> occupy(SqliteWriter writer, CountDownLatch release, CountDownLatch running) {
        return writer.submitJob(() -> {
            running.countDown();
            release.await();
            return 0;
        });
    }

    @Test
    void submitJobNotStartedIsCancelledOnTimeout() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            writer.start();
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch running = new CountDownLatch(1);
            WriterJob<Integer> blocker = occupy(writer, release, running);
            assertTrue(running.await(5, TimeUnit.SECONDS));
            AtomicBoolean ran = new AtomicBoolean();
            WriterJob<Integer> job = writer.submitJob(() -> {
                ran.set(true);
                return 1;
            });
            StorageBusyException busy = assertThrows(StorageBusyException.class, () -> job.await(100, 10_000));
            assertEquals("WatchTower is busy saving. Try again.", busy.getMessage());
            release.countDown();
            blocker.done().get(5, TimeUnit.SECONDS);
            assertEquals(0, writer.submitJob(() -> 0).await(5_000, 10_000));
            assertFalse(ran.get());
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void submitJobStartedReturnsRealResult() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            writer.start();
            CountDownLatch running = new CountDownLatch(1);
            WriterJob<Integer> job = writer.submitJob(() -> {
                running.countDown();
                Thread.sleep(300);
                return 7;
            });
            assertTrue(running.await(5, TimeUnit.SECONDS));
            assertEquals(7, job.await(50, 10_000));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void submitJobStartedPastGraceThrowsButStillCompletes() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            writer.start();
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch running = new CountDownLatch(1);
            WriterJob<Integer> job = occupy(writer, release, running);
            assertTrue(running.await(5, TimeUnit.SECONDS));
            assertThrows(StorageBusyException.class, () -> job.await(50, 100));
            release.countDown();
            assertEquals(0, job.done().get(5, TimeUnit.SECONDS));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void jobsSubmittedRightAfterACycleRunWithoutWaitingForTheFlushTimer() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            writer.start();
            for (int i = 0; i < 300; i++) {
                long t0 = System.nanoTime();
                assertEquals(0, writer.submitJob(() -> 0).await(10_000, 10_000));
                long ms = (System.nanoTime() - t0) / 1_000_000;
                assertTrue(ms < 1_000, "job " + i + " waited " + ms + " ms");
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void jobThrowingAnErrorFailsItsFutureAndTheWriterKeepsRunning() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            writer.start();
            WriterJob<Integer> bad = writer.submitJob(() -> {
                throw new AssertionError("boom");
            });
            assertThrows(java.util.concurrent.ExecutionException.class, () -> bad.done().get(5, TimeUnit.SECONDS));
            assertTrue(bad.done().isCompletedExceptionally());
            assertEquals(7, writer.submitJob(() -> 7).await(5_000, 10_000));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void submitJobRethrowsIOException() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            writer.start();
            WriterJob<Integer> job = writer.submitJob(() -> {
                throw new IOException("x");
            });
            IOException e = assertThrows(IOException.class, () -> job.await(2_000, 10_000));
            assertFalse(e instanceof StorageBusyException);
            assertEquals("x", e.getMessage());
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void runOnWriterTimeoutCancelsQueuedJob() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            writer.start();
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch running = new CountDownLatch(1);
            WriterJob<Integer> blocker = occupy(writer, release, running);
            assertTrue(running.await(5, TimeUnit.SECONDS));
            AtomicBoolean ran = new AtomicBoolean();
            assertThrows(IOException.class, () -> writer.runOnWriter(() -> {
                ran.set(true);
                return 1;
            }, 100));
            release.countDown();
            blocker.done().get(5, TimeUnit.SECONDS);
            assertEquals(0, writer.submitJob(() -> 0).await(5_000, 10_000));
            assertFalse(ran.get());
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void connectionOnWriterOnlyOnWriterThread() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            writer.start();
            assertThrows(IllegalStateException.class, writer::connectionOnWriter);
            assertNotNull(writer.submitJob(writer::connectionOnWriter).await(5_000, 10_000));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void writerTimeoutClamps() {
        assertEquals(2_000, SqliteWriter.clampSubmitTimeoutMs(2_000));
        assertEquals(100, SqliteWriter.clampSubmitTimeoutMs(1));
        assertEquals(60_000, SqliteWriter.clampSubmitTimeoutMs(99_999));
        assertEquals(2_500, SqliteWriter.clampSubmitTimeoutMs(2_500));
    }

    /** One run of the 4-arg async read: what {@code onRows} and {@code onFailed} each saw. */
    private record AsyncRead(List<List<JsonObject>> rows, List<Throwable> failures, CountDownLatch done) {
        static AsyncRead create() {
            return new AsyncRead(new ArrayList<>(), new ArrayList<>(), new CountDownLatch(1));
        }
    }

    /** R51 T5-0 m6: a read error reaches onFailed, not onRows, so a caller's "already asked" flag can be cleared. */
    @Test
    void anAsyncRollupReadThatErrorsCallsOnFailed() throws Exception {
        SqliteWriter writer = openWriter();
        writer.start();
        try {
            AsyncRead seen = AsyncRead.create();
            writer.readAsync(() -> {
                throw new IllegalStateException("readRollups failed");
            }, rows -> {
                seen.rows().add(rows);
                seen.done().countDown();
            }, failure -> {
                seen.failures().add(failure);
                seen.done().countDown();
            });
            assertTrue(seen.done().await(10, TimeUnit.SECONDS));
            assertTrue(seen.rows().isEmpty());
            assertEquals(1, seen.failures().size());
            assertNotNull(seen.failures().get(0), "the error is handed over");
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void anAsyncRollupReadThatErrorsInTheRealQueryCallsOnFailed() throws Exception {
        SqliteWriter writer = openWriter();
        writer.start();
        try {
            writer.submitJob(() -> {
                writer.connectionOnWriter().createStatement().execute("DROP TABLE rollups");
                return null;
            }).done().get(10, TimeUnit.SECONDS);
            AsyncRead seen = AsyncRead.create();
            writer.readRollupsAsync(0, Long.MAX_VALUE / 2, rows -> {
                seen.rows().add(rows);
                seen.done().countDown();
            }, failure -> {
                seen.failures().add(failure);
                seen.done().countDown();
            });
            assertTrue(seen.done().await(10, TimeUnit.SECONDS));
            assertTrue(seen.rows().isEmpty());
            assertEquals(1, seen.failures().size());
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void anAsyncRollupReadThatGivesNoRowsCallsOnFailed() throws Exception {
        SqliteWriter writer = openWriter();
        writer.start();
        try {
            AsyncRead seen = AsyncRead.create();
            writer.readAsync(() -> null, rows -> {
                seen.rows().add(rows);
                seen.done().countDown();
            }, failure -> {
                seen.failures().add(failure);
                seen.done().countDown();
            });
            assertTrue(seen.done().await(10, TimeUnit.SECONDS));
            assertTrue(seen.rows().isEmpty());
            assertEquals(1, seen.failures().size());
            assertEquals(null, seen.failures().get(0), "no error, only no rows");
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void anOnRowsThatThrowsIsNotAFailedReadAndLeavesTheWriterWorking() throws Exception {
        SqliteWriter writer = openWriter();
        writer.start();
        try {
            AsyncRead seen = AsyncRead.create();
            CountDownLatch thrown = new CountDownLatch(1);
            writer.readAsync(List::of, rows -> {
                thrown.countDown();
                throw new IllegalStateException("the caller's handler broke");
            }, failure -> seen.failures().add(failure));
            assertTrue(thrown.await(10, TimeUnit.SECONDS));
            // the writer still serves reads
            writer.readRollupsAsync(0, Long.MAX_VALUE / 2, rows -> {
                seen.rows().add(rows);
                seen.done().countDown();
            }, failure -> seen.done().countDown());
            assertTrue(seen.done().await(10, TimeUnit.SECONDS));
            assertEquals(1, seen.rows().size());
            assertTrue(seen.failures().isEmpty(), "a throwing onRows is the caller's finally to handle");
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    private static final long THIN_NOW = 1_700_000_000L;

    /** Autocommit syncs the file on every row, so seed inside one transaction. */
    private static void insertInOneTransaction(java.sql.Connection c, int series,
            List<SqliteLiveDao.LivePointRow> rows) throws Exception {
        c.setAutoCommit(false);
        SqliteLiveDao.insertPoints(c, series, rows, 0, rows.size());
        c.commit();
        c.setAutoCommit(true);
    }

    /** 35,000 one-per-second rows, ten days old, in series 1. Returns the points seeded. */
    private List<LiveSeriesRetention.Point> seedOldRows() throws Exception {
        long base = THIN_NOW - 10L * 86400L;
        List<SqliteLiveDao.LivePointRow> rows = new ArrayList<>();
        List<LiveSeriesRetention.Point> points = new ArrayList<>();
        for (int i = 0; i < 35_000; i++) {
            rows.add(new SqliteLiveDao.LivePointRow(base + i, i % 17));
            points.add(new LiveSeriesRetention.Point(base + i, i % 17));
        }
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
            insertInOneTransaction(c, 1, rows);
        }
        return points;
    }

    private void assertSeriesEquals(List<LiveSeriesRetention.Point> input, long nowSec) throws Exception {
        List<LiveSeriesRetention.Point> expected = LiveSeriesRetention.downsample(input, nowSec, 24);
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
            List<SqliteLiveDao.LivePointRow> stored = SqliteLiveDao.points(c, 1, 0, nowSec + 1);
            assertEquals(expected.size(), stored.size());
            for (int i = 0; i < expected.size(); i++) {
                assertEquals(expected.get(i).epochSec(), stored.get(i).epochSec());
                assertEquals(expected.get(i).value(), stored.get(i).value(), 1e-9);
            }
        }
    }

    @Test
    void thinNeverRewritesMoreThanOneChunkPerTransaction() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            List<LiveSeriesRetention.Point> input = seedOldRows();
            long[] clock = {THIN_NOW};
            StorageTestHooks.setClock(writer, () -> clock[0]);
            List<Integer> chunks = new ArrayList<>();
            StorageTestHooks.setThinChunkObserver(writer, chunks::add);
            StorageTestHooks.flush(writer);
            clock[0] += 3600;
            StorageTestHooks.flush(writer);
            assertTrue(chunks.size() >= 4, "chunks: " + chunks);
            for (int rows : chunks) {
                assertTrue(rows <= 10_000, "chunk of " + rows);
            }
            assertSeriesEquals(input, THIN_NOW + 3600);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void failedChunkBacksOffThenResumes() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            List<LiveSeriesRetention.Point> input = seedOldRows();
            long[] clock = {THIN_NOW};
            StorageTestHooks.setClock(writer, () -> clock[0]);
            int[] asked = {0};
            StorageTestHooks.setThinFault(writer, () -> ++asked[0] == 2);
            StorageTestHooks.flush(writer);
            clock[0] += 3600;
            long failedAt = clock[0];
            StorageTestHooks.flush(writer);
            assertEquals(2, asked[0]);
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                int left = SqliteLiveDao.countPoints(c, 1);
                assertTrue(left < 35_000, "first chunk stays thinned, rows left " + left);
                assertTrue(left > 200, "rest not thinned yet, rows left " + left);
            }
            for (int i = 1; i < 600; i++) {
                clock[0] = failedAt + i;
                StorageTestHooks.flush(writer);
                assertEquals(2, asked[0], "attempt during backoff at +" + i);
            }
            clock[0] = failedAt + 600;
            StorageTestHooks.flush(writer);
            assertTrue(asked[0] > 2, "no attempt after the backoff");
            assertSeriesEquals(input, failedAt);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void eachChunkRestartsTheBusyClock() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            seedOldRows();
            long[] clock = {THIN_NOW};
            StorageTestHooks.setClock(writer, () -> clock[0]);
            List<Long> ages = new ArrayList<>();
            StorageTestHooks.setThinChunkObserver(writer, rows -> {
                ages.add(StorageTestHooks.busyAgeMs(writer));
                try {
                    Thread.sleep(300);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            StorageTestHooks.flush(writer);
            clock[0] += 3600;
            StorageTestHooks.flush(writer);
            assertTrue(ages.size() >= 4, "chunks: " + ages);
            for (long age : ages) {
                assertTrue(age < 250, "busy age " + age + " ms");
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void busyClockIsFreshBetweenChunksInsideAFlush() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            seedOldRows();
            long[] clock = {THIN_NOW};
            StorageTestHooks.setClock(writer, () -> clock[0]);
            StorageTestHooks.flush(writer);
            clock[0] += 3600;
            StorageTestHooks.setThinChunkObserver(writer, rows -> {
                try {
                    Thread.sleep(150);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            AtomicBoolean stop = new AtomicBoolean();
            long[] worst = {0};
            Thread poller = new Thread(() -> {
                while (!stop.get()) {
                    worst[0] = Math.max(worst[0], StorageTestHooks.busyAgeMs(writer));
                    Thread.onSpinWait();
                }
            });
            poller.start();
            StorageTestHooks.flush(writer);
            stop.set(true);
            poller.join();
            assertTrue(worst[0] < 400, "busy age after thinning was " + worst[0] + " ms; stale start restored");
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void thinCursorOfOneSeriesIsNeverUsedForAnother() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            List<LiveSeriesRetention.Point> input = seedOldRows();
            List<SqliteLiveDao.LivePointRow> rows = new ArrayList<>();
            for (LiveSeriesRetention.Point p : input) {
                rows.add(new SqliteLiveDao.LivePointRow(p.epochSec(), p.value()));
            }
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                insertInOneTransaction(c, 2, rows);
            }
            int[] asked = {0};
            StorageTestHooks.setThinFault(writer, () -> ++asked[0] == 6);
            assertThrows(IllegalStateException.class,
                    () -> StorageTestHooks.thin(writer, THIN_NOW + 3600, 24, 24 * 30, 90));
            StorageTestHooks.setThinFault(writer, null);
            StorageTestHooks.thin(writer, THIN_NOW + 3600, 24, 24 * 30, 90);
            assertSeriesEquals(input, THIN_NOW + 3600);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }
}
