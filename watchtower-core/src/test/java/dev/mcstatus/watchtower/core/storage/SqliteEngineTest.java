package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteEngineTest {

    @TempDir
    Path dir;

    @TempDir
    Path other;

    private SqliteOpenRequest req(Path d) {
        return SqliteOpenRequest.defaults(d, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir());
    }

    private StorageOpenResult openOk(SqliteOpenRequest r) {
        StorageOpenResult res = SqliteEngine.open(r);
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        return res;
    }

    private static String pragma(Connection c, String name) throws Exception {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("PRAGMA " + name)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static Map<String, String> meta(Connection c) throws Exception {
        Map<String, String> m = new HashMap<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT key, value FROM meta")) {
            while (rs.next()) {
                m.put(rs.getString(1), rs.getString(2));
            }
        }
        return m;
    }

    private Map<String, String> metaOfClosedDb(Path d) throws Exception {
        try (Connection c = SqliteTestSupport.openFile(d.resolve(WatchtowerFiles.DATABASE_FILENAME))) {
            return meta(c);
        }
    }

    /** The refused open left the lock free, and a good open on a fresh folder still works. */
    private void assertCleanFailure(Path d, StorageOpenResult res, SqliteStartException.Reason reason) throws Exception {
        assertFalse(res.isOpen());
        assertNull(res.engine());
        assertEquals(reason, res.reason());
        assertNotNull(res.message());
        assertFalse(res.quickCheckRan());
        SqliteLockFile lock = SqliteLockFile.tryAcquire(d.resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME));
        assertNotNull(lock, "lock must be free after a failed open");
        lock.close();
        Path fresh = Files.createTempDirectory(other, "fresh");
        StorageOpenResult good = openOk(req(fresh));
        good.engine().close();
    }

    @Test
    void openerRefusesOrphanWal() throws Exception {
        for (String side : new String[] {"-wal", "-shm"}) {
            Path d = Files.createTempDirectory(other, "orphan");
            Path orphan = d.resolve(WatchtowerFiles.DATABASE_FILENAME + side);
            Files.writeString(orphan, "left over");

            StorageOpenResult res = SqliteEngine.open(req(d));

            assertCleanFailure(d, res, SqliteStartException.Reason.ORPHAN_WAL);
            assertFalse(Files.exists(d.resolve(WatchtowerFiles.DATABASE_FILENAME)), side);
            assertEquals("left over", Files.readString(orphan), side);
        }
    }

    @Test
    void freshOpenHasPragmasTablesAndMeta() throws Exception {
        StorageOpenResult res = openOk(req(dir));
        assertNull(res.reason());
        assertNull(res.message());
        assertNull(res.unknownFsType());
        SqliteEngine e = res.engine();
        try {
            Connection c = e.connection();
            assertEquals("wal", pragma(c, "journal_mode"));
            assertEquals("2", pragma(c, "auto_vacuum"));
            assertEquals("1", pragma(c, "synchronous"));
            assertEquals("250", pragma(c, "busy_timeout"));
            assertEquals("-8000", pragma(c, "cache_size"));
            assertEquals("1000", pragma(c, "wal_autocheckpoint"));
            assertEquals(String.valueOf(32L * 1024 * 1024), pragma(c, "journal_size_limit"));
            assertEquals("3", pragma(c, "user_version"));
            List<String> tables = new ArrayList<>();
            try (Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            assertEquals(List.of("audit_log", "incidents", "issues_live", "live_points", "meta", "ops_sections",
                    "reports", "rollups", "sqlite_sequence", "state_sections", "system_snapshots"), tables);
            String seriesType = null;
            try (Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery("PRAGMA table_info(live_points)")) {
                while (rs.next()) {
                    if ("series".equals(rs.getString("name"))) {
                        seriesType = rs.getString("type");
                    }
                }
            }
            assertEquals("INTEGER", seriesType);
            Map<String, String> m = meta(c);
            assertFalse(m.containsKey("series_map"));
            assertNotNull(m.get("created_at"));
            assertNotNull(m.get("opened_at"));
            assertEquals("0", m.get("clean_stop"));
            assertEquals(dir.resolve(WatchtowerFiles.DATABASE_FILENAME).toAbsolutePath(), e.databaseFile());
            assertFalse(e.isClosed());
        } finally {
            e.close();
        }
        assertTrue(e.isClosed());
        Map<String, String> after = metaOfClosedDb(dir);
        assertEquals("1", after.get("clean_stop"));
        assertNotNull(after.get("last_clean_stop_at"));
    }

    @Test
    void walLimitIsClampedToOneAndTo1024() throws Exception {
        StorageOpenResult low = openOk(req(dir).withWalLimitMb(0));
        try {
            assertEquals(String.valueOf(1024L * 1024), pragma(low.engine().connection(), "journal_size_limit"));
        } finally {
            low.engine().close();
        }
        Path d2 = Files.createTempDirectory(other, "hi");
        StorageOpenResult high = openOk(req(d2).withWalLimitMb(5000));
        try {
            assertEquals(String.valueOf(1024L * 1024 * 1024), pragma(high.engine().connection(), "journal_size_limit"));
        } finally {
            high.engine().close();
        }
    }

    @Test
    void createdAtSurvivesASecondOpen() throws Exception {
        String created;
        try (SqliteEngine a = openOk(req(dir)).engine()) {
            created = meta(a.connection()).get("created_at");
        }
        try (SqliteEngine b = openOk(req(dir)).engine()) {
            assertEquals(created, meta(b.connection()).get("created_at"));
        }
    }

    @Test
    void openCloseOpenAgainWorksAndNativeDirMayDiffer() throws Exception {
        openOk(req(dir)).engine().close();
        Path emptyNative = Files.createTempDirectory(other, "nat");
        StorageOpenResult again = openOk(req(dir).withNativeDir(emptyNative));
        again.engine().close();
        try (var files = Files.list(emptyNative)) {
            assertEquals(0, files.count(), "a cached driver must not touch the new native folder");
        }
    }

    @Test
    void closeIsIdempotent() throws Exception {
        SqliteEngine e = openOk(req(dir)).engine();
        e.close();
        e.close();
        assertTrue(e.isClosed());
    }

    @Test
    void secondOpenerIsRefusedThenSucceedsAfterClose() throws Exception {
        SqliteEngine first = openOk(req(dir)).engine();
        try {
            StorageOpenResult second = SqliteEngine.open(req(dir));
            assertFalse(second.isOpen());
            assertEquals(SqliteStartException.Reason.LOCK_HELD, second.reason());
            assertNull(second.cause());
        } finally {
            first.close();
        }
        SqliteEngine third = openOk(req(dir)).engine();
        third.close();
    }

    @Test
    void cleanCloseTruncatesWal() throws Exception {
        try (SqliteEngine e = openOk(req(dir)).engine();
             Statement s = e.connection().createStatement()) {
            for (int i = 0; i < 200; i++) {
                s.execute("INSERT INTO live_points(series, epoch_sec, value) VALUES (1, " + i + ", 1.5)");
            }
        }
        Path wal = dir.resolve(WatchtowerFiles.DATABASE_FILENAME + "-wal");
        assertTrue(!Files.exists(wal) || Files.size(wal) == 0, "wal must be empty or gone");
        assertEquals("1", metaOfClosedDb(dir).get("clean_stop"));
    }

    @Test
    void uncleanStopMakesTheNextOpenRunQuickCheck() throws Exception {
        SqliteEngine e = openOk(req(dir)).engine();
        StorageTestHooks.abandon(e);
        StorageOpenResult res = openOk(req(dir));
        try {
            assertTrue(res.quickCheckRan());
        } finally {
            res.engine().close();
        }
    }

    @Test
    void quickCheckRunsEvenWhenTheFileIsBeyond256MbAfterACleanStop() throws Exception {
        StorageOpenResult first = openOk(req(dir));
        Path db = first.engine().databaseFile();
        first.engine().close();
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(db.toFile(), "rw")) {
            raf.setLength(300L * 1024 * 1024);
        }
        assertTrue(java.nio.file.Files.size(db) > 256L * 1024 * 1024, "file is past the old 256 MB skip");
        StorageOpenResult res = openOk(req(dir));
        try {
            assertTrue(res.quickCheckRan(), "m1: no size or clean-stop shortcut");
        } finally {
            res.engine().close();
        }
    }

    @Test
    void smallFileRunsQuickCheckEvenAfterCleanStop() throws Exception {
        openOk(req(dir)).engine().close();
        StorageOpenResult res = openOk(req(dir));
        try {
            assertTrue(res.quickCheckRan());
        } finally {
            res.engine().close();
        }
    }

    // Depends on the 4096 page size and the layout written by driver 3.46.1.3; a driver bump may need the offsets revisited.
    @Test
    void corruptedDatabaseFailsIntegrity() throws Exception {
        SqliteEngine e = openOk(req(dir)).engine();
        try (Statement s = e.connection().createStatement()) {
            s.execute("BEGIN");
            for (int i = 0; i < 20000; i++) {
                s.execute("INSERT INTO live_points(series, epoch_sec, value) VALUES (1, " + i + ", 1.5)");
            }
            s.execute("COMMIT");
            s.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        }
        // abandoning leaves clean_stop = 0, so the check will run
        StorageTestHooks.abandon(e);
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        byte[] bytes = Files.readAllBytes(db);
        assertTrue(bytes.length > 4096 * 4, "need several pages, got " + bytes.length);
        Random rnd = new Random(7);
        for (int i = 4096 * 12; i < bytes.length; i++) {
            if (i % 4096 < 3000) {
                bytes[i] = (byte) rnd.nextInt(256);
            }
        }
        Files.write(db, bytes);
        Files.deleteIfExists(dir.resolve(WatchtowerFiles.DATABASE_FILENAME + "-wal"));
        Files.deleteIfExists(dir.resolve(WatchtowerFiles.DATABASE_FILENAME + "-shm"));
        StorageOpenResult res = SqliteEngine.open(req(dir));
        assertCleanFailure(dir, res, SqliteStartException.Reason.INTEGRITY_FAILED);
    }

    @Test
    void garbageFileIsRefusedAndLeftAlone() throws Exception {
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        byte[] junk = new byte[6000];
        new Random(42).nextBytes(junk);
        Files.write(db, junk);
        StorageOpenResult res = SqliteEngine.open(req(dir));
        assertNotNull(res.cause());
        assertCleanFailure(dir, res, SqliteStartException.Reason.INTEGRITY_FAILED);
        assertArrayEquals(junk, Files.readAllBytes(db));
    }

    @Test
    void higherVersionIsRefusedAndBytesUnchanged() throws Exception {
        openOk(req(dir)).engine().close();
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        try (Connection c = SqliteTestSupport.openFile(db); Statement s = c.createStatement()) {
            s.execute("PRAGMA user_version = 99");
        }
        byte[] before = Files.readAllBytes(db);
        StorageOpenResult res = SqliteEngine.open(req(dir));
        assertCleanFailure(dir, res, SqliteStartException.Reason.NEWER_DATABASE);
        assertArrayEquals(before, Files.readAllBytes(db));
    }

    @Test
    void versionZeroWithTablesIsRefusedAndBytesUnchanged() throws Exception {
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        try (Connection c = SqliteTestSupport.openFile(db); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE foreign_t(x)");
        }
        byte[] before = Files.readAllBytes(db);
        StorageOpenResult res = SqliteEngine.open(req(dir));
        assertCleanFailure(dir, res, SqliteStartException.Reason.UNKNOWN_DATABASE);
        assertArrayEquals(before, Files.readAllBytes(db));
    }

    @Test
    void lowerVersionRunsTheMigrationSteps() throws Exception {
        openOk(req(dir).withMigrations(List.of())).engine().close();
        List<SqliteMigrations.Step> steps = twoSteps();
        StorageOpenResult res = openOk(req(dir).withMigrations(steps));
        try {
            Connection c = res.engine().connection();
            assertEquals("3", pragma(c, "user_version"));
            for (String t : List.of("step_two", "step_three")) {
                try (Statement s = c.createStatement();
                     ResultSet rs = s.executeQuery("SELECT name FROM sqlite_master WHERE name='" + t + "'")) {
                    assertTrue(rs.next(), t);
                }
            }
        } finally {
            res.engine().close();
        }
    }

    @Test
    void networkTypeIsRefusedAndTheAllowFlagLetsItThrough() throws Exception {
        StorageOpenResult refused = SqliteEngine.open(req(dir).withFileStoreTypeOverride("nfs"));
        assertCleanFailure(dir, refused, SqliteStartException.Reason.NETWORK_FS);
        assertEquals("nfs", refused.message());
        assertFalse(Files.exists(dir.resolve(WatchtowerFiles.DATABASE_FILENAME)));
        StorageOpenResult allowed = openOk(req(dir).withFileStoreTypeOverride("nfs").withAllowNetworkFs(true));
        allowed.engine().close();
    }

    @Test
    void unknownTypeContinuesAndIsReported() throws Exception {
        StorageOpenResult res = openOk(req(dir).withFileStoreTypeOverride("weird"));
        try {
            assertEquals("weird", res.unknownFsType());
        } finally {
            res.engine().close();
        }
    }

    @Test
    void unknownTypeIsReportedOnFailureToo() throws Exception {
        SqliteLockFile held = SqliteLockFile.tryAcquire(dir.resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME));
        assertNotNull(held);
        StorageOpenResult res;
        try {
            res = SqliteEngine.open(req(dir).withFileStoreTypeOverride("weird"));
        } finally {
            held.close();
        }
        assertEquals(SqliteStartException.Reason.LOCK_HELD, res.reason());
        assertEquals("weird", res.unknownFsType());
    }

    @Test
    void refusedOpenNamesTheHolderAndDoesNotWait() throws Exception {
        SqliteLockFile held = SqliteLockFile.tryAcquire(dir.resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME));
        assertNotNull(held);
        try {
            long start = System.nanoTime();
            StorageOpenResult res = SqliteEngine.open(req(dir));
            long ms = (System.nanoTime() - start) / 1_000_000;
            assertEquals(SqliteStartException.Reason.LOCK_HELD, res.reason());
            assertEquals(ProcessHandle.current().pid(), res.holderPid());
            assertTrue(ms < 5_000, "a held lock refuses at once, took " + ms + " ms");
        } finally {
            held.close();
        }
    }

    @Test
    void lockFileErrorIsNotReportedAsAnotherProcess() throws Exception {
        Files.createDirectory(dir.resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME));
        StorageOpenResult res = SqliteEngine.open(req(dir));
        assertEquals(SqliteStartException.Reason.LOCK_FILE_ERROR, res.reason());
        assertEquals(SqliteLockFile.UNKNOWN_PID, res.holderPid());
        assertFalse(res.message().isBlank());
    }

    @Test
    void lockHeldRefusesBeforeCleanupEvenWhenDriverIsNotLoaded() throws Exception {
        Path nat = Files.createTempDirectory(other, "stale");
        Path planted = nat.resolve("sqlite-0.0.0-fake-sqlitejdbc.dll");
        Files.writeString(planted, "x");
        SqliteLockFile held = SqliteLockFile.tryAcquire(dir.resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME));
        assertNotNull(held);
        StorageOpenResult res;
        try {
            res = SqliteEngine.open(req(dir).withNativeDir(nat), () -> false);
        } finally {
            held.close();
        }
        assertTrue(Files.exists(planted));
        assertCleanFailure(dir, res, SqliteStartException.Reason.LOCK_HELD);
    }

    @Test
    void cleanupRunsWhenDriverIsNotLoadedAndKeepsOtherFiles() throws Exception {
        SqliteTestSupport.loadRealDriver();
        Path nat = Files.createTempDirectory(other, "cleanup");
        Path stale = nat.resolve("sqlite-0.0.0-fake-sqlitejdbc.dll");
        Path notes = nat.resolve("notes.txt");
        Files.writeString(stale, "x");
        Files.writeString(notes, "keep");
        String savedTmp = System.getProperty("org.sqlite.tmpdir");
        try {
            StorageOpenResult res = SqliteEngine.open(req(dir).withNativeDir(nat), () -> false);
            assertTrue(res.isOpen(), String.valueOf(res.message()));
            res.engine().close();
        } finally {
            if (savedTmp == null) {
                System.clearProperty("org.sqlite.tmpdir");
            } else {
                System.setProperty("org.sqlite.tmpdir", savedTmp);
            }
        }
        assertFalse(Files.exists(stale));
        assertTrue(Files.exists(notes));
    }

    @Test
    void tmpdirIsPutBackAfterOpen() throws Exception {
        SqliteTestSupport.loadRealDriver();
        String savedTmp = System.getProperty("org.sqlite.tmpdir");
        try {
            System.setProperty("org.sqlite.tmpdir", "sentinel-admin-value");
            Path nat = Files.createTempDirectory(other, "tmp1");
            openOk(req(dir).withNativeDir(nat), () -> false).engine().close();
            assertEquals("sentinel-admin-value", System.getProperty("org.sqlite.tmpdir"));

            System.clearProperty("org.sqlite.tmpdir");
            Path d2 = Files.createTempDirectory(other, "tmp2");
            Path nat2 = Files.createTempDirectory(other, "tmp3");
            openOk(req(d2).withNativeDir(nat2), () -> false).engine().close();
            assertNull(System.getProperty("org.sqlite.tmpdir"));
        } finally {
            if (savedTmp == null) {
                System.clearProperty("org.sqlite.tmpdir");
            } else {
                System.setProperty("org.sqlite.tmpdir", savedTmp);
            }
        }
    }

    private StorageOpenResult openOk(SqliteOpenRequest r, java.util.function.BooleanSupplier loaded) {
        StorageOpenResult res = SqliteEngine.open(r, loaded);
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        return res;
    }

    @Test
    void createdAtIsWrittenAgainWhenARowIsMissing() throws Exception {
        openOk(req(dir)).engine().close();
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        try (Connection c = SqliteTestSupport.openFile(db); Statement s = c.createStatement()) {
            s.execute("DELETE FROM meta WHERE key = 'created_at'");
            assertFalse(meta(c).containsKey("created_at"));
        }
        try (SqliteEngine e = openOk(req(dir)).engine()) {
            assertNotNull(meta(e.connection()).get("created_at"));
        }
    }

    @Test
    void freshDatabaseReachesTheMigrationTarget()throws Exception {
        try (SqliteEngine e = openOk(req(dir).withMigrations(twoSteps())).engine()) {
            Connection c = e.connection();
            assertEquals("3", pragma(c, "user_version"));
            for (String t : List.of("step_two", "step_three")) {
                try (Statement s = c.createStatement();
                     ResultSet rs = s.executeQuery("SELECT name FROM sqlite_master WHERE name='" + t + "'")) {
                    assertTrue(rs.next(), t);
                }
            }
            assertNotNull(meta(c).get("created_at"));
        }
    }

    private static List<SqliteMigrations.Step> twoSteps() {
        return List.of(
                new SqliteMigrations.Step(2, c -> {
                    try (Statement s = c.createStatement()) {
                        s.execute("CREATE TABLE step_two(x)");
                    }
                }),
                new SqliteMigrations.Step(3, c -> {
                    try (Statement s = c.createStatement()) {
                        s.execute("CREATE TABLE step_three(x)");
                    }
                }));
    }

    @Test
    void negativeVersionIsRefusedAndBytesUnchanged() throws Exception {
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        try (Connection c = SqliteTestSupport.openFile(db); Statement s = c.createStatement()) {
            s.execute("PRAGMA user_version = -5");
        }
        byte[] before = Files.readAllBytes(db);
        StorageOpenResult res = SqliteEngine.open(req(dir));
        assertCleanFailure(dir, res, SqliteStartException.Reason.UNKNOWN_DATABASE);
        assertArrayEquals(before, Files.readAllBytes(db));
    }

    @Test
    void versionOneWithoutMetaTableIsRefusedAndBytesUnchanged() throws Exception {
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        try (Connection c = SqliteTestSupport.openFile(db); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE foreign_t(x)");
            s.execute("PRAGMA user_version = 1");
        }
        byte[] before = Files.readAllBytes(db);
        StorageOpenResult res = SqliteEngine.open(req(dir));
        assertCleanFailure(dir, res, SqliteStartException.Reason.UNKNOWN_DATABASE);
        assertArrayEquals(before, Files.readAllBytes(db));
    }

    @Test
    void higherVersionInRollbackModeIsRefusedWithoutTouchingTheFile() throws Exception {
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        try (Connection c = SqliteTestSupport.openFile(db); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)");
            s.execute("PRAGMA user_version = 99");
        }
        byte[] before = Files.readAllBytes(db);
        StorageOpenResult res = SqliteEngine.open(req(dir));
        assertCleanFailure(dir, res, SqliteStartException.Reason.NEWER_DATABASE);
        assertArrayEquals(before, Files.readAllBytes(db));
    }

    @Test
    void pragmaThatReadsBackWrongIsRefused() throws Exception {
        SqlitePragmas.PragmaReader lying = (c, name) -> "synchronous".equals(name)
                ? "2" : SqlitePragmas.DEFAULT.read(c, name);
        StorageOpenResult res = SqliteEngine.open(req(dir).withPragmaReader(lying));
        assertCleanFailure(dir, res, SqliteStartException.Reason.PRAGMA_MISMATCH);
        openOk(req(dir)).engine().close();
    }

    @Test
    void walThatDoesNotTurnOnIsRefused() throws Exception {
        SqlitePragmas.PragmaReader lying = (c, name) -> "journal_mode".equals(name)
                ? "delete" : SqlitePragmas.DEFAULT.read(c, name);
        StorageOpenResult res = SqliteEngine.open(req(dir).withPragmaReader(lying));
        assertCleanFailure(dir, res, SqliteStartException.Reason.WAL_NOT_ENABLED);
        openOk(req(dir)).engine().close();
    }

    @Test
    void versionOneMissingLivePointsIsRefused() throws Exception {
        openOk(req(dir)).engine().close();
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        try (Connection c = SqliteTestSupport.openFile(db); Statement s = c.createStatement()) {
            s.execute("DROP TABLE live_points");
        }
        StorageOpenResult res = SqliteEngine.open(req(dir));
        assertCleanFailure(dir, res, SqliteStartException.Reason.UNKNOWN_DATABASE);
        List<String> tables = new ArrayList<>();
        try (Connection c = SqliteTestSupport.openFile(db); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name")) {
            while (rs.next()) {
                tables.add(rs.getString(1));
            }
        }
        assertEquals(List.of("audit_log", "incidents", "issues_live", "meta", "ops_sections", "reports", "rollups",
                "sqlite_sequence", "state_sections", "system_snapshots"), tables);
    }

    @Test
    void versionTwoMissingReportsIsRefusedByName() throws Exception {
        openOk(req(dir)).engine().close();
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        try (Connection c = SqliteTestSupport.openFile(db); Statement s = c.createStatement()) {
            s.execute("DROP TABLE reports");
        }
        StorageOpenResult res = SqliteEngine.open(req(dir));
        assertCleanFailure(dir, res, SqliteStartException.Reason.UNKNOWN_DATABASE);
        assertTrue(res.message().contains("reports"), res.message());
        assertTrue(res.message().contains("version-2"), res.message());
    }

    @Test
    void openMarkerSurvivesWithoutALaterCheckpoint() throws Exception {
        SqliteEngine e = openOk(req(dir)).engine();
        StorageTestHooks.abandon(e);
        Path db = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
        try (Connection c = SqliteTestSupport.openFile(db)) {
            assertEquals("0", meta(c).get("clean_stop"));
        }
    }

    @Test
    void failingCloseLogsAndDoesNotThrow() throws Exception {
        Logger log = Logger.getLogger(SqliteEngine.class.getName());
        boolean parent = log.getUseParentHandlers();
        List<LogRecord> seen = new ArrayList<>();
        Handler h = new Handler() {
            @Override
            public void publish(LogRecord r) {
                seen.add(r);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        log.addHandler(h);
        log.setUseParentHandlers(false);
        try {
            SqliteEngine e = openOk(req(dir)).engine();
            e.connection().close();
            e.close();
            assertTrue(e.isClosed());
            assertTrue(seen.stream().allMatch(r -> r.getLevel() == Level.WARNING));
            List<String> msgs = seen.stream().map(LogRecord::getMessage).toList();
            assertTrue(msgs.contains("Could not write the clean stop marker to watchtower.db"), msgs.toString());
            assertTrue(msgs.contains("Could not checkpoint watchtower.db"), msgs.toString());
        } finally {
            log.setUseParentHandlers(parent);
            log.removeHandler(h);
        }
        SqliteEngine next = openOk(req(dir)).engine();
        next.close();
    }
}
