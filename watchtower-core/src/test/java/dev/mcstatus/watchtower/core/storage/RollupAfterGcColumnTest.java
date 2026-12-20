package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R12 T12 fix: {@code rollups.heap_after_gc_pct_avg}, schema version 3 and the move from version 2. */
class RollupAfterGcColumnTest {

    private static final String COLUMN = "heap_after_gc_pct_avg";

    @TempDir
    Path dir;

    private SqliteOpenRequest req() {
        return SqliteOpenRequest.defaults(dir, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir());
    }

    private static List<String> rollupColumns(Connection c) throws Exception {
        List<String> out = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("PRAGMA table_info(rollups)")) {
            while (rs.next()) {
                out.add(rs.getString("name"));
            }
        }
        return out;
    }

    private static JsonObject row(String ts, Double afterGc) {
        JsonObject r = new JsonObject();
        r.addProperty("ts", ts);
        r.addProperty("tps_avg", 19.9);
        r.addProperty("heap_pressure_pct_avg", 71.5);
        r.addProperty("world_save_pulse", false);
        r.addProperty("low_tps_flag", false);
        if (afterGc != null) {
            r.addProperty(COLUMN, afterGc);
        }
        return r;
    }

    @Test
    void columnIsListedWithTheOtherRollupColumns() {
        assertTrue(SqliteSchema.rollupColumns().contains(COLUMN));
    }

    @Test
    void freshDatabaseHasTheColumnAndEndsAtVersionThree() throws Exception {
        StorageOpenResult res = SqliteEngine.open(req());
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        try {
            Connection c = res.engine().connection();
            assertEquals(3, SqliteSchema.readUserVersion(c));
            assertTrue(rollupColumns(c).contains(COLUMN), rollupColumns(c).toString());
        } finally {
            res.engine().close();
        }
    }

    @Test
    void versionTwoFileMigratesKeepsItsRowsAndReadsThemWithTheKeyAbsent() throws Exception {
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        try (Connection c = SqliteTestSupport.openFile(db); Statement s = c.createStatement()) {
            SqlitePragmas.apply(c, SqliteOpenRequest.DEFAULT_WAL_LIMIT_MB, SqlitePragmas.DEFAULT);
            SqliteSchema.createVersion1(c);
            SqliteSchema.createVersion2Tables(c);
            // Make it look like a file written before this change: no after-GC column, version 2.
            s.execute("ALTER TABLE rollups DROP COLUMN " + COLUMN);
            s.execute("PRAGMA user_version = 2");
            assertFalse(rollupColumns(c).contains(COLUMN));
            s.execute("INSERT INTO rollups (minute_epoch, tps_avg, heap_pressure_pct_avg, world_save_pulse,"
                    + " low_tps_flag, extra) VALUES (1700000040, 19.9, 71.5, 0, 0, '{\"a\":1}')");
            s.execute("INSERT INTO rollups (minute_epoch, tps_avg, world_save_pulse, low_tps_flag)"
                    + " VALUES (1700000100, 18.2, 1, 1)");
        }
        StorageOpenResult res = SqliteEngine.open(req());
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        try {
            Connection c = res.engine().connection();
            assertEquals(3, SqliteSchema.readUserVersion(c));
            assertTrue(rollupColumns(c).contains(COLUMN));
            List<JsonObject> rows = SqliteRollupDao.rowsBetween(c, 0, 2_000_000_000L);
            assertEquals(2, rows.size());
            assertEquals(19.9, rows.get(0).get("tps_avg").getAsDouble(), 1e-9);
            assertEquals(71.5, rows.get(0).get("heap_pressure_pct_avg").getAsDouble(), 1e-9);
            assertFalse(rows.get(0).has(COLUMN), rows.get(0).toString());
            assertFalse(rows.get(1).has(COLUMN), rows.get(1).toString());
            assertTrue(rows.get(1).get("low_tps_flag").getAsBoolean());
            try (Statement s = c.createStatement();
                    ResultSet rs = s.executeQuery("SELECT extra FROM rollups WHERE minute_epoch = 1700000040")) {
                assertTrue(rs.next());
                assertEquals("{\"a\":1}", rs.getString(1));
            }
            // A new row on the migrated file stores and returns the value.
            SqliteRollupDao.insert(c, row("2023-11-14T22:15:00Z", 44.5));
            List<JsonObject> after = SqliteRollupDao.rowsBetween(c, 1_700_000_100L, 2_000_000_000L);
            assertEquals(44.5, after.get(after.size() - 1).get(COLUMN).getAsDouble(), 1e-9);
        } finally {
            res.engine().close();
        }
    }

    @Test
    void valueRoundTripsAndAMissingValueStaysMissing() throws Exception {
        StorageOpenResult res = SqliteEngine.open(req());
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        try {
            Connection c = res.engine().connection();
            SqliteRollupDao.insert(c, row("2023-11-14T22:14:00Z", 52.3));
            SqliteRollupDao.insert(c, row("2023-11-14T22:15:00Z", null));
            List<JsonObject> rows = SqliteRollupDao.rowsBetween(c, 0, 2_000_000_000L);
            assertEquals(2, rows.size());
            assertEquals(52.3, rows.get(0).get(COLUMN).getAsDouble(), 1e-9);
            assertFalse(rows.get(1).has(COLUMN), "a missing reading is not stored as 0");
        } finally {
            res.engine().close();
        }
    }
}
