package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;

import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * One open {@code watchtower.db}: the connection and the process lock. {@link #open} never throws and
 * never deletes or moves a file; every failure closes what it opened and returns a reason.
 */
public final class SqliteEngine implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(SqliteEngine.class.getName());

    private static final String TMPDIR_PROPERTY = "org.sqlite.tmpdir";

    private final Connection connection;
    private final Driver driver;
    private final SqliteLockFile lock;
    private final Path databaseFile;
    private SqliteWriter writer;
    private boolean closed;
    private int schemaVersion;
    private int releaseCalls;
    private boolean quickCheckTimedOut;

    private SqliteEngine(Connection connection, Driver driver, SqliteLockFile lock, Path databaseFile) {
        this.connection = connection;
        this.driver = driver;
        this.lock = lock;
        this.databaseFile = databaseFile;
    }

    public static StorageOpenResult open(SqliteOpenRequest r) {
        return open(r, SqliteDriverLoader::isLoaded);
    }

    /** As {@link #open(SqliteOpenRequest)}, with {@code threads} making the engine's own threads. */
    public static StorageOpenResult open(SqliteOpenRequest r, java.util.concurrent.ThreadFactory threads) {
        return open(r, SqliteDriverLoader::isLoaded, REAL_CHECK, Clock.systemUTC(), threads);
    }

    /**
     * Test seam for other modules: opens with a start-up check that never finishes in time, so the result is
     * the "health unknown" case of D15. Pair it with a short {@link SqliteOpenRequest#withQuickCheckCapMs}.
     */
    static StorageOpenResult openWithEndlessCheck(SqliteOpenRequest r) {
        return open(r, SqliteDriverLoader::isLoaded, s -> {
            try (ResultSet rs = s.executeQuery("WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c"
                    + " WHERE x < 2000000000) SELECT count(*) FROM c")) {
                return rs.next() ? rs.getString(1) : null;
            }
        });
    }

    /** Test seam: {@code driverLoaded} only decides whether the native folder is prepared. */
    static StorageOpenResult open(SqliteOpenRequest r, BooleanSupplier driverLoaded) {
        return open(r, driverLoaded, REAL_CHECK);
    }

    /** Test seam: runs the check statement and returns its first row, or null when there is none. */
    @FunctionalInterface
    interface CheckRunner {
        String run(Statement s) throws SQLException;
    }

    static final CheckRunner REAL_CHECK = s -> {
        try (ResultSet rs = s.executeQuery("PRAGMA quick_check")) {
            return rs.next() ? rs.getString(1) : null;
        }
    };

    static StorageOpenResult open(SqliteOpenRequest r, BooleanSupplier driverLoaded, CheckRunner check) {
        return open(r, driverLoaded, check, Clock.systemUTC());
    }

    /**
     * The open order of spec 3.2: lock, then check, then backup, then migrate. A file whose
     * {@code user_version} is above what this WatchTower knows is refused with {@code NEWER_DATABASE} and is
     * never changed (D-68).
     */
    static StorageOpenResult open(SqliteOpenRequest r, BooleanSupplier driverLoaded, CheckRunner check,
            Clock clock) {
        return open(r, driverLoaded, check, clock, null);
    }

    static StorageOpenResult open(SqliteOpenRequest r, BooleanSupplier driverLoaded, CheckRunner check,
            Clock clock, java.util.concurrent.ThreadFactory threads) {
        Connection conn = null;
        SqliteLockFile lock = null;
        String unknownFs = null;
        try {
            Path dir = r.watchtowerDir();
            Files.createDirectories(dir);

            // 1. filesystem check
            String type = r.fileStoreTypeOverride() != null
                    ? r.fileStoreTypeOverride() : StorageFilesystemCheck.typeOf(dir);
            String absolute = dir.toAbsolutePath().toString();
            StorageFilesystemCheck.Verdict verdict =
                    StorageFilesystemCheck.classify(absolute, type, r.allowNetworkFs());
            if (verdict == StorageFilesystemCheck.Verdict.REFUSED_NETWORK) {
                String what = absolute.startsWith("\\\\") ? "UNC path" : (type == null ? "" : type);
                throw new SqliteStartException(SqliteStartException.Reason.NETWORK_FS, what, null);
            }
            if (verdict == StorageFilesystemCheck.Verdict.WARN_UNKNOWN) {
                unknownFs = type == null ? "" : type;
            }

            // 2. lock
            Path lockPath = dir.resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME);
            SqliteLockFile.Attempt attempt = SqliteLockFile.acquire(lockPath, threads);
            lock = attempt.lock();
            if (lock == null && attempt.error() != null) {
                throw new SqliteStartException(SqliteStartException.Reason.LOCK_FILE_ERROR, attempt.error(), null);
            }
            if (lock == null) {
                throw new SqliteStartException(SqliteStartException.Reason.LOCK_HELD,
                        "another WatchTower process holds the database", null, attempt.holderPid());
            }

            // 3. driver
            Driver driver;
            if (!driverLoaded.getAsBoolean()) {
                // prepare points the driver at our folder; put the property back once the library is loaded
                String previousTmpDir = System.getProperty(TMPDIR_PROPERTY);
                try {
                    SqliteNativeDir.prepare(r.nativeDir(), SqliteDriverLoader.libJarName(r.source()));
                    driver = SqliteDriverLoader.load(r.nativeDir(), r.source());
                } finally {
                    if (previousTmpDir == null) {
                        System.clearProperty(TMPDIR_PROPERTY);
                    } else {
                        System.setProperty(TMPDIR_PROPERTY, previousTmpDir);
                    }
                }
            } else {
                driver = SqliteDriverLoader.load(r.nativeDir(), r.source());
            }

            // 4. connect
            Path dbFile = dir.resolve(WatchtowerFiles.DATABASE_FILENAME);
            // a -wal or -shm with no main file would be adopted by the database made next to it
            if (!Files.exists(dbFile)
                    && (Files.exists(dir.resolve(WatchtowerFiles.DATABASE_FILENAME + "-wal"))
                    || Files.exists(dir.resolve(WatchtowerFiles.DATABASE_FILENAME + "-shm")))) {
                throw new SqliteStartException(SqliteStartException.Reason.ORPHAN_WAL,
                        "a -wal or -shm file is here but " + WatchtowerFiles.DATABASE_FILENAME + " is missing", null);
            }
            conn = driver.connect("jdbc:sqlite:" + dbFile.toAbsolutePath(), new Properties());
            if (conn == null) {
                throw new SqliteStartException(SqliteStartException.Reason.OTHER,
                        "the SQLite driver did not accept the database path", null);
            }

            // 5. peek before any pragma: journal_mode = WAL rewrites the header of a file that is not ours
            int version;
            boolean hasTables;
            try {
                version = SqliteSchema.readUserVersion(conn);
                hasTables = SqliteSchema.hasAnyTable(conn);
            } catch (SQLException e) {
                throw new SqliteStartException(SqliteStartException.Reason.OTHER,
                        "the file is not a SQLite database or could not be read", e);
            }
            int target = SqliteMigrations.targetVersion(r.migrations());
            if (version < 0) {
                throw new SqliteStartException(SqliteStartException.Reason.UNKNOWN_DATABASE,
                        "the file has an invalid WatchTower version", null);
            }
            if (version > target) {
                throw new SqliteStartException(SqliteStartException.Reason.NEWER_DATABASE,
                        "the database is version " + version + " but this WatchTower knows version " + target, null);
            }
            if (version == 0 && hasTables) {
                throw new SqliteStartException(SqliteStartException.Reason.UNKNOWN_DATABASE,
                        "the file has tables but no WatchTower version", null);
            }
            if (version >= 1 && !hasMetaTable(conn)) {
                throw new SqliteStartException(SqliteStartException.Reason.UNKNOWN_DATABASE,
                        "the file has a version but is missing the WatchTower meta table", null);
            }
            if (version >= 1 && !SqliteSchema.hasVersion1Tables(conn)) {
                throw new SqliteStartException(SqliteStartException.Reason.UNKNOWN_DATABASE,
                        "the file has a WatchTower version but is missing a version-1 table", null);
            }
            String missingV2 = version >= 2 ? SqliteSchema.firstMissingVersion2Table(conn) : null;
            if (missingV2 != null) {
                throw new SqliteStartException(SqliteStartException.Reason.UNKNOWN_DATABASE,
                        "the file has a WatchTower version but is missing the version-2 table " + missingV2, null);
            }
            if (version >= 1) {
                String missingColumn = SqliteSchema.firstMissingColumn(conn, SqliteSchema.columns(driver), version);
                if (missingColumn != null) {
                    throw new SqliteStartException(SqliteStartException.Reason.UNKNOWN_DATABASE,
                            "the file has a WatchTower version but is missing the column " + missingColumn, null);
                }
            }

            // 6. pragmas
            SqlitePragmas.apply(conn, r.walLimitMb(), r.pragmaReader());

            // 7. quick check on every start, at any size, before anything is backed up or migrated.
            // A check that runs out of the cap is not a failure (D-69): the database opens, health is unknown.
            boolean quickCheckRan = true;
            boolean[] timedOut = {false};
            String first = runCheck(conn, r.quickCheckCapMs(), check, timedOut, threads);
            if (first == null || !"ok".equalsIgnoreCase(first.trim())) {
                throw new SqliteStartException(SqliteStartException.Reason.INTEGRITY_FAILED,
                        "the database check found damage", null);
            }

            // 8. backup, then migrate. A new file has nothing to protect.
            if (version == 0) {
                SqliteSchema.createVersion1(conn);
                if (target > 1) {
                    SqliteMigrations.upgrade(conn, 1, r.migrations());
                }
            } else if (version < target) {
                SqliteBackup.preMigrateBackup(driver, dbFile, dir.resolve("storage").resolve("backups"), version,
                        target, clock, r.freeBytes() != null ? r.freeBytes() : freeBytesOf(dir), r.preMigrateKeep());
                try {
                    SqliteMigrations.upgrade(conn, version, r.migrations());
                } catch (SQLException | RuntimeException e) {
                    throw new SqliteStartException(SqliteStartException.Reason.MIGRATION_FAILED,
                            "the database update from version " + version + " to " + target + " failed: "
                                    + e.getMessage(), e);
                }
            }
            // also covers a crash between creating the tables and writing this row on an earlier run
            if (readMeta(conn, "created_at") == null) {
                putMeta(conn, "created_at", Instant.now().toString());
            }

            // 9. mark open
            writeDurableOpenMarker(conn);
            putMeta(conn, "opened_at", Instant.now().toString());
            restrictPermissions(dbFile, lockPath);

            SqliteEngine engine = new SqliteEngine(conn, driver, lock, dbFile);
            engine.schemaVersion = SqliteSchema.readUserVersion(conn);
            engine.quickCheckTimedOut = timedOut[0];
            return StorageOpenResult.opened(engine, quickCheckRan, unknownFs);
        } catch (Throwable t) {
            return fail(conn, lock, t, unknownFs);
        }
    }

    /** True when the open-time check ran out of time: the database opened anyway and its health is unknown. */
    public boolean quickCheckTimedOut() {
        return quickCheckTimedOut;
    }

    private static java.util.function.LongSupplier freeBytesOf(Path dir) {
        return () -> {
            try {
                return Files.getFileStore(dir).getUsableSpace();
            } catch (java.io.IOException e) {
                return Long.MAX_VALUE; // unknown: let the copy try and report its own failure
            }
        };
    }

    public Connection connection() {
        return connection;
    }

    /** The {@code user_version} the file had when it finished opening, after any migrations. */
    public int schemaVersion() {
        return schemaVersion;
    }

    public Driver driver() {
        return driver;
    }

    /** The writer {@link WatchtowerStorage} attached after open, or null before start or without a writer. */
    public synchronized SqliteWriter writer() {
        return writer;
    }

    public synchronized void attachWriter(SqliteWriter writer) {
        this.writer = writer;
    }

    public Path databaseFile() {
        return databaseFile;
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    /**
     * After {@link SqliteWriter#finish(long)}: closes the read pool and the connection, then the lock.
     * Does not write {@code clean_stop}; {@code markClean} only records whether finish succeeded.
     */
    public synchronized void releaseAfterWriter(boolean markClean) {
        releaseCalls++;
        if (closed) {
            return;
        }
        closed = true;
        boolean writerStillRunning = false;
        if (writer != null) {
            writer.closeReadPoolAfterFinish();
            writerStillRunning = writer.writerAlive();
            writer = null;
        }
        // Closing under a hung JDBC call can block; the daemon writer thread dies with the JVM.
        if (!writerStillRunning) {
            try {
                connection.close();
            } catch (Throwable t) {
                LOG.log(Level.WARNING, "Could not close watchtower.db", t);
            }
        }
        lock.close();
    }

    /** Tests only: how many times {@link #releaseAfterWriter} was called, including calls that did nothing. */
    synchronized int releaseCalls() {
        return releaseCalls;
    }

    boolean connectionClosed() {
        try {
            return connection.isClosed();
        } catch (java.sql.SQLException e) {
            return true;
        }
    }

    /** Clean stop: flag, checkpoint, close, release. Idempotent. Logs failures, never throws. */
    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        if (writer != null) {
            LOG.warning("SqliteEngine.close called while a writer is still attached; use releaseAfterWriter");
        }
        closed = true;
        try {
            try {
                putMeta(connection, "clean_stop", "1");
                putMeta(connection, "last_clean_stop_at", Instant.now().toString());
            } catch (Throwable t) {
                LOG.log(Level.WARNING, "Could not write the clean stop marker to watchtower.db", t);
            }
            try (Statement s = connection.createStatement();
                 ResultSet rs = s.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
                if (rs.next() && rs.getInt(1) != 0) {
                    LOG.warning("The watchtower.db checkpoint did not complete (database busy)");
                }
            } catch (Throwable t) {
                LOG.log(Level.WARNING, "Could not checkpoint watchtower.db", t);
            }
            try {
                connection.close();
            } catch (Throwable t) {
                LOG.log(Level.WARNING, "Could not close watchtower.db", t);
            }
        } finally {
            lock.close();
        }
    }

    /** Test only: drops the connection and the lock without the checkpoint or the clean stop marker. */
    synchronized void abandon() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            connection.close();
        } catch (Throwable ignored) {
            // test helper
        }
        lock.close();
    }

    /** Returns the first check row, or "ok" when the cap cancelled the check (logged, then open goes on). */
    private static String runCheck(Connection conn, long capMs, CheckRunner check, boolean[] timedOut,
            java.util.concurrent.ThreadFactory threads) throws SqliteStartException {
        AtomicBoolean capFired = new AtomicBoolean();
        Object gate = new Object();
        boolean[] active = {true};
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(task -> {
            // D12: the handle's factory makes the thread when there is one; the name is ours either way.
            Thread t = threads != null ? threads.newThread(task) : new Thread(task);
            t.setName("watchtower-quick-check-cap");
            t.setDaemon(true);
            return t;
        });
        try (Statement s = conn.createStatement()) {
            // cancel() interrupts the whole connection, so it must never run once the check is over
            timer.schedule(() -> {
                synchronized (gate) {
                    if (!active[0]) {
                        return;
                    }
                    capFired.set(true);
                    try {
                        s.cancel();
                    } catch (SQLException ignored) {
                        // the check may have just finished
                    }
                }
            }, capMs, TimeUnit.MILLISECONDS);
            try {
                return check.run(s);
            } finally {
                synchronized (gate) {
                    active[0] = false;
                }
            }
        } catch (SQLException e) {
            int code = e.getErrorCode() & 0xFF;
            if (code == 9 && capFired.get()) {
                LOG.warning("The database check did not finish within 30 seconds. "
                        + "WatchTower opened the database without it.");
                timedOut[0] = true;
                return "ok";
            }
            if (code == 11 || code == 26) {
                throw new SqliteStartException(SqliteStartException.Reason.INTEGRITY_FAILED,
                        "the database check found damage: " + e.getMessage(), e);
            }
            throw new SqliteStartException(SqliteStartException.Reason.CHECK_COULD_NOT_RUN,
                    "the database check could not run: " + e.getMessage(), e);
        } finally {
            timer.shutdownNow();
        }
    }

    static boolean isDamageCode(Throwable t) {
        int hops = 0;
        for (Throwable c = t; c != null && hops < 32; c = c.getCause(), hops++) {
            if (c instanceof SQLException e) {
                int code = e.getErrorCode() & 0xFF;
                if (code == 11 || code == 26) {
                    return true;
                }
            }
        }
        return false;
    }

    private static StorageOpenResult fail(Connection conn, SqliteLockFile lock, Throwable t, String unknownFs) {
        if (conn != null) {
            try {
                conn.close();
            } catch (Throwable ignored) {
                // nothing more to do
            }
        }
        if (lock != null) {
            lock.close();
        }
        SqliteStartException.Reason reason = SqliteStartException.Reason.OTHER;
        String message = t.getMessage();
        long holderPid = SqliteLockFile.UNKNOWN_PID;
        if (t instanceof SqliteStartException e) {
            reason = e.reason();
            holderPid = e.holderPid();
        }
        if (isDamageCode(t)) {
            reason = SqliteStartException.Reason.INTEGRITY_FAILED;
        }
        if (message == null || message.isBlank()) {
            message = t.getClass().getSimpleName();
        }
        Throwable cause = t instanceof SqliteStartException e ? e.getCause() : t;
        return StorageOpenResult.failed(reason, message, unknownFs, cause, holderPid);
    }

    private static void writeDurableOpenMarker(Connection c) throws SQLException, SqliteStartException {
        try (Statement s = c.createStatement()) {
            s.execute("PRAGMA synchronous = FULL");
        }
        expectSynchronous(c, "2");
        putMeta(c, "clean_stop", "0");
        try (Statement s = c.createStatement()) {
            s.execute("PRAGMA synchronous = NORMAL");
        }
        expectSynchronous(c, "1");
    }

    private static void expectSynchronous(Connection c, String expected) throws SQLException, SqliteStartException {
        String actual;
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("PRAGMA synchronous")) {
            actual = rs.next() ? rs.getString(1) : null;
        }
        String got = actual == null ? "" : actual.trim();
        if (!got.equalsIgnoreCase(expected)) {
            throw new SqliteStartException(SqliteStartException.Reason.PRAGMA_MISMATCH,
                    "pragma synchronous reads " + got + ", expected " + expected, null);
        }
    }

    private static void putMeta(Connection c, String key, String value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO meta(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    private static boolean hasMetaTable(Connection c) throws SQLException {
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'meta'")) {
            return rs.next();
        }
    }

    private static String readMeta(Connection c, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT value FROM meta WHERE key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static void restrictPermissions(Path dbFile, Path lockPath) {
        try {
            if (!FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
                return;
            }
            Set<PosixFilePermission> ownerOnly = Set.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
            List<Path> files = List.of(dbFile,
                    dbFile.resolveSibling(dbFile.getFileName() + "-wal"),
                    dbFile.resolveSibling(dbFile.getFileName() + "-shm"),
                    lockPath);
            for (Path p : files) {
                try {
                    if (Files.exists(p)) {
                        Files.setPosixFilePermissions(p, ownerOnly);
                    }
                } catch (Throwable ignored) {
                    // best effort
                }
            }
        } catch (Throwable ignored) {
            // best effort
        }
    }
}
