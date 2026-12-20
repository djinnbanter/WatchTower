package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R51 T3b: lock, then check, then backup, then migrate. Old-version files are built here, not checked in. */
class OpenOrderTest {

    @TempDir
    Path server;

    private final List<StorageHandles.Opened> opened = new ArrayList<>();
    private final MovableClock clock = new MovableClock();

    /** A clock the test moves by hand, so each backup gets its own name. */
    static final class MovableClock extends Clock {
        private final AtomicLong millis = new AtomicLong(Instant.parse("2026-11-15T10:00:00Z").toEpochMilli());

        void advanceSeconds(long s) {
            millis.addAndGet(s * 1000);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }
    }

    @AfterEach
    void closeAll() {
        for (StorageHandles.Opened o : opened) {
            o.close();
        }
    }

    private Path wt() {
        return WatchtowerFiles.root(server);
    }

    private Path db() {
        return wt().resolve(WatchtowerFiles.DATABASE_FILENAME);
    }

    private Path backupsDir() {
        return wt().resolve("storage").resolve("backups");
    }

    private SqliteOpenRequest req() {
        return SqliteOpenRequest.defaults(wt(), SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir());
    }

    private StorageHandles.Opened open(SqliteOpenRequest r) {
        StorageHandles.Opened o = StorageHandles.open(r, null, () -> false, clock);
        opened.add(o);
        return o;
    }

    private void closeOpened(StorageHandles.Opened o) {
        o.close();
        opened.remove(o);
    }

    /** A real version-1 file with one marker row, closed cleanly. */
    private void makeVersionOne() throws Exception {
        StorageOpenResult res = SqliteEngine.open(req().withMigrations(List.of()));
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        try (Statement s = res.engine().connection().createStatement()) {
            s.execute("INSERT INTO meta(key, value) VALUES ('marker', 'v1-original')");
        }
        res.engine().close();
        assertEquals(1, userVersionOf(db()));
    }

    private static int userVersionOf(Path file) throws Exception {
        try (Connection c = SqliteTestSupport.openFile(file)) {
            return SqliteSchema.readUserVersion(c);
        }
    }

    private static String markerOf(Path file) throws Exception {
        try (Connection c = SqliteTestSupport.openFile(file);
             Statement s = c.createStatement();
             var rs = s.executeQuery("SELECT value FROM meta WHERE key = 'marker'")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private List<Path> preMigrateBackups() throws Exception {
        if (!Files.isDirectory(backupsDir())) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(backupsDir())) {
            return s.filter(p -> p.getFileName().toString().startsWith("pre-migrate-")
                    && p.getFileName().toString().endsWith(".db")).sorted().toList();
        }
    }

    private static void deleteDbFiles(Path dbFile) throws Exception {
        Files.deleteIfExists(dbFile);
        Files.deleteIfExists(dbFile.resolveSibling(dbFile.getFileName() + "-wal"));
        Files.deleteIfExists(dbFile.resolveSibling(dbFile.getFileName() + "-shm"));
    }

    @Test
    void heldLockRefusesAtOnceAndFreshBeatWaitIs12s() throws Exception {
        // D-70: a held OS lock refuses at once; only a fresh heartbeat with a free lock waits, for 12 s
        assertEquals(12_000L, SqliteLockFile.Timing.DEFAULT.waitMaxMs());
        Files.createDirectories(wt());
        SqliteLockFile holder = SqliteLockFile.tryAcquire(wt().resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME));
        assertNotNull(holder);
        try {
            long t0 = System.nanoTime();
            StorageHandles.Opened o = open(req());
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            assertTrue(ms < 2_000L, "a held lock must refuse within 2 s, took " + ms + " ms");
            assertTrue(o.memory());
            assertEquals(SqliteStartException.Reason.LOCK_HELD, o.failure());
            assertNotNull(o.notice());
            assertTrue(o.handle().isBound(Kind.OPS), "memory mode opens");
        } finally {
            holder.close();
        }
    }

