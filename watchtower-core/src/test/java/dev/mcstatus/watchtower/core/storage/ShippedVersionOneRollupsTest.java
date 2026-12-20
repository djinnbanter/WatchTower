package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R12 T12 fix 2: a file built from the version 1 DDL exactly as it shipped (commit 2cb03c6, no
 * {@code heap_after_gc_pct_avg}) opens, migrates to version 3 in one open, and has the same columns as a
 * fresh file.
 */
class ShippedVersionOneRollupsTest {

    private static final String COLUMN = "heap_after_gc_pct_avg";

    /** Literal copy of the shipped version 1 DDL. Do not edit: it stands for files already in the field. */
    private static final String[] SHIPPED_V1 = {
        "CREATE TABLE live_points ("
            + " series INTEGER NOT NULL,"
            + " epoch_sec INTEGER NOT NULL,"
            + " value REAL NOT NULL,"
            + " PRIMARY KEY (series, epoch_sec)"
            + ") WITHOUT ROWID",
        "CREATE TABLE rollups ("
            + " minute_epoch INTEGER PRIMARY KEY,"
            + " tps_avg REAL, tps_min REAL,"
            + " mspt_avg REAL, mspt_p95 REAL, mspt_jitter_max REAL,"
            + " players_max INTEGER,"
            + " entities_max INTEGER, chunks_max INTEGER, unattended_chunks_max INTEGER,"
            + " heap_used_gb_avg REAL, heap_used_gb_max REAL,"
            + " mem_used_gb_avg REAL, cpu_pct_avg REAL,"
            + " heap_pressure_pct_avg REAL, heap_pressure_pct_max REAL,"
            + " gc_pause_pct_avg REAL,"
            + " disk_use_pct_avg REAL, disk_free_gb_avg REAL,"
            + " disk_write_mb_s_avg REAL, disk_write_await_ms_avg REAL,"
            + " world_save_pulse INTEGER NOT NULL DEFAULT 0,"
            + " low_tps_flag INTEGER NOT NULL DEFAULT 0,"
            + " extra TEXT"
            + ")",
        "CREATE TABLE issues_live ("
            + " issue_key TEXT PRIMARY KEY,"
            + " position INTEGER NOT NULL,"
            + " payload TEXT NOT NULL"
            + ")",
        "CREATE TABLE ops_sections ("
            + " section TEXT PRIMARY KEY,"
            + " updated_at TEXT NOT NULL,"
            + " payload TEXT NOT NULL"
            + ")",
        "CREATE TABLE meta ("
            + " key TEXT PRIMARY KEY,"
            + " value TEXT NOT NULL"
            + ")",
    };

    @TempDir
    Path dir;

    private SqliteOpenRequest req(Path d) {
        return SqliteOpenRequest.defaults(d, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir());
    }

    private static List<String> columns(Connection c) throws Exception {
        List<String> out = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("PRAGMA table_info(rollups)")) {
            while (rs.next()) {
                out.add(rs.getString("name"));
            }
        }
        return out;
    }

    private static JsonObject newRow(String ts, double afterGc) {
        JsonObject r = new JsonObject();
        r.addProperty("ts", ts);
        r.addProperty("tps_avg", 20.0);
        r.addProperty("world_save_pulse", false);
        r.addProperty("low_tps_flag", false);
        r.addProperty(COLUMN, afterGc);
        return r;
    }

    private static void buildShippedV1(Path db) throws Exception {
        try (Connection c = SqliteTestSupport.openFile(db); Statement s = c.createStatement()) {
            SqlitePragmas.apply(c, SqliteOpenRequest.DEFAULT_WAL_LIMIT_MB, SqlitePragmas.DEFAULT);
            for (String ddl : SHIPPED_V1) {
                s.execute(ddl);
            }
            s.execute("PRAGMA user_version = 1");
        }
    }

    @Test
    void shippedVersionOneFileMigratesToThreeInOneOpen() throws Exception {
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        buildShippedV1(db);
        try (Connection c = SqliteTestSupport.openFile(db); Statement s = c.createStatement()) {
            for (int i = 0; i < 5; i++) {
                s.execute("INSERT INTO rollups (minute_epoch, tps_avg, heap_pressure_pct_avg, world_save_pulse,"
                        + " low_tps_flag, extra) VALUES (" + (1700000040L + 60L * i) + ", 19.5, 70.0, 0, " + (i % 2)
                        + ", '{\"k\":" + i + "}')");
            }
            assertFalse(columns(c).contains(COLUMN));
        }
        StorageOpenResult res = SqliteEngine.open(req(dir));
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        try {
            Connection c = res.engine().connection();
            assertEquals(3, SqliteSchema.readUserVersion(c));
            List<String> cols = columns(c);
            assertEquals(COLUMN, cols.get(cols.size() - 1));
            assertEquals("extra", cols.get(cols.size() - 2));
            List<JsonObject> rows = SqliteRollupDao.rowsBetween(c, 0, 2_000_000_000L);
            assertEquals(5, rows.size());
            for (JsonObject r : rows) {
                assertFalse(r.has(COLUMN), "old rows must not read 0: " + r);
            }
            try (Statement s = c.createStatement();
                    ResultSet rs = s.executeQuery(
                            "SELECT minute_epoch, extra, low_tps_flag FROM rollups ORDER BY minute_epoch")) {
                for (int i = 0; i < 5; i++) {
                    assertTrue(rs.next());
                    assertEquals(1700000040L + 60L * i, rs.getLong(1));
                    assertEquals("{\"k\":" + i + "}", rs.getString(2));
                    assertEquals(i % 2, rs.getInt(3));
                }
                assertFalse(rs.next());
            }
            SqliteRollupDao.insert(c, newRow("2023-11-14T23:00:00Z", 41.25));
            List<JsonObject> after = SqliteRollupDao.rowsBetween(c, 1_700_002_000L, 2_000_000_000L);
            assertEquals(41.25, after.get(after.size() - 1).get(COLUMN).getAsDouble(), 1e-9);
            // Step 3 again changes nothing.
            List<String> before = columns(c);
            c.setAutoCommit(false);
            SqliteSchema.addRollupAfterGcColumn(c);
            c.commit();
            c.setAutoCommit(true);
            assertEquals(before, columns(c));
            assertEquals(3, SqliteSchema.readUserVersion(c));
        } finally {
            res.engine().close();
        }
    }

    @Test
    void freshFileAndMigratedFileHaveTheSameColumns() throws Exception {
        Path freshDir = dir.resolve("fresh");
        Path oldDir = dir.resolve("old");
        Files.createDirectories(freshDir);
        Files.createDirectories(oldDir);
        buildShippedV1(oldDir.resolve(WatchtowerFiles.DATABASE_FILENAME));
        List<String> fresh;
        List<String> migrated;
        StorageOpenResult a = SqliteEngine.open(req(freshDir));
        assertTrue(a.isOpen(), String.valueOf(a.message()));
        try {
            fresh = columns(a.engine().connection());
        } finally {
            a.engine().close();
        }
        StorageOpenResult b = SqliteEngine.open(req(oldDir));
        assertTrue(b.isOpen(), String.valueOf(b.message()));
        try {
            migrated = columns(b.engine().connection());
        } finally {
            b.engine().close();
        }
        assertEquals(migrated, fresh);
        assertEquals(COLUMN, fresh.get(fresh.size() - 1));
        // A bare createVersion1 (used by fixtures) has the same shape too.
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("bare.db"))) {
            SqliteSchema.createVersion1(c);
            assertEquals(fresh, columns(c));
        }
    }
}
