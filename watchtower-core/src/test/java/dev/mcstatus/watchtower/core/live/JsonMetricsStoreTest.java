package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonMetricsStoreTest {

    @TempDir
    Path dir;

    /**
     * A 30-day live-history.json with 17 series, one point every 60 s at now - (k * 60 + 30).
     * The non-compacting append is used so building it is fast; each series ends with one compacting
     * append.
     */
    /**
     * The store cuts windows (1 h, 72 h, 720 h retention) from the real clock. A point 30 s from a cut drops out
     * when the test runs slowly, and two reads a second apart then differ. Leave a 5-minute gap at each cut so
     * no point crosses one while the test runs.
     */
    private static boolean nearAWindowEdge(long ageSec) {
        for (long edge : new long[] {3600L, 72 * 3600L, 720 * 3600L}) {
            if (Math.abs(ageSec - edge) <= 300) {
                return true;
            }
        }
        return false;
    }

    private static Path writePastDatedLiveHistory(Path file) throws IOException {
        long now = Instant.now().getEpochSecond();
        int retentionHours = 720;
        Map<String, List<LiveSeriesRetention.Point>> series = new LinkedHashMap<>();
        for (String key : new LiveHistoryStore().snapshotForFlush().series().keySet()) {
            List<LiveSeriesRetention.Point> points = new ArrayList<>();
            for (int k = 30 * 1440 - 1; k >= 0; k--) {
                long age = (long) k * 60 + 30;
                if (nearAWindowEdge(age)) {
                    continue;
                }
                long epoch = now - age;
                LiveSeriesRetention.appendPoint(points, epoch, (k % 97) + 0.25, retentionHours,
                        LiveHistoryStore.MAX_SERIES_POINTS, false);
            }
            LiveSeriesRetention.appendPoint(points, now - 15, 1.0, retentionHours,
                    LiveHistoryStore.MAX_SERIES_POINTS, true);
            series.put(key, points);
        }
        LiveHistoryStore.writeSnapshot(file, new LiveHistoryStore.FlushSnapshot(
                LiveHistoryStore.SCHEMA, 1, retentionHours, new JsonObject(), series));
        return file;
    }

    private static JsonObject row(long agoSec, double tps) {
        long minute = Instant.now().getEpochSecond() - agoSec;
        minute -= minute % 60;
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        acc.addSample(tps, 20.0, 3, 2.0, 6.0, 30.0, 19.5);
        return acc.finalizeRow(minute);
    }

    private JsonMetricsStore storeFor(Path folder) {
        JsonMetricsStore s = new JsonMetricsStore();
        s.configureLive(1, 24, 30, folder.resolve("live-history.json"));
        s.configureRollups(folder.resolve("performance-rollups.json"), 90, true);
        return s;
    }

    private static LiveHistoryStore rawLive(Path file) throws IOException {
        LiveHistoryStore raw = new LiveHistoryStore();
        raw.configure(1, 24, 30, file);
        raw.loadFromDisk();
        return raw;
    }

    @Test
    void thirtyDayQueryOnAll17SeriesMatchesTheEngine() throws IOException {
        Path file = writePastDatedLiveHistory(dir.resolve("past.json"));
        JsonMetricsStore adapter = new JsonMetricsStore();
        adapter.configureLive(1, 24, 30, file);
        adapter.loadLive();
        LiveHistoryStore raw = rawLive(file);

        for (int h : new int[] {1, 72, 720}) {
            JsonObject expected = raw.getSamples(h, 2000);
            JsonObject actual = adapter.liveSamplesForHours(h, 2000);
            assertEquals(17, actual.keySet().stream().filter(k -> actual.get(k).isJsonArray()).count(), "hours " + h);
            assertEquals(expected, actual, "hours " + h);
        }
        assertTrue(adapter.liveSamplesForHours(720, 2000).getAsJsonArray("mspt").size() > 100);
    }

    @Test
    void writeLiveSnapshotWritesWhatTheEngineWrites() throws IOException {
        Path source = writePastDatedLiveHistory(dir.resolve("past.json"));
        Path adapterFile = dir.resolve("adapter-live.json");
        JsonMetricsStore adapter = new JsonMetricsStore();
        adapter.configureLive(1, 24, 30, source);
        adapter.loadLive();
        adapter.configureLive(1, 720, 30, adapterFile);
        assertFalse(Files.exists(adapterFile));
        LiveHistoryStore raw = rawLive(source);
        Path engineFile = dir.resolve("engine-live.json");
        raw.compactForFlush();
        LiveHistoryStore.writeSnapshot(engineFile, raw.snapshotForFlush());

        adapter.writeLiveSnapshot();
        assertArrayEquals(Files.readAllBytes(engineFile), Files.readAllBytes(adapterFile));
    }

    @Test
    void flushLiveWritesTheSameBytes() throws IOException {
        Path source = writePastDatedLiveHistory(dir.resolve("past.json"));
        Path adapterFile = dir.resolve("adapter-live.json");
        JsonMetricsStore adapter = new JsonMetricsStore();
        adapter.configureLive(1, 24, 30, source);
        adapter.loadLive();
        adapter.configureLive(1, 720, 30, adapterFile);

        adapter.writeLiveSnapshot();
        assertTrue(Files.exists(adapterFile));
        byte[] viaSnapshot = Files.readAllBytes(adapterFile);
        Files.delete(adapterFile);
        adapter.flushLive();
        assertArrayEquals(viaSnapshot, Files.readAllBytes(adapterFile));
    }

    @Test
    void flushRollupsWritesWhatTheEngineWrites() throws IOException {
        JsonMetricsStore adapter = storeFor(dir);
        Path engineFile = dir.resolve("engine-rollups.json");
        PerformanceRollupWriter raw = new PerformanceRollupWriter();
        raw.configure(engineFile, 90, true);
        for (JsonObject r : List.of(row(3 * 3600, 19.0), row(600, 20.0))) {
            adapter.appendRollup(r);
            raw.appendRow(r);
        }
        adapter.flushRollups();
        raw.flushToDisk();
        assertArrayEquals(Files.readAllBytes(engineFile), Files.readAllBytes(dir.resolve("performance-rollups.json")));
    }

    @Test
    void appendLiveSignalsTheListenerAndWritesNothing() throws IOException {
        JsonMetricsStore adapter = new JsonMetricsStore();
        adapter.configureLive(1, 24, 0, dir.resolve("live-history.json"));
        AtomicInteger calls = new AtomicInteger();
        adapter.setLiveFlushListener(calls::incrementAndGet);

        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 11.0);
        adapter.appendLive(snap);

        assertTrue(calls.get() >= 1);
        try (Stream<Path> files = Files.list(dir)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void readsFallBackToTheFileWhenMemoryIsEmpty() throws IOException {
        Path file = dir.resolve("performance-rollups.json");
        PerformanceRollupWriter raw = new PerformanceRollupWriter();
        raw.configure(file, 90, true);
        raw.appendRow(row(3 * 3600, 19.0));
        raw.appendRow(row(600, 20.0));
        raw.flushToDisk();

        JsonMetricsStore adapter = storeFor(dir);
        assertTrue(adapter.rollupsEmpty());
        List<JsonObject> rows = adapter.rollupsForHours(24);
        assertEquals(2, rows.size());
        assertEquals(PerformanceRollupWriter.loadRowsFromFile(file, 24), rows);
        JsonObject summary = adapter.rollupSummary(24);
        assertEquals(2, summary.get("sample_minutes").getAsInt());
        assertEquals(PerformanceRollupWriter.summarizeFromFile(file, 24), summary);
    }

    @Test
    void fallsBackWhenMemoryHasRowsButNoneInTheWindow() throws IOException {
        Path file = dir.resolve("performance-rollups.json");
        JsonMetricsStore adapter = storeFor(dir);
        JsonObject oldRow = row(30 * 3600, 18.0);
        adapter.appendRollup(oldRow);
        assertFalse(adapter.rollupsEmpty());

        JsonObject recent = row(600, 20.0);
        PerformanceRollupWriter raw = new PerformanceRollupWriter();
        raw.configure(file, 90, true);
        raw.appendRow(recent);
        raw.flushToDisk();

        List<JsonObject> rows = adapter.rollupsForHours(24);
        assertEquals(PerformanceRollupWriter.loadRowsFromFile(file, 24), rows);
        assertEquals(List.of(recent), rows);
        assertEquals(PerformanceRollupWriter.summarizeFromFile(file, 24), adapter.rollupSummary(24));
        assertEquals(List.of(oldRow), adapter.rollupsForHours(48));
    }

    @Test
    void damagedRowGivesTheEmptySummaryAsTheFileReaderDoes()throws IOException {
        Path file = dir.resolve("performance-rollups.json");
        String ts = Instant.ofEpochSecond(Instant.now().getEpochSecond() - 600).toString();
        Files.writeString(file, "{\"schema\":1,\"interval_sec\":60,\"retention_days\":90,\"rows\":["
                + "{\"ts\":\"" + ts + "\",\"tps_avg\":null,\"mspt_avg\":20.0}]}");

        JsonMetricsStore adapter = storeFor(dir);
        adapter.loadRollups();
        assertEquals(1, adapter.rollupsForHours(24).size());
        JsonObject summary = adapter.rollupSummary(24);
        assertEquals(0, summary.get("sample_minutes").getAsInt());
        assertEquals(PerformanceRollupWriter.summarizeFromFile(file, 24), summary);
    }

    @Test
    void memoryWinsWhenItHasRows() throws IOException {
        Path file = dir.resolve("performance-rollups.json");
        PerformanceRollupWriter raw = new PerformanceRollupWriter();
        raw.configure(file, 90, true);
        JsonObject rowA = row(2 * 3600, 18.0);
        raw.appendRow(rowA);
        raw.flushToDisk();

        JsonMetricsStore adapter = storeFor(dir);
        JsonObject rowB = row(600, 20.0);
        adapter.appendRollup(rowB);
        assertEquals(List.of(rowB), adapter.rollupsForHours(24));
        assertNotEquals(rowA, rowB);
        assertEquals(1, adapter.rollupSummary(24).get("sample_minutes").getAsInt());
    }

    @Test
    void loadLiveAndLoadRollupsReadTheFiles() throws IOException {
        LiveHistoryStore seed = new LiveHistoryStore();
        seed.configure(1, 24, 30, dir.resolve("live-history.json"));
        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 7.5);
        seed.append(snap);
        LiveHistoryStore.writeSnapshot(dir.resolve("live-history.json"), seed.snapshotForFlush());
        PerformanceRollupWriter raw = new PerformanceRollupWriter();
        raw.configure(dir.resolve("performance-rollups.json"), 90, true);
        JsonObject r = row(600, 20.0);
        raw.appendRow(r);
        raw.flushToDisk();

        JsonMetricsStore adapter = storeFor(dir);
        assertFalse(adapter.latest().getAsJsonObject("latest").has("mspt"));
        adapter.loadLive();
        adapter.loadRollups();
        assertEquals(7.5, adapter.latest().getAsJsonObject("latest").get("mspt").getAsDouble(), 1e-9);
        assertFalse(adapter.rollupsEmpty());
        assertEquals(List.of(r), adapter.rollupsForHours(24));
    }

    @Test
    void inMemoryAdapterNeverCreatesAFile() throws IOException {
        InMemoryMetricsStore store = new InMemoryMetricsStore();
        store.configureLive(1, 24, 0, dir.resolve("live-history.json"));
        store.configureRollups(dir.resolve("performance-rollups.json"), 90, true);
        store.setLiveFlushListener(() -> { });
        store.loadLive();
        store.loadRollups();

        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 9.0);
        store.appendLive(snap);
        long now = Instant.now().getEpochSecond();
        store.appendThermal(now, 50.0, 20.0);
        store.appendIoMetrics(now, 1.0, 1.0, 1.0, 1.0);
        store.appendRollup(row(600, 20.0));
        store.writeLiveSnapshot();
        store.flushLive();
        store.flushRollups();

        try (Stream<Path> files = Files.list(dir)) {
            assertEquals(List.of(), files.toList());
        }
        assertEquals(1, store.rollupsForHours(1).size());
    }

    @Test
    void inMemoryAdapterWithNoListenerStillWritesNothing() throws IOException {
        InMemoryMetricsStore store = new InMemoryMetricsStore();
        store.configureLive(1, 24, 0, dir.resolve("live-history.json"));
        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 9.0);
        store.appendLive(snap);
        store.appendIoMetrics(Instant.now().getEpochSecond(), 1.0, 1.0, 1.0, 1.0);
        try (Stream<Path> files = Files.list(dir)) {
            assertEquals(List.of(), files.toList());
        }
    }
}
