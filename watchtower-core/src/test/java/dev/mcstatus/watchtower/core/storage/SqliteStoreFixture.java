package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Assumptions;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.util.ArrayList;
import java.util.List;

/** A fresh version 2 database with production pragmas and a started writer, for the store contract suites. */
public final class SqliteStoreFixture {

    private final Path dbFile;
    private final SqliteWriter writer;
    private final List<Connection> readConnections = new ArrayList<>();
    private boolean closed;

    private SqliteStoreFixture(Path dbFile, SqliteWriter writer) {
        this.dbFile = dbFile;
        this.writer = writer;
    }

    /** Skips the calling test when the SQLite driver cannot be loaded. */
    public static SqliteStoreFixture open(Path tempDir) throws Exception {
        Driver driver = null;
        try {
            driver = SqliteTestSupport.loadRealDriver();
        } catch (Exception | LinkageError e) {
            Assumptions.abort("SQLite driver not available: " + e);
        }
        Path dbFile = tempDir.resolve("fixture.db");
        Connection c = SqliteTestSupport.openFile(dbFile);
        SqliteWriter writer = null;
        try {
            SqlitePragmas.apply(c, SqliteOpenRequest.DEFAULT_WAL_LIMIT_MB, SqlitePragmas.DEFAULT);
            SqliteSchema.createVersion1(c);
            SqliteMigrations.upgrade(c, 1, SqliteMigrations.STEPS);
            writer = new SqliteWriter(c, driver);
            writer.start();
        } catch (Exception | Error e) {
            if (writer != null) {
                closeQuietly(writer);
            } else {
                c.close();
            }
            throw e;
        }
        return new SqliteStoreFixture(dbFile, writer);
    }

    public SqliteWriter writer() {
        return writer;
    }

    /** A separate connection to the same file, for assertions only. Closed by {@link #close()}. */
    public Connection readConnection() throws Exception {
        Connection c = SqliteTestSupport.openFile(dbFile);
        readConnections.add(c);
        return c;
    }

    /** Finishes the writer and closes every connection, even when a step throws. Safe to call twice. */
    public void close() throws Exception {
        if (closed) {
            return;
        }
        closed = true;
        Exception first = null;
        for (Connection c : readConnections) {
            try {
                c.close();
            } catch (Exception e) {
                first = first == null ? e : first;
            }
        }
        try {
            StorageTestHooks.closeWriter(writer);
        } catch (Exception e) {
            first = first == null ? e : first;
        }
        if (first != null) {
            throw first;
        }
    }

    private static void closeQuietly(SqliteWriter writer) {
        try {
            StorageTestHooks.closeWriter(writer);
        } catch (Exception ignored) {
            // the original failure is the one worth reporting
        }
    }
}
