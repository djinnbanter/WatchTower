package dev.mcstatus.watchtower.core.live;


import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One contract, run over the JSON adapter and the in-memory adapter. */
class MetricsStoreContractTest {

    /** A store plus the folder its JSON twin would use. */
    record Adapter(String name, MetricsStore store, Path dir) {
        @Override
        public String toString() {
            return name;
        }
    }

    /** Every folder a provider call creates; removed after the class. */
    private static final List<Path> CREATED = new ArrayList<>();
    private static final List<SqliteWriter> SQLITE_WRITERS = new ArrayList<>();

    @AfterAll
    static void deleteCreatedFolders() throws Exception {
        for (SqliteWriter writer : SQLITE_WRITERS) {
            StorageTestHooks.closeWriter(writer);
        }
        SQLITE_WRITERS.clear();
        for (Path root : CREATED) {
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
        CREATED.clear();
    }

    static synchronized Stream<Adapter> adapters() throws Exception {
        Path jsonDir = Files.createTempDirectory("metrics-contract-json");
        CREATED.add(jsonDir);
        MetricsStore json = new JsonMetricsStore();
        json.configureLive(1, 24, 30, jsonDir.resolve("live-history.json"));
        json.configureRollups(jsonDir.resolve("performance-rollups.json"), 90, true);
        json.setLiveFlushListener(new AtomicInteger()::incrementAndGet);

        Path memDir = Files.createTempDirectory("metrics-contract-mem");
        CREATED.add(memDir);
        MetricsStore mem = new InMemoryMetricsStore();
        mem.configureLive(1, 24, 30, null);
        mem.configureRollups(null, 90, true);

        Path sqliteDir = Files.createTempDirectory("metrics-contract-sqlite");
        CREATED.add(sqliteDir);
        java.sql.Driver sqliteDriver = SqliteTestSupport.loadRealDriver();
        Connection sqliteConn = SqliteTestSupport.openFile(sqliteDir.resolve("watchtower.db"));
        SqliteSchema.createVersion1(sqliteConn);
        SqliteWriter sqliteWriter = new SqliteWriter(sqliteConn, sqliteDriver);
        sqliteWriter.start();
        SQLITE_WRITERS.add(sqliteWriter);
        MetricsStore sqlite = new SqliteMetricsStore(sqliteWriter);
        sqlite.configureLive(1, 24, 30, sqliteDir.resolve("live-history.json"));
        sqlite.configureRollups(sqliteDir.resolve("performance-rollups.json"), 90, true);
        sqlite.setLiveFlushListener(new AtomicInteger()::incrementAndGet);

        return Stream.of(
                new Adapter("json", json, jsonDir),
                new Adapter("in-memory", mem, memDir),
                new Adapter("sqlite", sqlite, sqliteDir));
    }

    /** A rollup row for the minute that contains {@code agoSec} seconds before now. */
    private static JsonObject row(long agoSec, double tps, double mspt, int players) {
        long minute = Instant.now().getEpochSecond() - agoSec;
        minute -= minute % 60;
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        acc.addSample(tps, mspt, players, 2.0, 6.0, 30.0, 19.5);
        acc.addSample(tps - 0.5, mspt + 5, players, 2.1, 6.0, 32.0, 19.5);
        return acc.finalizeRow(minute);
    }

    private static List<JsonObject> threeRows() {
        return List.of(
                row(30 * 3600, 20.0, 18.0, 4),
                row(3 * 3600, 19.0, 40.0, 7),
                row(10 * 60, 20.0, 22.0, 2));
    }

    private static PerformanceRollupWriter rawWriter(Path file, List<JsonObject> rows) {
        PerformanceRollupWriter w = new PerformanceRollupWriter();
        w.configure(file, 90, true);
        rows.forEach(w::appendRow);
        return w;
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void emptyStoreHasNoRollups(Adapter a) {
        assertTrue(a.store().rollupsEmpty());
        assertTrue(a.store().rollupsForHours(24).isEmpty());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void appendedRollupsComeBackForTheirWindow(Adapter a) {
        List<JsonObject> rows = threeRows();
        rows.forEach(a.store()::appendRollup);
        assertFalse(a.store().rollupsEmpty());
        assertEquals(List.of(rows.get(2)), a.store().rollupsForHours(1));
        assertEquals(List.of(rows.get(1), rows.get(2)), a.store().rollupsForHours(24));
        assertEquals(rows, a.store().rollupsForHours(48));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void rollupRowsArePrivateCopies(Adapter a) {
        a.store().appendRollup(row(10 * 60, 20.0, 22.0, 2));
        List<JsonObject> first = a.store().rollupsForHours(1);
        JsonObject before = first.get(0).deepCopy();
        first.get(0).addProperty("tps_avg", -1);
        first.get(0).addProperty("injected", true);
        assertEquals(before, a.store().rollupsForHours(1).get(0));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void disabledRollupsIgnoreAppends(Adapter a) {
        a.store().configureRollups(a.dir().resolve("performance-rollups.json"), 90, false);
        a.store().appendRollup(row(10 * 60, 20.0, 22.0, 2));
        assertTrue(a.store().rollupsEmpty());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void summaryEqualsTheFileSummaryOfTheSameRows(Adapter a) throws IOException {
        List<JsonObject> rows = threeRows();
        rows.forEach(a.store()::appendRollup);
        Path file = a.dir().resolve("reference.json");
        rawWriter(file, rows).flushToDisk();
        JsonObject expected = PerformanceRollupWriter.summarizeFromFile(file, 24);
        assertEquals(2, expected.get("sample_minutes").getAsInt());
        assertEquals(expected, a.store().rollupSummary(24));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void rowsEqualTheFileRowsOfTheSameRows(Adapter a) throws IOException {
        List<JsonObject> rows = threeRows();
        rows.forEach(a.store()::appendRollup);
        Path file = a.dir().resolve("reference.json");
        rawWriter(file, rows).flushToDisk();
        List<JsonObject> expected = PerformanceRollupWriter.loadRowsFromFile(file, 24);
        assertEquals(2, expected.size());
        assertEquals(expected, a.store().rollupsForHours(24));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void apiResponseEqualsTheEngines(Adapter a) {
        List<JsonObject> rows = threeRows();
        rows.forEach(a.store()::appendRollup);
        JsonObject expected = rawWriter(null, rows).buildApiResponse(24);
        assertEquals(2, expected.getAsJsonArray("rows").size());
        assertEquals(expected, a.store().rollupApiResponse(24));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void appendLiveShowsInLatestAndSamples(Adapter a) {
        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 12.5);
        snap.addProperty("tps", 20.0);
        snap.addProperty("players_online", 3);
        a.store().appendLive(snap);

        assertEquals(snap, a.store().latest().getAsJsonObject("latest"));

        JsonObject samples = a.store().liveSamplesForMinutes(5, 2000);
        assertSinglePoint(samples, "mspt", 12.5);
        assertSinglePoint(samples, "tps", 20.0);
        assertSinglePoint(samples, "players", 3.0);
        assertEquals(0, samples.getAsJsonArray("host_cpu").size());
    }

    /** R53 T4f: a snapshot with no MSPT adds no MSPT point. It is never drawn as 0 or 50. */
    @ParameterizedTest
    @MethodSource("adapters")
    void missingMsptIsMissing(Adapter a) {
        JsonObject absent = new JsonObject();
        absent.addProperty("players_online", 3);
        a.store().appendLive(absent);
        JsonObject nulled = new JsonObject();
        nulled.add("mspt", com.google.gson.JsonNull.INSTANCE);
        nulled.addProperty("players_online", 3);
        a.store().appendLive(nulled);

        JsonObject samples = a.store().liveSamplesForMinutes(5, 2000);
        assertEquals(0, samples.getAsJsonArray("mspt").size(), "no reading, no point");
        // A series keeps one point per second, so two appends in the same second are one point; only "recorded at all" is pinned.
        assertTrue(samples.getAsJsonArray("players").size() >= 1, "other series still record");

        JsonObject real = new JsonObject();
        real.addProperty("mspt", 12.5);
        a.store().appendLive(real);
        assertSinglePoint(a.store().liveSamplesForMinutes(5, 2000), "mspt", 12.5);
    }

    private static void assertSinglePoint(JsonObject samples, String series, double value) {
        JsonArray arr = samples.getAsJsonArray(series);
        assertEquals(1, arr.size(), series);
        assertEquals(value, arr.get(0).getAsJsonObject().get("v").getAsDouble(), 1e-9, series);
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void thermalAndIoAppendsLandAtTheirTime(Adapter a) {
        long tenMinutesAgo = Instant.now().getEpochSecond() - 600;
        a.store().appendThermal(tenMinutesAgo, 55.5, 24.0);
        a.store().appendIoMetrics(tenMinutesAgo, 1.5, 2.5, 3.5, 4.5);

        List<String> six = List.of("thermal_package", "thermal_ambient",
                "net_rx_mbps", "net_tx_mbps", "disk_read_mb_s", "disk_write_mb_s");
        JsonObject hour = a.store().liveSamplesForHours(1, 2000);
        JsonObject recent = a.store().liveSamplesForMinutes(5, 2000);
        double[] expected = {55.5, 24.0, 1.5, 2.5, 3.5, 4.5};
        for (int i = 0; i < six.size(); i++) {
            assertSinglePoint(hour, six.get(i), expected[i]);
            assertEquals(0, recent.getAsJsonArray(six.get(i)).size(), six.get(i));
        }
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void appendSystemBasicsShowsInSamples(Adapter a) {
        JsonObject before = a.store().latest();
        a.store().appendSystemBasics(Instant.now().getEpochSecond() - 5, 8.5, 7.5, 16.0, 41.0);

        JsonObject samples = a.store().liveSamplesForMinutes(5, 100);
        assertSinglePoint(samples, "mem_available_gb", 8.5);
        assertSinglePoint(samples, "mem_used_gb", 7.5);
        assertSinglePoint(samples, "mem_total_gb", 16.0);
        assertSinglePoint(samples, "disk_use_pct", 41.0);
        assertEquals(before, a.store().latest());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void snapshotHasAll17SeriesInEngineOrder(Adapter a) {
        List<String> expected = new ArrayList<>(new LiveHistoryStore().snapshotForFlush().series().keySet());
        List<String> actual = new ArrayList<>(a.store().snapshotForFlush().series().keySet());
        assertEquals(17, actual.size());
        assertEquals(expected, actual);
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void thirtyDayLiveQueryReturnsAllSeventeenSeries(Adapter a) {
        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 12.5);
        snap.addProperty("tps", 20.0);
        snap.addProperty("host_cpu_pct", 35.0);
        snap.addProperty("cpu_cores_used", 2.5);
        snap.addProperty("players_online", 3);
        JsonObject heap = new JsonObject();
        heap.addProperty("used", 2048.0);
        snap.add("heap_mb", heap);
        snap.addProperty("gc_pause_pct", 1.5);
        snap.addProperty("net_rx_mbps", 1.5);
        snap.addProperty("net_tx_mbps", 2.5);
        snap.addProperty("disk_read_mb_s", 3.5);
        snap.addProperty("disk_write_mb_s", 4.5);
        a.store().appendLive(snap);
        long now = Instant.now().getEpochSecond();
        a.store().appendSystemBasics(now - 5, 8.5, 7.5, 16.0, 41.0);
        a.store().appendThermal(now - 5, 55.5, 24.0);

        JsonObject month = a.store().liveSamplesForHours(30 * 24, 2000);
        List<String> names = new ArrayList<>(new LiveHistoryStore().snapshotForFlush().series().keySet());
        assertEquals(17, names.size());
        for (String series : names) {
            assertTrue(month.has(series), series);
            assertEquals(1, month.getAsJsonArray(series).size(), series);
        }
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void windowBeforeMatchesTheEngineShape(Adapter a) {
        JsonObject w = a.store().liveWindowBefore(Instant.now().getEpochSecond(), 5);
        assertEquals(5, w.get("window_minutes").getAsInt());
        assertTrue(w.has("retention_hours"));
        assertEquals(24, w.get("retention_hours").getAsInt());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void backfillBuildsRollupsFromLiveHistory(Adapter a) {
        long base = Instant.now().getEpochSecond() - 2 * 3600;
        base -= base % 60;
        List<LiveSeriesRetention.Point> tps = new ArrayList<>();
        List<LiveSeriesRetention.Point> mspt = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            long t = base + (long) i * 30;
            tps.add(new LiveSeriesRetention.Point(t, 19.0 + (i % 2)));
            mspt.add(new LiveSeriesRetention.Point(t, 30.0 + i));
        }
        Map<String, List<LiveSeriesRetention.Point>> series = new LinkedHashMap<>();
        series.put("tps", tps);
        series.put("mspt", mspt);
        JsonObject liveHistory = LiveHistoryStore.toJson(new LiveHistoryStore.FlushSnapshot(
                LiveHistoryStore.SCHEMA, 1, 24, new JsonObject(), series));

        int expected = rawWriter(null, List.of()).backfillFromLiveHistory(liveHistory, 19.5);
        assertEquals(3, expected);
        assertEquals(expected, a.store().backfillRollups(liveHistory, 19.5));
        assertFalse(a.store().rollupsEmpty());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void droppedPointsIsZeroAndCloseIsQuiet(Adapter a) throws IOException {
        assertEquals(0L, a.store().droppedPoints());
        a.store().close();
        assertEquals(0L, a.store().droppedPoints());
    }

    /** A JSON adapter on its own folder, with a listener so appends never write inline. */
    private static JsonMetricsStore jsonStoreIn(Path folder) {
        JsonMetricsStore json = new JsonMetricsStore();
        json.configureLive(1, 24, 30, folder.resolve("live-history.json"));
        json.setLiveFlushListener(() -> { });
        return json;
    }

    @Test
    void writeLiveSnapshotTwiceWritesTailThenNothingNew(@TempDir Path folder) throws IOException {
        JsonMetricsStore json = jsonStoreIn(folder);
        Path main = folder.resolve("live-history.json");
        Path tail = LiveHistoryFiles.tailOf(main);
        JsonObject snap = new JsonObject();
        snap.addProperty("mspt", 12.5);
        json.appendLive(snap);
        json.writeLiveSnapshot();
        assertTrue(Files.isRegularFile(main), "the first write after boot is a full rewrite");
        assertFalse(Files.exists(tail));
        byte[] mainBefore = Files.readAllBytes(main);

        json.appendIoMetrics(Instant.now().getEpochSecond() + 1, 1.5, 2.5, 3.5, 4.5);
        json.writeLiveSnapshot();
        assertEquals(4, Files.readAllLines(tail).size());
        byte[] tailBefore = Files.readAllBytes(tail);

        json.writeLiveSnapshot();
        assertArrayEquals(tailBefore, Files.readAllBytes(tail), "nothing new gives no new tail lines");
        assertArrayEquals(mainBefore, Files.readAllBytes(main), "the main file waits for the rewrite interval");
    }

    @Test
    void flushLiveLeavesNoTail(@TempDir Path folder) throws IOException {
        JsonMetricsStore json = jsonStoreIn(folder);
        Path main = folder.resolve("live-history.json");
        Path tail = LiveHistoryFiles.tailOf(main);
        json.writeLiveSnapshot();
        json.appendIoMetrics(Instant.now().getEpochSecond(), 1.5, 2.5, 3.5, 4.5);
        json.writeLiveSnapshot();
        assertTrue(Files.exists(tail));

        json.flushLive();
        assertFalse(Files.exists(tail), "the stop write empties the tail");
        JsonMetricsStore reloaded = jsonStoreIn(folder);
        reloaded.loadLive();
        assertEquals(json.snapshotForFlush().series(), reloaded.snapshotForFlush().series());
    }

    /** R53 T4 fix 1 (M4): the JSON store also keeps players, heap and cpu from a second with no MSPT, across a reload. */
    @Test
    void jsonReloadKeepsPointsFromASecondWithoutMspt(@TempDir Path folder) throws IOException {
        JsonMetricsStore json = jsonStoreIn(folder);
        JsonObject snap = new JsonObject();
        snap.addProperty("players_online", 4);
        JsonObject heap = new JsonObject();
        heap.addProperty("used", 2048.0);
        snap.add("heap_mb", heap);
        json.appendLive(snap);
        json.flushLive();
        JsonMetricsStore reloaded = jsonStoreIn(folder);
        reloaded.loadLive();
        JsonObject samples = reloaded.liveSamplesForMinutes(5, 2000);
        assertEquals(0, samples.getAsJsonArray("mspt").size());
        assertSinglePoint(samples, "players", 4.0);
        assertSinglePoint(samples, "heap_mb", 2048.0);
    }
}
