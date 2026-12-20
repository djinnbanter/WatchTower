package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R51 T3c: the open checks that each table has the columns the code expects. The list comes from SqliteSchema. */
class SchemaColumnsTest {

    @TempDir
    Path dir;

    private SqliteOpenRequest req() {
        return SqliteOpenRequest.defaults(dir, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir());
    }

    private Path dbFile() {
        return dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
    }

    private void makeCurrentFile() throws Exception {
        StorageOpenResult res = SqliteEngine.open(req());
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        res.engine().close();
    }

    private void drop(String table, String column) throws Exception {
        try (Connection c = SqliteTestSupport.openFile(dbFile()); Statement s = c.createStatement()) {
            s.execute("ALTER TABLE " + table + " DROP COLUMN " + column);
        }
    }

    @Test
    void columnsListAllTenTablesFromTheSchemaCode() throws Exception {
        Map<String, List<String>> columns = SqliteSchema.columns(SqliteTestSupport.loadRealDriver());
        List<String> tables = new ArrayList<>(SqliteSchema.VERSION_1_TABLES);
        tables.addAll(SqliteSchema.VERSION_2_TABLES);
        assertEquals(10, columns.size(), columns.keySet().toString());
        assertTrue(columns.keySet().containsAll(tables), columns.keySet().toString());
        assertEquals(List.of("section", "updated_at", "payload"), columns.get("state_sections"));
        List<String> rollups = columns.get("rollups");
        assertEquals("minute_epoch", rollups.get(0));
        assertTrue(rollups.containsAll(SqliteSchema.rollupColumns()));
        assertEquals("heap_after_gc_pct_avg", rollups.get(rollups.size() - 1), "version 3 adds it last");
    }

    @Test
    void allColumnsPasses() throws Exception {
        makeCurrentFile();
        StorageOpenResult again = SqliteEngine.open(req());
        assertTrue(again.isOpen(), String.valueOf(again.message()));
        again.engine().close();
    }

    @Test
    void missingColumnFails() throws Exception {
        makeCurrentFile();
        drop("incidents", "severity");
        String hashBefore = SqliteTestSupport.sha256Hex(Files.readAllBytes(dbFile()));

        StorageOpenResult res = SqliteEngine.open(req());

        assertFalse(res.isOpen());
        assertEquals(SqliteStartException.Reason.UNKNOWN_DATABASE, res.reason());
        assertTrue(res.message().contains("incidents") && res.message().contains("severity"), res.message());
        assertEquals(hashBefore, SqliteTestSupport.sha256Hex(Files.readAllBytes(dbFile())),
                "the file is left as found");
    }

    @Test
    void missingRollupColumnFailsToo() throws Exception {
        makeCurrentFile();
        drop("rollups", "cpu_pct_avg");

        StorageOpenResult res = SqliteEngine.open(req());

        assertFalse(res.isOpen());
        assertTrue(res.message().contains("rollups") && res.message().contains("cpu_pct_avg"), res.message());
    }

    @Test
    void olderFileWithoutTheVersionThreeColumnStillMigrates() throws Exception {
        // a version 1 file built by the engine with no steps holds the v3 column already; take it out to look shipped
        StorageOpenResult v1 = SqliteEngine.open(req().withMigrations(List.of()));
        assertTrue(v1.isOpen(), String.valueOf(v1.message()));
        v1.engine().close();
        drop("rollups", "heap_after_gc_pct_avg");

        StorageOpenResult res = SqliteEngine.open(req());

        assertTrue(res.isOpen(), String.valueOf(res.message()));
        assertEquals(3, res.engine().schemaVersion());
        res.engine().close();
    }

    @Test
    void missingTableStillNamesTheTable() throws Exception {
        makeCurrentFile();
        try (Connection c = SqliteTestSupport.openFile(dbFile()); Statement s = c.createStatement()) {
            s.execute("DROP TABLE reports");
        }
        StorageOpenResult res = SqliteEngine.open(req());
        assertFalse(res.isOpen());
        assertTrue(res.message().contains("reports"), res.message());
        assertNull(res.engine());
    }

    private void makeVersionTwoFile() throws Exception {
        StorageOpenResult v2 = SqliteEngine.open(req().withMigrations(SqliteMigrations.STEPS.subList(0, 1)));
        assertTrue(v2.isOpen(), String.valueOf(v2.message()));
        assertEquals(2, v2.engine().schemaVersion());
        v2.engine().close();
    }

    @Test
    void columnCheckRunsBeforeBackupAndMigration() throws Exception {
        makeVersionTwoFile();
        drop("incidents", "severity");

        StorageOpenResult res = SqliteEngine.open(req());

        assertFalse(res.isOpen());
        assertTrue(res.message().contains("incidents.severity"), res.message());
        Path backups = dir.resolve("storage").resolve("backups");
        try (var files = Files.exists(backups) ? Files.list(backups) : java.util.stream.Stream.<Path>empty()) {
            assertEquals(List.of(), files.filter(p -> p.getFileName().toString().startsWith("pre-migrate")).toList());
        }
        try (Connection c = SqliteTestSupport.openFile(dbFile())) {
            assertEquals(2, SqliteSchema.readUserVersion(c), "no migration ran");
        }
    }

    @Test
    void versionTwoFileWithoutTheVersionThreeColumnMigrates() throws Exception {
        makeVersionTwoFile();
        drop("rollups", "heap_after_gc_pct_avg");

        StorageOpenResult res = SqliteEngine.open(req());

        assertTrue(res.isOpen(), String.valueOf(res.message()));
        assertEquals(3, res.engine().schemaVersion());
        res.engine().close();
    }
}
