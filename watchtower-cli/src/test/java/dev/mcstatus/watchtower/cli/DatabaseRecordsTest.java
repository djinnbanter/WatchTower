package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseRecordsTest {

    @TempDir
    Path tmp;

    private Path server;
    private Path cliDir;
    private Path tempBase;
    private DatabaseRecords opened;

    @BeforeAll
    static void warmDriver() throws Exception {
        SqliteTestFixture.warmDriver();
    }

    @AfterEach
    void closeOpened() {
        if (opened != null) {
            opened.close();
        }
    }

    private void layout() throws Exception {
        server = tmp.resolve("server");
        cliDir = tmp.resolve("cli");
        tempBase = tmp.resolve("scratch");
        Files.createDirectories(WatchtowerFiles.root(server));
        Files.createDirectories(server.resolve("mods"));
        Files.createDirectories(cliDir);
        Files.createDirectories(tempBase);
        Files.writeString(WatchtowerFiles.conf(server), "STORAGE_ENGINE=sqlite\n");
    }

    private static String sha256(Path file) throws Exception {
        return SqliteTestFixture.sha256(file);
    }

    private static void fakeModJar(Path dir, boolean withDriver) throws Exception {
        SqliteTestFixture.fakeModJar(dir, withDriver);
    }

    /** Writes a version 2 database in WAL mode with one ops document. The connection is returned open. */
    private static Connection buildDb(Path dbFile) throws Exception {
        return SqliteTestFixture.buildDb(dbFile);
    }

    private void cleanDb() throws Exception {
        buildDb(WatchtowerFiles.database(server)).close();
    }

    private List<Path> originals() {
        Path db = WatchtowerFiles.database(server);
        return Stream.of(db, Path.of(db + "-wal"), Path.of(db + "-shm")).filter(Files::exists).toList();
    }

    private List<String> hashes(List<Path> files) throws Exception {
        List<String> out = new ArrayList<>();
        for (Path p : files) {
            out.add(sha256(p));
        }
        return out;
    }

    private long leftoverTempDirs() throws IOException {
        try (Stream<Path> s = Files.list(tempBase)) {
            return s.count();
        }
    }

    @Test
    void readsDbWithoutTouchingOriginals() throws Exception {
        layout();
        cleanDb();
        fakeModJar(server.resolve("mods"), true);
        List<Path> before = originals();
        assertFalse(before.isEmpty());
        List<String> hashesBefore = hashes(before);

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
        opened = r.records();

        assertNull(r.failureReason(), r.failureReason());
        assertNotNull(r.records());
        assertEquals("from-the-database", OpsStores.forServer(server).readDocument().get("marker").getAsString());
        assertEquals(before, originals());
        assertEquals(hashesBefore, hashes(before));
        assertFalse(Files.exists(WatchtowerFiles.databaseLock(server)));
    }

    @Test
    void walServerKeepsItsFilesAndYieldsCommittedRows() throws Exception {
        layout();
        fakeModJar(server.resolve("mods"), true);
        try (Connection live = buildDb(WatchtowerFiles.database(server))) {
            Path db = WatchtowerFiles.database(server);
            assertTrue(Files.exists(Path.of(db + "-wal")), "test needs a live -wal");
            assertTrue(Files.exists(Path.of(db + "-shm")), "test needs a live -shm");
            List<Path> before = originals();
            List<String> hashesBefore = hashes(before);

            DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
            opened = r.records();

            assertNull(r.failureReason(), r.failureReason());
            assertEquals("from-the-database", OpsStores.forServer(server).readDocument().get("marker").getAsString());
            assertEquals(1, r.records().dbCopies().size());
            // the -shm is SQLite's shared index: any reader of a live database rewrites it, so only the data files count
            assertEquals(hashesBefore.subList(0, 2), hashes(before).subList(0, 2));
            assertFalse(Files.exists(WatchtowerFiles.databaseLock(server)));
        }
    }

    @Test
    void cliCopyUsesVacuumInto() throws Exception {
        layout();
        fakeModJar(server.resolve("mods"), true);
        Path db = WatchtowerFiles.database(server);
        try (Connection live = buildDb(db)) {
            assertTrue(Files.exists(Path.of(db + "-wal")), "test needs a live -wal");
            // a write that only the -wal holds: a raw copy of the main file alone would miss it
            try (Statement st = live.createStatement()) {
                st.execute("CREATE TABLE copy_probe (x)");
                st.execute("INSERT INTO copy_probe VALUES ('committed-in-wal')");
            }

            DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
            opened = r.records();

            assertNull(r.failureReason(), r.failureReason());
            List<Path> copies = r.records().dbCopies();
            assertEquals(1, copies.size(), copies.toString());
            Path copy = copies.get(0);
            assertEquals("watchtower.db", copy.getFileName().toString());
            try (Stream<Path> siblings = Files.list(copy.getParent())) {
                assertEquals(List.of("watchtower.db"), siblings.map(p -> p.getFileName().toString()).toList(),
                        "no -wal or -shm may be copied");
            }
            try (Connection c = SqliteTestFixture.driver().connect("jdbc:sqlite:" + copy.toAbsolutePath(),
                    new java.util.Properties());
                 Statement st = c.createStatement()) {
                try (var rs = st.executeQuery("PRAGMA integrity_check")) {
                    assertTrue(rs.next());
                    assertEquals("ok", rs.getString(1));
                }
                try (var rs = st.executeQuery("SELECT x FROM copy_probe")) {
                    assertTrue(rs.next(), "the copy holds the row that only the -wal had");
                    assertEquals("committed-in-wal", rs.getString(1));
                }
                try (var rs = st.executeQuery("SELECT sqlite_version()")) {
                    rs.next();
                    System.out.println("SQLITE_VERSION=" + rs.getString(1));
                }
            }
        }
    }

    @Test
    void onlyDbFileStillReads() throws Exception {
        layout();
        cleanDb();
        Path db = WatchtowerFiles.database(server);
        assertFalse(Files.exists(Path.of(db + "-wal")));
        assertFalse(Files.exists(Path.of(db + "-shm")));
        fakeModJar(server.resolve("mods"), true);
        byte[] before = Files.readAllBytes(db);

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
        opened = r.records();

        assertNull(r.failureReason(), r.failureReason());
        assertArrayEquals(before, Files.readAllBytes(db), "the original database is byte-identical");
        assertFalse(Files.exists(Path.of(db + "-wal")), "no -wal appeared");
        assertFalse(Files.exists(Path.of(db + "-shm")), "no -shm appeared");
        assertEquals(1, r.records().dbCopies().size());
        assertEquals("from-the-database", OpsStores.forServer(server).readDocument().get("marker").getAsString());
    }

    @Test
    void sideFileThatAppearsLateRedoesTheCopy() throws Exception {
        layout();
        cleanDb();
        Path db = WatchtowerFiles.database(server);
        fakeModJar(server.resolve("mods"), true);
        int runsBefore = DatabaseRecords.vacuumRuns.get();
        DatabaseRecords.afterImmutableVacuum = src -> {
            try {
                Files.createFile(Path.of(src + "-wal"));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
        try {
            DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
            opened = r.records();

            assertNull(r.failureReason(), r.failureReason());
            assertEquals(2, DatabaseRecords.vacuumRuns.get() - runsBefore, "the copy was redone without immutable");
            assertEquals("from-the-database", OpsStores.forServer(server).readDocument().get("marker").getAsString());
        } finally {
            DatabaseRecords.afterImmutableVacuum = p -> { };
        }
    }

    @Test
    void foundInServerModsWhenCliElsewhere() throws Exception {
        layout();
        cleanDb();
        fakeModJar(server.resolve("mods"), true);
        try (Stream<Path> s = Files.list(cliDir)) {
            assertEquals(0, s.count());
        }

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
        opened = r.records();

        assertNull(r.failureReason(), r.failureReason());
        assertNotNull(r.records());
    }

    @Test
    void foundBesideTheCliJar() throws Exception {
        layout();
        cleanDb();
        fakeModJar(cliDir, true);

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
        opened = r.records();

        assertNull(r.failureReason(), r.failureReason());
    }

    @Test
    void pristineCopiesMatchOriginals() throws Exception {
        layout();
        fakeModJar(server.resolve("mods"), true);
        try (Connection live = buildDb(WatchtowerFiles.database(server))) {
            List<Path> before = originals();
            List<String> hashesBefore = hashes(before);
            DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
            opened = r.records();
            assertNull(r.failureReason(), r.failureReason());

            // the copy is one VACUUM INTO file, so it is no longer byte for byte the server's main file
            List<Path> copies = r.records().dbCopies();
            assertEquals(1, copies.size());
            assertEquals(WatchtowerFiles.database(server).getFileName().toString(),
                    copies.get(0).getFileName().toString());
            assertEquals("pristine", copies.get(0).getParent().getFileName().toString());
            // the -shm is SQLite's shared index: any reader of a live database rewrites it, so only the data files count
            assertEquals(hashesBefore.subList(0, 2), hashes(before).subList(0, 2),
                    "the server's own database and -wal are not changed");
        }
    }

    @Test
    void noModJarFails() throws Exception {
        layout();
        cleanDb();

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);

        assertNull(r.records());
        assertEquals("no WatchTower mod jar with the database driver was found", r.failureReason());
        assertEquals(0, leftoverTempDirs());
    }

    @Test
    void jarWithoutDriverFails() throws Exception {
        layout();
        cleanDb();
        fakeModJar(server.resolve("mods"), false);

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);

        assertNull(r.records());
        assertEquals("no WatchTower mod jar with the database driver was found", r.failureReason());
        assertEquals(0, leftoverTempDirs());
    }

    @Test
    void corruptDbFails() throws Exception {
        layout();
        fakeModJar(server.resolve("mods"), true);
        Files.writeString(WatchtowerFiles.database(server),
                "this is not a database file at all, just text".repeat(50));

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);

        assertNull(r.records());
        assertNotNull(r.failureReason());
        assertFalse(r.failureReason().isBlank());
        assertFalse(r.failureReason().contains("Exception"));
        assertEquals(0, leftoverTempDirs());
    }

    @Test
    void missingDbFails() throws Exception {
        layout();
        fakeModJar(server.resolve("mods"), true);

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);

        assertNull(r.records());
        assertNotNull(r.failureReason());
        assertEquals(0, leftoverTempDirs());
    }

    @Test
    void otherVersionFails() throws Exception {
        layout();
        fakeModJar(server.resolve("mods"), true);
        try (Connection c = buildDb(WatchtowerFiles.database(server)); Statement st = c.createStatement()) {
            st.execute("PRAGMA user_version=99");
        }

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);

        assertNull(r.records());
        assertEquals("the database was made by a different WatchTower version", r.failureReason());
        assertEquals(0, leftoverTempDirs());
    }

    private static boolean hasRollupColumn(Path dbFile) throws Exception {
        java.util.Properties props = new java.util.Properties();
        props.setProperty("open_mode", "1");
        try (Connection c = SqliteTestFixture.driver().connect("jdbc:sqlite:" + dbFile.toAbsolutePath(), props);
             Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery("PRAGMA table_info(rollups)")) {
            while (rs.next()) {
                if ("heap_after_gc_pct_avg".equals(rs.getString("name"))) {
                    return true;
                }
            }
            return false;
        }
    }

    private static int versionOf(Path dbFile) throws Exception {
        java.util.Properties props = new java.util.Properties();
        props.setProperty("open_mode", "1");
        try (Connection c = SqliteTestFixture.driver().connect("jdbc:sqlite:" + dbFile.toAbsolutePath(), props);
             Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            return rs.getInt(1);
        }
    }

    /** Hash of pristine/watchtower.db taken right after the copy is made, before anything opens it. */
    private String pristineHashAtCopy;

    private void shippedOlderFileIsUpgradedOnTheWorkCopyOnly(int version) throws Exception {
        layout();
        fakeModJar(server.resolve("mods"), true);
        try (Connection c = SqliteTestFixture.buildOlderDb(WatchtowerFiles.database(server), version);
             Statement st = c.createStatement()) {
            st.execute("ALTER TABLE rollups DROP COLUMN heap_after_gc_pct_avg");
        }
        List<Path> before = originals();
        List<String> hashesBefore = hashes(before);
        pristineHashAtCopy = null;
        DatabaseRecords.afterImmutableVacuum = source -> {
            try (Stream<Path> dirs = Files.list(tempBase)) {
                Path pristineFile = dirs.findFirst().orElseThrow().resolve("pristine")
                        .resolve(source.getFileName());
                pristineHashAtCopy = sha256(pristineFile);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        DatabaseRecords.Result r;
        try {
            r = DatabaseRecords.open(server, cliDir, tempBase);
        } finally {
            DatabaseRecords.afterImmutableVacuum = p -> { };
        }
        opened = r.records();

        assertNull(r.failureReason(), r.failureReason());
        assertNotNull(pristineHashAtCopy, "the copy was made without side files, so the hook ran");
        Path pristine = opened.dbCopies().get(0);
        Path work = pristine.getParent().resolveSibling("work").resolve(pristine.getFileName());
        assertEquals(3, versionOf(work), "the work copy was brought up to date");
        assertTrue(hasRollupColumn(work));
        assertEquals(version, versionOf(pristine), "the pristine copy is as the server left it");
        assertFalse(hasRollupColumn(pristine));
        assertEquals(pristineHashAtCopy, sha256(pristine), "pristine is byte-identical to the moment it was copied");
        assertEquals("from-the-database", OpsStores.forServer(server).readDocument().get("marker").getAsString());
        assertEquals(before, originals());
        assertEquals(hashesBefore, hashes(before), "the server's files are byte-identical");
    }

    /** R51 T3d: a version 1 file as it shipped (no v3 rollups column) is upgraded on work/ only. */
    @Test
    void shippedVersionOneIsUpgradedOnTheWorkCopyOnly() throws Exception {
        shippedOlderFileIsUpgradedOnTheWorkCopyOnly(1);
    }

    @Test
    void shippedVersionTwoIsUpgradedOnTheWorkCopyOnly() throws Exception {
        shippedOlderFileIsUpgradedOnTheWorkCopyOnly(2);
    }

    @Test
    void versionZeroAndNegativeVersionsAreRefused() throws Exception {
        for (int bad : new int[] {0, -5}) {
            layout();
            fakeModJar(server.resolve("mods"), true);
            try (Connection c = buildDb(WatchtowerFiles.database(server)); Statement st = c.createStatement()) {
                st.execute("PRAGMA user_version=" + bad);
            }

            DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);

            assertNull(r.records(), "version " + bad);
            assertEquals(DatabaseRecords.OTHER_VERSION, r.failureReason(), "version " + bad);
            assertEquals(0, leftoverTempDirs());
            for (String f : new String[] {"watchtower.db", "watchtower.db-wal", "watchtower.db-shm"}) {
                Files.deleteIfExists(WatchtowerFiles.root(server).resolve(f));
            }
        }
    }

    @Test
    void freshLockSetsRunning() throws Exception {
        layout();
        cleanDb();
        fakeModJar(server.resolve("mods"), true);
        Files.writeString(WatchtowerFiles.databaseLock(server),
                "pid=1 boot=abcd beat=" + System.currentTimeMillis());

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
        opened = r.records();

        assertNull(r.failureReason(), r.failureReason());
        assertTrue(r.serverLooksRunning());
    }

    @Test
    void noLockMeansNotRunning() throws Exception {
        layout();
        cleanDb();
        fakeModJar(server.resolve("mods"), true);

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
        opened = r.records();

        assertFalse(r.serverLooksRunning());
        assertFalse(Files.exists(WatchtowerFiles.databaseLock(server)));
    }

    @Test
    void failureStillReportsRunning() throws Exception {
        layout();
        cleanDb();
        Files.writeString(WatchtowerFiles.databaseLock(server),
                "pid=1 boot=abcd beat=" + System.currentTimeMillis());

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);

        assertNull(r.records());
        assertTrue(r.serverLooksRunning());
    }

    @Test
    void workCopyIsReadOnly() throws Exception {
        layout();
        cleanDb();
        fakeModJar(server.resolve("mods"), true);

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
        opened = r.records();

        assertNull(r.failureReason(), r.failureReason());
        assertTrue(r.records().connectionRefusesWritesForTest());
    }

    @Test
    void closeUnbindsAndDeletes() throws Exception {
        layout();
        cleanDb();
        fakeModJar(server.resolve("mods"), true);
        Path statePath = WatchtowerFiles.state(server);

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
        assertNull(r.failureReason(), r.failureReason());
        List<Path> copies = r.records().dbCopies();
        assertTrue(leftoverTempDirs() > 0);

        r.records().close();

        assertEquals(0, leftoverTempDirs());
        for (Path p : copies) {
            assertFalse(Files.exists(p));
        }
        assertEquals("dev.mcstatus.watchtower.core.report.JsonStateStore",
                StateStores.at(statePath).getClass().getName());
        assertFalse(Files.exists(WatchtowerFiles.opsCache(server)));
        r.records().close();
    }

    @Test
    void dbAndWalWithoutShmNeverThrowsAndCleansUp() throws Exception {
        layout();
        fakeModJar(server.resolve("mods"), true);
        Path scratchDb = tmp.resolve("scratch-live").resolve("watchtower.db");
        Files.createDirectories(scratchDb.getParent());
        try (Connection live = buildDb(scratchDb)) {
            Path wal = Path.of(scratchDb + "-wal");
            assertTrue(Files.exists(wal), "test needs a live -wal");
            Files.copy(scratchDb, WatchtowerFiles.database(server));
            Files.copy(wal, Path.of(WatchtowerFiles.database(server) + "-wal"));
        }
        assertFalse(Files.exists(Path.of(WatchtowerFiles.database(server) + "-shm")));

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
        opened = r.records();

        assertNull(r.failureReason(), r.failureReason());
        assertNotNull(r.records());
        assertEquals(1, r.records().dbCopies().size());
        assertEquals("from-the-database", OpsStores.forServer(server).readDocument().get("marker").getAsString());
        r.records().close();
        assertEquals(0, leftoverTempDirs());
    }

    /** R51 T5e-1: the staged records live in the world's storage handle, on the JSON engine kind (D30). */
    @Test
    void theStagedRecordsLiveInTheStorageHandleOnTheJsonEngine() throws Exception {
        layout();
        cleanDb();
        fakeModJar(server.resolve("mods"), true);

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
        opened = r.records();

        assertNull(r.failureReason(), r.failureReason());
        StorageHandle handle = StorageHandles.find(server).orElseThrow(
                () -> new AssertionError("no storage handle was opened for the world"));
        assertEquals(StorageHandle.Engine.JSON, handle.engine(), "the staged files are JSON stores");
        for (Kind kind : List.of(Kind.OPS, Kind.STATE, Kind.INCIDENTS, Kind.REPORTS, Kind.SNAPSHOTS, Kind.ROLLUPS)) {
            assertTrue(handle.isBound(kind), kind + " slot is not bound");
        }
        assertFalse(handle.isBound(Kind.AUDIT), "the CLI never binds the audit log");
        assertEquals("from-the-database", handle.ops().readDocument().get("marker").getAsString());
        assertEquals("from-the-database", OpsStores.forServer(server).readDocument().get("marker").getAsString());
    }

    @Test
    void closeClosesTheStorageHandleAndLeavesNoOpenOne() throws Exception {
        layout();
        cleanDb();
        fakeModJar(server.resolve("mods"), true);

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
        assertNull(r.failureReason(), r.failureReason());
        StorageHandle handle = StorageHandles.find(server).orElseThrow(
                () -> new AssertionError("no storage handle was opened for the world"));

        r.records().close();

        assertTrue(handle.isClosed());
        assertTrue(StorageHandles.find(server).isEmpty(), "close must not leave an open handle");
        r.records().close();
    }

    @Test
    void aFailedOpenLeavesNoHandleBehind() throws Exception {
        layout();
        cleanDb();
        // no mod jar: the open fails before any store is staged

        DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);

        assertNull(r.records());
        assertTrue(StorageHandles.find(server).isEmpty());
    }

    /** A bind that fails must leave the world as it was: the report code reads the disk files and honours switches. */
    @Test
    void aFailedBindLeavesTheDiskFilesAndRuleSwitchesInForce() throws Exception {
        layout();
        cleanDb();
        fakeModJar(server.resolve("mods"), true);
        Path state = WatchtowerFiles.state(server);
        Files.writeString(state, "{\"rulebook_switches\":{\"" + InstalledRulebook.RULE_ID + "\":false},\"marker\":\"disk\"}");
        InstalledRulebook.install(server, InstalledRulebook.newKeys(), false);
        InstalledRulebook.useOfficial(server);
        DatabaseRecords.afterHandleForTest = () -> {
            throw new IllegalStateException("bind failed for the test");
        };
        try {
            DatabaseRecords.Result r = DatabaseRecords.open(server, cliDir, tempBase);
            assertNull(r.records());
            assertEquals(DatabaseRecords.NOT_STAGED, r.failureReason());
        } finally {
            DatabaseRecords.afterHandleForTest = null;
        }

        assertEquals("disk", dev.mcstatus.watchtower.core.storage.StorageHandles.stateView(state).read()
                .get("marker").getAsString(), "the state lookup must fall back to the disk file");
        assertTrue(dev.mcstatus.watchtower.core.storage.StorageHandles
                .opsStore(WatchtowerFiles.opsCache(server), state) != null);
        assertEquals(0, leftoverTempDirs());
    }
}
