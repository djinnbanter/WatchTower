package dev.mcstatus.watchtower.core.live;


import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.SqliteLiveDao;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LiveSeriesCodesTest {

    private static final Map<String, Integer> PINNED = Map.ofEntries(
            Map.entry("mspt", 1), Map.entry("tps", 2), Map.entry("host_cpu", 3),
            Map.entry("cpu_cores", 4), Map.entry("players", 5), Map.entry("heap_mb", 6),
            Map.entry("gc_pause_pct", 7), Map.entry("mem_available_gb", 8),
            Map.entry("mem_used_gb", 9), Map.entry("mem_total_gb", 10),
            Map.entry("disk_use_pct", 11), Map.entry("net_rx_mbps", 12),
            Map.entry("net_tx_mbps", 13), Map.entry("disk_read_mb_s", 14),
            Map.entry("disk_write_mb_s", 15), Map.entry("thermal_package", 16),
            Map.entry("thermal_ambient", 17));

    @Test
    void codesArePinned() {
        assertEquals(17, PINNED.size());
        assertEquals(17, LiveSeriesCodes.NAMES.size());
        for (Map.Entry<String, Integer> e : PINNED.entrySet()) {
            assertEquals(e.getValue(), LiveSeriesCodes.code(e.getKey()), e.getKey());
        }
    }

    @Test
    void noDuplicateCodesOrNames() {
        assertEquals(17, new HashSet<>(LiveSeriesCodes.NAMES).size());
        HashSet<Integer> codes = new HashSet<>();
        for (String n : LiveSeriesCodes.NAMES) {
            codes.add(LiveSeriesCodes.code(n));
        }
        assertEquals(17, codes.size());
    }

    @Test
    void orderMatchesTheEngine() {
        JsonObject root = LiveHistoryStore.toJson(new LiveHistoryStore().snapshotForFlush());
        List<String> engine = new ArrayList<>(root.getAsJsonObject("series").keySet());
        assertEquals(engine, LiveSeriesCodes.NAMES);
    }

    @Test
    void unknownCodeIsEmpty() {
        assertTrue(LiveSeriesCodes.name(0).isEmpty());
        assertTrue(LiveSeriesCodes.name(18).isEmpty());
        assertTrue(LiveSeriesCodes.name(-1).isEmpty());
    }

    @Test
    void unknownNameThrows() {
        assertThrows(IllegalArgumentException.class, () -> LiveSeriesCodes.code("nope"));
    }

    @Test
    void seriesMapRoundTrips() {
        JsonObject map = LiveSeriesCodes.seriesMapJson();
        assertEquals(17, map.size());
        for (String k : map.keySet()) {
            assertEquals(map.get(k).getAsString(), LiveSeriesCodes.name(Integer.parseInt(k)).orElseThrow());
        }
    }

    @TempDir
    Path dir;

    private SqliteWriter openWriter() throws Exception {
        java.sql.Driver driver = SqliteTestSupport.loadRealDriver();
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        SqliteWriter writer = new SqliteWriter(c, driver);
        writer.start();
        return writer;
    }

    private SqliteMetricsStore openStore(SqliteWriter writer) {
        SqliteMetricsStore store = new SqliteMetricsStore(writer);
        store.configureLive(1, 24, 30, dir.resolve("live-history.json"));
        return store;
    }

    private static JsonObject msptSnap(double v) {
        JsonObject o = new JsonObject();
        o.addProperty("mspt", v);
        return o;
    }

    @Test
    void unknownCodeInFileIsKept() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
                 Statement s = c.createStatement()) {
                s.execute("INSERT INTO live_points(series, epoch_sec, value) VALUES (99, 1700000000, 1.0)");
            }
            store.appendLive(msptSnap(5.0));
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
    void seriesMapIsWrittenOnceAndMatches() throws Exception {
        SqliteWriter writer = openWriter();
        try {
            SqliteMetricsStore store = openStore(writer);
            store.appendLive(msptSnap(1.0));
            store.writeLiveSnapshot();
            try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
                assertEquals(LiveSeriesCodes.seriesMapJson().toString(), SqliteLiveDao.getMeta(c, "series_map"));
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
}
