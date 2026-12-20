package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteQuickCheckTest {

    @TempDir
    Path dir;

    private SqliteOpenRequest req() {
        return SqliteOpenRequest.defaults(dir, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir());
    }

    private Path db() {
        return dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
    }

    /** Opens, runs the sql, checkpoints and drops the engine so the next open sees clean_stop = 0. */
    private void makeUncleanFile(String... sql) throws Exception {
        StorageOpenResult res = SqliteEngine.open(req());
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        SqliteEngine e = res.engine();
        try (Statement s = e.connection().createStatement()) {
            for (String q : sql) {
                s.execute(q);
            }
            s.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        }
        StorageTestHooks.abandon(e);
        Files.deleteIfExists(dir.resolve(WatchtowerFiles.DATABASE_FILENAME + "-wal"));
        Files.deleteIfExists(dir.resolve(WatchtowerFiles.DATABASE_FILENAME + "-shm"));
    }

    @Test
    void capFiresAndOpenProceeds() throws Exception {
        // 200 MB of random rows so the real check runs for seconds; a cap of 100 ms is long enough
        // for the check to have started (an interrupt sent before the statement starts is lost).
        makeUncleanFile(
                "CREATE TABLE filler(b BLOB)",
                "WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < 200000) "
                        + "INSERT INTO filler SELECT randomblob(1000) FROM c");
        List<String> lines = new ArrayList<>();
        Logger log = Logger.getLogger(SqliteEngine.class.getName());
        Handler h = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel().intValue() >= Level.WARNING.intValue()) {
                    lines.add(r.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        log.addHandler(h);
        StorageOpenResult res;
        try {
            res = SqliteEngine.open(req().withQuickCheckCapMs(100));
        } finally {
            log.removeHandler(h);
        }
        try {
            assertTrue(res.isOpen(), String.valueOf(res.message()));
            assertTrue(res.quickCheckRan());
            assertEquals(List.of("The database check did not finish within 30 seconds. "
                    + "WatchTower opened the database without it."), lines);
        } finally {
            if (res.engine() != null) {
                res.engine().close();
            }
        }
    }

    // Depends on the 4096 page size and the layout written by driver 3.46.1.3.
    @Test
    void corruptFileIsIntegrityFailed() throws Exception {
        makeUncleanFile("WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < 20000) "
                + "INSERT INTO live_points(series, epoch_sec, value) SELECT 1, x, 1.5 FROM c");
        byte[] bytes = Files.readAllBytes(db());
        assertTrue(bytes.length > 4096 * 8, "need several pages, got " + bytes.length);
        byte[] ff = new byte[4096];
        Arrays.fill(ff, (byte) 0xFF);
        int mid = (bytes.length / 2 / 4096) * 4096;
        System.arraycopy(ff, 0, bytes, mid, ff.length);
        Files.write(db(), bytes);
        StorageOpenResult res = SqliteEngine.open(req());
        assertFalse(res.isOpen());
        assertEquals(SqliteStartException.Reason.INTEGRITY_FAILED, res.reason(), String.valueOf(res.message()));
    }

    @Test
    void busyCheckIsCouldNotRun() throws Exception {
        makeUncleanFile();
        SqliteEngine.CheckRunner busy = s -> {
            throw new SQLException("database is locked", "", 5);
        };
        StorageOpenResult res = SqliteEngine.open(req(), SqliteDriverLoader::isLoaded, busy);
        assertFalse(res.isOpen());
        assertEquals(SqliteStartException.Reason.CHECK_COULD_NOT_RUN, res.reason());
        assertTrue(Files.exists(db()));
    }

    @Test
    void notOkRowIsIntegrityFailed() throws Exception {
        makeUncleanFile();
        StorageOpenResult res = SqliteEngine.open(req(), SqliteDriverLoader::isLoaded,
                s -> "*** in database main ***");
        assertFalse(res.isOpen());
        assertEquals(SqliteStartException.Reason.INTEGRITY_FAILED, res.reason());
    }

    @Test
    void damagedHeaderBeforeCheckIsIntegrityFailed() throws Exception {
        makeUncleanFile();
        try (var ch = Files.newByteChannel(db(), StandardOpenOption.WRITE)) {
            ch.write(java.nio.ByteBuffer.wrap(new byte[16]));
        }
        StorageOpenResult res = SqliteEngine.open(req());
        assertFalse(res.isOpen());
        assertEquals(SqliteStartException.Reason.INTEGRITY_FAILED, res.reason(), String.valueOf(res.message()));
    }

    @Test
    void interruptWithoutCapIsCouldNotRun() throws Exception {
        makeUncleanFile();
        StorageOpenResult res = SqliteEngine.open(req(), SqliteDriverLoader::isLoaded, s -> {
            throw new SQLException("", "", 9);
        });
        assertFalse(res.isOpen());
        assertEquals(SqliteStartException.Reason.CHECK_COULD_NOT_RUN, res.reason());
    }

    @Test
    void corruptAndNotadbCodesAreIntegrityFailed() throws Exception {
        makeUncleanFile();
        for (int code : new int[] {11, 26}) {
            StorageOpenResult res = SqliteEngine.open(req(), SqliteDriverLoader::isLoaded, s -> {
                throw new SQLException("", "", code);
            });
            assertFalse(res.isOpen());
            assertEquals(SqliteStartException.Reason.INTEGRITY_FAILED, res.reason(), "code " + code);
        }
    }

    @Test
    void cyclicCauseChainTerminates() {
        Exception a = new Exception("a");
        Exception b = new Exception("b", a);
        a.initCause(b);
        assertFalse(SqliteEngine.isDamageCode(a));
    }

    // Race guard: the cap fires about when the check ends. A late cancel() must never interrupt the
    // marker write that follows. The race itself is timing dependent, so this is a stress run.
    @Test
    void lateCapNeverBreaksTheOpen() throws Exception {
        makeUncleanFile();
        for (int i = 0; i < 100; i++) {
            StorageOpenResult res = SqliteEngine.open(req().withQuickCheckCapMs(1), SqliteDriverLoader::isLoaded, s -> {
                long end = System.nanoTime() + 1_000_000L;
                while (System.nanoTime() < end) {
                    Thread.onSpinWait();
                }
                return "ok";
            });
            assertTrue(res.isOpen(), "iteration " + i + ": " + res.message());
            StorageTestHooks.abandon(res.engine());
        }
    }
}
