package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveHistoryStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void appendRecordsExtendedSeries() throws Exception {
        LiveHistoryStore store = new LiveHistoryStore();
        Path disk = tempDir.resolve("live-history.json");
        store.configure(1, 24, 30, disk);

        JsonObject snap = new JsonObject();
        snap.addProperty("tps", 19.8);
        snap.addProperty("mspt", 2.5);
        snap.addProperty("host_cpu_pct", 42.0);
        snap.addProperty("cpu_cores_used", 3.0);
        snap.addProperty("players_online", 3);
        JsonObject heap = new JsonObject();
        heap.addProperty("used", 4096);
        heap.addProperty("max", 8192);
        snap.add("heap_mb", heap);

        store.append(snap);
        store.appendSystemBasics(Instant.now().getEpochSecond(), 8.5, null, null, 12.0);
        store.flushToDisk();

        JsonObject samples = store.getSamples(1);
        assertEquals(1, samples.getAsJsonArray("tps").size());
        assertEquals(1, samples.getAsJsonArray("heap_mb").size());
        assertEquals(1, samples.getAsJsonArray("host_cpu").size());
        assertEquals(1, samples.getAsJsonArray("cpu_cores").size());
        assertEquals(3.0, samples.getAsJsonArray("cpu_cores").get(0).getAsJsonObject().get("v").getAsDouble(), 0.01);
        assertEquals(1, samples.getAsJsonArray("mem_available_gb").size());
        assertEquals(1, samples.getAsJsonArray("disk_use_pct").size());

        store.loadFromDisk();
        JsonObject reloaded = store.getSamples(1);
        assertTrue(reloaded.getAsJsonArray("tps").size() >= 1);
    }

    @Test
    void appendIoMetricsPersistsNetworkAndDiskSeries() throws Exception {
        LiveHistoryStore store = new LiveHistoryStore();
        Path disk = tempDir.resolve("live-history-io.json");
        store.configure(1, 24, 30, disk);

        long epoch = Instant.now().getEpochSecond();
        store.appendIoMetrics(epoch, 12.5, 3.2, 4.1, 0.8);
        store.flushToDisk();

        JsonObject samples = store.getSamples(1);
        assertEquals(1, samples.getAsJsonArray("net_rx_mbps").size());
        assertEquals(1, samples.getAsJsonArray("net_tx_mbps").size());
        assertEquals(1, samples.getAsJsonArray("disk_read_mb_s").size());
        assertEquals(1, samples.getAsJsonArray("disk_write_mb_s").size());

        store.loadFromDisk();
        JsonObject reloaded = store.getSamples(1);
        assertTrue(reloaded.getAsJsonArray("net_rx_mbps").size() >= 1);
        assertTrue(reloaded.getAsJsonArray("disk_read_mb_s").size() >= 1);
    }

    @Test
    void getSamplesForMinutesUsesSubHourWindow() throws Exception {
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, tempDir.resolve("live-history-minutes.json"));

        JsonObject snap = new JsonObject();
        snap.addProperty("tps", 20.0);
        snap.addProperty("mspt", 1.0);
        store.append(snap);

        JsonObject tenMin = store.getSamplesForMinutes(10);
        assertEquals(1, tenMin.getAsJsonArray("tps").size());
        assertEquals(10, tenMin.get("minutes").getAsInt());
    }

    @Test
    void getSamplesSupportsLongRetentionWindow() throws Exception {
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 2160, 30, tempDir.resolve("live-history-long.json"));

        JsonObject snap = new JsonObject();
        snap.addProperty("tps", 19.0);
        snap.addProperty("mspt", 2.0);
        store.append(snap);

        JsonObject week = store.getSamples(168);
        assertEquals(1, week.getAsJsonArray("tps").size());
        assertEquals(168, week.get("hours").getAsInt());
    }

    @Test
    void getSamplesForMinutesRespectsMaxPointsCap() throws Exception {
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, tempDir.resolve("live-history-cap.json"));

        for (int i = 0; i < 5; i++) {
            JsonObject snap = new JsonObject();
            snap.addProperty("tps", 18.0 + i * 0.2);
            snap.addProperty("mspt", 1.0 + i);
            store.append(snap);
        }

        JsonObject capped = store.getSamplesForMinutes(60, 100);
        JsonArray tps = capped.getAsJsonArray("tps");
        assertTrue(tps.size() >= 1);
        assertEquals(100, capped.get("max_points").getAsInt());
    }

    @Test
    void getWindowBeforeSlicesSeriesEndingAtCrash() throws Exception {
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, tempDir.resolve("live-history-window.json"));

        long end = Instant.now().getEpochSecond();
        for (int i = 0; i < 5; i++) {
            JsonObject snap = new JsonObject();
            snap.addProperty("tps", 19.0 + i * 0.1);
            snap.addProperty("mspt", 10.0 + i);
            store.append(snap);
        }

        JsonObject window = store.getWindowBefore(end, 10);
        JsonObject tps = window.getAsJsonObject("tps");
        assertTrue(tps.getAsJsonArray("points").size() > 0);
        assertTrue(tps.has("min"));
        assertTrue(tps.has("max"));
        assertEquals(10, window.get("window_minutes").getAsInt());
    }

    @Test
    void flushListenerReplacesInlineDiskWrite() throws Exception {
        Path disk = tempDir.resolve("live-history-listener.json");
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 0, disk);
        AtomicInteger calls = new AtomicInteger();
        store.setFlushListener(calls::incrementAndGet);

        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 42.0);
        store.append(snap);

        assertTrue(calls.get() >= 1, "flush listener must be invoked when a flush is due");
        assertFalse(Files.exists(disk), "listener path must not write on the calling thread");
    }

    @Test
    void snapshotForFlushWritesSameShapeAsInlineFlush() throws Exception {
        Path inline = tempDir.resolve("live-history-inline.json");
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 0, inline);
        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 21.5);
        snap.addProperty("tps", 20.0);
        snap.addProperty("players_online", 3);
        store.append(snap);
        store.flushToDisk();

        Path offThread = tempDir.resolve("live-history-offthread.json");
        LiveHistoryStore.writeSnapshot(offThread, store.snapshotForFlush());

        JsonObject a = JsonParser.parseString(Files.readString(inline, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject b = JsonParser.parseString(Files.readString(offThread, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(a, b, "off-thread snapshot must produce the same file content as the inline flush");
        assertEquals(LiveHistoryStore.SCHEMA, b.get("schema").getAsInt());
        assertTrue(b.getAsJsonObject("series").has("mspt"));
        assertTrue(b.getAsJsonObject("series").has("thermal_ambient"));
    }

    @Test
    void writeSnapshotLeavesNoTempFileBehind() throws Exception {
        Path disk = tempDir.resolve("live-history-atomic.json");
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, disk);
        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 10.0);
        store.append(snap);

        LiveHistoryStore.writeSnapshot(disk, store.snapshotForFlush());

        assertTrue(Files.isRegularFile(disk));
        assertFalse(Files.exists(disk.resolveSibling(disk.getFileName() + ".tmp")),
                "atomic write must clean up its temp file");
    }

    @Test
    void appendKeepsRawPointsUntilCompactForFlush() throws Exception {
        LiveHistoryStore store = new LiveHistoryStore();
        Path disk = tempDir.resolve("live-history-raw.json");
        store.configure(1, 2160, 30, disk);
        long now = Instant.now().getEpochSecond();
        int raw = 120;
        List<LiveSeriesRetention.Point> mspt = new ArrayList<>();
        for (int i = 0; i < raw; i++) {
            long t = now - 2L * 24 * 3600 + i * 30L;
            mspt.add(new LiveSeriesRetention.Point(t, i));
        }
        Map<String, List<LiveSeriesRetention.Point>> seeded = new LinkedHashMap<>();
        seeded.put("mspt", mspt);
        LiveHistoryStore.writeSnapshot(disk, new LiveHistoryStore.FlushSnapshot(
                LiveHistoryStore.SCHEMA, 1, 2160, new JsonObject(), seeded));
        store.loadFromDisk();
        for (int i = 0; i < raw; i++) {
            long t = now - 2L * 24 * 3600 + i * 30L;
            store.appendIoMetrics(t, (double) i, null, null, null);
            store.appendThermal(t, (double) i, null);
        }

        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 4.0);
        store.append(snap);

        assertEquals(raw, rawCount(store, "net_rx_mbps"),
                "appendIoMetrics must keep every raw point until compactForFlush");
        assertEquals(raw, rawCount(store, "thermal_package"),
                "appendThermal must keep every raw point until compactForFlush");
        assertEquals(raw + 1, rawCount(store, "mspt"),
                "append must keep loaded raw points until compactForFlush");

        store.compactForFlush();

        assertTrue(seriesCount(store, "net_rx_mbps") < raw,
                "compactForFlush must bucket points older than a day");
        assertTrue(seriesCount(store, "thermal_package") < raw,
                "compactForFlush must bucket thermal points older than a day");
        assertTrue(seriesCount(store, "mspt") < raw + 1,
                "compactForFlush must bucket the loaded mspt points");
    }

    @Test
    void pointAppendedAfterCopySurvivesTheSwap() throws Exception {
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 2160, 30, tempDir.resolve("live-history-race.json"));
        long t0 = Instant.now().getEpochSecond() - 10;
        store.appendIoMetrics(t0, 1.0, null, null, null);

        CountDownLatch copied = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        store.setBeforePruneForTest(() -> {
            copied.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("prune pause was not released");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        });

        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread compactor = new Thread(() -> {
            try {
                store.compactForFlush();
            } catch (Throwable t) {
                error.set(t);
            }
        });
        compactor.start();
        try {
            assertTrue(copied.await(5, TimeUnit.SECONDS),
                    "compactForFlush must pause after the copy and before the prune");
            long newer = t0 + 5;
            Thread appender = new Thread(() -> store.appendIoMetrics(newer, 9.0, null, null, null));
            appender.start();
            appender.join(3000);
            assertFalse(appender.isAlive(),
                    "append during the prune must not block on the store lock");
        } finally {
            release.countDown();
        }
        compactor.join(5000);
        assertFalse(compactor.isAlive(), "compactForFlush must finish after the prune is released");
        if (error.get() != null) {
            throw new AssertionError("compactForFlush failed", error.get());
        }

        JsonArray rx = store.getSamples(1, 5000).getAsJsonArray("net_rx_mbps");
        assertEquals(2, rx.size(), "the point appended after the copy must still be in the list");
        boolean found = false;
        for (var el : rx) {
            if (el.getAsJsonObject().get("v").getAsDouble() == 9.0) {
                found = true;
            }
        }
        assertTrue(found, "the point appended after the copy must survive the swap");
    }

    @Test
    void secondCompactionWaitsForTheFirst() throws Exception {
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 2160, 30, tempDir.resolve("live-history-two-compactors.json"));
        store.appendIoMetrics(Instant.now().getEpochSecond() - 10, 1.0, null, null, null);

        CountDownLatch firstCopied = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger entered = new AtomicInteger();
        store.setBeforePruneForTest(() -> {
            if (entered.incrementAndGet() > 1) {
                return;
            }
            firstCopied.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        Thread first = new Thread(store::compactForFlush);
        Thread second = new Thread(store::compactForFlush);
        first.start();
        try {
            assertTrue(firstCopied.await(5, TimeUnit.SECONDS));
            second.start();
            second.join(500);
            assertTrue(second.isAlive(),
                    "a second compaction must not copy and swap while the first is between its copy and its swap");
            assertEquals(1, entered.get(), "the second compaction must not have taken its copy yet");
        } finally {
            release.countDown();
        }
        first.join(5000);
        second.join(5000);
        assertFalse(first.isAlive());
        assertFalse(second.isAlive());
        assertEquals(1, store.getSamples(1, 5000).getAsJsonArray("net_rx_mbps").size());
    }

    @Test
    void sameEpochPointAppendedDuringPruneSurvivesTheSwap() throws Exception {
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 2160, 30, tempDir.resolve("live-history-same-epoch.json"));
        long epoch = Instant.now().getEpochSecond() - 10;
        store.appendIoMetrics(epoch, 1.0, null, null, null);

        CountDownLatch copied = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        store.setBeforePruneForTest(() -> {
            copied.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("prune pause was not released");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        });

        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread compactor = new Thread(() -> {
            try {
                store.compactForFlush();
            } catch (Throwable t) {
                error.set(t);
            }
        });
        compactor.start();
        try {
            assertTrue(copied.await(5, TimeUnit.SECONDS),
                    "compactForFlush must pause after the copy and before the prune");
            Thread appender = new Thread(() -> store.appendIoMetrics(epoch, 7.5, null, null, null));
            appender.start();
            appender.join(3000);
            assertFalse(appender.isAlive(),
                    "append during the prune must not block on the store lock");
        } finally {
            release.countDown();
        }
        compactor.join(5000);
        assertFalse(compactor.isAlive(), "compactForFlush must finish after the prune is released");
        if (error.get() != null) {
            throw new AssertionError("compactForFlush failed", error.get());
        }

        List<LiveSeriesRetention.Point> rx = store.snapshotForFlush().series().get("net_rx_mbps");
        assertEquals(2, rx.size(), "a same-epoch point appended after the copy must still be in the list");
        boolean found = false;
        for (var el : rx) {
            if (el.value() == 7.5) {
                found = true;
            }
        }
        assertTrue(found, "a same-epoch point appended after the copy must survive the swap");
    }

    @Test
    void appendMethodsDoNotCallFiveArgAppendPoint() throws Exception {
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/core/live/LiveHistoryStore.java");
        assertTrue(Files.isRegularFile(src), "source present: " + src.toAbsolutePath());
        String text = Files.readString(src, StandardCharsets.UTF_8);
        String append = between(text, "public long append(JsonObject snapshot)", "public void appendThermal");
        String thermal = between(text, "public void appendThermal", "public void appendSystemBasics");
        String system = between(text, "public void appendSystemBasics", "public void appendIoMetrics");
        String io = between(text, "public void appendIoMetrics", "private void appendOptionalPoint");
        String optional = between(text, "private void appendOptionalPoint", "private void maybeFlush");

        assertCompactFalse(append, "append");
        assertCompactFalse(thermal, "appendThermal");
        assertCompactFalse(system, "appendSystemBasics");
        assertCompactFalse(io, "appendIoMetrics");
        assertCompactFalse(optional, "appendOptionalPoint");
        assertFalse(append.contains("compactForFlush"), "append must not compact on the tick");
        assertFalse(thermal.contains("compactForFlush"), "appendThermal must not compact under the store lock");
        assertFalse(system.contains("compactForFlush"), "appendSystemBasics must not compact under the store lock");
        assertFalse(io.contains("compactForFlush"), "appendIoMetrics must not compact under the store lock");
        assertFalse(text.contains("COMPACT_INTERVAL_SEC"), "there must not be a second compact timer");
        assertFalse(text.contains("Thread.sleep"), "production compact must not sleep");
    }

    /** Raw points held, before any bucketing on the way out. */
    private static int rawCount(LiveHistoryStore store, String key) {
        return store.snapshotForFlush().series().get(key).size();
    }

    private static int seriesCount(LiveHistoryStore store, String key) {
        return store.getSamples(72, 5000).getAsJsonArray(key).size();
    }

    private static String between(String text, String from, String to) {
        int start = text.indexOf(from);
        assertTrue(start >= 0, "marker not found: " + from);
        int end = text.indexOf(to, start + from.length());
        assertTrue(end > start, "marker not found: " + to);
        return text.substring(start, end);
    }

    private static void assertCompactFalse(String body, String method) {
        int idx = 0;
        int calls = 0;
        while ((idx = body.indexOf("LiveSeriesRetention.appendPoint(", idx)) >= 0) {
            int end = body.indexOf(");", idx);
            assertTrue(end > idx, method + " appendPoint call must be closed");
            String call = body.substring(idx, end);
            assertTrue(call.contains(", false"),
                    method + " must call the 6-arg appendPoint with compact=false: " + call);
            calls++;
            idx = end + 2;
        }
        assertTrue(calls > 0, method + " must append points");
    }

    @Test
    void appendReturnsTheStampedEpoch() {
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, tempDir.resolve("live-history.json"));
        store.setClockForTest(() -> 1_700_000_000L);
        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 3.5);
        assertEquals(1_700_000_000L, store.append(snap));
        var mspt = store.snapshotForFlush().series().get("mspt");
        assertEquals(1_700_000_000L, mspt.get(mspt.size() - 1).epochSec());
    }

    private LiveHistoryStore storeWithMemSeries(long now) {
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, tempDir.resolve("live-history.json"));
        store.setClockForTest(() -> now);
        store.setWindowClockForTest(() -> now);
        for (int i = 0; i < 2000; i++) {
            store.appendSystemBasics(now - (1999L - i) * 5L, (double) i, null, null, null);
        }
        return store;
    }

    @Test
    void windowSliceMatchesLinearFilter() {
        long now = 1_700_000_000L;
        LiveHistoryStore store = storeWithMemSeries(now);
        for (long windowSec : new long[] {60L, 600L, 10_000L}) {
            int minutes = (int) (windowSec / 60L);
            JsonObject s = windowSec == 10_000L ? store.getSamplesForMinutes(167, 5000) : store.getSamplesForMinutes(minutes, 5000);
            long span = windowSec == 10_000L ? 167L * 60L : windowSec;
            JsonArray arr = s.getAsJsonArray("mem_available_gb");
            int expected = 0;
            for (int i = 0; i < 2000; i++) {
                if (now - (1999L - i) * 5L >= now - span) {
                    expected++;
                }
            }
            // The answer is clock-aligned buckets of the raw points inside the window (cut at a bucket edge).
            int width = LiveBuckets.widthSec(span, 5000);
            long cutoff = LiveBuckets.alignedCutoff(now, span, width);
            LiveBuckets.Accumulator acc = new LiveBuckets.Accumulator(width);
            for (int i = 0; i < 2000; i++) {
                long t = now - (1999L - i) * 5L;
                if (t >= cutoff) {
                    acc.addRaw(t, i);
                }
            }
            JsonArray want = acc.toJson();
            assertEquals(want, arr, "window " + span);
            assertEquals(width, s.get("bucket_sec").getAsInt());
            assertTrue(expected >= arr.size());
            assertEquals(1999.0, arr.get(arr.size() - 1).getAsJsonObject().get("max").getAsDouble(), 0.001);
        }
    }

    @Test
    void appendIsNotBlockedWhileDownsampling() throws Exception {
        long now = 1_700_000_000L;
        LiveHistoryStore store = storeWithMemSeries(now);
        CountDownLatch inHook = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        store.afterSliceHookForTest = () -> {
            inHook.countDown();
            try {
                release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var reader = pool.submit(() -> store.getSamplesForMinutes(10, 5000));
            assertTrue(inHook.await(5, TimeUnit.SECONDS), "hook not reached");
            JsonObject snap = new JsonObject();
            snap.addProperty("mspt", 4.0);
            var writer = pool.submit(() -> store.append(snap));
            try {
                writer.get(1, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            reader.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void windowWithNoPointsInItIsEmptyNotTheWholeSeries() {
        long now = 1_700_000_000L;
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, tempDir.resolve("live-history.json"));
        store.setClockForTest(() -> now);
        store.setWindowClockForTest(() -> now);
        for (int i = 0; i < 20; i++) {
            store.appendSystemBasics(now - 7200L - i * 5L, (double) i, null, null, null);
        }
        JsonObject s = store.getSamplesForMinutes(10, 5000);
        assertEquals(0, s.getAsJsonArray("mem_available_gb").size());
    }

    @Test
    void pointsAtTheWindowStartAreKeptWhenSeveralShareOneSecond() {
        long now = 1_700_000_000L;
        long start = now - 600L;
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, tempDir.resolve("live-history.json"));
        store.setClockForTest(() -> now);
        store.setWindowClockForTest(() -> now);
        // Thermal points are appended as given. The slow readings merge two points in one second, so they would hide the case.
        store.appendThermal(start - 1, 1.0, null);
        store.appendThermal(start, 2.0, null);
        store.appendThermal(start, 3.0, null);
        store.appendThermal(start + 1, 4.0, null);
        JsonArray arr = store.getSamplesForMinutes(10, 5000).getAsJsonArray("thermal_package");
        // 600 s over 5 s buckets: the window starts on a bucket edge. The point before it is out; the three after share one bucket.
        assertEquals(1, arr.size(), "the point before the start is out, the three after it are one bucket");
        JsonObject b = arr.get(0).getAsJsonObject();
        assertEquals(3.0, b.get("avg").getAsDouble(), 0.001);
        assertEquals(4.0, b.get("max").getAsDouble(), 0.001);
    }
}
