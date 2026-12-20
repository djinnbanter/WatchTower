package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.JsonSnapshotStore;
import dev.mcstatus.watchtower.core.incident.JsonIncidentStore;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.report.JsonReportStore;
import dev.mcstatus.watchtower.core.report.JsonStateStore;
import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.core.storage.SqliteLockFile;
import dev.mcstatus.watchtower.core.storage.SqliteMigrations;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteStartException;
import dev.mcstatus.watchtower.core.storage.StorageExport;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

/**
 * Reads a server's records from its SQLite database for the recovery CLI, when the game will not boot.
 *
 * <p>The server's own database files are never written. SQLite makes one {@code VACUUM INTO} copy of
 * the database from a read-only connection, with no {@code -wal} or {@code -shm}. That copy goes into
 * {@code pristine/}, which nothing opens (the recovery zip takes its database file from there), and is copied
 * again into {@code work/}, which is opened read-only. The records are written out as the usual JSON files into
 * {@code staging/}, and file stores over that folder are installed in the server's storage handle so the report
 * code reads them unchanged. {@link #close()} closes the handle and deletes all three folders.
 *
 * <p>The mod's database driver is not in the CLI jar. It is found inside the mod jar (beside the CLI,
 * then in the server's {@code mods/} folder) and loaded through {@link SqliteDriverLoader}.
 */
final class DatabaseRecords implements AutoCloseable {

    static final String NO_JAR = "no WatchTower mod jar with the database driver was found";
    static final String OTHER_VERSION = "the database was made by a different WatchTower version";
    static final String NOT_READABLE = "the database file could not be read";
    static final String NOT_COPIED = "the database files could not be copied";
    static final String NOT_STAGED = "the records could not be read out of the database";

    /** Oldest schema version the recovery CLI reads. Anything between this and the build's own version is accepted. */
    static final int OLDEST_READABLE = 1;

    private static final String TEMP_PREFIX = "watchtower-cli-records-";

    record Result(DatabaseRecords records, String failureReason, boolean serverLooksRunning) {
    }

    private final Path serverDir;
    private final Path tempRoot;
    private final List<Path> copies;
    private final Connection connection;
    private boolean closed;
    private StorageHandle handle;
    /** Runs right after the handle is made in {@link #bindStores}; a test makes it throw to fake a failed bind. */
    static volatile Runnable afterHandleForTest;

    private DatabaseRecords(Path serverDir, Path tempRoot, List<Path> copies, Connection connection) {
        this.serverDir = serverDir;
        this.tempRoot = tempRoot;
        this.copies = List.copyOf(copies);
        this.connection = connection;
    }

    /** Opens and stages, then binds file stores at serverDir's paths. Never throws; returns a failure with a reason. */
    static Result open(Path serverDir, Path cliJarDir) {
        return open(serverDir, cliJarDir, null);
    }