    @Test
    void lockNamesHolder() throws Exception {
        // a live process other than this one, with a fresh heartbeat and a free OS lock (the Linux case)
        ProcessHandle other = ProcessHandle.current().parent().orElse(null);
        Assumptions.assumeTrue(other != null && other.isAlive(), "no parent process to name");
        Files.createDirectories(wt());
        Files.writeString(wt().resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME),
                "pid=" + other.pid() + " boot=abcd beat=" + System.currentTimeMillis(), StandardCharsets.UTF_8);
        long t0 = System.nanoTime();
        StorageHandles.Opened o = open(req());
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        assertTrue(ms < 2_000L, "took " + ms + " ms");
        assertTrue(o.memory());
        assertEquals(SqliteStartException.Reason.LOCK_HELD, o.failure());
        assertEquals(other.pid(), o.holderPid());
        assertTrue(o.notice().contains("PID " + other.pid()), o.notice());
    }

    /** D15 / D-69: a check that runs out of time is "unknown"; the database still opens and takes writes. */
    @Test
    void quickCheckTimeoutIsUnknownAndWritesContinue() throws Exception {
        SqliteEngine.CheckRunner endless = s -> {
            try (var rs = s.executeQuery("WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c"
                    + " WHERE x < 2000000000) SELECT count(*) FROM c")) {
                return rs.next() ? rs.getString(1) : null;
            }
        };
        StorageHandles.Opened o = StorageHandles.open(req().withQuickCheckCapMs(200), null, () -> false, clock,
                endless);
        opened.add(o);
        assertFalse(o.memory());
        assertNotNull(o.engine());
        assertTrue(o.healthUnknown());
        assertNull(o.notice(), "a timed-out check is not an Issues or Overview notice");
        assertEquals("Database health unknown: the start-up check ran out of time. WatchTower is saving normally"
                + " and checks again next start.", o.healthNote());
        try (Statement s = o.engine().connection().createStatement()) {
            s.execute("INSERT INTO meta(key, value) VALUES ('after-timeout', 'written')");
        }
    }

    @Test
    void backupBeforeMigrate() throws Exception {
        makeVersionOne();
        StorageHandles.Opened o = open(req());
        assertFalse(o.memory(), String.valueOf(o.notice()));
        assertEquals(3, o.engine().schemaVersion());
        List<Path> backups = preMigrateBackups();
        assertEquals(1, backups.size());
        String name = backups.get(0).getFileName().toString();
        assertTrue(name.matches("pre-migrate-1-3-\\d{8}-\\d{6}\\.db"), name);
        assertEquals(1, userVersionOf(backups.get(0)), "the copy is the old version");
        assertEquals("v1-original", markerOf(backups.get(0)));
        // D18: not a migration-backup folder entry
        assertFalse(Files.exists(wt().resolve(".migration-backup")));
        closeOpened(o);

        // a boot that does not migrate makes no backup
        StorageHandles.Opened again = open(req());
        assertFalse(again.memory());
        assertEquals(1, preMigrateBackups().size());
    }

    @Test
    void keepsThreeBackups() throws Exception {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            deleteDbFiles(db());
            makeVersionOne();
            clock.advanceSeconds(60);
            StorageHandles.Opened o = open(req());
            assertFalse(o.memory(), String.valueOf(o.notice()));
            closeOpened(o);
            names.add(preMigrateBackups().stream().map(p -> p.getFileName().toString()).sorted()
                    .reduce((a, b) -> b).orElseThrow());
        }
        List<Path> kept = preMigrateBackups();
        assertEquals(3, kept.size(), String.valueOf(kept));
        List<String> keptNames = kept.stream().map(p -> p.getFileName().toString()).sorted().toList();
        assertEquals(names.subList(2, 5).stream().sorted().toList(), keptNames, "the newest three stay");
    }

    @Test
    void failedMigrationKeepsOriginal() throws Exception {
        makeVersionOne();
        List<SqliteMigrations.Step> broken = List.of(new SqliteMigrations.Step(2, c -> {
            try (Statement s = c.createStatement()) {
                s.execute("CREATE TABLE half_done (x INTEGER)");
            }
            throw new SQLException("boom");
        }));
        StorageHandles.Opened o = open(req().withMigrations(broken));
        assertTrue(o.memory());
        assertEquals(SqliteStartException.Reason.MIGRATION_FAILED, o.failure());
        assertNotNull(o.notice());
        assertTrue(o.handle().isBound(Kind.OPS), "memory mode opens");
        // the original and the backup both stay
        assertEquals(1, userVersionOf(db()));
        assertEquals("v1-original", markerOf(db()));
        List<Path> backups = preMigrateBackups();
        assertEquals(1, backups.size());
        assertEquals("v1-original", markerOf(backups.get(0)));
        try (Connection c = SqliteTestSupport.openFile(db());
             Statement s = c.createStatement();
             var rs = s.executeQuery("SELECT 1 FROM sqlite_master WHERE name = 'half_done'")) {
            assertFalse(rs.next(), "the failed step left nothing behind");
        }
        // the lock is free again
        SqliteLockFile lock = SqliteLockFile.tryAcquire(wt().resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME));
        assertNotNull(lock);
        lock.close();
    }

    @Test
    void backupRenameFailureRefusesMigrationAndKeepsOriginal() throws Exception {
        makeVersionOne();
        // a non-empty folder sits where the backup would land, so the final rename cannot succeed (D17)
        Path blocker = backupsDir().resolve("pre-migrate-1-3-20261115-100000.db");
        Files.createDirectories(blocker);
        Files.writeString(blocker.resolve("keep.txt"), "x");
        AtomicBoolean stepRan = new AtomicBoolean();
        List<SqliteMigrations.Step> steps = List.of(
                new SqliteMigrations.Step(2, c -> {
                    stepRan.set(true);
                    SqliteSchema.createVersion2Tables(c);
                }),
                new SqliteMigrations.Step(3, SqliteSchema::addRollupAfterGcColumn));
        StorageHandles.Opened o = open(req().withMigrations(steps));
        assertTrue(o.memory());
        assertEquals(SqliteStartException.Reason.BACKUP_FAILED, o.failure());
        assertFalse(stepRan.get(), "no migration without a backup");
        assertEquals(1, userVersionOf(db()));
        assertEquals("v1-original", markerOf(db()));
        try (Stream<Path> s = Files.list(backupsDir())) {
            assertTrue(s.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")),
                    "no temp file left behind");
        }
    }

    @Test
    void noSpaceNoMigrate() throws Exception {
        makeVersionOne();
        AtomicBoolean stepRan = new AtomicBoolean();
        List<SqliteMigrations.Step> steps = List.of(new SqliteMigrations.Step(2, c -> {
            stepRan.set(true);
            SqliteSchema.createVersion2Tables(c);
        }));
        StorageHandles.Opened o = open(req().withMigrations(steps).withFreeBytes(() -> 0L));
        assertTrue(o.memory());
        assertEquals(SqliteStartException.Reason.NO_SPACE_FOR_BACKUP, o.failure());
        assertEquals(RulebookText.say("text.storage.backup_no_space", RulebookText.values()), o.notice());
        assertFalse(stepRan.get());
        assertEquals(1, userVersionOf(db()));
        assertTrue(preMigrateBackups().isEmpty());
    }

    /** D-68 supersedes the plan's "open read-only": a newer database is refused and WatchTower runs from memory. */
    @Test
    void newerSchemaRefusedNeverDowngraded() throws Exception {
        StorageHandles.Opened first = open(req());
        assertFalse(first.memory());
        closeOpened(first);
        try (Connection c = SqliteTestSupport.openFile(db()); Statement s = c.createStatement()) {
            s.execute("PRAGMA user_version = 99");
        }
        byte[] before = sha(db());
        StorageHandles.Opened o = open(req());
        assertTrue(o.memory());
        assertNull(o.engine(), "never opened, not even read-only");
        assertEquals(SqliteStartException.Reason.NEWER_DATABASE, o.failure());
        assertEquals(RulebookText.say("text.storage.newer_database", RulebookText.values()), o.notice());
        assertEquals("This database was made by a newer WatchTower.", o.notice());
        assertTrue(o.handle().isBound(Kind.OPS), "memory mode opens");
        assertTrue(preMigrateBackups().isEmpty());
        closeOpened(o);
        assertArrayEquals(before, sha(db()), "the file is byte for byte the same");
        assertEquals(99, userVersionOf(db()), "never downgraded");
    }

    /** I3: a failure at step 3 undoes step 2 too, so the file stays at its original version. */
    @Test
    void failureAtStepThreeLeavesVersionOneAndNoStepTwoTables() throws Exception {
        makeVersionOne();
        List<SqliteMigrations.Step> steps = List.of(
                new SqliteMigrations.Step(2, SqliteSchema::createVersion2Tables),
                new SqliteMigrations.Step(3, c -> {
                    throw new SQLException("step three boom");
                }));
        StorageHandles.Opened o = open(req().withMigrations(steps));
        assertTrue(o.memory());
        assertEquals(SqliteStartException.Reason.MIGRATION_FAILED, o.failure());
        assertEquals(1, userVersionOf(db()));
        assertEquals("v1-original", markerOf(db()));
        try (Connection c = SqliteTestSupport.openFile(db());
             Statement s = c.createStatement();
             var rs = s.executeQuery("SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name IN ("
                     + SqliteSchema.VERSION_2_TABLES.stream().map(n -> "'" + n + "'")
                             .collect(java.util.stream.Collectors.joining(",")) + ")")) {
            assertTrue(rs.next());
            assertEquals(0, rs.getInt(1), "the version 2 tables were rolled back with the failed step");
        }
        List<Path> backups = preMigrateBackups();
        assertEquals(1, backups.size());
        assertEquals(1, userVersionOf(backups.get(0)));
        assertEquals("v1-original", markerOf(backups.get(0)));
    }

    /** I5: the admin sets how many backups stay. */
    @Test
    void keepCountComesFromTheRequest() throws Exception {
        for (int i = 0; i < 4; i++) {
            deleteDbFiles(db());
            makeVersionOne();
            clock.advanceSeconds(60);
            StorageHandles.Opened o = open(req().withPreMigrateKeep(2));
            assertFalse(o.memory(), String.valueOf(o.notice()));
            closeOpened(o);
        }
        assertEquals(2, preMigrateBackups().size());
    }

    @Test
    void preMigrateKeepValueParsing() {
        assertEquals(3, SqliteBackup.parsePreMigrateKeep(""));
        assertEquals(3, SqliteBackup.parsePreMigrateKeep(null));
        assertEquals(5, SqliteBackup.parsePreMigrateKeep(" 5 "));
        assertEquals(1, SqliteBackup.parsePreMigrateKeep("1"));
        assertEquals(20, SqliteBackup.parsePreMigrateKeep("20"));
        assertEquals(0, SqliteBackup.parsePreMigrateKeep("0"));
        assertEquals(0, SqliteBackup.parsePreMigrateKeep("21"));
        assertEquals(0, SqliteBackup.parsePreMigrateKeep("-2"));
        assertEquals(0, SqliteBackup.parsePreMigrateKeep("lots"));
        assertEquals(3, SqliteOpenRequest.defaults(wt(), SqliteTestSupport.realSource()).withPreMigrateKeep(0)
                .preMigrateKeep());
    }

    /** m3: the -wal file counts toward the free-space rule. */
    @Test
    void freeSpaceRuleCountsTheWalFile() throws Exception {
        Files.createDirectories(wt());
        Files.write(db(), new byte[1000]);
        Files.write(wt().resolve(WatchtowerFiles.DATABASE_FILENAME + "-wal"), new byte[500]);
        SqliteStartException e = assertThrows(SqliteStartException.class, () ->
                SqliteBackup.preMigrateBackup(null, db(), backupsDir(), 1, 3, clock, () -> 2_500L, 3));
        assertEquals(SqliteStartException.Reason.NO_SPACE_FOR_BACKUP, e.reason());
    }

    /** m4: a temp file a crashed backup left behind is swept by the next one. */
    @Test
    void staleBackupTempIsSwept() throws Exception {
        makeVersionOne();
        Files.createDirectories(backupsDir());
        Path stale = backupsDir().resolve("pre-migrate-1-3-20200101-000000.db.123.tmp");
        Files.writeString(stale, "half a copy");
        StorageHandles.Opened o = open(req());
        assertFalse(o.memory(), String.valueOf(o.notice()));
        assertFalse(Files.exists(stale));
        assertEquals(1, preMigrateBackups().size());
    }

    private static byte[] sha(Path p) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p));
    }
}
