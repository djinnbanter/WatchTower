package dev.mcstatus.watchtower.core.storage;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/** Version 1 of the database schema (Rev 3 section 6) and two small probes the engine needs. */
public final class SqliteSchema {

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
            + " heap_pressure_pct_avg REAL, heap_pressure_pct_max REAL,"
            + " mem_used_gb_avg REAL, cpu_pct_avg REAL, gc_pause_pct_avg REAL,"
            + " disk_use_pct_avg REAL, disk_free_gb_avg REAL,"
            + " disk_write_mb_s_avg REAL, disk_write_await_ms_avg REAL,"
            + " low_tps_flag INTEGER NOT NULL DEFAULT 0,"
            + " world_save_pulse INTEGER NOT NULL DEFAULT 0,"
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

    /** Creates the five version 1 tables and sets {@code user_version} to 1, in one transaction. */
    public static void createVersion1(Connection c) throws SQLException {
        runInTransaction(c, 1, () -> {
            try (Statement s = c.createStatement()) {
                for (String ddl : VERSION_1_DDL) {
                    s.execute(ddl);
                }
            }
        });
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
