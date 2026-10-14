package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqlitePragmasTest {

    @TempDir
    Path dir;

    private static String read(Connection c, String pragma) throws Exception {
        return SqlitePragmas.DEFAULT.read(c, pragma);
    }

    @Test
    void sevenReadBacksOnFreshFile() throws Exception {
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("a.db"))) {
            SqlitePragmas.apply(c, 32, SqlitePragmas.DEFAULT);
            assertEquals("2", read(c, "auto_vacuum"));
            assertEquals("wal", read(c, "journal_mode"));
            assertEquals("1", read(c, "synchronous"));
            assertEquals("250", read(c, "busy_timeout"));
            assertEquals("-8000", read(c, "cache_size"));
            assertEquals("1000", read(c, "wal_autocheckpoint"));
            assertEquals("33554432", read(c, "journal_size_limit"));
        }
    }

    @Test
    void walLimitIsClamped() throws Exception {
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("lo.db"))) {
            SqlitePragmas.apply(c, 0, SqlitePragmas.DEFAULT);
            assertEquals("1048576", read(c, "journal_size_limit"));
        }
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("hi.db"))) {
            SqlitePragmas.apply(c, 5000, SqlitePragmas.DEFAULT);
            assertEquals("1073741824", read(c, "journal_size_limit"));
        }
    }

    @Test
    void reapplyingOnExistingFileIsHarmless() throws Exception {
        Path f = dir.resolve("again.db");
        try (Connection c = SqliteTestSupport.openFile(f)) {
            SqlitePragmas.apply(c, 32, SqlitePragmas.DEFAULT);
            SqliteSchema.createVersion1(c);
        }
        try (Connection c = SqliteTestSupport.openFile(f)) {
            SqlitePragmas.apply(c, 32, SqlitePragmas.DEFAULT);
            assertEquals("2", read(c, "auto_vacuum"));
        }
    }

    @Test
    void wrongCacheSizeIsPragmaMismatch() throws Exception {
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("m.db"))) {
            SqlitePragmas.PragmaReader bad = (conn, p) ->
                "cache_size".equals(p) ? "-2000" : SqlitePragmas.DEFAULT.read(conn, p);
            SqliteStartException e = assertThrows(SqliteStartException.class,
                () -> SqlitePragmas.apply(c, 32, bad));
            assertEquals(SqliteStartException.Reason.PRAGMA_MISMATCH, e.reason());
        }
    }

    @Test
    void deleteJournalModeIsWalNotEnabled() throws Exception {
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"))) {
            SqlitePragmas.PragmaReader bad = (conn, p) ->
                "journal_mode".equals(p) ? "delete" : SqlitePragmas.DEFAULT.read(conn, p);
            SqliteStartException e = assertThrows(SqliteStartException.class,
                () -> SqlitePragmas.apply(c, 32, bad));
            assertEquals(SqliteStartException.Reason.WAL_NOT_ENABLED, e.reason());
        }
    }

    @Test
    void readerSqlExceptionIsOther() throws Exception {
        try (Connection c = SqliteTestSupport.openFile(dir.resolve("o.db"))) {
            SqlitePragmas.PragmaReader bad = (conn, p) -> {
                throw new SQLException("boom");
            };
            SqliteStartException e = assertThrows(SqliteStartException.class,
                () -> SqlitePragmas.apply(c, 32, bad));
            assertEquals(SqliteStartException.Reason.OTHER, e.reason());
        }
    }
}
