package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteSchemaTest {

    @TempDir
    Path dir;

    private static List<String> tables(Connection c) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name")) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        }
        return out;
    }

    @Test
    void newFileGetsFiveTablesVersionOneAndIncrementalVacuum() throws Exception {
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("s.db"))) {
            assertFalse(SqliteSchema.hasAnyTable(c));
            assertEquals(0, SqliteSchema.readUserVersion(c));
            SqlitePragmas.apply(c, 32, SqlitePragmas.DEFAULT);
            SqliteSchema.createVersion1(c);
            assertTrue(c.getAutoCommit());
            assertTrue(SqliteSchema.hasAnyTable(c));
            assertEquals(1, SqliteSchema.readUserVersion(c));
            assertEquals(List.of("issues_live", "live_points", "meta", "ops_sections", "rollups"), tables(c));
            assertEquals("2", SqlitePragmas.DEFAULT.read(c, "auto_vacuum"));
        }
    }

    @Test
    void seriesColumnIsInteger() throws Exception {
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("t.db"));
             Statement s = c.createStatement()) {
            SqliteSchema.createVersion1(c);
            try (ResultSet rs = s.executeQuery("PRAGMA table_info(live_points)")) {
                String type = null;
                while (rs.next()) {
                    if ("series".equals(rs.getString("name"))) {
                        type = rs.getString("type");
                    }
                }
                assertEquals("INTEGER", type);
            }
        }
    }

    @Test
    void rollupsHasMinuteEpochAndExtra() throws Exception {
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("r.db"));
             Statement s = c.createStatement()) {
            SqliteSchema.createVersion1(c);
            List<String> cols = new ArrayList<>();
            try (ResultSet rs = s.executeQuery("PRAGMA table_info(rollups)")) {
                while (rs.next()) {
                    cols.add(rs.getString("name"));
                }
            }
            assertEquals("minute_epoch", cols.get(0));
            // v1 shipped with extra last; step 3 appends heap_after_gc_pct_avg after it, in every file.
            assertEquals("heap_after_gc_pct_avg", cols.get(cols.size() - 1));
            assertEquals("extra", cols.get(cols.size() - 2));
            assertEquals(25, cols.size());
        }
    }

    @Test
    void twoStepListUpgradesInOrder() throws Exception {
        List<String> ran = new ArrayList<>();
        List<SqliteMigrations.Step> steps = List.of(
            new SqliteMigrations.Step(2, c -> {
                ran.add("2");
                try (Statement s = c.createStatement()) {
                    s.execute("CREATE TABLE two (a INTEGER)");
                }
            }),
            new SqliteMigrations.Step(3, c -> {
                ran.add("3");
                try (Statement s = c.createStatement()) {
                    s.execute("CREATE TABLE three (a INTEGER)");
                }
            }));
        assertEquals(3, SqliteMigrations.targetVersion(steps));
        assertEquals(1, SqliteMigrations.targetVersion(List.of()));
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("m.db"))) {
            SqliteSchema.createVersion1(c);
            SqliteMigrations.upgrade(c, 1, steps);
            assertEquals(List.of("2", "3"), ran);
            assertEquals(3, SqliteSchema.readUserVersion(c));
            assertTrue(tables(c).containsAll(List.of("two", "three")));
            assertTrue(c.getAutoCommit());
        }
    }

    @Test
    void emptyListAndNoStepAboveFromDoNothing() throws Exception {
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("n.db"))) {
            SqliteSchema.createVersion1(c);
            SqliteMigrations.upgrade(c, 1, List.of());
            SqliteMigrations.upgrade(c, 2, List.of(new SqliteMigrations.Step(2, x -> {
                throw new SQLException("must not run");
            })));
            assertEquals(1, SqliteSchema.readUserVersion(c));
        }
    }

    @Test
    void failingStepRollsBackEveryStep() throws Exception {
        List<SqliteMigrations.Step> steps = List.of(
            new SqliteMigrations.Step(2, c -> {
                try (Statement s = c.createStatement()) {
                    s.execute("CREATE TABLE two (a INTEGER)");
                }
            }),
            new SqliteMigrations.Step(3, c -> {
                try (Statement s = c.createStatement()) {
                    s.execute("CREATE TABLE three (a INTEGER)");
                }
                throw new SQLException("step 3 fails");
            }));
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("f.db"))) {
            SqliteSchema.createVersion1(c);
            assertThrows(SQLException.class, () -> SqliteMigrations.upgrade(c, 1, steps));
            // one transaction for the whole upgrade (spec 3.2): the file never rests between versions
            assertEquals(1, SqliteSchema.readUserVersion(c));
            assertFalse(tables(c).contains("two"));
            assertFalse(tables(c).contains("three"));
            assertTrue(c.getAutoCommit());
        }
    }

    @Test
    void errorInAStepRollsBackAndSurfaces() throws Exception {
        List<SqliteMigrations.Step> steps = List.of(
            new SqliteMigrations.Step(2, c -> {
                try (Statement s = c.createStatement()) {
                    s.execute("CREATE TABLE two (a INTEGER)");
                }
                throw new AssertionError("step 2 blows up");
            }));
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("e.db"))) {
            SqliteSchema.createVersion1(c);
            AssertionError thrown = assertThrows(AssertionError.class, () -> SqliteMigrations.upgrade(c, 1, steps));
            assertEquals("step 2 blows up", thrown.getMessage());
            assertFalse(tables(c).contains("two"));
            assertEquals(1, SqliteSchema.readUserVersion(c));
            assertTrue(c.getAutoCommit());
        }
    }
}
