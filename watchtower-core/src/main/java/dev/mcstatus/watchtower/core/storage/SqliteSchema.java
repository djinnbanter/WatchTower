package dev.mcstatus.watchtower.core.storage;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
/**
 * Version 1 of the database schema (Rev 3 section 6) and two small probes the engine needs.
 *
 * <p>The version 1 DDL below is exactly what shipped. {@code rollups.heap_after_gc_pct_avg} (R12 T12) is added
 * by {@link #addRollupAfterGcColumn} (schema version 3), after {@code extra}. {@link #createVersion1} runs that
 * step too, so a fresh file and a migrated file have one shape.
 */
public final class SqliteSchema {

    /** Same order as {@code PerformanceRollupAccumulator#finalizeRow} metric keys (not {@code ts}). */
    private static final List<String> ROLLUP_COLUMNS = List.of(
            "tps_avg",
            "tps_min",
            "mspt_avg",
            "mspt_p95",
            "mspt_jitter_max",
            "players_max",
            "entities_max",
            "chunks_max",
            "unattended_chunks_max",
            "heap_used_gb_avg",
            "heap_used_gb_max",
            "mem_used_gb_avg",
            "cpu_pct_avg",
            "heap_pressure_pct_avg",
            "heap_pressure_pct_max",
            "heap_after_gc_pct_avg",
            "gc_pause_pct_avg",
            "disk_use_pct_avg",
            "disk_free_gb_avg",
            "disk_write_mb_s_avg",
            "disk_write_await_ms_avg",
            "world_save_pulse",
            "low_tps_flag");

    private static final String AFTER_GC_COLUMN = "heap_after_gc_pct_avg";

    public static final List<String> VERSION_1_TABLES = List.of(
            "live_points", "rollups", "issues_live", "ops_sections", "meta");

    public static final List<String> VERSION_2_TABLES = List.of(
            "state_sections", "audit_log", "incidents", "reports", "system_snapshots");

    private static final String[] VERSION_2_DDL = {
        "CREATE TABLE state_sections ("
            + " section TEXT PRIMARY KEY,"
            + " updated_at TEXT NOT NULL,"
            + " payload TEXT NOT NULL"
            + ")",
        "CREATE TABLE audit_log ("
            + " id INTEGER PRIMARY KEY AUTOINCREMENT,"
            + " at TEXT NOT NULL,"
            + " event TEXT NOT NULL,"
            + " actor TEXT,"
            + " actor_id TEXT,"
            + " role TEXT,"
            + " target TEXT,"
            + " detail TEXT,"
            + " ip TEXT,"
            + " result TEXT,"
            + " payload TEXT NOT NULL"
            + ")",
        "CREATE INDEX audit_log_at ON audit_log (at)",
        "CREATE TABLE incidents ("
            + " incident_id TEXT PRIMARY KEY,"
            + " pinned_at TEXT,"
            + " source TEXT,"
            + " trigger TEXT,"
            + " severity TEXT,"
            + " modified_at_ms INTEGER NOT NULL,"
            + " payload TEXT NOT NULL"
            + ")",
        "CREATE INDEX incidents_mtime ON incidents (modified_at_ms)",
        "CREATE TABLE reports ("
            + " report_id TEXT PRIMARY KEY,"
            + " created_at TEXT NOT NULL,"
            + " kind TEXT NOT NULL,"
            + " modified_at_ms INTEGER NOT NULL,"
            + " facts TEXT NOT NULL,"
            + " brief TEXT"
            + ")",
        "CREATE TABLE system_snapshots ("
            + " name TEXT PRIMARY KEY,"
            + " updated_at TEXT NOT NULL,"
            + " payload TEXT NOT NULL"
            + ")",
    };

    private static final String[] VERSION_1_DDL = {
        // series is a number code (amended 13 Oct 2026; was TEXT)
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

    private SqliteSchema() {
    }

    static {
        String rollupsDdl = rollupsCreateDdl();
        List<String> parsed = parseRollupsColumnNames(rollupsDdl);
        // The shipped v1 DDL: minute_epoch + rollup columns (without the v3 column) + extra.
        List<String> expected = new ArrayList<>();
        expected.add("minute_epoch");
        for (String col : ROLLUP_COLUMNS) {
            if (!AFTER_GC_COLUMN.equals(col)) {
                expected.add(col);
            }
        }
        expected.add("extra");
        if (!parsed.equals(expected)) {
            throw new ExceptionInInitializerError(
                    "shipped v1 rollups DDL must be minute_epoch + rollupColumns() (no v3 column) + extra");
        }
        // Every file ends as v1 + step 3, so the full physical order is the v1 order then the v3 column.
        if (!ROLLUP_COLUMNS.contains(AFTER_GC_COLUMN)) {
            throw new ExceptionInInitializerError("rollup column list must include " + AFTER_GC_COLUMN);
        }
    }

    /** Rollup data columns in {@code finalizeRow} key order (excludes {@code minute_epoch} and {@code extra}). */
    public static List<String> rollupColumns() {
        return ROLLUP_COLUMNS;
    }

    private static String rollupsCreateDdl() {
        for (String ddl : VERSION_1_DDL) {
            if (ddl.startsWith("CREATE TABLE rollups")) {
                return ddl;
            }
        }
        throw new IllegalStateException("rollups DDL missing");
    }

    private static List<String> parseRollupsColumnNames(String ddl) {
        int open = ddl.indexOf('(');
        int close = ddl.lastIndexOf(')');
        String body = ddl.substring(open + 1, close);
        List<String> names = new ArrayList<>();
        for (String part : body.split(",")) {
            String trimmed = part.trim();
            int space = trimmed.indexOf(' ');
            names.add(space < 0 ? trimmed : trimmed.substring(0, space));
        }
        return names;
    }

    /**
     * Creates the five version 1 tables exactly as they shipped, then runs migration step 3 so the file has
     * the same columns in the same order as a migrated file ({@code heap_after_gc_pct_avg} after {@code extra}).
     * Sets {@code user_version} to 1, in one transaction; steps 2 and 3 are still run by the migrator.
     */
    public static void createVersion1(Connection c) throws SQLException {
        runInTransaction(c, 1, () -> {
            try (Statement s = c.createStatement()) {
                for (String ddl : VERSION_1_DDL) {
                    s.execute(ddl);
                }
            }
            addRollupAfterGcColumn(c);
        });
    }

    /** Creates the five version 2 tables and their indexes. Runs inside the migration's transaction. */
    public static void createVersion2Tables(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            for (String ddl : VERSION_2_DDL) {
                s.execute(ddl);
            }
        }
    }