    /** Same, with the folder the temp folders are made in. Null means the system temp folder. */
    static Result open(Path serverDir, Path cliJarDir, Path tempBase) {
        boolean running = false;
        Path tempRoot = null;
        Connection conn = null;
        boolean handedOver = false;
        try {
            running = SqliteLockFile.looksHeld(WatchtowerFiles.databaseLock(serverDir), System.currentTimeMillis());

            Path modJar = findModJar(cliJarDir, serverDir.resolve("mods"));
            if (modJar == null) {
                return new Result(null, NO_JAR, running);
            }
            Driver driver;
            try (ZipFile zip = new ZipFile(modJar.toFile())) {
                driver = SqliteDriverLoader.load(WatchtowerFiles.nativeDir(serverDir), name -> {
                    var entry = zip.getEntry(name);
                    return entry == null ? null : zip.getInputStream(entry);
                });
            }

            tempRoot = tempBase == null ? Files.createTempDirectory(TEMP_PREFIX)
                    : Files.createTempDirectory(tempBase, TEMP_PREFIX);
            Path pristineDir = Files.createDirectory(tempRoot.resolve("pristine"));
            Path workDir = Files.createDirectory(tempRoot.resolve("work"));
            Path stagingServer = Files.createDirectory(tempRoot.resolve("staging"));

            List<Path> copies = new ArrayList<>();
            try {
                Path db = WatchtowerFiles.database(serverDir);
                if (Files.isRegularFile(db)) {
                    Path copy = pristineDir.resolve(db.getFileName().toString());
                    vacuumInto(driver, db, copy);
                    Files.copy(copy, workDir.resolve(copy.getFileName().toString()),
                            StandardCopyOption.REPLACE_EXISTING);
                    copies.add(copy);
                }
            } catch (IOException | SQLException | RuntimeException e) {
                return new Result(null, NOT_COPIED, running);
            }
            if (copies.isEmpty()
                    || !copies.get(0).getFileName().equals(WatchtowerFiles.database(serverDir).getFileName())) {
                return new Result(null, NOT_COPIED, running);
            }

            Properties props = new Properties();
            props.setProperty("open_mode", "1");
            try {
                conn = driver.connect("jdbc:sqlite:" + workDir.resolve(WatchtowerFiles.database(serverDir).getFileName())
                        .toAbsolutePath(), props);
                int version = SqliteSchema.readUserVersion(conn);
                int newest = SqliteMigrations.targetVersion(SqliteMigrations.STEPS);
                if (version < OLDEST_READABLE || version > newest) {
                    return new Result(null, OTHER_VERSION, running);
                }
                if (version < newest) {
                    // an older file is brought up to date on the private work copy only; the server's file and the
                    // pristine copy stay as they were
                    conn.close();
                    conn = null;
                    upgradeWorkCopy(driver, workDb(workDir, serverDir), version);
                    conn = driver.connect("jdbc:sqlite:" + workDb(workDir, serverDir).toAbsolutePath(), props);
                }
            } catch (SQLException | RuntimeException e) {
                return new Result(null, NOT_READABLE, running);
            }

            try {
                StorageExport.stage(conn, WatchtowerFiles.root(stagingServer));
            } catch (IOException | SQLException | RuntimeException e) {
                return new Result(null, NOT_STAGED, running);
            }

            DatabaseRecords records = new DatabaseRecords(serverDir, tempRoot, copies, conn);
            handedOver = true;
            try {
                records.bindStores(stagingServer);
            } catch (RuntimeException e) {
                records.close();
                // close() leaves a closed-world mark on this server's paths (D33), which would make the report code
                // refuse. Nothing was bound, so give the world a fresh empty handle: its slots read the disk files,
                // as they did before the bind was tried.
                StorageHandles.of(serverDir);
                return new Result(null, NOT_STAGED, running);
            }
            return new Result(records, null, running);
        } catch (SqliteStartException e) {
            return new Result(null, e.getMessage() == null ? NOT_READABLE : e.getMessage(), running);
        } catch (IOException | RuntimeException | LinkageError e) {
            return new Result(null, NOT_READABLE, running);
        } finally {
            if (!handedOver) {
                closeQuietly(conn);
                deleteTree(tempRoot);
            }
        }
    }

    /**
     * One consistent copy of the server's database, made by SQLite itself on a read-only connection. The
     * {@code -wal} and {@code -shm} files are never copied: a raw copy of a live database and its log can be torn.
     */
    private static void vacuumInto(Driver driver, Path source, Path dest) throws SQLException, IOException {
        boolean noSideFiles = !hasSideFiles(source);
        // With no -wal or -shm the file is complete as it stands. Opening it immutable keeps SQLite from making
        // those two files beside the server's database just to read it.
        runVacuum(driver, source, dest, noSideFiles);
        if (noSideFiles) {
            afterImmutableVacuum.accept(source);
            // A server that started during the copy may have written while the immutable reader read.
            if (hasSideFiles(source)) {
                Files.deleteIfExists(dest);
                runVacuum(driver, source, dest, false);
            }
        }
        checkIntegrity(driver, dest);
    }

    /** Test seam: runs right after an immutable VACUUM, before the side files are looked at again. */
    static volatile java.util.function.Consumer<Path> afterImmutableVacuum = p -> { };

    private static boolean hasSideFiles(Path source) {
        return Files.exists(Path.of(source + "-wal")) || Files.exists(Path.of(source + "-shm"));
    }

    /** Test seam: counts VACUUM runs, so a test can see the copy was redone. */
    static final java.util.concurrent.atomic.AtomicInteger vacuumRuns = new java.util.concurrent.atomic.AtomicInteger();

    private static void runVacuum(Driver driver, Path source, Path dest, boolean immutable) throws SQLException {
        vacuumRuns.incrementAndGet();
        Properties props = new Properties();
        props.setProperty("open_mode", "1");
        String url = immutable
                ? "jdbc:sqlite:" + source.toAbsolutePath().toUri() + "?immutable=1"
                : "jdbc:sqlite:" + source.toAbsolutePath();
        try (Connection c = driver.connect(url, props)) {
            if (c == null) {
                throw new SQLException("the SQLite driver did not accept the database path");
            }
            try (java.sql.Statement st = c.createStatement()) {
                st.execute("VACUUM INTO '" + dest.toAbsolutePath().toString().replace("'", "''") + "'");
            }
        }
    }

