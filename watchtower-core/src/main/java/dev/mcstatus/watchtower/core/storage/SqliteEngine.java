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
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.Set;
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
    private final SqliteLockFile lock;
    private final Path databaseFile;
    private boolean closed;

    private SqliteEngine(Connection connection, SqliteLockFile lock, Path databaseFile) {
        this.connection = connection;
        this.lock = lock;
        this.databaseFile = databaseFile;
    }

    public static StorageOpenResult open(SqliteOpenRequest r) {
        return open(r, SqliteDriverLoader::isLoaded);
    }

    /** Test seam: {@code driverLoaded} only decides whether the native folder is prepared. */
    static StorageOpenResult open(SqliteOpenRequest r, BooleanSupplier driverLoaded) {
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
            lock = SqliteLockFile.tryAcquire(lockPath);
            if (lock == null) {
                throw new SqliteStartException(SqliteStartException.Reason.LOCK_HELD,
                        "another WatchTower process holds the database", null);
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
            long sizeBefore = Files.isRegularFile(dbFile) ? Files.size(dbFile) : 0L;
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

            // 6. pragmas
            SqlitePragmas.apply(conn, r.walLimitMb(), r.pragmaReader());

            // 7. schema
            if (version == 0) {
                SqliteSchema.createVersion1(conn);
                if (target > 1) {
                    SqliteMigrations.upgrade(conn, 1, r.migrations());
                }
            } else if (version < target) {
                SqliteMigrations.upgrade(conn, version, r.migrations());
            }
            // also covers a crash between creating the tables and writing this row on an earlier run
            if (readMeta(conn, "created_at") == null) {
                putMeta(conn, "created_at", Instant.now().toString());
            }

            // 8. quick check
            boolean quickCheckRan = false;
            if ("0".equals(readMeta(conn, "clean_stop")) || sizeBefore < r.quickCheckThresholdBytes()) {
                quickCheckRan = true;
                String first;
                try (Statement s = conn.createStatement(); ResultSet rs = s.executeQuery("PRAGMA quick_check")) {
                    first = rs.next() ? rs.getString(1) : null;
                } catch (SQLException e) {
                    throw new SqliteStartException(SqliteStartException.Reason.INTEGRITY_FAILED,
                            "the database check could not finish: " + e.getMessage(), e);
                }
                if (first == null || !"ok".equalsIgnoreCase(first.trim())) {
                    throw new SqliteStartException(SqliteStartException.Reason.INTEGRITY_FAILED,
                            "the database check found damage", null);
                }
            }

            // 9. mark open
            putMeta(conn, "clean_stop", "0");
            putMeta(conn, "opened_at", Instant.now().toString());
            restrictPermissions(dbFile, lockPath);

            return StorageOpenResult.opened(new SqliteEngine(conn, lock, dbFile), quickCheckRan, unknownFs);
        } catch (Throwable t) {
            return fail(conn, lock, t, unknownFs);
        }
    }

    public Connection connection() {
        return connection;
    }

    public Path databaseFile() {
        return databaseFile;
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    /** Clean stop: flag, checkpoint, close, release. Idempotent. Logs failures, never throws. */
    @Override
    public synchronized void close() {
        if (closed) {
            return;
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
    synchronized void abandonForTest() {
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
        if (t instanceof SqliteStartException e) {
            reason = e.reason();
        }
        if (message == null || message.isBlank()) {
            message = t.getClass().getSimpleName();
        }
        Throwable cause = t instanceof SqliteStartException e ? e.getCause() : t;
        return StorageOpenResult.failed(reason, message, unknownFs, cause);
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
