package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.LiveSeriesCodes;
import dev.mcstatus.watchtower.core.live.SqliteMetricsStore;
import dev.mcstatus.watchtower.core.storage.SqliteLiveDao.LivePointRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Measures the widest live-chart read on a database holding 14 days of full-detail points at the Linux sampling
 * cadence. It is a measurement for a decision, not a regression test, so it only runs when
 * {@code WATCHTOWER_PROBE=true} is in the environment. Prints {@code median_ms=<n>} and {@code points=<n>}.
 */
@EnabledIfEnvironmentVariable(named = "WATCHTOWER_PROBE", matches = "true")
class LiveQuerySpeedProbe {

    private static final int DAYS = Integer.parseInt(System.getenv().getOrDefault("WATCHTOWER_PROBE_DAYS", "14"));
    private static final int DAY_SEC = 86_400;
    private static final int RUNS = 5;

    @TempDir
    Path dir;

    @Test
    void probe14Days() throws Exception {
        long nowSec = Instant.now().getEpochSecond();
        long baseEpoch = nowSec - (long) DAYS * DAY_SEC;

        java.sql.Driver driver = SqliteTestSupport.loadRealDriver();
        Path db = dir.resolve("probe14.db");
        long rows = 0;
        try (Connection insertConn = SqliteTestSupport.openFile(db)) {
            SqliteSchema.createVersion1(insertConn);
            rows = insertDays(insertConn, baseEpoch);
        }

        SqliteWriter writer = new SqliteWriter(SqliteTestSupport.openFile(db), driver);
        writer.start();
        try {
            SqliteMetricsStore store = new SqliteMetricsStore(writer);
            store.configureLive(1, 2160, 30, dir.resolve("live-history.json"));
            store.configureRollups(dir.resolve("performance-rollups.json"), 90, true);

            long points = pointsIn(store.liveSamplesForHours(DAYS * 24, 2000));
            long[] timings = new long[RUNS];
            for (int i = 0; i < RUNS; i++) {
                long start = System.nanoTime();
                store.liveSamplesForHours(DAYS * 24, 2000);
                timings[i] = (System.nanoTime() - start) / 1_000_000L;
            }
            try (Connection rc = SqliteTestSupport.openFile(db)) {
                long toSec = Instant.now().getEpochSecond() - 61;
                for (int series : new int[] {1, 8, 14}) {
                    long s = System.nanoTime();
                    int n = SqliteLiveDao.sampled(rc, series, toSec - (long) DAYS * DAY_SEC, toSec, 1990).size();
                    System.out.println("LiveQuerySpeedProbe dao series=" + series + " rows=" + n + " ms="
                            + (System.nanoTime() - s) / 1_000_000L);
                }
            }
            Arrays.sort(timings);
            System.out.println("LiveQuerySpeedProbe rows_stored=" + rows);
            System.out.println("LiveQuerySpeedProbe timings_ms=" + Arrays.toString(timings));
            System.out.println("days=" + DAYS);
            System.out.println("median_ms=" + timings[RUNS / 2]);
            System.out.println("points=" + points);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    /** The Overview poll reads seven days of minute rollups more than once; this times one such read. */
    @Test
    void probeRollupRead() throws Exception {
        long nowSec = Instant.now().getEpochSecond() / 60 * 60;
        int minutes = 7 * 24 * 60;
        Path db = dir.resolve("probe-rollups.db");
        try (Connection c = SqliteTestSupport.openFile(db)) {
            SqliteSchema.createVersion1(c);
        }
        SqliteWriter writer = new SqliteWriter(SqliteTestSupport.openFile(db), SqliteTestSupport.loadRealDriver());
        writer.start();
        try {
            SqliteMetricsStore store = new SqliteMetricsStore(writer);
            store.configureLive(1, 2160, 30, dir.resolve("live-history.json"));
            store.configureRollups(dir.resolve("performance-rollups.json"), 90, true);
            for (int i = 0; i < minutes; i++) {
                JsonObject row = new JsonObject();
                row.addProperty("ts", Instant.ofEpochSecond(nowSec - (long) (minutes - i) * 60).toString());
                for (String k : new String[] {"tps_avg", "tps_min", "mspt_avg", "mspt_p95", "mspt_max", "players_avg",
                        "players_max", "heap_used_mb_avg", "heap_max_mb", "cpu_pct_avg", "gc_pause_ms_avg",
                        "entities_avg", "chunks_avg", "disk_use_pct_avg", "disk_free_gb_avg", "samples"}) {
                    row.addProperty(k, 1.0 + (i % 50));
                }
                store.appendRollup(row);
                if (i % 500 == 499) {
                    StorageTestHooks.flush(writer);
                }
            }
            StorageTestHooks.flush(writer);
            long[] timings = new long[RUNS];
            int n = 0;
            for (int i = 0; i < RUNS; i++) {
                long start = System.nanoTime();
                n = store.rollupsForHours(168).size();
                timings[i] = (System.nanoTime() - start) / 1_000_000L;
            }
            Arrays.sort(timings);
            System.out.println("LiveQuerySpeedProbe rollup_rows=" + n);
            System.out.println("LiveQuerySpeedProbe rollup_timings_ms=" + Arrays.toString(timings));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    private static long pointsIn(JsonObject samples) {
        long total = 0;
        for (String name : LiveSeriesCodes.NAMES) {
            JsonArray series = samples.getAsJsonArray(name);
            total += series == null ? 0 : series.size();
        }
        return total;
    }

    /** Series 1-7 every second, 8-13 every 15 s, 14-17 every 30 s, the cadence the Linux sampler writes. */
    private static long insertDays(Connection c, long baseEpoch) throws SQLException {
        boolean prev = c.getAutoCommit();
        c.setAutoCommit(false);
        long rows = 0;
        try {
            for (int series = 1; series <= 7; series++) {
                rows += insert(c, series, baseEpoch, 1, DAYS * DAY_SEC);
            }
            for (int series = 8; series <= 13; series++) {
                rows += insert(c, series, baseEpoch, 15, DAYS * DAY_SEC / 15);
            }
            for (int series = 14; series <= 17; series++) {
                rows += insert(c, series, baseEpoch, 30, DAYS * DAY_SEC / 30);
            }
            c.commit();
        } catch (SQLException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(prev);
        }
        return rows;
    }

    private static long insert(Connection c, int series, long baseEpoch, int stepSec, int count) throws SQLException {
        List<LivePointRow> batch = new ArrayList<>(5_000);
        for (int i = 0; i < count; i++) {
            batch.add(new LivePointRow(baseEpoch + (long) i * stepSec, 1.0 + (i % 50)));
            if (batch.size() == 5_000) {
                SqliteLiveDao.insertPoints(c, series, batch, 0, batch.size());
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            SqliteLiveDao.insertPoints(c, series, batch, 0, batch.size());
        }
        return count;
    }
}
