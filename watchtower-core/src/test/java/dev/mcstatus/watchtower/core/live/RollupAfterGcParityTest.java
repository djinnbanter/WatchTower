package dev.mcstatus.watchtower.core.live;


import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.GcAdvisor;
import dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R12 T12 fix: the JSON store and the SQLite store give the same report-window advice for the same rows. */
class RollupAfterGcParityTest {

    @TempDir
    Path dir;

    private static List<JsonObject> days(Double afterGc, double pausePct, double mspt) {
        long now = Instant.now().getEpochSecond();
        long base = now - 8L * 86400L;
        List<JsonObject> rows = new ArrayList<>();
        // Eight days, one minute row an hour: enough span for the window, few rows.
        for (int i = 0; i < 8 * 24; i++) {
            long minute = base + i * 3600L;
            minute -= minute % 60;
            PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
            acc.addSample(20.0, mspt, 4, 6.0, 8.0, 30.0, 19.5, 90.0, pausePct, null, null, null, null,
                    null, null, null, afterGc);
            rows.add(acc.finalizeRow(minute));
        }
        return rows;
    }

    private static String advice(List<JsonObject> rows) {
        LimitResolver limits = LimitResolver.bookOnly(RulebookService.builtin().current());
        JsonObject stats = PerformanceInsightEngine.buildRamSizingStats(rows, limits);
        JsonObject in = PerformanceInsightEngine.buildWindowGcAdvisorInput(stats, 50.0);
        in.addProperty("xmx_gb", 8);
        in.addProperty("java_major", 21);
        JsonObject r = GcAdvisor.evaluate(in, limits);
        return r.get("verdict").getAsString() + " | " + r.get("advice").getAsString();
    }

    private List<List<JsonObject>> bothEngines(List<JsonObject> rows) throws Exception {
        MetricsStore json = new JsonMetricsStore();
        json.configureLive(1, 24, 30, dir.resolve("json-live.json"));
        json.configureRollups(dir.resolve("json-rollups.json"), 90, true);
        json.setLiveFlushListener(new AtomicInteger()::incrementAndGet);

        java.sql.Driver driver = SqliteTestSupport.loadRealDriver();
        Connection conn = SqliteTestSupport.openFile(dir.resolve("watchtower.db"));
        SqliteSchema.createVersion1(conn);
        SqliteWriter writer = new SqliteWriter(conn, driver);
        writer.start();
        try {
            MetricsStore sqlite = new SqliteMetricsStore(writer);
            sqlite.configureLive(1, 24, 30, dir.resolve("sqlite-live.json"));
            sqlite.configureRollups(dir.resolve("sqlite-rollups.json"), 90, true);
            sqlite.setLiveFlushListener(new AtomicInteger()::incrementAndGet);
            rows.forEach(json::appendRollup);
            rows.forEach(sqlite::appendRollup);
            StorageTestHooks.flush(writer);
            return List.of(json.rollupsForHours(24 * 30), sqlite.rollupsForHours(24 * 30));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void rowsWithAfterGcGiveTheSameAdviceOnBothEngines() throws Exception {
        List<List<JsonObject>> back = bothEngines(days(87.0, 12.0, 30.0));
        assertTrue(back.get(0).get(0).has("heap_after_gc_pct_avg"), "json row keeps the key");
        assertTrue(back.get(1).get(0).has("heap_after_gc_pct_avg"), "sqlite row keeps the key");
        String json = advice(back.get(0));
        String sqlite = advice(back.get(1));
        assertEquals(json, sqlite);
        assertTrue(json.startsWith("heap_bound"), json);
    }

    @Test
    void rowsWithoutAfterGcGiveTheSameAdviceAndSayTheReadingIsMissing() throws Exception {
        List<List<JsonObject>> back = bothEngines(days(null, 1.0, 20.0));
        assertFalse(back.get(0).get(0).has("heap_after_gc_pct_avg"));
        assertFalse(back.get(1).get(0).has("heap_after_gc_pct_avg"));
        String json = advice(back.get(0));
        assertEquals(json, advice(back.get(1)));
        assertTrue(json.contains("no after-cleanup memory readings"), json);
    }
}
