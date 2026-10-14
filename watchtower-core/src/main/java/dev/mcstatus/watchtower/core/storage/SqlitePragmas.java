package dev.mcstatus.watchtower.core.storage;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/** The seven connection pragmas of the SQLite engine (Rev 3 section 8.3), applied and read back. */
public final class SqlitePragmas {

    /** Reads one pragma value as text. Tests inject a lying reader to reach the mismatch paths. */
    public interface PragmaReader {
        String read(Connection c, String pragma) throws SQLException;
    }

    /** Runs {@code PRAGMA <name>} and returns the first column as a string. */
    public static final PragmaReader DEFAULT = (c, pragma) -> {
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA " + pragma)) {
            return rs.next() ? rs.getString(1) : null;
        }
    };

    private SqlitePragmas() {
    }

    /**
     * Applies the pragmas and checks each one stuck. {@code auto_vacuum} goes first: it only takes
     * effect before the file has content, and {@code journal_mode = WAL} writes the header.
     */
    public static void apply(Connection c, int walLimitMb, PragmaReader reader) throws SqliteStartException {
        long limitBytes = (long) Math.max(1, Math.min(1024, walLimitMb)) * 1024L * 1024L;
        String[][] pragmas = {
            {"auto_vacuum", "INCREMENTAL", "2"},
            {"journal_mode", "WAL", "wal"},
            {"synchronous", "NORMAL", "1"},
            {"busy_timeout", "250", "250"},
            {"cache_size", "-8000", "-8000"},
            {"wal_autocheckpoint", "1000", "1000"},
            {"journal_size_limit", Long.toString(limitBytes), Long.toString(limitBytes)},
        };
        try {
            try (Statement s = c.createStatement()) {
                for (String[] p : pragmas) {
                    s.execute("PRAGMA " + p[0] + " = " + p[1]);
                }
            }
            for (String[] p : pragmas) {
                String actual = reader.read(c, p[0]);
                String got = actual == null ? "" : actual.trim();
                if (!got.equalsIgnoreCase(p[2])) {
                    if ("journal_mode".equals(p[0])) {
                        throw new SqliteStartException(SqliteStartException.Reason.WAL_NOT_ENABLED,
                            "WAL mode did not turn on (journal_mode is " + got + ")", null);
                    }
                    throw new SqliteStartException(SqliteStartException.Reason.PRAGMA_MISMATCH,
                        "pragma " + p[0] + " reads " + got + ", expected " + p[2], null);
                }
            }
        } catch (SQLException e) {
            throw new SqliteStartException(SqliteStartException.Reason.OTHER,
                "could not set connection pragmas: " + e.getMessage(), e);
        }
    }
}
