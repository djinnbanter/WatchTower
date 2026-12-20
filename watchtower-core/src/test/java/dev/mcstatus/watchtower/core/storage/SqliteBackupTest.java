package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteBackupTest {

    @TempDir
    Path dir;

    private SqliteEngine engine;

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.close();
        }
    }

    private SqliteEngine open() throws Exception {
        Files.createDirectories(dir.resolve("wt"));
        StorageOpenResult res = SqliteEngine.open(SqliteOpenRequest.defaults(dir.resolve("wt"),
                        SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir()));
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        engine = res.engine();
        return engine;
    }

    private static long scalar(Connection c, String sql) throws Exception {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    @Test
    void backupIsAWorkingDatabase() throws Exception {
        SqliteEngine e = open();
        try (Statement s = e.connection().createStatement()) {
            s.execute("INSERT INTO ops_sections(section, updated_at, payload) VALUES ('a','t','{}')");
            s.execute("INSERT INTO ops_sections(section, updated_at, payload) VALUES ('b','t','{}')");
        }
        Path target = dir.resolve("backups").resolve("copy.db");
        Files.createDirectories(target.getParent());

        assertTrue(SqliteBackup.backupTo(e, target, () -> Long.MAX_VALUE));

        try (Connection copy = SqliteTestSupport.openFile(target)) {
            assertEquals(2, scalar(copy, "SELECT COUNT(*) FROM ops_sections"));
            assertEquals(scalar(e.connection(), "PRAGMA auto_vacuum"), scalar(copy, "PRAGMA auto_vacuum"));
        }
        try (Stream<Path> files = Files.list(target.getParent())) {
            assertEquals(List.of("copy.db"), files.map(p -> p.getFileName().toString()).toList(),
                    "no temp file is left behind");
        }
    }

    @Test
    void dailyKeepsThree() throws Exception {
        Path backups = Files.createDirectories(dir.resolve("backups"));
        for (int day = 1; day <= 5; day++) {
            Files.writeString(backups.resolve("daily-2026-10-0" + day + ".db"), "x");
        }
        Files.writeString(backups.resolve("notes.txt"), "keep me");
        Files.writeString(backups.resolve("latest-safe-backup.db"), "x");

        SqliteBackup.keepNewestDaily(backups, 3);

        try (Stream<Path> files = Files.list(backups)) {
            assertEquals(List.of("daily-2026-10-03.db", "daily-2026-10-04.db", "daily-2026-10-05.db",
                            "latest-safe-backup.db", "notes.txt"),
                    files.map(p -> p.getFileName().toString()).sorted().toList());
        }
    }

    @Test
    void skippedWhenDiskTooSmall() throws Exception {
        SqliteEngine e = open();
        Path target = Files.createDirectories(dir.resolve("backups")).resolve("copy.db");
        List<String> warnings = new java.util.ArrayList<>();
        Logger log = Logger.getLogger(SqliteBackup.class.getName());
        Handler h = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel().intValue() >= java.util.logging.Level.WARNING.intValue()) {
                    warnings.add(r.getMessage());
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
        try {
            assertFalse(SqliteBackup.backupTo(e, target, () -> 1L));
        } finally {
            log.removeHandler(h);
        }
        assertFalse(Files.exists(target));
        assertEquals(List.of("WatchTower skipped the database backup. Free space is less than twice the database size."),
                warnings);
    }

    @Test
    void lowDiskFlagFollowsBackup() throws Exception {
        StorageTestHooks.resetBackupState();
        SqliteEngine e = open();
        Path target = dir.resolve("backups").resolve("flag.db");
        assertFalse(SqliteBackup.lastAttemptSkippedLowDisk());
        assertFalse(SqliteBackup.backupTo(e, target, () -> 0L));
        assertTrue(SqliteBackup.lastAttemptSkippedLowDisk());
        assertTrue(SqliteBackup.backupTo(e, target, () -> Long.MAX_VALUE));
        assertFalse(SqliteBackup.lastAttemptSkippedLowDisk());
    }

    /** Runs a once-job inline and keeps the repeating task so a test can fire the daily tick by hand. */
    private static final class CaptureJobs implements StorageJobs {
        Runnable tick;

        @Override
        public Handle repeat(String name, long initialDelayMs, long periodMs, Runnable task) {
            tick = task;
            return StorageJobs.NONE.repeat(name, initialDelayMs, periodMs, task);
        }

        @Override
        public Handle once(String threadName, Runnable task) {
            task.run();
            return StorageJobs.NONE.once(threadName, () -> { });
        }
    }

    private long dailyCopies() throws Exception {
        try (java.util.stream.Stream<Path> files = Files.list(dir.resolve("backups"))) {
            return files.filter(p -> p.getFileName().toString().startsWith("daily-")).count();
        }
    }

    // Changed from theStopBackupMovesLastBackupAt: that test asserted the stop wrote meta last_backup_at, which is the
    // daily copy's clock (dailyDue), so a restart every day starved the daily copy. The stop must leave the stamp alone.
    @Test
    void theStopBackupLeavesTheDailyStampAndTheDailyCopyStillRuns() throws Exception {
        SqliteEngine e = open();
        String old = "2020-01-01T00:00:00Z";
        SqliteLiveDao.putMeta(e.connection(), SqliteBackup.META_LAST_BACKUP_AT, old);
        SqliteWriter writer = new SqliteWriter(e.connection(), e.driver());
        writer.start();
        try {
            CaptureJobs jobs = new CaptureJobs();
            SqliteBackup backup = new SqliteBackup(e, writer, dir.resolve("backups"), () -> false, jobs);
            backup.start(1_000_000, 1_000_000);
            backup.cleanStopBackup();
            Path latest = dir.resolve("backups").resolve(SqliteBackup.LATEST_FILE);
            assertTrue(Files.exists(latest));
            assertEquals(old, writer.readMeta(SqliteBackup.META_LAST_BACKUP_AT), "the stop did not touch the daily stamp");
            // the Storage row reads this file time, so it shows the stop backup
            assertTrue(Files.getLastModifiedTime(latest).toInstant().isAfter(java.time.Instant.now().minusSeconds(60)));
            assertEquals(0, dailyCopies());
            jobs.tick.run();
            assertEquals(1, dailyCopies(), "the daily copy is still made after a stop backup");
            String stamp = writer.readMeta(SqliteBackup.META_LAST_BACKUP_AT);
            assertTrue(java.time.Instant.parse(stamp).isAfter(java.time.Instant.parse("2021-01-01T00:00:00Z")), stamp);
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    // Changed from theStopBackupStampGoesThroughALiveWriter: the dead-writer case (writer never started, the stop path
    // after finish()) now asserts the file is written and the stamp is untouched, not that a stamp was written.
    @Test
    void theStopBackupWithADeadWriterWritesTheFileAndNoStamp() throws Exception {
        SqliteEngine e = open();
        SqliteLiveDao.putMeta(e.connection(), SqliteBackup.META_LAST_BACKUP_AT, "2020-01-01T00:00:00Z");
        SqliteWriter writer = new SqliteWriter(e.connection(), e.driver()); // never started
        SqliteBackup backup = new SqliteBackup(e, writer, dir.resolve("backups"), () -> false, new CaptureJobs());
        backup.cleanStopBackup();
        assertTrue(Files.exists(dir.resolve("backups").resolve(SqliteBackup.LATEST_FILE)));
        assertEquals("2020-01-01T00:00:00Z", SqliteLiveDao.getMeta(e.connection(), SqliteBackup.META_LAST_BACKUP_AT));
    }
}