    private static void checkIntegrity(Driver driver, Path copy) throws SQLException {
        Properties props = new Properties();
        props.setProperty("open_mode", "1");
        try (Connection c = driver.connect("jdbc:sqlite:" + copy.toAbsolutePath(), props);
             java.sql.Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
            if (!rs.next() || !"ok".equalsIgnoreCase(rs.getString(1))) {
                throw new SQLException("the copy did not pass the integrity check");
            }
        }
    }

    private static Path workDb(Path workDir, Path serverDir) {
        return workDir.resolve(WatchtowerFiles.database(serverDir).getFileName().toString());
    }

    private static void upgradeWorkCopy(Driver driver, Path workCopy, int from) throws SQLException {
        try (Connection rw = driver.connect("jdbc:sqlite:" + workCopy.toAbsolutePath(), new Properties())) {
            SqliteMigrations.upgrade(rw, from, SqliteMigrations.STEPS);
        }
        // the connection is read-only again for the staging read
    }

    private void bindStores(Path stagingServer) {
        Path stagedOps = WatchtowerFiles.opsCache(stagingServer);
        Path stagedState = WatchtowerFiles.state(stagingServer);
        // The world's own storage handle, on the JSON engine kind: the staged files are JSON stores. Every lookup that
        // reaches this server's paths (the report code, the ops reconcile) finds these stores through it.
        StorageHandle opened = StorageHandles.of(serverDir);
        handle = opened;
        Runnable hook = afterHandleForTest;
        if (hook != null) {
            hook.run();
        }
        opened.install(Kind.OPS, new JsonOpsStore(stagedOps, stagedState));
        opened.install(Kind.STATE, new JsonStateStore(stagedState));
        opened.install(Kind.INCIDENTS, new JsonIncidentStore(WatchtowerFiles.incidentsDir(stagingServer)));
        opened.install(Kind.REPORTS, new JsonReportStore(WatchtowerFiles.reportDir(stagingServer)));
        opened.install(Kind.SNAPSHOTS, new JsonSnapshotStore(WatchtowerFiles.root(stagingServer)));
        opened.install(Kind.ROLLUPS, MetricsStores.fileSource(WatchtowerFiles.performanceRollups(stagingServer)));
    }

    /** The one consistent copy of watchtower.db. Nothing opens it. */
    List<Path> dbCopies() {
        return copies;
    }

    /** True when a write on the open connection is refused. For the test that pins the read-only open. */
    boolean connectionRefusesWritesForTest() {
        try (java.sql.Statement st = connection.createStatement()) {
            st.execute("CREATE TABLE write_probe (x)");
            return false;
        } catch (SQLException e) {
            return true;
        }
    }

    /** Closes the storage handle that holds the staged stores, closes the connection and deletes pristine/, work/ and staging. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        StorageHandle owned = handle;
        try {
            if (owned != null) {
                owned.close();
            }
        } finally {
            closeQuietly(connection);
            deleteTree(tempRoot);
        }
    }

    private static Path findModJar(Path cliJarDir, Path modsDir) {
        for (Path dir : Arrays.asList(cliJarDir, modsDir)) {
            if (dir == null || !Files.isDirectory(dir)) {
                continue;
            }
            List<Path> jars;
            try (Stream<Path> s = Files.list(dir)) {
                jars = s.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                        .filter(Files::isRegularFile).sorted().toList();
            } catch (IOException | UncheckedIOException e) {
                continue;
            }
            for (Path jar : jars) {
                try (ZipFile zip = new ZipFile(jar.toFile())) {
                    if (zip.getEntry(SqliteDriverLoader.BIN_RESOURCE) != null) {
                        return jar;
                    }
                } catch (IOException | RuntimeException e) {
                    // not a readable jar: try the next one
                }
            }
        }
        return null;
    }

    private static void closeQuietly(Connection c) {
        if (c == null) {
            return;
        }
        try {
            c.close();
        } catch (SQLException | RuntimeException ignored) {
            // the copy is deleted next
        }
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException ignored) {
                        // a leftover temp file is harmless
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                    try {
                        Files.deleteIfExists(dir);
                    } catch (IOException ignored) {
                        // a leftover temp folder is harmless
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException | RuntimeException ignored) {
            // best effort
        }
    }
}
