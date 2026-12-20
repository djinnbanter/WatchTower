package dev.mcstatus.watchtower.core.live;


import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.SqliteLiveDao;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.util.ServerThread;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteMetricsStoreTest {

    @TempDir
    Path dir;

    private SqliteMetricsStore openStore(SqliteWriter writer) {
        SqliteMetricsStore store = new SqliteMetricsStore(writer);
        store.configureLive(1, 24, 30, dir.resolve("live-history.json"));
        store.configureRollups(dir.resolve("performance-rollups.json"), 90, true);
        return store;
    }

    private SqliteWriter openWriter() throws Exception {
        java.sql.Driver driver = SqliteTestSupport.loadRealDriver();
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        SqliteWriter writer = new SqliteWriter(c, driver);
        writer.start();
        return writer;
    }

    @Test
    void writeLiveSnapshotCreatesNoHistoryFiles() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            JsonObject snap = new JsonObject();
            snap.addProperty("mspt", 12.5);
            store.appendLive(snap);
            store.writeLiveSnapshot();
            assertFalse(Files.exists(dir.resolve("live-history.json")));
            assertFalse(Files.exists(dir.resolve("live-history-tail.jsonl")));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void queuedPointOlderThanSixtySecondsIsVisible() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            StorageTestHooks.pause(writer);
            long epoch = Instant.now().getEpochSecond() - 600;
            store.appendThermal(epoch, 55.5, 24.0);
            JsonObject hour = store.liveSamplesForHours(1, 2000);
            assertSinglePoint(hour, "thermal_package", 55.5);
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertTrue(SqliteLiveDao.points(c, LiveSeriesCodes.code("thermal_package"), epoch, epoch).isEmpty());
            }
            StorageTestHooks.resume(writer);
            StorageTestHooks.flush(writer);
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertEquals(55.5, SqliteLiveDao.points(
                        c, LiveSeriesCodes.code("thermal_package"), epoch, epoch).get(0).value());
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void oneMinuteReadDoesNotNeedACommittedRow() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            StorageTestHooks.pause(writer);
            JsonObject snap = new JsonObject();
            snap.addProperty("mspt", 11.0);
            store.appendLive(snap);
            JsonObject samples = store.liveSamplesForMinutes(1, 2000);
            assertSinglePoint(samples, "mspt", 11.0);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void sameSnapshotStoresTheSameSeries() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            JsonObject snap = fullSnapshot();
            store.appendLive(snap);
            LiveHistoryStore reference = new LiveHistoryStore();
            reference.configure(1, 24, 30, null);
            reference.append(snap);

            LiveHistoryStore.FlushSnapshot sqliteSnap = store.snapshotForFlush();
            LiveHistoryStore.FlushSnapshot refSnap = reference.snapshotForFlush();
            assertEquals(0, sqliteSnap.series().get("mem_available_gb").size());
            for (String name : LiveSeriesCodes.NAMES) {
                if ("mem_available_gb".equals(name)) {
                    continue;
                }
                assertEquals(refSnap.series().get(name), sqliteSnap.series().get(name), name);
            }

            long epoch = Instant.now().getEpochSecond() - 5;
            store.appendSystemBasics(epoch, 8.5, null, null, null);
            assertEquals(1, store.snapshotForFlush().series().get("mem_available_gb").size());
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void unknownCodeIsKeptAndOmitted() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
                 Statement s = c.createStatement()) {
                s.execute("INSERT INTO live_points(series, epoch_sec, value) VALUES (99, 1700000000, 1.0)");
            }
            JsonObject snap = new JsonObject();
            snap.addProperty("mspt", 5.0);
            store.appendLive(snap);
            store.writeLiveSnapshot();
            JsonObject samples = store.liveSamplesForHours(24, 2000);
            for (String key : samples.keySet()) {
                if (key.equals("hours") || key.equals("max_points") || key.equals("bucket_sec")) {
                    continue;
                }
                assertTrue(LiveSeriesCodes.NAMES.contains(key), key);
            }
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertEquals(1, SqliteLiveDao.countPoints(c, 99));
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void seriesMapIsWrittenOnce() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            store.appendLive(msptSnap(1.0));
            store.writeLiveSnapshot();
            String expected = LiveSeriesCodes.seriesMapJson().toString();
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertEquals(expected, SqliteLiveDao.getMeta(c, "series_map"));
            }
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
                 Statement s = c.createStatement()) {
                s.execute("UPDATE meta SET value = '{\"1\":\"wrong\"}' WHERE key = 'series_map'");
            }
            store.appendLive(msptSnap(2.0));
            store.writeLiveSnapshot();
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertEquals("{\"1\":\"wrong\"}", SqliteLiveDao.getMeta(c, "series_map"));
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void slowSeriesDoNotComeFromAppendLive() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            JsonObject snap = fullSnapshot();
            store.appendLive(snap);
            assertEquals(0, store.snapshotForFlush().series().get("mem_available_gb").size());

            long e1 = 1_700_000_010L;
            long e2 = 1_700_000_020L;
            store.appendSystemBasics(e1, 1.0, 2.0, 3.0, 4.0);
            store.appendSystemBasics(e2, 5.0, 6.0, 7.0, 8.0);
            assertEquals(2, store.snapshotForFlush().series().get("mem_available_gb").size());

            long same = 1_700_000_030L;
            store.appendSystemBasics(same, 1.0, null, null, null);
            store.appendSystemBasics(same, 9.0, null, null, null);
            var memSeries = store.snapshotForFlush().series().get("mem_available_gb");
            assertEquals(3, memSeries.size());
            assertEquals(
                    9.0,
                    memSeries.stream()
                            .filter(p -> p.epochSec() == same)
                            .findFirst()
                            .orElseThrow()
                            .value());
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void loadLiveRestoresFastSeriesForOneMinuteRead() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore first = openStore(writer);
            JsonObject snap = msptSnap(12.5);
            snap.addProperty("tps", 20.0);
            first.appendLive(snap);
            first.writeLiveSnapshot();
            SqliteMetricsStore second = openStore(writer);
            second.loadLive();
            JsonObject samples = second.liveSamplesForMinutes(1, 2000);
            assertSinglePoint(samples, "mspt", 12.5);
            assertSinglePoint(samples, "tps", 20.0);
            assertEquals(snap, second.latest().getAsJsonObject("latest"));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    /** R53 T4 fix 1 (M4): a second with no MSPT still restores its players, heap and cpu points at boot. */
    @Test
    void loadLiveRestoresPointsFromASecondWithoutMspt() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore first = openStore(writer);
            JsonObject snap = new JsonObject();
            snap.addProperty("players_online", 4);
            snap.addProperty("host_cpu_pct", 31.5);
            JsonObject heap = new JsonObject();
            heap.addProperty("used", 2048.0);
            snap.add("heap_mb", heap);
            first.appendLive(snap);
            first.writeLiveSnapshot();
            SqliteMetricsStore second = openStore(writer);
            second.loadLive();
            JsonObject samples = second.liveSamplesForMinutes(1, 2000);
            assertEquals(0, samples.getAsJsonArray("mspt").size(), "no reading, no point");
            assertSinglePoint(samples, "players", 4.0);
            assertSinglePoint(samples, "heap_mb", 2048.0);
            assertSinglePoint(samples, "host_cpu", 31.5);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    /** A crash always ends the previous run, so its window is older than anything restored at boot. */
    @Test
    void windowBeforeACrashInTheLastRunComesFromTheDatabase() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            long crash = Instant.now().getEpochSecond() - 2 * 3600;
            LiveHistoryStore expected = new LiveHistoryStore();
            expected.configure(1, 24, 30, null);
            for (int i = 0; i < 900; i += 5) {
                long epoch = crash - 840 + i;
                double tps = 20.0 - (i % 40) * 0.1;
                double mspt = 30.0 + (i % 60);
                int players = 3 + i / 300;
                writer.enqueueLive(LiveSeriesCodes.code("tps"), epoch, tps);
                writer.enqueueLive(LiveSeriesCodes.code("mspt"), epoch, mspt);
                writer.enqueueLive(LiveSeriesCodes.code("players"), epoch, players);
                JsonObject snap = new JsonObject();
                snap.addProperty("tps", tps);
                snap.addProperty("mspt", mspt);
                snap.addProperty("players_online", players);
                expected.setClockForTest(() -> epoch);
                expected.append(snap);
            }
            StorageTestHooks.flush(writer);

            SqliteMetricsStore afterRestart = openStore(writer);
            afterRestart.loadLive();
            JsonObject window = afterRestart.liveWindowBefore(crash, 10);

            assertFalse(window.has("unavailable_reason"), "the database holds the ten minutes before the crash");
            assertEquals(expected.getWindowBefore(crash, 10), window);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void loadLiveRestoresCommittedPointForOneMinuteRead() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore first = openStore(writer);
            long epoch = Instant.now().getEpochSecond() - 30;
            first.appendThermal(epoch, 77.7, null);
            first.writeLiveSnapshot();
            SqliteMetricsStore second = openStore(writer);
            second.loadLive();
            JsonObject samples = second.liveSamplesForMinutes(1, 2000);
            assertSinglePoint(samples, "thermal_package", 77.7);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void loadLiveFromServerThreadRestoresOneMinuteRead() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore first = openStore(writer);
            long epoch = Instant.now().getEpochSecond() - 30;
            first.appendThermal(epoch, 88.8, null);
            first.writeLiveSnapshot();
            SqliteMetricsStore second = openStore(writer);
            AtomicReference<JsonObject> samples = new AtomicReference<>();
            AtomicReference<Throwable> err = new AtomicReference<>();
            Thread server = new Thread(
                    () -> {
                        ServerThread.bind(Thread.currentThread());
                        try {
                            second.loadLive();
                            // D14: loadLive returns at once; the restored points land when the writer answers.
                            long deadline = System.nanoTime() + 5_000_000_000L;
                            JsonObject got = second.liveSamplesForMinutes(1, 2000);
                            while (got.getAsJsonArray("thermal_package").size() == 0
                                    && System.nanoTime() < deadline) {
                                Thread.sleep(25);
                                got = second.liveSamplesForMinutes(1, 2000);
                            }
                            samples.set(got);
                        } catch (Throwable t) {
                            err.set(t);
                        } finally {
                            ServerThread.unbind();
                        }
                    },
                    "Server thread");
            server.start();
            server.join();
            assertEquals(null, err.get());
            assertSinglePoint(samples.get(), "thermal_package", 88.8);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void serverThreadCanSubmitAndWaitWithoutRunningSql() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            store.appendLive(msptSnap(3.0));
            AtomicReference<Throwable> err = new AtomicReference<>();
            Thread server = new Thread(
                    () -> {
                        ServerThread.bind(Thread.currentThread());
                        try {
                            store.flushLive();
                        } catch (Throwable t) {
                            err.set(t);
                        } finally {
                            ServerThread.unbind();
                        }
                    },
                    "Server thread");
            server.start();
            server.join();
            assertEquals(null, err.get());
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void liveLatestIsRestored() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore first = openStore(writer);
            JsonObject snap = msptSnap(42.0);
            first.appendLive(snap);
            first.writeLiveSnapshot();
            SqliteMetricsStore second = openStore(writer);
            second.loadLive();
            assertEquals(snap, second.latest().getAsJsonObject("latest"));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    /** D14: a slow disk answers loadLive after the first fresh sample. The old "latest" must not come back. */
    @Test
    void lateLoadLiveDoesNotBringBackTheOldLatest() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore first = openStore(writer);
            first.appendLive(msptSnap(42.0));
            first.writeLiveSnapshot();
            SqliteMetricsStore second = openStore(writer);
            java.util.concurrent.CountDownLatch hold = new java.util.concurrent.CountDownLatch(1);
            writer.submitJob(() -> {
                hold.await();
                return null;
            });
            JsonObject fresh = msptSnap(77.0);
            AtomicReference<Throwable> err = new AtomicReference<>();
            Thread server = new Thread(() -> {
                ServerThread.bind(Thread.currentThread());
                try {
                    second.loadLive();
                    second.appendLive(fresh);
                } catch (Throwable t) {
                    err.set(t);
                } finally {
                    ServerThread.unbind();
                }
            }, "Server thread");
            server.start();
            server.join();
            assertEquals(null, err.get());
            hold.countDown();
            // wait until the late answer has been applied: a job queued behind it has then run
            writer.submitJob(() -> null).await(5_000, 10_000);
            Thread.sleep(200);
            assertEquals(fresh, second.latest().getAsJsonObject("latest"));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    /** m1: the boot backfill asks rollupsEmpty; once the writer has answered, the answer is exact. */
    @Test
    void rollupsEmptyOnTheServerThreadBecomesExactAfterTheWriterAnswers() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore empty = openStore(writer);
            AtomicReference<Boolean> answer = new AtomicReference<>();
            Thread server = new Thread(() -> {
                ServerThread.bind(Thread.currentThread());
                try {
                    empty.rollupsEmpty();
                    long deadline = System.nanoTime() + 5_000_000_000L;
                    boolean v = false;
                    while (!v && System.nanoTime() < deadline) {
                        Thread.sleep(25);
                        v = empty.rollupsEmpty();
                    }
                    answer.set(v);
                } catch (Throwable t) {
                    answer.set(null);
                } finally {
                    ServerThread.unbind();
                }
            }, "Server thread");
            server.start();
            server.join();
            assertEquals(Boolean.TRUE, answer.get());
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void serverThreadCannotReadThroughThePool() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            AtomicReference<Throwable> err = new AtomicReference<>();
            Thread server = new Thread(
                    () -> {
                        ServerThread.bind(Thread.currentThread());
                        try {
                            writer.readPoints(1, 0, Long.MAX_VALUE);
                        } catch (Throwable t) {
                            err.set(t);
                        } finally {
                            ServerThread.unbind();
                        }
                    },
                    "Server thread");
            server.start();
            server.join();
            assertTrue(err.get() instanceof IllegalStateException);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void rollupSummaryOnTheServerThreadReadsThroughTheWriter() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            store.appendRollup(rollupRow(3 * 3600, 12.0));
            store.appendRollup(rollupRow(600, 19.9));
            store.flushRollups();
            assertTrue(writer.queuedRollups().isEmpty());

            JsonObject summary = store.rollupSummary(24);
            java.util.List<JsonObject> rows = store.rollupsForHours(24);
            JsonObject api = store.rollupApiResponse(24);
            assertEquals(2, rows.size());

            AtomicReference<JsonObject> serverSummary = new AtomicReference<>();
            AtomicReference<java.util.List<JsonObject>> serverRows = new AtomicReference<>();
            AtomicReference<JsonObject> serverApi = new AtomicReference<>();
            AtomicReference<Throwable> err = new AtomicReference<>();
            Thread server = new Thread(
                    () -> {
                        ServerThread.bind(Thread.currentThread());
                        try {
                            serverSummary.set(store.rollupSummary(24));
                            serverRows.set(store.rollupsForHours(24));
                            serverApi.set(store.rollupApiResponse(24));
                        } catch (Throwable t) {
                            err.set(t);
                        } finally {
                            ServerThread.unbind();
                        }
                    },
                    "Server thread");
            server.start();
            server.join();
            assertEquals(null, err.get());
            assertEquals(summary, serverSummary.get());
            assertEquals(rows, serverRows.get());
            assertEquals(api, serverApi.get());
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void rollupReadOffTheServerThreadStillUsesTheReadPool() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            store.appendRollup(rollupRow(600, 12.0));
            store.flushRollups();
            writer.setSubmitTimeoutMs(1);
            StorageTestHooks.pause(writer);
            long start = System.nanoTime();
            assertEquals(1, store.rollupsForHours(24).size());
            assertEquals(1, store.rollupSummary(24).get("sample_minutes").getAsInt());
            assertTrue(System.nanoTime() - start < 500_000_000L, "read waited on the paused writer");
            StorageTestHooks.resume(writer);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void repeatedRollupReadsInOnePollShareOneDatabaseLoad() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            store.appendRollup(rollupRow(3 * 3600, 12.0));
            store.appendRollup(rollupRow(600, 19.9));
            store.flushRollups();

            int before = store.rollupLoadsForTest();
            assertEquals(2, store.rollupsForHours(168).size());
            store.rollupSummary(168);
            store.rollupApiResponse(168);
            assertEquals(2, store.rollupsForHours(168).size());
            assertEquals(1, store.rollupLoadsForTest() - before, "one load serves the whole poll");

            // A caller changing its copy must not change what the next caller sees.
            store.rollupsForHours(168).get(0).addProperty("tps_avg", -1);
            assertTrue(store.rollupsForHours(168).get(0).get("tps_avg").getAsDouble() != -1);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void aNewRollupRowIsVisibleToTheNextRead() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            store.appendRollup(rollupRow(3 * 3600, 12.0));
            store.flushRollups();
            assertEquals(1, store.rollupsForHours(168).size());
            store.appendRollup(rollupRow(600, 19.9));
            assertEquals(2, store.rollupsForHours(168).size(), "queued row shows before it is flushed");
            store.flushRollups();
            assertEquals(2, store.rollupsForHours(168).size());
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void theRollupCacheHoldsOnlyAFewWindows() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            store.appendRollup(rollupRow(600, 19.9));
            store.flushRollups();
            for (int hours = 1; hours <= 200; hours++) {
                store.rollupsForHours(hours);
            }
            assertTrue(store.rollupCacheSizeForTest() <= 4, "cache grew to " + store.rollupCacheSizeForTest());
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void anExpiredRollupWindowIsDroppedByTheNextCallEvenOnAHit() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            store.appendRollup(rollupRow(600, 19.9));
            store.flushRollups();
            java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(1_000_000_000L);
            store.nanoClock = now::get;
            store.rollupsForHours(1);
            store.rollupsForHours(2);
            assertEquals(2, store.rollupCacheSizeForTest());
            now.addAndGet(3_000_000_000L);
            store.rollupsForHours(3);
            now.addAndGet(2_500_000_000L); // windows 1 and 2 are now past the five second age limit, window 3 is not
            store.rollupsForHours(3); // a hit, not a miss
            assertEquals(1, store.rollupCacheSizeForTest(), "the two expired windows were dropped");
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    static JsonObject rollupRow(long agoSec, double tps) {
        long minute = Instant.now().getEpochSecond() - agoSec;
        minute -= minute % 60;
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        acc.addSample(tps, 20.0, 3, 2.0, 6.0, 30.0, 19.5);
        return acc.finalizeRow(minute);
    }

    private static JsonObject msptSnap(double mspt) {
        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", mspt);
        return snap;
    }

    /** R51 T5-0 n3: a read the writer refused must not leave the "already asked" flag set for good. */
    @Test
    void aFailedRollupReadOnTheServerThreadDoesNotBlockTheNextOne() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            StorageTestHooks.fail(writer, new IllegalStateException("writer gone"));
            AtomicReference<Boolean> stuckAfterFirst = new AtomicReference<>();
            AtomicReference<Boolean> readyAnswer = new AtomicReference<>();
            Thread server = new Thread(() -> {
                ServerThread.bind(Thread.currentThread());
                try {
                    readyAnswer.set(store.rollupsReady(24));
                    stuckAfterFirst.set(store.rollupLoadAskedForTest());
                } catch (Throwable t) {
                    stuckAfterFirst.set(null);
                } finally {
                    ServerThread.unbind();
                }
            }, "Server thread");
            server.start();
            server.join();
            assertEquals(Boolean.FALSE, readyAnswer.get(), "no rows yet, so not ready");
            assertEquals(Boolean.FALSE, stuckAfterFirst.get(),
                    "a failed read clears the flag, so a later server-thread read can start again");
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    /** R51 T5-0 m6: a read that fails inside the database (not a stopped writer) also clears the flag. */
    @Test
    void aRollupReadThatErrorsInTheDatabaseDoesNotBlockTheNextOne() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            writer.submitJob(() -> {
                writer.connectionOnWriter().createStatement().execute("DROP TABLE rollups");
                return null;
            }).done().get(10, java.util.concurrent.TimeUnit.SECONDS);
            Thread server = new Thread(() -> {
                ServerThread.bind(Thread.currentThread());
                try {
                    store.rollupsReady(24);
                } finally {
                    ServerThread.unbind();
                }
            }, "Server thread");
            server.start();
            server.join();
            long deadline = System.nanoTime() + 10_000_000_000L;
            while (store.rollupLoadAskedForTest() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(false, store.rollupLoadAskedForTest(), "the failed read gave the flag back");
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    /** R51 T5e-3 (T4 n1): each window has its own "already asked" flag, so two windows asked in one tick both load. */
    @Test
    void twoWindowsAskedInOneServerTickBothLoad() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            Thread server = new Thread(() -> {
                ServerThread.bind(Thread.currentThread());
                try {
                    store.rollupsReady(24);
                    store.rollupsReady(24 * 7);
                } finally {
                    ServerThread.unbind();
                }
            }, "Server thread");
            server.start();
            server.join();
            long deadline = System.nanoTime() + 10_000_000_000L;
            while ((store.rollupCacheSizeForTest() < 2 || store.rollupLoadAskedForTest())
                    && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(2, store.rollupCacheSizeForTest(), "both windows were read, not only the first");
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    /** R51 T5e-3 (T4 n2): a cache entry past its age limit is not "ready"; the read is asked for again. */
    @Test
    void anOldCacheEntryCountsAsNotReady() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            AtomicReference<Boolean> first = new AtomicReference<>();
            AtomicReference<Boolean> later = new AtomicReference<>();
            Thread server = new Thread(() -> {
                ServerThread.bind(Thread.currentThread());
                try {
                    first.set(store.rollupsReady(24));
                    long deadline = System.nanoTime() + 10_000_000_000L;
                    while (!Boolean.TRUE.equals(store.rollupsReady(24)) && System.nanoTime() < deadline) {
                        Thread.sleep(20);
                    }
                    Thread.sleep(5_300); // past the five second age limit
                    later.set(store.rollupsReady(24));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    ServerThread.unbind();
                }
            }, "Server thread");
            server.start();
            server.join();
            assertEquals(Boolean.FALSE, first.get());
            assertEquals(Boolean.FALSE, later.get(), "an entry older than the limit is asked for again");
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    /**
     * R51 T5e-3 (T4 n5): the boot backfill on SQLite. On the Server thread the empty check does not wait: it says
     * "not empty" until the writer has answered, then "empty"; the backfill then fills the table from live history.
     */
    @Test
    void theBootBackfillRunsOnAnEmptySqliteStoreAndFillsIt() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            java.util.concurrent.atomic.AtomicBoolean sawEmpty = new java.util.concurrent.atomic.AtomicBoolean();
            Thread server = new Thread(() -> {
                ServerThread.bind(Thread.currentThread());
                try {
                    long deadline = System.nanoTime() + 10_000_000_000L;
                    while (!sawEmpty.get() && System.nanoTime() < deadline) {
                        sawEmpty.set(store.rollupsEmpty());
                        Thread.sleep(20);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    ServerThread.unbind();
                }
            }, "Server thread");
            server.start();
            server.join();
            assertTrue(sawEmpty.get(), "the empty answer arrives without the tick waiting for it");

            long base = Instant.now().getEpochSecond() - 2 * 3600;
            base -= base % 60;
            java.util.List<LiveSeriesRetention.Point> tps = new java.util.ArrayList<>();
            java.util.List<LiveSeriesRetention.Point> mspt = new java.util.ArrayList<>();
            for (int i = 0; i < 6; i++) {
                long t = base + (long) i * 30;
                tps.add(new LiveSeriesRetention.Point(t, 19.0 + (i % 2)));
                mspt.add(new LiveSeriesRetention.Point(t, 30.0 + i));
            }
            java.util.Map<String, java.util.List<LiveSeriesRetention.Point>> series = new java.util.LinkedHashMap<>();
            series.put("tps", tps);
            series.put("mspt", mspt);
            JsonObject liveHistory = LiveHistoryStore.toJson(new LiveHistoryStore.FlushSnapshot(
                    LiveHistoryStore.SCHEMA, 1, 24, new JsonObject(), series));
            assertEquals(3, store.backfillRollups(liveHistory, 19.5));
            assertFalse(store.rollupsEmpty(), "the queued rows count at once");
            assertEquals(3, store.rollupsForHours(24).size());
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    private static JsonObject fullSnapshot() {
        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 12.0);
        snap.addProperty("tps", 20.0);
        snap.addProperty("host_cpu_pct", 30.0);
        snap.addProperty("cpu_cores_used", 4.0);
        snap.addProperty("players_online", 2);
        JsonObject heap = new JsonObject();
        heap.addProperty("used", 512.0);
        snap.add("heap_mb", heap);
        snap.addProperty("gc_pause_pct", 1.5);
        snap.addProperty("net_rx_mbps", 1.0);
        snap.addProperty("net_tx_mbps", 2.0);
        snap.addProperty("disk_read_mb_s", 3.0);
        snap.addProperty("disk_write_mb_s", 4.0);
        snap.addProperty("mem_available_gb", 99.0);
        return snap;
    }

    @Test
    void appendLiveDoesNotCopyTheSeries() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            int before = store.liveForTest().snapshotCopiesForTest.get();
            for (int i = 0; i < 5; i++) {
                JsonObject snap = new JsonObject();
                snap.addProperty("mspt", 10.0 + i);
                store.appendLive(snap);
            }
            assertEquals(0, store.liveForTest().snapshotCopiesForTest.get() - before);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void snapshotWithoutMsptKeepsItsOwnSecond() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            long t0 = Instant.now().getEpochSecond() - 20;
            java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(t0);
            store.setClockForTest(now::get);
            JsonObject first = new JsonObject();
            first.addProperty("mspt", 12.0);
            first.addProperty("players_online", 1);
            store.appendLive(first);
            now.set(t0 + 4);
            JsonObject second = new JsonObject();
            second.addProperty("players_online", 2);
            store.appendLive(second);
            StorageTestHooks.flush(writer);
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                var rows = SqliteLiveDao.points(c, LiveSeriesCodes.code("players"), t0, t0 + 4);
                assertEquals(2, rows.size());
                assertEquals(t0, rows.get(0).epochSec());
                assertEquals(1.0, rows.get(0).value(), 0.001);
                assertEquals(t0 + 4, rows.get(1).epochSec());
                assertEquals(2.0, rows.get(1).value(), 0.001);
            }
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    private static void assertSinglePoint(JsonObject samples, String series, double value) {
        JsonArray arr = samples.getAsJsonArray(series);
        assertEquals(1, arr.size(), series);
        assertEquals(value, arr.get(0).getAsJsonObject().get("v").getAsDouble(), 1e-9, series);
    }
}
