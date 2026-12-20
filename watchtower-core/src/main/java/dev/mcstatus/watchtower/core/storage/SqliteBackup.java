package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.util.Times;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Database backups (spec 4.7). Each backup is a {@code VACUUM INTO} a temporary file on its own short read-only
 * connection, then an atomic move. It never runs on the writer or the Server thread. The daily thread checks
 * every ten minutes; a clean stop asks for one more through {@link #cleanStopBackup}.
 */
public final class SqliteBackup {

    private static final Logger LOG = Logger.getLogger(SqliteBackup.class.getName());

    public static final long PERIOD_MS = Duration.ofMinutes(10).toMillis();
    public static final long INITIAL_DELAY_MS = Duration.ofMinutes(1).toMillis();
    public static final String LATEST_FILE = "latest-safe-backup.db";
    public static final String META_LAST_BACKUP_AT = "last_backup_at";
    static final int DAILY_KEPT = 3;
    static final String DISK_SKIPPED_LOG =
            "WatchTower skipped the database backup. Free space is less than twice the database size.";

    private static final Duration DAILY_AFTER = Duration.ofHours(24);
    private static final Duration RETRY_AFTER_FAILURE = Duration.ofHours(1);
    private static final long STOP_JOIN_MS = 60_000;
    private static final long SCHEDULER_STOP_MS = 5_000;
    /** The daily job. Jobs adds the {@code watchtower-} prefix to its thread. */
    private static final String DAILY_JOB = "storage-backup";
    /** The stop backup's thread, used as given. It is not a Jobs job: storage closes after the Jobs stop. */
    private static final String STOP_THREAD = "watchtower-storage-stop-backup";
    private static final Pattern DAILY_FILE = Pattern.compile("daily-\\d{4}-\\d{2}-\\d{2}\\.db");

    public static final String PRE_MIGRATE_PREFIX = "pre-migrate-";
    /** Upper bound for the conf key; the default is {@link SqliteOpenRequest#DEFAULT_PRE_MIGRATE_KEEP}. */
    public static final int PRE_MIGRATE_KEEP_MAX = 20;
    private static final Pattern PRE_MIGRATE_FILE =
            Pattern.compile("pre-migrate-\\d+-\\d+-\\d{8}-\\d{6}\\.db");
    private static final java.time.format.DateTimeFormatter PRE_MIGRATE_STAMP =
            Times.pattern("yyyyMMdd-HHmmss").withZone(java.time.ZoneOffset.UTC);

    private static volatile boolean lastSkippedLowDisk;

    /** True when the most recent {@link #backupTo} was skipped because the disk was low. */
    public static boolean lastAttemptSkippedLowDisk() {
        return lastSkippedLowDisk;
    }

    static void resetState() {
        lastSkippedLowDisk = false;
    }

    /** Tests only: told the name of the thread each {@link #backupTo} runs on. */
    public static volatile Consumer<String> backupThreadObserver;

    private final SqliteEngine engine;
    private final SqliteWriter writer;
    private final Path backupsDir;
    private final BooleanSupplier degraded;
    /** One backup at a time: the daily tick and the stop backup both hold it. */
    private final Object backupLock = new Object();
    /** Set by {@link #stop}: a tick that sees it does no copy and no meta write. */
    private volatile boolean stopping;
    private final StorageJobs jobs;
    private StorageJobs.Handle daily;
    private volatile Instant retryAfter = Instant.MIN;

    public SqliteBackup(SqliteEngine engine, SqliteWriter writer, Path backupsDir, BooleanSupplier degraded,
            StorageJobs jobs) {
        this.jobs = jobs == null ? StorageJobs.NONE : jobs;
        this.engine = engine;
        this.writer = writer;
        this.backupsDir = backupsDir;
        this.degraded = degraded;
    }

    public void start() {
        start(INITIAL_DELAY_MS, PERIOD_MS);
    }

    public synchronized void start(long initialDelayMs, long periodMs) {
        if (daily != null) {
            return;
        }
        deleteStaleTemps(backupsDir);
        daily = jobs.repeat(DAILY_JOB, initialDelayMs, periodMs, this::tick);
    }

    /**
     * Stops the daily job. A Jobs stop interrupts a copy in progress; the copy goes to a temp file, so the old
     * file stays and the temp is removed (I5). Waits a short while so the engine is not released under a copy.
     */
    public synchronized void stop() {
        stopping = true;
        StorageJobs.Handle h = daily;
        if (h == null) {
            return;
        }
        daily = null;
        h.cancel();
        h.awaitDone(SCHEDULER_STOP_MS);
    }

    /**
     * Writes {@code latest-safe-backup.db} on a thread of its own and waits for it (60 s at most), so a stop on the Server thread
     * never runs the copy itself. The caller has checked that the stop was clean and storage is not degraded.
     */
    public void cleanStopBackup() {
        StorageJobs.Handle h = jobs.once(STOP_THREAD, () -> {
            try {
                synchronized (backupLock) {
                    Files.createDirectories(backupsDir);
                    // No meta stamp here: last_backup_at is the daily copy's clock (dailyDue). The Storage row reads the
                    // file time of latest-safe-backup.db, so it still shows this copy.
                    backupTo(engine, backupsDir.resolve(LATEST_FILE), freeBytesOf(backupsDir));
                }
            } catch (IOException | RuntimeException e) {
                LOG.log(Level.WARNING, "WatchTower could not back up the database at stop (" + StorageHealth.describe(e) + ").");
            }
        });
        h.awaitDone(STOP_JOIN_MS);
    }

    private void tick() {
        synchronized (backupLock) {
            tickLocked();
        }
    }

    private void tickLocked() {
        try {
            if (stopping || degraded.getAsBoolean() || engine.isClosed() || writer.failure().isPresent()
                    || Instant.now().isBefore(retryAfter) || !dailyDue()) {
                return;
            }
            Files.createDirectories(backupsDir);
            Path daily = backupsDir.resolve("daily-" + LocalDate.now() + ".db");
            if (!backupTo(engine, daily, freeBytesOf(backupsDir))) {
                retryAfter = Instant.now().plus(RETRY_AFTER_FAILURE);
                return;
            }
            if (stopping) {
                return;
            }
            copyAtomically(daily, backupsDir.resolve(LATEST_FILE));
            keepNewestDaily(backupsDir, DAILY_KEPT);
            if (stopping) {
                return;
            }
            writer.runOnWriter(() -> {
                SqliteLiveDao.putMeta(writer.connectionOnWriter(), META_LAST_BACKUP_AT, Instant.now().toString());
                return null;
            }, writer.submitTimeoutMs());
        } catch (StorageStoppedException e) {
            // the writer stopped: no backup, and the health switch has already said so
        } catch (IOException | RuntimeException e) {
            if (stopping) {
                return; // the stop interrupted the copy: nothing failed
            }
            retryAfter = Instant.now().plus(RETRY_AFTER_FAILURE);
            LOG.log(Level.WARNING, "WatchTower could not back up the database (" + StorageHealth.describe(e) + ").");
        }
    }

    private boolean dailyDue() {
        String stamp = writer.readMeta(META_LAST_BACKUP_AT);
        if (stamp == null) {
            return true;
        }
        try {
            return Instant.parse(stamp).isBefore(Instant.now().minus(DAILY_AFTER));
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static LongSupplier freeBytesOf(Path dir) {
        return () -> {
            try {
                return Files.getFileStore(dir).getUsableSpace();
            } catch (IOException e) {
                return Long.MAX_VALUE; // unknown: let the copy try and report its own failure
            }
        };
    }

    /**
     * One backup on one short read-only connection. Returns false, with one log line, when free space is under
     * twice the database size.
     */
    public static boolean backupTo(SqliteEngine engine, Path target, LongSupplier freeBytes) throws IOException {
        Consumer<String> observer = backupThreadObserver;
        if (observer != null) {
            observer.accept(Thread.currentThread().getName());
        }
        Path dbFile = engine.databaseFile();
        if (freeBytes.getAsLong() < 2 * Files.size(dbFile)) {
            LOG.warning(DISK_SKIPPED_LOG);
            lastSkippedLowDisk = true;
            return false;
        }
        Path dir = target.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path temp = Files.createTempFile(dir, target.getFileName() + ".", ".tmp");
        Files.deleteIfExists(temp); // VACUUM INTO needs a name that does not exist yet
        Properties props = new Properties();
        props.setProperty("open_mode", "1"); // SQLITE_OPEN_READONLY
        try {
            try (Connection c = engine.driver().connect("jdbc:sqlite:" + dbFile.toAbsolutePath(), props);
                 Statement s = c.createStatement()) {
                s.execute("PRAGMA busy_timeout = 5000");
                s.execute("VACUUM INTO '" + temp.toString().replace("'", "''") + "'");
            } catch (SQLException e) {
                throw new IOException("database backup failed: " + e.getMessage(), e);
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
        lastSkippedLowDisk = false;
        return true;
    }

    /**
     * The backup taken before a migration (spec 3.2, D17). Copies the database with {@code VACUUM INTO} on a
     * short read-only connection into {@code backupsDir/pre-migrate-<from>-<to>-<time>.db}, then moves it into
     * place with {@link dev.mcstatus.watchtower.core.fs.SafeFiles#move}, and keeps the newest
     * {@code keep}. The free-space rule counts the {@code -wal} file too. A leftover {@code pre-migrate-*.tmp}
     * from a crashed earlier run is deleted first. There is no retry and no fallback copy: a failed copy or rename throws, the
     * temp file is removed, and the caller must not migrate.
     */
    static Path preMigrateBackup(java.sql.Driver driver, Path dbFile, Path backupsDir, int from, int to,
            java.time.Clock clock, LongSupplier freeBytes, int keep) throws SqliteStartException {
        try {
            if (freeBytes.getAsLong() < 2 * (Files.size(dbFile) + walSize(dbFile))) {
                throw new SqliteStartException(SqliteStartException.Reason.NO_SPACE_FOR_BACKUP,
                        "free space is under twice the database size", null);
            }
            Files.createDirectories(backupsDir);
            deleteStalePreMigrateTemps(backupsDir);
        } catch (IOException e) {
            throw new SqliteStartException(SqliteStartException.Reason.BACKUP_FAILED,
                    "the backup folder could not be made: " + e.getMessage(), e);
        }
        Path target = backupsDir.resolve(PRE_MIGRATE_PREFIX + from + "-" + to + "-"
                + PRE_MIGRATE_STAMP.format(clock.instant()) + ".db");
        Path temp = null;
        try {
            temp = Files.createTempFile(backupsDir, target.getFileName() + ".", ".tmp");
            Files.deleteIfExists(temp); // VACUUM INTO needs a name that does not exist yet
            Properties props = new Properties();
            props.setProperty("open_mode", "1"); // SQLITE_OPEN_READONLY
            try (Connection c = driver.connect("jdbc:sqlite:" + dbFile.toAbsolutePath(), props);
                 Statement s = c.createStatement()) {
                s.execute("PRAGMA busy_timeout = 5000");
                s.execute("VACUUM INTO '" + temp.toString().replace("'", "''") + "'");
            }
            dev.mcstatus.watchtower.core.fs.SafeFiles.move(temp, target);
        } catch (IOException | SQLException | RuntimeException e) {
            LOG.log(Level.WARNING, "WatchTower could not save a backup before updating the database ("
                    + StorageHealth.describe(e) + "). The database was not changed.");
            throw new SqliteStartException(SqliteStartException.Reason.BACKUP_FAILED,
                    "the pre-migrate backup failed: " + e.getMessage(), e);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // the next pre-migrate backup sweeps a leftover temp
                }
            }
        }
        keepNewestPreMigrate(backupsDir, keep < 1 ? SqliteOpenRequest.DEFAULT_PRE_MIGRATE_KEEP : keep);
        return target;
    }

    /** Size of the {@code -wal} file next to {@code dbFile}, or 0 when there is none. */
    private static long walSize(Path dbFile) throws IOException {
        Path wal = dbFile.resolveSibling(dbFile.getFileName() + "-wal");
        return Files.isRegularFile(wal) ? Files.size(wal) : 0L;
    }

    /** Removes {@code pre-migrate-*.tmp} files a crashed earlier backup left in {@code dir}. */
    private static void deleteStalePreMigrateTemps(Path dir) {
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p : files.filter(p -> {
                String n = p.getFileName().toString();
                return n.startsWith(PRE_MIGRATE_PREFIX) && n.endsWith(".tmp") && Files.isRegularFile(p);
            }).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "WatchTower could not clear an old backup temp file (" + StorageHealth.describe(e) + ").");
        }
    }

    /**
     * Reads the {@code watchtower.conf} number of pre-migrate backups to keep. Blank gives the default. A value
     * that is not a whole number from 1 to {@value #PRE_MIGRATE_KEEP_MAX} gives 0, so the caller can log a
     * warning and use the default.
     */
    public static int parsePreMigrateKeep(String raw) {
        if (raw == null || raw.isBlank()) {
            return SqliteOpenRequest.DEFAULT_PRE_MIGRATE_KEEP;
        }
        try {
            int v = Integer.parseInt(raw.trim());
            return v >= 1 && v <= PRE_MIGRATE_KEEP_MAX ? v : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Public entry point for retention settings saves: trims {@code watchtower/storage/backups/} to {@code keep}. */
    public static void trimPreMigrate(Path watchtowerDir, int keep) {
        if (watchtowerDir == null) {
            return;
        }
        Path dir = watchtowerDir.resolve("storage").resolve("backups");
        if (Files.isDirectory(dir)) {
            keepNewestPreMigrate(dir, Math.max(1, keep));
        }
    }

    /** File names {@link #trimPreMigrate} would delete for {@code keep}, oldest first. */
    public static List<String> listPreMigrateBeyond(Path watchtowerDir, int keep) {
        if (watchtowerDir == null) {
            return List.of();
        }
        Path dir = watchtowerDir.resolve("storage").resolve("backups");
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            List<String> newestFirst = s.filter(p -> Files.isRegularFile(p)
                            && PRE_MIGRATE_FILE.matcher(p.getFileName().toString()).matches())
                    .sorted((a, b) -> preMigrateTime(b).compareTo(preMigrateTime(a)))
                    .map(p -> p.getFileName().toString())
                    .toList();
            int from = Math.max(1, keep);
            if (newestFirst.size() <= from) {
                return List.of();
            }
            List<String> out = new java.util.ArrayList<>(newestFirst.subList(from, newestFirst.size()));
            java.util.Collections.reverse(out);
            return out;
        } catch (IOException e) {
            return List.of();
        }
    }

    /** Deletes all but the newest {@code keep} {@code pre-migrate-*.db} files (by the time in the name). */
    static void keepNewestPreMigrate(Path dir, int keep) {
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> Files.isRegularFile(p)
                            && PRE_MIGRATE_FILE.matcher(p.getFileName().toString()).matches())
                    .sorted((a, b) -> preMigrateTime(b).compareTo(preMigrateTime(a)))
                    .toList();
        } catch (IOException e) {
            LOG.log(Level.WARNING, "WatchTower could not list old pre-update backups (" + StorageHealth.describe(e) + ").");
            return;
        }
        for (int i = keep; i < files.size(); i++) {
            try {
                Files.deleteIfExists(files.get(i));
            } catch (IOException e) {
                LOG.log(Level.WARNING, "WatchTower could not delete an old pre-update backup (" + StorageHealth.describe(e) + ").");
            }
        }
    }

    /** The {@code yyyyMMdd-HHmmss} part of a pre-migrate name, which sorts as time. */
    private static String preMigrateTime(Path p) {
        String n = p.getFileName().toString();
        return n.substring(n.length() - 3 - 15, n.length() - 3);
    }

    /** Removes {@code *.tmp} files an earlier run left in the backups folder. Only WatchTower writes there. */
    private static void deleteStaleTemps(Path dir) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p : files.filter(p -> p.getFileName().toString().endsWith(".tmp")).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "WatchTower could not clear old backup temp files (" + StorageHealth.describe(e) + ").");
        }
    }

    private static void copyAtomically(Path from, Path to) throws IOException {
        Path temp = Files.createTempFile(to.toAbsolutePath().getParent(), to.getFileName() + ".", ".tmp");
        try {
            Files.copy(from, temp, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temp, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** Deletes all but the newest {@code keep} files named {@code daily-yyyy-MM-dd.db}; touches nothing else. */
    public static void keepNewestDaily(Path dir, int keep) {
        List<Path> daily;
        try (Stream<Path> files = Files.list(dir)) {
            daily = files.filter(p -> DAILY_FILE.matcher(p.getFileName().toString()).matches())
                    .sorted((a, b) -> b.getFileName().toString().compareTo(a.getFileName().toString()))
                    .toList();
        } catch (IOException e) {
            LOG.log(Level.WARNING, "WatchTower could not list old database backups (" + StorageHealth.describe(e) + ").");
            return;
        }
        for (int i = keep; i < daily.size(); i++) {
            try {
                Files.deleteIfExists(daily.get(i));
            } catch (IOException e) {
                LOG.log(Level.WARNING, "WatchTower could not delete an old database backup (" + StorageHealth.describe(e) + ").");
            }
        }
    }
}