    /**
     * Version 3 step: adds {@code rollups.heap_after_gc_pct_avg} to a file that lacks it. A file made by
     * {@link #createVersion1} already ran the step, so a second run does nothing.
     * Runs inside the migration's transaction. {@code ALTER TABLE ... ADD COLUMN} appends the column after
     * {@code extra}; old rows read NULL, which the rollup reader leaves out of the row.
     */
    public static void addRollupAfterGcColumn(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            try (ResultSet rs = s.executeQuery("PRAGMA table_info(rollups)")) {
                while (rs.next()) {
                    if ("heap_after_gc_pct_avg".equals(rs.getString("name"))) {
                        return;
                    }
                }
            }
            s.execute("ALTER TABLE rollups ADD COLUMN heap_after_gc_pct_avg REAL");
        }
    }

    /**
     * The columns every current file must have, per table, read from a scratch in-memory database built by the
     * same code that makes a real file ({@link #createVersion1} and {@link #createVersion2Tables}). The list is
     * never typed out a second time. Tables are in creation order, columns in file order.
     */
    public static Map<String, List<String>> columns(java.sql.Driver driver) throws SQLException {
        try (Connection c = driver.connect("jdbc:sqlite::memory:", new java.util.Properties())) {
            if (c == null) {
                throw new SQLException("the SQLite driver did not accept the in-memory path");
            }
            createVersion1(c);
            createVersion2Tables(c);
            Map<String, List<String>> out = new java.util.LinkedHashMap<>();
            List<String> tables = new ArrayList<>(VERSION_1_TABLES);
            tables.addAll(VERSION_2_TABLES);
            for (String table : tables) {
                out.put(table, columnsOf(c, table));
            }
            return out;
        }
    }

    private static List<String> columnsOf(Connection c, String table) throws SQLException {
        List<String> names = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                names.add(rs.getString("name"));
            }
        }
        return names;
    }

    /**
     * First {@code table.column} the file lacks, or null when it has them all. A file at {@code version} is only
     * held to the tables and columns that version had: version 1 has no version 2 tables, and
     * {@code rollups.heap_after_gc_pct_avg} arrives at version 3, so an old file passes before it is migrated.
     */
    public static String firstMissingColumn(Connection c, Map<String, List<String>> expected, int version)
            throws SQLException {
        for (Map.Entry<String, List<String>> table : expected.entrySet()) {
            if (VERSION_2_TABLES.contains(table.getKey()) && version < 2) {
                continue;
            }
            List<String> have = columnsOf(c, table.getKey());
            for (String column : table.getValue()) {
                if (version < 3 && "rollups".equals(table.getKey()) && AFTER_GC_COLUMN.equals(column)) {
                    continue;
                }
                if (!have.contains(column)) {
                    return table.getKey() + "." + column;
                }
            }
        }
        return null;
    }

    public static int readUserVersion(Connection c) throws SQLException {
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** True when the file holds at least one ordinary table (SQLite's own {@code sqlite_*} tables do not count). */
    public static boolean hasAnyTable(Connection c) throws SQLException {
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\'")) {
            return rs.next() && rs.getInt(1) > 0;
        }
    }

    /** True when every version-1 table name exists in {@code sqlite_master}. */
    public static boolean hasVersion1Tables(Connection c) throws SQLException {
        for (String table : VERSION_1_TABLES) {
            try (Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery(
                         "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = '" + table + "'")) {
                if (!rs.next()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Name of the first version 2 table missing from the file, or null when all five exist. */
    public static String firstMissingVersion2Table(Connection c) throws SQLException {
        for (String table : VERSION_2_TABLES) {
            try (Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery(
                         "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = '" + table + "'")) {
                if (!rs.next()) {
                    return table;
                }
            }
        }
        return null;
    }

    interface Body {
        void run() throws SQLException;
    }

    /** Runs {@code body} and sets {@code user_version} in one transaction; rolls back and rethrows on failure. */
    static void runInTransaction(Connection c, int version, Body body) throws SQLException {
        c.setAutoCommit(false);
        try {
            body.run();
            try (Statement s = c.createStatement()) {
                s.execute("PRAGMA user_version = " + version);
            }
            c.commit();
        } catch (Throwable e) {
            try {
                c.rollback();
            } catch (Throwable suppressed) {
                e.addSuppressed(suppressed);
            }
            try {
                c.setAutoCommit(true);
            } catch (Throwable suppressed) {
                e.addSuppressed(suppressed);
            }
            if (e instanceof SQLException sql) {
                throw sql;
            }
            if (e instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (e instanceof Error error) {
                throw error;
            }
            throw new SQLException(e.getMessage(), e);
        }
        c.setAutoCommit(true);
    }
}
