package dev.mcstatus.watchtower;


import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditStore;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.audit.JsonAuditStore;
import dev.mcstatus.watchtower.core.audit.SqliteAuditStore;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.collect.JsonSnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.collect.SqliteSnapshotStore;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.incident.JsonIncidentStore;
import dev.mcstatus.watchtower.core.incident.SqliteIncidentStore;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.live.JsonMetricsStore;
import dev.mcstatus.watchtower.core.live.SqliteMetricsStore;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.ops.SqliteOpsStore;
import dev.mcstatus.watchtower.core.report.JsonReportStore;
import dev.mcstatus.watchtower.core.report.JsonStateStore;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.SqliteReportStore;
import dev.mcstatus.watchtower.core.report.SqliteStateStore;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.core.storage.SqliteLockFile;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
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
import java.util.logging.Handler;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WatchtowerStorageTest {

    private static final String FALLBACK = " WatchTower is using the JSON files.";

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        WatchtowerStorage.close();
        OpsStores.unbindServer(server);
        unbindRecords();
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> Runtime.version().feature());
        WatchtowerStorage.driverLoaded = null;
        WatchtowerStorage.afterOpsBind = null;
        WatchtowerStorage.afterRecordBind = null;
        WatchtowerStorage.beforeBackupStart = null;
        WatchtowerStorage.engineOpenForTest = null;
        WatchtowerStorage.resetHealthForTest();
    }

    private void unbindRecords() {
        StateStores.unbind(WatchtowerFiles.state(server));
        AuditStores.unbind(WatchtowerFiles.auditLog(server));
        IncidentStores.unbind(WatchtowerFiles.incidentsDir(server));
        ReportStores.unbind(WatchtowerFiles.reportDir(server));
        SnapshotStores.unbind(WatchtowerFiles.root(server));
    }

    /**
     * The world's {@code kind} records are the JSON files: the engine kind says JSON (D30) and the slot holds no
     * memory or database store. A JSON world may leave the slot empty; its view then reads the files.
     */
    private void assertJsonStore(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind kind) {
        var handle = WatchtowerStorage.handle(server);
        assertEquals(dev.mcstatus.watchtower.core.storage.StorageHandle.Engine.JSON, handle.engine(), kind.toString());
        assertFalse(handle.current(kind) instanceof dev.mcstatus.watchtower.core.storage.MemoryBacked, kind.toString());
        Object slot = handle.current(kind);
        assertFalse(slot != null && slot.getClass().getSimpleName().startsWith("Sqlite"), kind + " holds a database store");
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
        byte[] jar = SqliteJarBytes.get();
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
        // a missing or blank key is no longer a JSON case: it means SQLite on a new install (14 Dec 2026)
        String[] confs = {"STORAGE_ENGINE=json\n", "STORAGE_ENGINE=JSON\n"};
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

    @Test
    void sqliteOpenBindsOpsStore() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertNotNull(WatchtowerStorage.ops());
        assertSame(WatchtowerStorage.ops(), WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.OPS));
        assertTrue(log.entries.stream().anyMatch(e -> e.text().equals("SQLite stores the ops data.")));
    }

    @Test
    void jsonOpenBindsNothing() throws Exception {
        conf("STORAGE_ENGINE=json\n");
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        assertNull(WatchtowerStorage.ops());
        assertJsonStore(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.OPS);
    }

    @Test
    void saveAfterCloseFailsAndStaysBound() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        var store = WatchtowerStorage.handle(server).ops();
        WatchtowerStorage.close();
        assertNull(WatchtowerStorage.ops());
        assertSame(store, WatchtowerStorage.handle(server).ops());
        assertThrows(IOException.class, () -> store.save(save -> save.document().addProperty("x", 1)));
        assertFalse(Files.exists(WatchtowerFiles.opsCache(server)));
        assertNotNull(store.readDocument());
    }

    @Test
    void failedOpsOpenLeavesNothingBound() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        WatchtowerStorage.afterOpsBind = () -> {
            throw new IllegalStateException("boom");
        };
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        assertNull(WatchtowerStorage.engine());
        assertNull(WatchtowerStorage.ops());
        assertJsonStore(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.OPS);
    }

    // ---- record stores ------------------------------------------------------------------------

    private static final String RECORD_LINE = "SQLite stores state, the audit log, incidents, reports and snapshots.";
    private static final String COULD_NOT_OPEN = "SQLite could not open the WatchTower database";

    private static AuditEvent auditEvent(String detail) {
        return AuditEvent.of("api_write", "ella", "acc_1", AccountRole.OWNER, "POST /api/crashes/scan", detail,
                "10.0.0.4", "ok");
    }

    /** Warnings from the six holders, which log through java.util.logging. */
    private static final class HolderWarnings implements AutoCloseable {
        static final Class<?>[] HOLDERS = {OpsStores.class, StateStores.class, AuditStores.class,
                IncidentStores.class, ReportStores.class, SnapshotStores.class};
        final List<String> lines = new ArrayList<>();
        final Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel() == java.util.logging.Level.WARNING) {
                    synchronized (lines) {
                        lines.add(r.getMessage());
                    }
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };

        HolderWarnings() {
            for (Class<?> c : HOLDERS) {
                java.util.logging.Logger.getLogger(c.getName()).addHandler(handler);
            }
        }

        @Override
        public void close() {
            for (Class<?> c : HOLDERS) {
                java.util.logging.Logger.getLogger(c.getName()).removeHandler(handler);
            }
        }
    }

    @Test
    void sqliteOpenBindsAllFiveAndLogsLines() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertNotNull(WatchtowerStorage.engine());
        List<String> texts = log.entries.stream().map(Entry::text).toList();
        int open = texts.indexOf("SQLite storage is open (schema v3).");
        assertTrue(open >= 0, texts.toString());
        assertEquals(List.of("SQLite stores the ops data.", RECORD_LINE), texts.subList(open + 1, open + 3));
        assertTrue(WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.OPS) instanceof SqliteOpsStore);
        assertTrue(StateStores.at(WatchtowerFiles.state(server)) instanceof SqliteStateStore);
        assertTrue(WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.AUDIT) instanceof SqliteAuditStore);
        assertTrue(WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.INCIDENTS) instanceof SqliteIncidentStore);
        assertTrue(WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.REPORTS) instanceof SqliteReportStore);
        assertTrue(WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.SNAPSHOTS) instanceof SqliteSnapshotStore);
    }

    @Test
    void recordStoreFailureFallsBackToJson() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        WatchtowerStorage.afterRecordBind = () -> {
            throw new IllegalStateException("boom");
        };
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);

        assertNull(WatchtowerStorage.engine());
        assertNull(WatchtowerStorage.ops());
        assertJsonStore(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.OPS);
        assertTrue(StateStores.at(WatchtowerFiles.state(server)) instanceof JsonStateStore);
        assertJsonStore(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.AUDIT);
        assertJsonStore(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.INCIDENTS);
        assertJsonStore(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.REPORTS);
        assertJsonStore(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.SNAPSHOTS);
        List<Entry> warns = log.entries.stream().filter(e -> e.level() == Level.WARN).toList();
        assertEquals(1, warns.size(), log.entries.toString());
        assertTrue(warns.get(0).text().startsWith(COULD_NOT_OPEN), warns.get(0).text());
        assertTrue(warns.get(0).text().endsWith(FALLBACK), warns.get(0).text());
        assertTrue(log.entries.stream().noneMatch(e -> e.text().equals(RECORD_LINE)), log.entries.toString());
        SqliteLockFile lock = SqliteLockFile.tryAcquire(root().resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME));
        assertNotNull(lock, "the failed open let go of the lock");
        lock.close();
    }

    /**
     * R51 T7 I1 (spec Q1): a world that already has a database never goes back to JSON when one of its stores fails
     * to open. It keeps watching from memory and writes no JSON file.
     */
    @Test
    void recordStoreFailureOnAnExistingDatabaseGoesToMemoryNotJson() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        assertNotNull(WatchtowerStorage.engine());
        WatchtowerStorage.close();
        assertTrue(Files.exists(root().resolve(WatchtowerFiles.DATABASE_FILENAME)));

        WatchtowerStorage.afterRecordBind = () -> {
            throw new IllegalStateException("boom");
        };
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);

        assertNull(WatchtowerStorage.engine());
        assertTrue(WatchtowerStorage.degraded());
        var handle = WatchtowerStorage.handle(server);
        assertEquals(dev.mcstatus.watchtower.core.storage.StorageHandle.Engine.MEMORY, handle.engine());
        assertFalse(Files.exists(WatchtowerFiles.state(server)), "no state.json");
        assertFalse(Files.exists(WatchtowerFiles.opsCache(server)), "no ops-cache.json");
        assertFalse(Files.exists(WatchtowerFiles.auditLog(server)), "no audit log file");
        List<Entry> warns = log.entries.stream().filter(e -> e.level() == Level.WARN).toList();
        assertTrue(warns.stream().noneMatch(e -> e.text().endsWith(FALLBACK)), warns.toString());
        assertTrue(warns.stream().anyMatch(e -> e.text().contains("until a restart")), warns.toString());
        SqliteLockFile lock = SqliteLockFile.tryAcquire(root().resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME));
        assertNotNull(lock, "the failed open let go of the lock");
        lock.close();
    }

    /**
     * R65 T10 re-review (T-2): a failed open on a world with a database leaves the closed handle in a non-JSON kind.
     * The failure hook fires after the ops bind, so the failed-open branch has bound slots to let go of. A handle
     * that reports JSON afterwards would let a later reader build a JSON store beside the database.
     */
    @Test
    void failedOpenOnAnExistingDatabaseLeavesTheClosedHandleOffJson() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        assertNotNull(WatchtowerStorage.engine());
        WatchtowerStorage.close();
        assertTrue(Files.exists(root().resolve(WatchtowerFiles.DATABASE_FILENAME)));

        WatchtowerStorage.afterOpsBind = () -> {
            throw new IllegalStateException("boom");
        };
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());

        var json = dev.mcstatus.watchtower.core.storage.StorageHandle.Engine.JSON;
        // The degraded path opens a fresh handle, so the live one is the answer; a closed one, if any, must not say JSON either.
        assertNotEquals(json, WatchtowerStorage.handle(server).engine());
        dev.mcstatus.watchtower.core.storage.StorageHandles.closed(server)
                .ifPresent(closed -> assertNotEquals(json, closed.engine()));
    }

    /**
     * R51 T7 F2: the backup set-up runs after the stores are bound. A throw there on an existing database goes to
     * memory too, never to JSON, and the lock is let go.
     */
    @Test
    void backupStartFailureOnAnExistingDatabaseGoesToMemoryNotJson() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        assertNotNull(WatchtowerStorage.engine());
        WatchtowerStorage.close();
        assertTrue(Files.exists(root().resolve(WatchtowerFiles.DATABASE_FILENAME)));

        WatchtowerStorage.beforeBackupStart = () -> {
            throw new IllegalStateException("backup boom");
        };
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);

        assertNull(WatchtowerStorage.engine());
        assertTrue(WatchtowerStorage.degraded());
        assertEquals(dev.mcstatus.watchtower.core.storage.StorageHandle.Engine.MEMORY,
                WatchtowerStorage.handle(server).engine());
        assertFalse(Files.exists(WatchtowerFiles.state(server)), "no state.json");
        assertFalse(Files.exists(WatchtowerFiles.opsCache(server)), "no ops-cache.json");
        assertFalse(Files.exists(WatchtowerFiles.auditLog(server)), "no audit log file");
        List<Entry> warns = log.entries.stream().filter(e -> e.level() == Level.WARN).toList();
        assertTrue(warns.stream().noneMatch(e -> e.text().endsWith(FALLBACK)), warns.toString());
        assertTrue(warns.stream().anyMatch(e -> e.text().contains("until a restart")), warns.toString());
        SqliteLockFile lock = SqliteLockFile.tryAcquire(root().resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME));
        assertNotNull(lock, "the failed open let go of the lock");
        lock.close();
    }

    @Test
    void recordStoresStayBoundAfterClose() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        StateStore state = StateStores.at(WatchtowerFiles.state(server));
        AuditStore audit = WatchtowerStorage.handle(server).audit();
        var incidents = WatchtowerStorage.handle(server).incidents();
        var reports = WatchtowerStorage.handle(server).reports();
        var snapshots = WatchtowerStorage.handle(server).snapshots();
        assertTrue(state instanceof SqliteStateStore);

        WatchtowerStorage.close();

        JsonObject doc = new JsonObject();
        doc.addProperty("x", 1);
        assertThrows(IOException.class, () -> state.write(doc));
        audit.append(auditEvent("late"));
        assertEquals("late", audit.recent(1).get(0).detail());
        assertSame(state, StateStores.at(WatchtowerFiles.state(server)));
        assertSame(audit, WatchtowerStorage.handle(server).audit());
        assertSame(incidents, WatchtowerStorage.handle(server).incidents());
        assertSame(reports, WatchtowerStorage.handle(server).reports());
        assertSame(snapshots, WatchtowerStorage.handle(server).snapshots());
        assertFalse(Files.exists(WatchtowerFiles.state(server)));
        assertFalse(Files.exists(WatchtowerFiles.auditLog(server)));
        assertFalse(Files.exists(WatchtowerFiles.incidentsDir(server)));
    }

    @Test
    void noJsonAdapterBeforeBind() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        StateManager.updateScheduleState(WatchtowerFiles.state(server), "2026-10-18T06:00", "2026-10-18T06:00:05Z");
        WatchtowerStorage.close();
        // a restart starts a fresh process with nothing bound
        WatchtowerStorage.forgetBindingsForTest();

        WatchtowerScheduler scheduler = new WatchtowerScheduler();
        RecordingLogger log = new RecordingLogger();
        try (HolderWarnings warnings = new HolderWarnings()) {
            WatchtowerBootStorage.openThenLoadSchedule(server, nativeDir(), realSource(), log, scheduler);
            assertNotNull(WatchtowerStorage.engine());
            assertEquals(List.of(), warnings.lines);
        }
        assertEquals("2026-10-18T06:00", scheduler.lastWallClockSlotFired());
        assertFalse(Files.exists(WatchtowerFiles.state(server)));
        assertTrue(log.entries.stream().noneMatch(e -> e.level() == Level.WARN), log.entries.toString());
    }

    @Test
    void retryCounterSurvivesARestartOnSqlite() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        StateManager.updateScheduleState(WatchtowerFiles.state(server), "2026-10-18T06", "2026-10-18T06:00:05Z");
        StateManager.setScheduledRetry(WatchtowerFiles.state(server), "2026-10-18T06", 2);
        WatchtowerStorage.close();
        WatchtowerStorage.forgetBindingsForTest();

        WatchtowerScheduler scheduler = new WatchtowerScheduler();
        WatchtowerBootStorage.openThenLoadSchedule(server, nativeDir(), realSource(), new RecordingLogger(), scheduler);
        assertEquals("2026-10-18T06", scheduler.retrySlot());
        assertEquals(2, scheduler.retryCount());
        assertFalse(Files.exists(WatchtowerFiles.state(server)));
    }

    @Test
    void anOpenThatThrowsLogsTheRulebookSentenceWithTheJsonTail() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        WatchtowerStorage.engineOpenForTest = request -> {
            throw new IllegalStateException("boom");
        };
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertEquals(1, log.entries.stream().filter(e -> e.level() == Level.WARN).count(), log.entries.toString());
        Entry e = log.entries.stream().filter(x -> x.level() == Level.WARN).findFirst().orElseThrow();
        assertEquals("SQLite could not open the WatchTower database (boom). WatchTower is using the JSON files.", e.text());
        assertNotNull(e.error());
    }

    @Test
    void aStoreHandedOutBeforeTheOpenIsReportedAtTheBind() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        try (HolderWarnings warnings = new HolderWarnings()) {
            StateStores.at(WatchtowerFiles.state(server));
            WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
            assertEquals(List.of("A state store was handed out for {0} before SQLite was bound."), warnings.lines);
        }
    }

    @Test
    void jsonModeOpenStillReturnsAtOnce() throws Exception {
        // An existing conf that sets both keys is an upgrade with nothing to announce, so the open stays silent.
        conf("STORAGE_ENGINE=json\nUPDATE_CHECK=false\nMOD_MUTATE_ENABLED=false\n");
        StateManager.updateScheduleState(WatchtowerFiles.state(server), "2026-10-18T06:00", "2026-10-18T06:00:05Z");
        byte[] stateBefore = Files.readAllBytes(WatchtowerFiles.state(server));
        WatchtowerScheduler scheduler = new WatchtowerScheduler();
        RecordingLogger log = new RecordingLogger();

        long start = System.nanoTime();
        WatchtowerBootStorage.openThenLoadSchedule(server, nativeDir(), realSource(), log, scheduler);
        long tookMs = (System.nanoTime() - start) / 1_000_000L;

        assertTrue(tookMs < 2_000, "JSON open took " + tookMs + " ms");
        assertTrue(log.entries.isEmpty(), log.entries.toString());
        assertNull(WatchtowerStorage.engine());
        assertNothingCreated();
        assertEquals("2026-10-18T06:00", scheduler.lastWallClockSlotFired());
        assertJsonStore(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.OPS);
        assertTrue(StateStores.at(WatchtowerFiles.state(server)) instanceof JsonStateStore);
        assertJsonStore(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.AUDIT);
        assertJsonStore(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.INCIDENTS);
        assertJsonStore(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.REPORTS);
        assertJsonStore(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.SNAPSHOTS);
        // The first boot records the internet-use notice flag in the state document and changes nothing else.
        JsonObject before = com.google.gson.JsonParser.parseString(new String(stateBefore, StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonObject after = com.google.gson.JsonParser.parseString(
                Files.readString(WatchtowerFiles.state(server), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject flag = after.getAsJsonObject(dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice.STATE_KEY);
        assertFalse(flag.get("pending").getAsBoolean(), "both keys are set, so nothing is pending");
        after.remove(dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice.STATE_KEY);
        // The one-time TPS_WARN check records that it ran (D10); a conf without the old 19.5 line moved nothing.
        assertFalse(after.getAsJsonObject(TpsWarnMove.STATE_KEY).get("moved").getAsBoolean());
        after.remove(TpsWarnMove.STATE_KEY);
        assertEquals(before, after);
    }

    @Test
    void theUpgradeMarkerWriteOnTheServerThreadDoesNotWarn() throws Exception {
        // R52 boot fix: an upgraded SQLite server saves the marker on the server thread, as a known boot save.
        conf("STORAGE_ENGINE=sqlite\n");
        RecordingLogger log = new RecordingLogger();
        List<java.util.logging.LogRecord> warnings = new ArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord r) {
                if (r.getLevel() == java.util.logging.Level.WARNING) {
                    synchronized (warnings) {
                        warnings.add(r);
                    }
                }
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        java.util.logging.Logger commitLog = java.util.logging.Logger.getLogger(
                dev.mcstatus.watchtower.core.storage.SqliteRecordCommit.class.getName());
        commitLog.addHandler(handler);
        Throwable[] failure = new Throwable[1];
        Thread t = new Thread(() -> {
            dev.mcstatus.watchtower.core.util.ServerThread.bind(Thread.currentThread());
            try {
                WatchtowerBootStorage.openThenLoadSchedule(server, nativeDir(), realSource(), log,
                        new WatchtowerScheduler());
            } catch (Throwable e) {
                failure[0] = e;
            } finally {
                dev.mcstatus.watchtower.core.util.ServerThread.unbind();
            }
        }, "Server thread");
        try {
            t.start();
            t.join(60_000);
        } finally {
            commitLog.removeHandler(handler);
        }
        if (failure[0] != null) {
            throw new AssertionError(failure[0]);
        }
        assertEquals(List.of(), warnings.stream().map(LogRecord::getMessage).toList());
        assertEquals(List.of("update_check", "mod_downloads"),
                dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice.pending(WatchtowerFiles.state(server)));
        assertTrue(log.entries.stream().anyMatch(e -> e.level() == Level.INFO
                && e.text().equals(dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice.logLine(
                        List.of("update_check", "mod_downloads")))), log.entries.toString());
    }

    // ---- SQLite path -------------------------------------------------------------------------

    @Test
    void sqliteOpensLogsAndCleanStopsOnClose() throws Exception {
        conf("STORAGE_ENGINE=SQLITE \n");
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertNotNull(WatchtowerStorage.engine());
        assertEquals(3, log.entries.size(), log.entries.toString());
        assertEquals(Level.INFO, log.entries.get(0).level());
        assertEquals("SQLite storage is open (schema v3).", log.entries.get(0).text());
        assertEquals(Level.INFO, log.entries.get(1).level());
        assertEquals("SQLite stores the ops data.", log.entries.get(1).text());
        assertEquals(Level.INFO, log.entries.get(2).level());
        assertEquals(RECORD_LINE, log.entries.get(2).text());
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
    void preMigrateKeepThatIsNotAValidNumberWarnsAndKeepsThree() throws Exception {
        conf("STORAGE_ENGINE=sqlite\nSTORAGE_PRE_MIGRATE_BACKUPS_KEEP=abc\n");
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertNotNull(WatchtowerStorage.engine());
        assertTrue(log.entries.stream().anyMatch(e -> e.level() == Level.WARN
                && e.text().contains("STORAGE_PRE_MIGRATE_BACKUPS_KEEP") && e.text().contains("keeps the newest 3")),
                log.entries.toString());
    }

    @Test
    void preMigrateKeepOutOfRangeWarnsToo() throws Exception {
        conf("STORAGE_ENGINE=sqlite\nSTORAGE_PRE_MIGRATE_BACKUPS_KEEP=0\n");
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertTrue(log.entries.stream().anyMatch(e -> e.level() == Level.WARN
                && e.text().contains("STORAGE_PRE_MIGRATE_BACKUPS_KEEP")), log.entries.toString());
    }

    @Test
    void preMigrateKeepBlankIsQuiet() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertTrue(log.entries.stream().noneMatch(e -> e.text().contains("STORAGE_PRE_MIGRATE_BACKUPS_KEEP")),
                log.entries.toString());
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
        assertEquals("This database was made by a newer WatchTower. WatchTower did not open it and did not change it."
                + " Update WatchTower to use it. Until then WatchTower keeps watching from memory.",
                log.entries.get(0).text());
    }

    private static final String DEGRADED_TAIL = " WatchTower is still watching, but nothing new is saved until a restart."
            + " To recover, set STORAGE_RECOVERY in watchtower.conf to restore, new or json, then restart.";

    // ---- Java 24 notice ----------------------------------------------------------------------

    private static final String JAVA_LINE_25 = "Java 25 prints a warning when SQLite loads. "
            + "Start the server with --enable-native-access=ALL-UNNAMED to silence it.";
    private static final String PREPARED = "SQLite storage is open (schema v3).";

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
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 25);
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
    void reopeningInJsonModeUnbindsTheEarlierSqliteOpsStore() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        assertNotNull(WatchtowerStorage.ops());
        assertTrue(OpsStores.forServer(server) instanceof dev.mcstatus.watchtower.core.ops.SqliteOpsStore);

        conf("STORAGE_ENGINE=json\n");
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        assertNull(WatchtowerStorage.ops());
        assertFalse(OpsStores.forServer(server) instanceof dev.mcstatus.watchtower.core.ops.SqliteOpsStore);
    }

    @Test
    void javaLineIsAbsentWhenTheDriverWasAlreadyLoaded() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 25);
        WatchtowerStorage.driverLoaded = () -> true;
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertNotNull(WatchtowerStorage.engine());
        assertTrue(javaLines(log).isEmpty(), log.entries.toString());
    }

    @Test
    void javaLineIsAbsentWhenTheLockIsHeldAndTheDriverWasNeverReached() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 25);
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
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);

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
    void orphanWalStaysInMemoryModeWithAPlainSentence() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        Files.createDirectories(root());
        Path wal = root().resolve(WatchtowerFiles.DATABASE_FILENAME + "-wal");
        Files.writeString(wal, "left over");
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        RecordingLogger log = new RecordingLogger();

        WatchtowerStorage.open(server, nativeDir(), realSource(), log);

        assertNull(WatchtowerStorage.engine());
        assertTrue(WatchtowerStorage.degraded());
        assertEquals("Did not open a new database: a watchtower.db-wal or -shm file is here but watchtower.db is"
                + " missing. Move those files away, then restart. WatchTower is still watching, but nothing new is"
                + " saved until a restart.", WatchtowerStorage.health().orElseThrow().detail());
        assertFalse(Files.exists(root().resolve(WatchtowerFiles.DATABASE_FILENAME)));
        assertEquals("left over", Files.readString(wal));
        assertFalse(Files.exists(root().resolve("corrupt-quarantine")), "an orphan side file is not a damaged database");
    }

    @Test
    void garbageDatabaseIsQuarantinedWithOneDamagedLineAndNoThrowable() throws Exception {
        // sprint 28 (spec 4.4 case 3, A11): a file that is not a database counts as damaged, not as a JSON fallback
        conf("STORAGE_ENGINE=sqlite\n");
        Files.createDirectories(root());
        byte[] junk = new byte[6000];
        new java.util.Random(42).nextBytes(junk);
        Files.write(root().resolve(WatchtowerFiles.DATABASE_FILENAME), junk);
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertNull(WatchtowerStorage.engine());
        assertTrue(WatchtowerStorage.degraded());
        assertFalse(Files.exists(root().resolve(WatchtowerFiles.DATABASE_FILENAME)));
        Path folder;
        try (var folders = Files.list(root().resolve("corrupt-quarantine"))) {
            folder = folders.findFirst().orElseThrow();
        }
        assertArrayEquals(junk, Files.readAllBytes(folder.resolve(WatchtowerFiles.DATABASE_FILENAME)));
        assertTrue(Files.readString(folder.resolve("reason.txt"))
                .startsWith("the file is not a SQLite database or could not be read"));
        List<Entry> warns = log.entries.stream().filter(e -> e.level() == Level.WARN).toList();
        assertEquals(1, warns.size(), log.entries.toString());
        assertEquals("The WatchTower database is damaged. It was moved to watchtower/corrupt-quarantine/"
                + folder.getFileName() + ". WatchTower is still watching, but nothing new is saved until a restart."
                + " To recover, set STORAGE_RECOVERY in watchtower.conf to restore, new or json, then restart.",
                warns.get(0).text());
        assertNull(warns.get(0).error());
        // the engine's throwable goes to DEBUG only, so the WARN stays one plain line
        List<Entry> debugs = log.entries.stream()
                .filter(e -> e.level() == Level.DEBUG && "SQLite open failure detail".equals(e.text())).toList();
        assertEquals(1, debugs.size(), log.entries.toString());
        assertNotNull(debugs.get(0).error());
    }

    @Test
    void lockHeldHasItsOwnLine() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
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
        assertEquals("This server already has the world's database open." + FALLBACK,
                log.entries.get(0).text());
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
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        assertNull(WatchtowerStorage.engine());
        assertEquals(1, log.entries.size(), log.entries.toString());
        assertEquals(Level.WARN, log.entries.get(0).level());
        // spec Q1: the database already existed, so the server stays on it in degraded mode, never back on JSON
        assertEquals("SQLite could not open the WatchTower database "
                + "(the file has tables but no WatchTower version)." + DEGRADED_TAIL, log.entries.get(0).text());
        assertNull(log.entries.get(0).error());
    }

    @Test
    void blankDiskTypePrintsUnknown() {
        assertEquals("unknown", WatchtowerStorage.diskTypeText(null));
        assertEquals("unknown", WatchtowerStorage.diskTypeText(""));
        assertEquals("unknown", WatchtowerStorage.diskTypeText("  "));
        assertEquals("nfs", WatchtowerStorage.diskTypeText("nfs"));
    }

    // ---- live charts follow the engine (R39 task 9) -------------------------------------------

    private static final String JSON_CONF = "STORAGE_ENGINE=json" + System.lineSeparator();

    private static void resetSharedMetrics() throws Exception {
        java.lang.reflect.Field f = LiveMetricsService.class.getDeclaredField("metrics");
        f.setAccessible(true);
        f.set(LiveMetricsService.get(), new JsonMetricsStore());
    }

    private static int tpsPoints(LiveMetricsService live) {
        return live.metrics().snapshotForFlush().series().get("tps").size();
    }

    @Test
    void metricsMoveToMemory() throws Exception {
        conf("STORAGE_ENGINE=sqlite" + System.lineSeparator());
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        assertNotNull(WatchtowerStorage.engine());
        LiveMetricsService live = LiveMetricsService.get();
        try {
            live.bindServer(LiveMetricsServiceDegradedTest.stubServer(server));
            assertInstanceOf(SqliteMetricsStore.class, live.metrics());
            JsonObject sample = new JsonObject();
            sample.addProperty("tps", 19.9);
            sample.addProperty("mspt", 12.0);
            live.metrics().appendLive(sample);
            int before = tpsPoints(live);
            assertTrue(before > 0);

            WatchtowerStorage.enterDegraded(StorageHealth.Cause.STOPPED_SAVING, "forced for the test");

            assertInstanceOf(InMemoryMetricsStore.class, live.metrics());
            assertEquals(before, tpsPoints(live));
            live.metrics().appendLive(sample);
            assertEquals(before + 1, tpsPoints(live));
        } finally {
            live.unbindServer();
            LiveHostSampler.stop();
            resetSharedMetrics();
        }
    }

    @Test
    void worldStopReleasesEngineOnce() throws Exception {
        conf("STORAGE_ENGINE=sqlite" + System.lineSeparator());
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        var engine = WatchtowerStorage.engine();
        assertNotNull(engine);
        assertEquals(0, StorageTestHooks.releaseCalls(engine));

        WatchtowerStorage.close();
        assertEquals(1, StorageTestHooks.releaseCalls(engine));
        assertTrue(engine.isClosed());

        WatchtowerStorage.close(); // a second stop finds nothing to release
        assertEquals(1, StorageTestHooks.releaseCalls(engine));
    }

    /** M1: a degraded rebind keeps the engine held. Only the world stop releases it, and only once. */
    @Test
    void degradedRebindDoesNotReleaseEngine() throws Exception {
        conf("STORAGE_ENGINE=sqlite" + System.lineSeparator());
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        var engine = WatchtowerStorage.engine();
        assertNotNull(engine);

        WatchtowerStorage.enterDegraded(StorageHealth.Cause.STOPPED_SAVING, "forced for the test");
        assertEquals(0, StorageTestHooks.releaseCalls(engine), "the rebind must not release the engine");
        assertFalse(engine.isClosed());

        WatchtowerStorage.close();
        assertEquals(1, StorageTestHooks.releaseCalls(engine));
        assertTrue(engine.isClosed());
    }

    @Test
    void secondWorldResetsMetrics() throws Exception {
        conf("STORAGE_ENGINE=sqlite" + System.lineSeparator());
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        assertNotNull(WatchtowerStorage.engine());
        LiveMetricsService live = LiveMetricsService.get();
        try {
            live.bindServer(LiveMetricsServiceDegradedTest.stubServer(server));
            WatchtowerStorage.enterDegraded(StorageHealth.Cause.STOPPED_SAVING, "forced for the test");
            assertInstanceOf(InMemoryMetricsStore.class, live.metrics());
            live.unbindServer();
            LiveHostSampler.stop();

            // a new world opens the engine again; the charts must follow it, not stay on the old memory store
            WatchtowerStorage.close();
            WatchtowerStorage.resetHealthForTest();
            conf(JSON_CONF);
            WatchtowerStorage.open(server, null, name -> null, new RecordingLogger());
            live.bindServer(LiveMetricsServiceDegradedTest.stubServer(server));
            assertInstanceOf(JsonMetricsStore.class, live.metrics());
        } finally {
            live.unbindServer();
            LiveHostSampler.stop();
            resetSharedMetrics();
        }
    }
}
