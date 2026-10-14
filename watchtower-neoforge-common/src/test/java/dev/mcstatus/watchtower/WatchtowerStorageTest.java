package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.core.storage.SqliteLockFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Marker;
import org.slf4j.event.Level;
import org.slf4j.helpers.LegacyAbstractLogger;
import org.slf4j.helpers.MessageFormatter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WatchtowerStorageTest {

    private static final String FALLBACK = " WatchTower is using the JSON files.";

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        WatchtowerStorage.close();
        WatchtowerStorage.javaFeature = () -> Runtime.version().feature();
        WatchtowerStorage.driverLoaded = null;
    }

    // ---- helpers -----------------------------------------------------------------------------

    record Entry(Level level, String text, Throwable error) {
    }

    static final class RecordingLogger extends LegacyAbstractLogger {
        final List<Entry> entries = new ArrayList<>();

        @Override public boolean isTraceEnabled() { return true; }
        @Override public boolean isDebugEnabled() { return true; }
        @Override public boolean isInfoEnabled() { return true; }
        @Override public boolean isWarnEnabled() { return true; }
        @Override public boolean isErrorEnabled() { return true; }
        @Override public boolean isTraceEnabled(Marker m) { return true; }
        @Override public boolean isDebugEnabled(Marker m) { return true; }
        @Override public boolean isInfoEnabled(Marker m) { return true; }
        @Override public boolean isWarnEnabled(Marker m) { return true; }
        @Override public boolean isErrorEnabled(Marker m) { return true; }

        @Override
        protected String getFullyQualifiedCallerName() {
            return null;
        }

        @Override
        protected void handleNormalizedLoggingCall(Level level, Marker marker, String msg, Object[] args, Throwable t) {
            entries.add(new Entry(level, MessageFormatter.arrayFormat(msg, args).getMessage(), t));
        }
    }

    private static Path nativeDir() {
        return Path.of(System.getProperty("watchtower.test.nativeDir"));
    }

    private static SqliteDriverLoader.ResourceSource realSource() throws Exception {
        byte[] jar = Files.readAllBytes(Path.of(System.getProperty("watchtower.test.sqliteDriverJar")));
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(jar)) {
            hex.append(String.format("%02x", b));
        }
        byte[] props = ("version=3.46.1.3\nsha256=" + hex + "\n").getBytes(StandardCharsets.UTF_8);
        return name -> {
            if (SqliteDriverLoader.BIN_RESOURCE.equals(name)) {
                return new ByteArrayInputStream(jar);
            }
            if (SqliteDriverLoader.PROPERTIES_RESOURCE.equals(name)) {
                return new ByteArrayInputStream(props);
            }
            return null;
        };
    }

    private void conf(String text) throws IOException {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, text, StandardCharsets.UTF_8);
    }

    private Path root() {
        return WatchtowerPaths.watchtowerRoot(server);
    }

    private void assertNothingCreated() {
        assertFalse(Files.exists(root().resolve(WatchtowerFiles.DATABASE_FILENAME)));
        assertFalse(Files.exists(root().resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME)));
        assertFalse(Files.exists(root().resolve(WatchtowerFiles.NATIVE_DIR)));
    }

    private static String readMeta(Path db, String key) throws Exception {
        try (Connection c = SqliteDriverLoader.load(nativeDir(), realSource())
                .connect("jdbc:sqlite:" + db, new Properties());
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT value FROM meta WHERE key = '" + key + "'")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    // ---- JSON path ---------------------------------------------------------------------------

    @Test
    void jsonCasesStaySilentAndCreateNothing() throws Exception {
        String[] confs = {null, "SOMETHING_ELSE=1\n", "STORAGE_ENGINE=\n", "STORAGE_ENGINE=json\n", "STORAGE_ENGINE=JSON\n"};
        for (String text : confs) {
            if (text != null) {
                conf(text);
            }
            RecordingLogger log = new RecordingLogger();
            WatchtowerStorage.open(server, nativeDir(), realSource(), log);
            assertTrue(log.entries.isEmpty(), "no log for " + text + ": " + log.entries);
            assertNull(WatchtowerStorage.engine());
            assertNothingCreated();
        }
    }

    @Test
    void unknownValueWarnsWithTheRawValue() throws Exception {
        for (String raw : new String[] {"postgres", "sqlite # c"}) {
            conf("STORAGE_ENGINE=" + raw + "\n");
            RecordingLogger log = new RecordingLogger();
            WatchtowerStorage.open(server, nativeDir(), realSource(), log);
            assertEquals(1, log.entries.size(), log.entries.toString());
            assertEquals(Level.WARN, log.entries.get(0).level());
            assertEquals("STORAGE_ENGINE=" + raw + " is not recognised." + FALLBACK, log.entries.get(0).text());
            assertNull(WatchtowerStorage.engine());
            assertNothingCreated();
        }
    }

    @Test
    void unreadableConfWarnsOnce() throws Exception {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.write(conf, new byte[] {(byte) 0xFF, (byte) 0xFE, (byte) 0xFD});
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertEquals(1, log.entries.size(), log.entries.toString());
        assertEquals(Level.WARN, log.entries.get(0).level());
        assertEquals("Could not read watchtower.conf for the storage setting." + FALLBACK, log.entries.get(0).text());
        assertNull(WatchtowerStorage.engine());
        assertNothingCreated();
    }

    // ---- SQLite path -------------------------------------------------------------------------

    @Test
    void sqliteOpensLogsAndCleanStopsOnClose() throws Exception {
        conf("STORAGE_ENGINE=SQLITE \n");
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertNotNull(WatchtowerStorage.engine());
        assertEquals(1, log.entries.size(), log.entries.toString());
        assertEquals(Level.INFO, log.entries.get(0).level());
        assertEquals("SQLite storage is being prepared (database opened, schema v1). "
                + "In this version WatchTower still saves its data in the JSON files.", log.entries.get(0).text());
        Path db = root().resolve(WatchtowerFiles.DATABASE_FILENAME);
        WatchtowerStorage.close();
        assertNull(WatchtowerStorage.engine());
        assertEquals("1", readMeta(db, "clean_stop"));
        WatchtowerStorage.close(); // safe when nothing is open
    }

    @Test
    void secondOpenClosesTheFirst() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        var first = WatchtowerStorage.engine();
        assertNotNull(first);
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        assertTrue(first.isClosed());
        assertNotNull(WatchtowerStorage.engine());
        assertFalse(WatchtowerStorage.engine().isClosed());
    }

    @Test
    void missingDriverWarnsAndThrowsNothing() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), name -> null, log);
        assertNull(WatchtowerStorage.engine());
        assertEquals(1, log.entries.size(), log.entries.toString());
        assertEquals(Level.WARN, log.entries.get(0).level());
        assertEquals("SQLite could not start on this system." + FALLBACK, log.entries.get(0).text());
    }

    @Test
    void walLimitThatIsNotANumberFallsBackTo32() throws Exception {
        conf("STORAGE_ENGINE=sqlite\nSTORAGE_SQLITE_WAL_SIZE_LIMIT_MB=abc\n");
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        assertNotNull(WatchtowerStorage.engine());
        try (Statement s = WatchtowerStorage.engine().connection().createStatement();
             ResultSet rs = s.executeQuery("PRAGMA journal_size_limit")) {
            assertTrue(rs.next());
            assertEquals(32L * 1024 * 1024, rs.getLong(1));
        }
    }

    @Test
    void newerDatabaseGetsItsOwnLine() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        Files.createDirectories(root());
        try (Connection c = SqliteDriverLoader.load(nativeDir(), realSource())
                .connect("jdbc:sqlite:" + root().resolve(WatchtowerFiles.DATABASE_FILENAME), new Properties());
             Statement s = c.createStatement()) {
            s.execute("PRAGMA user_version = 99");
        }
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertNull(WatchtowerStorage.engine());
        assertEquals(1, log.entries.size(), log.entries.toString());
        assertEquals("This database was made by a newer WatchTower." + FALLBACK, log.entries.get(0).text());
    }

    // ---- Java 24 notice ----------------------------------------------------------------------

    private static final String JAVA_LINE_25 = "Java 25 prints a warning when SQLite loads. "
            + "Start the server with --enable-native-access=ALL-UNNAMED to silence it.";
    private static final String PREPARED = "SQLite storage is being prepared (database opened, schema v1). "
            + "In this version WatchTower still saves its data in the JSON files.";

    /** First answer is "not loaded yet", every later answer is "loaded": the driver loaded during this open. */
    private static BooleanSupplier loadedDuringOpen() {
        AtomicInteger calls = new AtomicInteger();
        return () -> calls.getAndIncrement() > 0;
    }

    private static List<Entry> javaLines(RecordingLogger log) {
        return log.entries.stream().filter(e -> e.text().contains("native-access")).toList();
    }

    private SqliteLockFile holdLock() throws IOException {
        Files.createDirectories(root());
        SqliteLockFile held = SqliteLockFile.tryAcquire(root().resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME));
        assertNotNull(held);
        return held;
    }

    @Test
    void javaLineIsLoggedBeforeThePreparedLineWhenTheDriverLoadedDuringThisOpen() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        WatchtowerStorage.javaFeature = () -> 25;
        WatchtowerStorage.driverLoaded = loadedDuringOpen();
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertNotNull(WatchtowerStorage.engine());
        List<Entry> hits = javaLines(log);
        assertEquals(1, hits.size(), log.entries.toString());
        assertEquals(Level.INFO, hits.get(0).level());
        assertEquals(JAVA_LINE_25, hits.get(0).text());
        int javaAt = log.entries.indexOf(hits.get(0));
        int preparedAt = -1;
        for (int i = 0; i < log.entries.size(); i++) {
            if (PREPARED.equals(log.entries.get(i).text())) {
                preparedAt = i;
            }
        }
        assertTrue(preparedAt > javaAt, log.entries.toString());
    }

    @Test
    void javaLineIsAbsentWhenTheDriverWasAlreadyLoaded() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        WatchtowerStorage.javaFeature = () -> 25;
        WatchtowerStorage.driverLoaded = () -> true;
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertNotNull(WatchtowerStorage.engine());
        assertTrue(javaLines(log).isEmpty(), log.entries.toString());
    }

    @Test
    void javaLineIsAbsentWhenTheLockIsHeldAndTheDriverWasNeverReached() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        WatchtowerStorage.javaFeature = () -> 25;
        WatchtowerStorage.driverLoaded = () -> false;
        SqliteLockFile held = holdLock();
        RecordingLogger log = new RecordingLogger();
        try {
            WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        } finally {
            held.close();
        }
        assertNull(WatchtowerStorage.engine());
        assertTrue(javaLines(log).isEmpty(), log.entries.toString());
    }

    @Test
    void javaLineIsAbsentOnJava21InEveryCase() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        WatchtowerStorage.javaFeature = () -> 21;

        WatchtowerStorage.driverLoaded = loadedDuringOpen();
        RecordingLogger loadedNow = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), loadedNow);
        assertTrue(javaLines(loadedNow).isEmpty(), loadedNow.entries.toString());
        WatchtowerStorage.close();

        WatchtowerStorage.driverLoaded = () -> true;
        RecordingLogger before = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), before);
        assertTrue(javaLines(before).isEmpty(), before.entries.toString());
        WatchtowerStorage.close();

        WatchtowerStorage.driverLoaded = () -> false;
        SqliteLockFile held = holdLock();
        RecordingLogger locked = new RecordingLogger();
        try {
            WatchtowerStorage.open(server, nativeDir(), realSource(), locked);
        } finally {
            held.close();
        }
        assertTrue(javaLines(locked).isEmpty(), locked.entries.toString());
    }

    // ---- failure lines -----------------------------------------------------------------------

    @Test
    void garbageDatabaseWarnsOnceWithoutAThrowableAndKeepsTheCauseForDebug() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        Files.createDirectories(root());
        byte[] junk = new byte[6000];
        new java.util.Random(42).nextBytes(junk);
        Files.write(root().resolve(WatchtowerFiles.DATABASE_FILENAME), junk);
        WatchtowerStorage.javaFeature = () -> 21;
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertNull(WatchtowerStorage.engine());
        List<Entry> warns = log.entries.stream().filter(e -> e.level() == Level.WARN).toList();
        assertEquals(1, warns.size(), log.entries.toString());
        assertEquals("SQLite could not open the WatchTower database "
                + "(the file is not a SQLite database or could not be read)." + FALLBACK, warns.get(0).text());
        assertNull(warns.get(0).error());
        List<Entry> debugs = log.entries.stream().filter(e -> e.level() == Level.DEBUG).toList();
        assertEquals(1, debugs.size(), log.entries.toString());
        assertEquals("SQLite open failure detail", debugs.get(0).text());
        assertNotNull(debugs.get(0).error());
    }

    @Test
    void lockHeldHasItsOwnLine() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        WatchtowerStorage.javaFeature = () -> 21;
        SqliteLockFile held = holdLock();
        RecordingLogger log = new RecordingLogger();
        try {
            WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        } finally {
            held.close();
        }
        assertNull(WatchtowerStorage.engine());
        assertEquals(1, log.entries.size(), log.entries.toString());
        assertEquals(Level.WARN, log.entries.get(0).level());
        assertEquals("Another program has the WatchTower database open." + FALLBACK, log.entries.get(0).text());
    }

    @Test
    void unknownDatabaseGivesTheOpenFailureLineWithTheEnginesReason() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        Path db = root().resolve(WatchtowerFiles.DATABASE_FILENAME);
        Files.createDirectories(root());
        try (Connection c = SqliteDriverLoader.load(nativeDir(), realSource())
                .connect("jdbc:sqlite:" + db, new Properties());
             Statement s = c.createStatement()) {
            s.execute("CREATE TABLE foreign_t(x)");
        }
        WatchtowerStorage.javaFeature = () -> 21;
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertNull(WatchtowerStorage.engine());
        assertEquals(1, log.entries.size(), log.entries.toString());
        assertEquals(Level.WARN, log.entries.get(0).level());
        assertEquals("SQLite could not open the WatchTower database "
                + "(the file has tables but no WatchTower version)." + FALLBACK, log.entries.get(0).text());
        assertNull(log.entries.get(0).error());
    }

    @Test
    void blankDiskTypePrintsUnknown() {
        assertEquals("unknown", WatchtowerStorage.diskTypeText(null));
        assertEquals("unknown", WatchtowerStorage.diskTypeText(""));
        assertEquals("unknown", WatchtowerStorage.diskTypeText("  "));
        assertEquals("nfs", WatchtowerStorage.diskTypeText("nfs"));
    }
}
