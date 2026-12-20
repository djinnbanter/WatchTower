package dev.mcstatus.watchtower.core.live;


import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.SqliteLiveDao;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import dev.mcstatus.watchtower.core.storage.SqliteLiveDao.LivePointRow;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteLiveQueryProbeTest {

    private static final int ONE_DAY_SEC = 86_400;
    private static final double PROBE_VALUE = 1.0;

    @TempDir
    Path dir;

    @Test
    void oneDayAtTheLinuxCadenceReadsAThirtyDayWindow() throws Exception {
        long nowSec = Instant.now().getEpochSecond();
        long baseEpoch = nowSec - ONE_DAY_SEC;

        java.sql.Driver driver = SqliteTestSupport.loadRealDriver();
        Path db = dir.resolve("probe.db");
        try (Connection insertConn = SqliteTestSupport.openFile(db)) {
            SqliteSchema.createVersion1(insertConn);
            insertOneDayAtLinuxCadence(insertConn, baseEpoch);
        }

        Connection writerConn = SqliteTestSupport.openFile(db);
        SqliteWriter writer = new SqliteWriter(writerConn, driver);
        writer.start();
        try {
            SqliteMetricsStore store = new SqliteMetricsStore(writer);
            store.configureLive(1, 2160, 30, dir.resolve("live-history.json"));
            store.configureRollups(dir.resolve("performance-rollups.json"), 90, true);

            long startMs = System.nanoTime();
            JsonObject samples = store.liveSamplesForHours(720, 2000);
            long readMs = (System.nanoTime() - startMs) / 1_000_000L;
            System.out.println("SqliteLiveQueryProbeTest one-day read ms=" + readMs);

            boolean anyNonEmpty = false;
            for (String name : LiveSeriesCodes.NAMES) {
                JsonArray series = samples.getAsJsonArray(name);
                assertTrue(series.size() <= 5_000, name + " length " + series.size());
                if (!series.isEmpty()) {
                    anyNonEmpty = true;
                }
            }
            assertTrue(anyNonEmpty);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    private static void insertOneDayAtLinuxCadence(Connection c, long baseEpoch) throws SQLException {
        boolean prevAutoCommit = c.getAutoCommit();
        c.setAutoCommit(false);
        try {
            for (int series = 1; series <= 7; series++) {
                insertEverySecond(c, series, baseEpoch, ONE_DAY_SEC);
            }
            for (int series = 8; series <= 13; series++) {
                insertEveryNthSecond(c, series, baseEpoch, 15, 5_760);
            }
            for (int series = 14; series <= 17; series++) {
                insertEveryNthSecond(c, series, baseEpoch, 30, 2_880);
            }
            c.commit();
        } catch (SQLException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(prevAutoCommit);
        }
    }

    private static void insertEverySecond(Connection c, int series, long baseEpoch, int count) throws SQLException {
        List<LivePointRow> batch = new ArrayList<>(5_000);
        for (int i = 0; i < count; i++) {
            batch.add(new LivePointRow(baseEpoch + i, PROBE_VALUE));
            if (batch.size() == 5_000) {
                SqliteLiveDao.insertPoints(c, series, batch, 0, batch.size());
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            SqliteLiveDao.insertPoints(c, series, batch, 0, batch.size());
        }
    }

    private static void insertEveryNthSecond(
            Connection c, int series, long baseEpoch, int stepSec, int count) throws SQLException {
        List<LivePointRow> batch = new ArrayList<>(5_000);
        for (int i = 0; i < count; i++) {
            batch.add(new LivePointRow(baseEpoch + (long) i * stepSec, PROBE_VALUE));
            if (batch.size() == 5_000) {
                SqliteLiveDao.insertPoints(c, series, batch, 0, batch.size());
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            SqliteLiveDao.insertPoints(c, series, batch, 0, batch.size());
        }
    }
}
