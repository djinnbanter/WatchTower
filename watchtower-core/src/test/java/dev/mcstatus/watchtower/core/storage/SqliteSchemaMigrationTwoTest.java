package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteSchemaMigrationTwoTest {

    @TempDir
    Path dir;

    private SqliteOpenRequest req() {
        return SqliteOpenRequest.defaults(dir, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir());
    }

    private static List<String> columns(Connection c, String table) throws Exception {
        List<String> out = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                out.add(rs.getString("name") + "|" + rs.getString("type") + "|" + rs.getInt("notnull")
                        + "|" + rs.getInt("pk"));
            }
        }
        return out;
    }

    private static String sqlOf(Connection c, String name) throws Exception {
        try (PreparedStatement ps = c.prepareStatement("SELECT sql FROM sqlite_master WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static List<String> allRows(Connection c, String table) throws Exception {
        List<String> out = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT * FROM " + table + " ORDER BY 1")) {
            int n = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                StringBuilder sb = new StringBuilder();
                for (int i = 1; i <= n; i++) {
                    sb.append(rs.getString(i)).append('\u0001');
                }
                out.add(sb.toString());
            }
        }
        return out;
    }

    private static int userVersion(Connection c) throws Exception {
        return SqliteSchema.readUserVersion(c);
    }

    @Test
    void versionOneFileMigratesWithRowsIntact() throws Exception {
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        List<String> tables = List.of("live_points", "rollups", "issues_live", "ops_sections", "meta");
        List<List<String>> before = new ArrayList<>();
        try (Connection c = SqliteTestSupport.openFile(db); Statement s = c.createStatement()) {
            SqlitePragmas.apply(c, SqliteOpenRequest.DEFAULT_WAL_LIMIT_MB, SqlitePragmas.DEFAULT);
            SqliteSchema.createVersion1(c);
            s.execute("INSERT INTO live_points VALUES (1, 1700000000, 19.5)");
            s.execute("INSERT INTO rollups (minute_epoch, tps_avg, world_save_pulse, low_tps_flag, extra)"
                    + " VALUES (28333333, 19.9, 1, 0, '{\"a\":1}')");
            s.execute("INSERT INTO issues_live VALUES ('k1', 0, '{\"key\":\"k1\"}')");
            s.execute("INSERT INTO ops_sections VALUES ('crashes', '2026-10-17T00:00:00Z', '{\"n\":2}')");
            s.execute("INSERT INTO meta VALUES ('ops.schema_version', '3')");
            for (String t : tables) {
                before.add(allRows(c, t));
            }
            assertEquals(1, userVersion(c));
        }
        StorageOpenResult res = SqliteEngine.open(req());
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        try {
            Connection c = res.engine().connection();
            assertEquals(3, userVersion(c));
            for (int i = 0; i < tables.size(); i++) {
                List<String> after = allRows(c, tables.get(i));
                if (tables.get(i).equals("meta")) {
                    assertTrue(after.containsAll(before.get(i)), "meta rows kept");
                } else {
                    assertEquals(before.get(i), after, tables.get(i));
                }
            }
            for (String t : SqliteSchema.VERSION_2_TABLES) {
                assertFalse(columns(c, t).isEmpty(), t);
            }
        } finally {
            res.engine().close();
        }
    }

    @Test
    void newTablesMatchRevThree() throws Exception {
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("t.db"))) {
            SqliteSchema.createVersion1(c);
            SqliteSchema.createVersion2Tables(c);
            assertEquals(List.of("section|TEXT|0|1", "updated_at|TEXT|1|0", "payload|TEXT|1|0"),
                    columns(c, "state_sections"));
            assertEquals(List.of("id|INTEGER|0|1", "at|TEXT|1|0", "event|TEXT|1|0", "actor|TEXT|0|0",
                            "actor_id|TEXT|0|0", "role|TEXT|0|0", "target|TEXT|0|0", "detail|TEXT|0|0",
                            "ip|TEXT|0|0", "result|TEXT|0|0", "payload|TEXT|1|0"),
                    columns(c, "audit_log"));
            assertTrue(sqlOf(c, "audit_log").contains("INTEGER PRIMARY KEY AUTOINCREMENT"));
            assertEquals(List.of("incident_id|TEXT|0|1", "pinned_at|TEXT|0|0", "source|TEXT|0|0",
                            "trigger|TEXT|0|0", "severity|TEXT|0|0", "modified_at_ms|INTEGER|1|0",
                            "payload|TEXT|1|0"),
                    columns(c, "incidents"));
            assertEquals(List.of("report_id|TEXT|0|1", "created_at|TEXT|1|0", "kind|TEXT|1|0",
                            "modified_at_ms|INTEGER|1|0", "facts|TEXT|1|0", "brief|TEXT|0|0"),
                    columns(c, "reports"));
            assertEquals(List.of("name|TEXT|0|1", "updated_at|TEXT|1|0", "payload|TEXT|1|0"),
                    columns(c, "system_snapshots"));
            assertEquals("CREATE INDEX audit_log_at ON audit_log (at)", sqlOf(c, "audit_log_at"));
            assertEquals("CREATE INDEX incidents_mtime ON incidents (modified_at_ms)", sqlOf(c, "incidents_mtime"));
        }
    }

    @Test
    void newFileEndsAtVersionThree() throws Exception {
        StorageOpenResult res = SqliteEngine.open(req());
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        try {
            assertEquals(3, userVersion(res.engine().connection()));
            assertEquals(3, res.engine().schemaVersion());
        } finally {
            res.engine().close();
        }
    }

    @Test
    void versionFourIsRefused() throws Exception {
        SqliteEngine.open(req()).engine().close();
        try (Connection c = SqliteTestSupport.openFile(dir.resolve(WatchtowerFiles.DATABASE_FILENAME));
             Statement s = c.createStatement()) {
            s.execute("PRAGMA user_version = 4");
        }
        StorageOpenResult res = SqliteEngine.open(req());
        assertFalse(res.isOpen());
        assertEquals(SqliteStartException.Reason.NEWER_DATABASE, res.reason());
    }
}
