package dev.mcstatus.watchtower;


import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.WatchtowerStorageTest.Entry;
import dev.mcstatus.watchtower.WatchtowerStorageTest.RecordingLogger;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.audit.InMemoryAuditStore;
import dev.mcstatus.watchtower.core.audit.JsonAuditStore;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.AuthKeyStore;
import dev.mcstatus.watchtower.core.auth.DashboardAuthStore;
import dev.mcstatus.watchtower.core.collect.InMemorySnapshotStore;
import dev.mcstatus.watchtower.core.collect.JsonSnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.incident.InMemoryIncidentStore;
import dev.mcstatus.watchtower.core.incident.JsonIncidentStore;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.live.JsonMetricsStore;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.ops.SqliteOpsStore;
import dev.mcstatus.watchtower.core.report.InMemoryReportStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.JsonReportStore;
import dev.mcstatus.watchtower.core.report.JsonStateStore;
import dev.mcstatus.watchtower.core.report.ReportKind;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.core.storage.SqliteStartException;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
import dev.mcstatus.watchtower.core.storage.StorageOpenResult;
import dev.mcstatus.watchtower.core.storage.StorageStoppedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.event.Level;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteDegradedModeTest {

    private static final String RECOVER = " To recover, set STORAGE_RECOVERY in watchtower.conf to restore, new or json,"
            + " then restart.";

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        WatchtowerStorage.close();
        WatchtowerStorage.forgetBindingsForTest();
        OpsStores.unbindServer(server);
        StateStores.unbind(WatchtowerFiles.state(server));
        AuditStores.unbind(WatchtowerFiles.auditLog(server));
        IncidentStores.unbind(WatchtowerFiles.incidentsDir(server));
        ReportStores.unbind(WatchtowerFiles.reportDir(server));
        SnapshotStores.unbind(WatchtowerFiles.root(server));
        WatchtowerStorage.resetHealthForTest();
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> Runtime.version().feature());
        WatchtowerStorage.driverLoaded = null;
        WatchtowerStorage.engineOpenForTest = null;
        WatchtowerStorage.beforeCopyForTest = null;
        StorageQuarantine.mover = StorageQuarantine.DEFAULT_MOVER;
    }

    // ---- helpers -----------------------------------------------------------------------------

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

    private Path db() {
        return WatchtowerFiles.database(server);
    }

    private Path quarantineRoot() {
        return WatchtowerFiles.root(server).resolve("corrupt-quarantine");
    }

    private RecordingLogger openSqlite() throws Exception {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "STORAGE_ENGINE=sqlite\n", StandardCharsets.UTF_8);
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        return log;
    }

    private SqliteWriter writer() {
        assertNotNull(WatchtowerStorage.engine(), "SQLite is open");
        return WatchtowerStorage.engine().writer();
    }

    /** A real database, closed, with its first page header overwritten. */
    private void corruptDatabase() throws Exception {
        openSqlite();
        assertNotNull(WatchtowerStorage.engine());
        OpsStores.forServer(server).save(s -> s.document().addProperty("before", 1));
        WatchtowerStorage.close();
        WatchtowerStorage.forgetBindingsForTest();
        byte[] junk = new byte[100];
        Arrays.fill(junk, (byte) 'x');
        try (FileChannel ch = FileChannel.open(db(), StandardOpenOption.WRITE)) {
            ch.write(ByteBuffer.wrap(junk), 0);
        }
    }

    private List<Path> quarantineFolders() throws IOException {
        if (!Files.isDirectory(quarantineRoot())) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(quarantineRoot())) {
            return s.filter(Files::isDirectory).sorted().toList();
        }
    }

    private static List<String> warns(RecordingLogger log) {
        return log.entries.stream().filter(e -> e.level() == Level.WARN).map(Entry::text).toList();
    }

    private static StorageHealth.Snapshot health() {
        return WatchtowerStorage.health().orElseThrow();
    }

    /** Spec 4.11: no DB-owned JSON path exists anywhere under the server folder (the quarantine is not looked in). */
    static void assertNoDbOwnedJson(Path server) throws IOException {
        Path quarantine = WatchtowerFiles.root(server).resolve("corrupt-quarantine");
        List<String> exact = List.of(
                WatchtowerFiles.OPS_CACHE_FILENAME,
                WatchtowerFiles.state(server).getFileName().toString(),
                WatchtowerFiles.SNAPSHOT_FILENAME,
                WatchtowerFiles.platform(server).getFileName().toString(),
                WatchtowerFiles.PERFORMANCE_ROLLUPS_FILENAME);
        List<String> found = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(server)) {
            walk.filter(p -> !p.equals(server) && !p.startsWith(quarantine)).forEach(p -> {
                String name = p.getFileName().toString();
                boolean hit = exact.contains(name)
                        || name.startsWith("audit-log")
                        || name.startsWith("live-history")
                        || name.contains("facts")
                        || name.startsWith(WatchtowerFiles.BRIEF_PREFIX)
                        || (name.equals(WatchtowerFiles.INCIDENTS_DIR) && Files.isDirectory(p));
                if (hit) {
                    found.add(server.relativize(p).toString());
                }
            });
        }
        assertTrue(found.isEmpty(), "DB-owned JSON written while degraded: " + found);
    }

    private static JsonObject incident(String id) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("kind", "lag");
        o.addProperty("at", "2026-10-19T14:00:00Z");
        return o;
    }

    private static AuditEvent auditEvent(String event) {
        return AuditEvent.of(event, "ella", "acc_1", AccountRole.OWNER, "POST /api/crashes/review", null,
                "10.0.0.4", AuditEvent.OK);
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    // ---- boot --------------------------------------------------------------------------------

    @Test
    void corruptFileIsQuarantined() throws Exception {
        corruptDatabase();

        RecordingLogger log = openSqlite();

        assertNull(WatchtowerStorage.engine());
        assertFalse(Files.exists(db()), "the damaged file was moved out of the server folder");
        List<Path> folders = quarantineFolders();
        assertEquals(1, folders.size(), folders.toString());
        assertTrue(Files.exists(folders.get(0).resolve("watchtower.db")));
        assertTrue(WatchtowerStorage.degraded());
        assertEquals(StorageHealth.Cause.DAMAGED, health().cause());
        String folder = folders.get(0).getFileName().toString();
        assertEquals(List.of("The WatchTower database is damaged. It was moved to watchtower/corrupt-quarantine/"
                + folder + ". WatchTower is still watching, but nothing new is saved until a restart." + RECOVER),
                warns(log));
        assertInstanceOf(InMemoryOpsStore.class, OpsStores.forServer(server));
    }

    @Test
    void nothingDbOwnedIsWrittenToJson() throws Exception {
        corruptDatabase();
        openSqlite();
        assertTrue(WatchtowerStorage.degraded());

        OpsStore ops = OpsStores.forServer(server);
        assertInstanceOf(InMemoryOpsStore.class, ops);
        ops.save(s -> {
            s.bumpSeq();
            s.document().addProperty("x", 1);
        });
        JsonObject state = new JsonObject();
        state.addProperty("last_scan", "2026-10-19T14:05:00Z");
        assertInstanceOf(InMemoryStateStore.class, StateStores.at(WatchtowerFiles.state(server)));
        StateStores.at(WatchtowerFiles.state(server)).write(state);
        assertInstanceOf(InMemoryAuditStore.class, WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.AUDIT));
        WatchtowerStorage.handle(server).audit().append(auditEvent("api_write"));
        assertInstanceOf(InMemoryIncidentStore.class, WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.INCIDENTS));
        WatchtowerStorage.handle(server).incidents().write(incident("inc-1"), 50);
        assertInstanceOf(InMemoryReportStore.class, WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.REPORTS));
        WatchtowerStorage.handle(server).reports().save(ReportKind.REPORT, "20261019-140500", "{\"ok\":true}", "brief");
        assertInstanceOf(InMemorySnapshotStore.class, WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.SNAPSHOTS));
        WatchtowerStorage.handle(server).snapshots().write("snapshot", "{\"tps\":20}");
        WatchtowerStorage.handle(server).snapshots().write("platform", "{\"os\":\"linux\"}");

        LiveMetricsService live = new LiveMetricsService(new JsonMetricsStore());
        try {
            live.bindServer(LiveMetricsServiceDegradedTest.stubServer(server));
            assertInstanceOf(InMemoryMetricsStore.class, live.metrics());
            JsonObject sample = new JsonObject();
            sample.addProperty("tps", 19.9);
            sample.addProperty("mspt", 12.0);
            live.metrics().appendLive(sample);
            live.metrics().flushLive();
            live.metrics().writeLiveSnapshot();
            live.metrics().flushRollups();
        } finally {
            live.unbindServer();
            LiveHostSampler.stop();
        }

        assertNoDbOwnedJson(server);
    }

    @Test
    void loginWorksWhileQuarantined() throws Exception {
        DashboardAuthStore before = new DashboardAuthStore(WatchtowerFiles.dashboardAuth(server),
                new AuthKeyStore(WatchtowerFiles.authKey(server)));
        String firstPassword = before.ensureDefaultAccount().password();
        String ownerId = before.ownerAccount().id;
        corruptDatabase();
        openSqlite();
        assertTrue(WatchtowerStorage.degraded());

        DashboardAuthStore after = new DashboardAuthStore(WatchtowerFiles.dashboardAuth(server),
                new AuthKeyStore(WatchtowerFiles.authKey(server)));
        assertTrue(after.verifyPassword(ownerId, firstPassword.toCharArray()));
        DashboardAuthServices.init(LiveMetricsServiceDegradedTest.stubServer(server));
        try {
            DashboardAudit.recordAnonymous("login_ok", "watchtower", null, "127.0.0.1", AuditEvent.OK);
        } finally {
            DashboardAuthServices.shutdown();
        }

        List<AuditEvent> recent = AuditStores.at(WatchtowerFiles.auditLog(server)).recent(1);
        assertEquals(1, recent.size());
        assertEquals("login_ok", recent.get(0).event());
        assertNoDbOwnedJson(server);
    }

    @Test
    void reviewWhileDegradedIsHeldInMemoryWithAuditEntry() throws Exception {
        corruptDatabase();
        openSqlite();
        assertTrue(WatchtowerStorage.degraded());

        OpsStores.forServer(server).save(s -> {
            JsonObject review = new JsonObject();
            review.addProperty("reviewed", true);
            review.addProperty("reviewed_by", "ella");
            JsonObject reviews = new JsonObject();
            reviews.add("crash-2026-10-19_13.55.02-server.txt", review);
            s.document().add("crash_reviews", reviews);
        });
        AuditStores.at(WatchtowerFiles.auditLog(server)).append(auditEvent("crash_reviewed"));

        JsonObject doc = OpsStores.forServer(server).readDocument();
        assertTrue(doc.getAsJsonObject("crash_reviews")
                .getAsJsonObject("crash-2026-10-19_13.55.02-server.txt").get("reviewed").getAsBoolean());
        assertEquals("crash_reviewed", AuditStores.at(WatchtowerFiles.auditLog(server)).recent(1).get(0).event());
        assertNoDbOwnedJson(server);
    }

    @Test
    void pendingQuarantineKeepsDegradedOnNextBoot() throws Exception {
        corruptDatabase();
        openSqlite();
        assertTrue(WatchtowerStorage.degraded());
        Path folder = quarantineFolders().get(0);
        String reason = Files.readString(folder.resolve("reason.txt")).strip();
        Instant since = Instant.parse(reason.substring(reason.lastIndexOf(' ') + 1));
        WatchtowerStorage.close();

        RecordingLogger log = openSqlite();

        assertTrue(WatchtowerStorage.degraded());
        assertEquals(StorageHealth.Cause.DAMAGED, health().cause());
        assertEquals(since, health().since());
        assertNull(WatchtowerStorage.engine());
        assertFalse(Files.exists(db()), "no new database is created while a quarantine is pending");
        assertEquals(1, quarantineFolders().size());
        assertEquals(List.of("A damaged WatchTower database is waiting in watchtower/corrupt-quarantine/"
                + folder.getFileName() + ". WatchTower is still watching, but nothing new is saved." + RECOVER),
                warns(log));
        assertInstanceOf(InMemoryOpsStore.class, OpsStores.forServer(server));
    }

    @Test
    void checkCouldNotRunLeavesFileInPlace() throws Exception {
        openSqlite();
        WatchtowerStorage.close();
        WatchtowerStorage.forgetBindingsForTest();
        assertTrue(Files.exists(db()));
        WatchtowerStorage.engineOpenForTest = request -> new StorageOpenResult(null,
                SqliteStartException.Reason.CHECK_COULD_NOT_RUN, "the database check could not run", false, null,
                new IOException("database is locked"));

        RecordingLogger log = openSqlite();

        assertTrue(WatchtowerStorage.degraded());
        assertEquals(StorageHealth.Cause.STOPPED_SAVING, health().cause());
        assertTrue(Files.exists(db()), "the file stays where it is");
        assertTrue(quarantineFolders().isEmpty());
        assertEquals(List.of("WatchTower could not check its database (IOException: database is locked). "
                + "The file was left in place. WatchTower is still watching, but nothing new is saved until a restart."),
                warns(log));
        assertInstanceOf(InMemoryOpsStore.class, OpsStores.forServer(server));
    }

    // ---- runtime switch ----------------------------------------------------------------------

    @Test
    void runtimeWriterDeathSwitchesToMemory() throws Exception {
        RecordingLogger log = openSqlite();
        OpsStores.forServer(server).save(s -> s.document().addProperty("x", 1));
        JsonObject state = new JsonObject();
        state.addProperty("a", 1);
        StateStores.at(WatchtowerFiles.state(server)).write(state);

        StorageTestHooks.fail(writer(), new Error("x"));

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (!WatchtowerStorage.degraded() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(WatchtowerStorage.degraded());
        assertEquals(StorageHealth.Cause.STOPPED_SAVING, health().cause());
        assertEquals(1, OpsStores.forServer(server).readDocument().get("x").getAsInt());
        assertEquals(1, StateStores.at(WatchtowerFiles.state(server)).read().get("a").getAsInt());

        OpsStore ops = OpsStores.forServer(server);
        assertInstanceOf(InMemoryOpsStore.class, ops);
        long start = System.nanoTime();
        ops.save(s -> s.document().addProperty("y", 2));
        assertTrue(millisSince(start) < 100, "save took " + millisSince(start) + " ms");
        assertEquals(2, OpsStores.forServer(server).readDocument().get("y").getAsInt());
        assertEquals(List.of("WatchTower stopped saving to its database (Error: x). It is still watching. "
                + "Changes from now on are lost when the server restarts. No JSON files are written."), warns(log));
        assertNoDbOwnedJson(server);
    }

    @Test
    void saveDuringSwitchFailsThenNextSaveLandsInMemory() throws Exception {
        openSqlite();
        SqliteWriter writer = writer();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch running = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            writer.submitJob(() -> {
                running.countDown();
                release.await();
                return null;
            });
            assertTrue(running.await(5, TimeUnit.SECONDS), "the blocking job started");
            Future<JsonObject> inFlight = pool.submit(
                    () -> OpsStores.forServer(server).save(s -> s.document().addProperty("lost", 1)));
            Thread.sleep(200);
            assertFalse(inFlight.isDone(), "the save is queued behind the blocking job");

            StorageTestHooks.fail(writer, new Error("x"));

            ExecutionException e = assertThrows(ExecutionException.class, () -> inFlight.get(5, TimeUnit.SECONDS));
            assertInstanceOf(IOException.class, e.getCause());
            assertTrue(WatchtowerStorage.degraded());
            OpsStores.forServer(server).save(s -> s.document().addProperty("kept", 2));
            JsonObject doc = OpsStores.forServer(server).readDocument();
            assertEquals(2, doc.get("kept").getAsInt());
            assertFalse(doc.has("lost"), "the failed save is not in the seed");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void cachedSqliteStoreFailsFastAfterSwitch() throws Exception {
        openSqlite();
        OpsStore cached = OpsStores.forServer(server);
        assertInstanceOf(SqliteOpsStore.class, cached);

        StorageTestHooks.fail(writer(), new Error("x"));
        assertTrue(WatchtowerStorage.degraded());

        long start = System.nanoTime();
        assertThrows(StorageStoppedException.class, () -> cached.save(s -> s.document().addProperty("z", 3)));
        assertTrue(millisSince(start) < 100, "failed save took " + millisSince(start) + " ms");
    }

    @Test
    void hungSaveSwitchIsFastAndCachedStoreFailsFast() throws Exception {
        openSqlite();
        SqliteOpsStore cached = (SqliteOpsStore) OpsStores.forServer(server);
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        cached.setBeforeApplyForTest(() -> {
            running.countDown();
            release.await();
        });
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> inFlight = pool.submit(() -> {
                cached.save(s -> s.document().addProperty("hung", 1));
                return null;
            });
            assertTrue(running.await(5, TimeUnit.SECONDS), "the save job started");

            // the watchdog's path: the writer fails while this save's job is still running
            long start = System.nanoTime();
            StorageTestHooks.fail(writer(), new Error("hung"));
            assertTrue(millisSince(start) < 1_000, "the switch took " + millisSince(start) + " ms");
            assertTrue(WatchtowerStorage.degraded());
            assertInstanceOf(InMemoryOpsStore.class, OpsStores.forServer(server));

            ExecutionException e = assertThrows(ExecutionException.class, () -> inFlight.get(1, TimeUnit.SECONDS));
            assertInstanceOf(StorageStoppedException.class, e.getCause());

            start = System.nanoTime();
            assertThrows(StorageStoppedException.class, () -> cached.save(s -> s.document().addProperty("z", 3)));
            assertTrue(millisSince(start) < 100, "failed save took " + millisSince(start) + " ms");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void quarantineMoveFailureLeavesTheFileForTheNextBoot() throws Exception {
        corruptDatabase();
        StorageQuarantine.mover = (from, to) -> {
            if (from.getFileName().toString().equals("watchtower.db")) {
                throw new IOException("in use");
            }
            Files.move(from, to);
        };

        RecordingLogger log = openSqlite();

        assertTrue(WatchtowerStorage.degraded());
        assertEquals(StorageHealth.Cause.DAMAGED, health().cause());
        assertTrue(Files.exists(db()), "the file stays where it is");
        assertTrue(quarantineFolders().isEmpty(), "no empty folder is left: " + quarantineFolders());
        assertTrue(StorageQuarantine.pending(server).isEmpty());
        assertEquals(List.of("WatchTower could not move the damaged database aside (IOException: in use).",
                "The WatchTower database is damaged. It could not be moved and was left in place."
                        + " WatchTower is still watching, but nothing new is saved until a restart." + RECOVER),
                warns(log));

        // the next boot checks the same file again and moves it this time
        StorageQuarantine.mover = StorageQuarantine.DEFAULT_MOVER;
        WatchtowerStorage.close();
        log = openSqlite();
        assertFalse(Files.exists(db()));
        List<Path> folders = quarantineFolders();
        assertEquals(1, folders.size(), folders.toString());
        assertEquals(List.of("The WatchTower database is damaged. It was moved to watchtower/corrupt-quarantine/"
                + folders.get(0).getFileName() + ". WatchTower is still watching, but nothing new is saved until"
                + " a restart." + RECOVER), warns(log));
    }

    @Test
    void partialQuarantineMoveUsesTheNormalDamagedLine() throws Exception {
        corruptDatabase();
        Path wal = db().resolveSibling("watchtower.db-wal");
        java.util.concurrent.atomic.AtomicBoolean walRefused = new java.util.concurrent.atomic.AtomicBoolean();
        // R38 spec 3.6: only the move into the folder is refused; the in-place rename of the -wal then works
        StorageQuarantine.mover = (from, to) -> {
            if (from.getFileName().toString().equals("watchtower.db-wal") && !to.getParent().equals(from.getParent())) {
                walRefused.set(true);
                throw new IOException("in use");
            }
            Files.move(from, to);
            if (from.getFileName().toString().equals("watchtower.db")) {
                // SQLite removes a stray -wal when the failed open closes, so the -wal appears only now
                Files.writeString(wal, "wal", StandardCharsets.UTF_8);
            }
        };

        RecordingLogger log = openSqlite();

        assertTrue(walRefused.get(), "the -wal move was tried and refused");
        assertFalse(Files.exists(wal), "the -wal is renamed away from its live name");
        try (var siblings = Files.list(wal.getParent())) {
            assertEquals(1, siblings.filter(f -> f.getFileName().toString()
                    .startsWith("watchtower.db-wal.quarantined-")).count());
        }
        assertTrue(WatchtowerStorage.degraded());
        assertFalse(Files.exists(db()));
        List<Path> folders = quarantineFolders();
        assertEquals(1, folders.size(), folders.toString());
        Path folder = folders.get(0);
        assertTrue(Files.exists(folder.resolve("watchtower.db")));
        assertTrue(Files.exists(folder.resolve("reason.txt")));
        assertEquals(folder, StorageQuarantine.pending(server).orElseThrow().folder());
        assertEquals(List.of("The WatchTower database is damaged. It was moved to watchtower/corrupt-quarantine/"
                + folder.getFileName() + ". WatchTower is still watching, but nothing new is saved until a restart."
                + RECOVER), warns(log));
    }

    @Test
    void opsCounterContinuesAfterSwitch() throws Exception {
        openSqlite();
        AtomicInteger seq = new AtomicInteger();
        for (int i = 0; i < 5; i++) {
            int n = i;
            OpsStores.forServer(server).save(s -> {
                seq.set(s.bumpSeq());
                s.document().addProperty("n", n);
            });
        }
        assertEquals(5, seq.get());

        StorageTestHooks.fail(writer(), new Error("x"));
        assertTrue(WatchtowerStorage.degraded());

        OpsStores.forServer(server).save(s -> {
            seq.set(s.bumpSeq());
            s.document().addProperty("n", 5);
        });
        assertEquals(6, seq.get());
    }

    @Test
    void stopWhileDegradedIsBoundedAndWritesNothing() throws Exception {
        RecordingLogger log = openSqlite();
        SqliteWriter writer = writer();
        // a hung writer keeps the connection open on purpose; the test closes it once the job ends
        java.sql.Connection connection = WatchtowerStorage.engine().connection();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch running = new CountDownLatch(1);
        try {
            writer.submitJob(() -> {
                running.countDown();
                release.await();
                return null;
            });
            assertTrue(running.await(5, TimeUnit.SECONDS), "the hanging job started");
            StorageTestHooks.fail(writer, new Error("hung"));
            assertTrue(WatchtowerStorage.degraded());
            AuditStores.at(WatchtowerFiles.auditLog(server)).append(auditEvent("api_write"));
            int linesBeforeStop = log.entries.size();

            long start = System.nanoTime();
            WatchtowerStorage.close();
            long took = millisSince(start);

            assertTrue(took < 20_000, "close took " + took + " ms");
            assertEquals(linesBeforeStop, log.entries.size(), "degraded mode logs nothing at stop: " + log.entries);
        } finally {
            release.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (writer.writerAlive() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            connection.close();
        }
        assertFalse(Files.exists(WatchtowerFiles.root(server).resolve("backups").resolve("latest-safe-backup.db")));
        assertNoDbOwnedJson(server);
        assertTrue(WatchtowerStorage.degraded(), "health resets only at the next open");
        // Ruling 44 (spec 4.11 over A15): the memory stores stay bound after a degraded stop
        assertInstanceOf(InMemoryOpsStore.class, OpsStores.forServer(server));
        assertInstanceOf(InMemoryStateStore.class, StateStores.at(WatchtowerFiles.state(server)));
        assertInstanceOf(InMemoryAuditStore.class, WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.AUDIT));
        assertInstanceOf(InMemoryIncidentStore.class, WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.INCIDENTS));
        assertInstanceOf(InMemoryReportStore.class, WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.REPORTS));
        assertInstanceOf(InMemorySnapshotStore.class, WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.SNAPSHOTS));
    }

    @Test
    void oneFailedCopyStillSwitchesTheOtherHolders() throws Exception {
        RecordingLogger log = openSqlite();
        OpsStores.forServer(server).save(s -> s.document().addProperty("x", 1));
        JsonObject state = new JsonObject();
        state.addProperty("a", 1);
        StateStores.at(WatchtowerFiles.state(server)).write(state);
        AuditStores.at(WatchtowerFiles.auditLog(server)).append(auditEvent("api_write"));
        WatchtowerStorage.beforeCopyForTest = name -> {
            if ("the ops data".equals(name)) {
                throw new IllegalStateException("too big");
            }
        };

        StorageTestHooks.fail(writer(), new Error("x"));

        assertTrue(WatchtowerStorage.degraded());
        // the failed holder is on an empty memory store that takes saves
        OpsStore ops = OpsStores.forServer(server);
        assertInstanceOf(InMemoryOpsStore.class, ops);
        assertFalse(ops.readDocument().has("x"), "the failed copy starts empty");
        ops.save(s -> s.document().addProperty("y", 2));
        assertEquals(2, OpsStores.forServer(server).readDocument().get("y").getAsInt());
        // the holders after it were still switched, with their copies
        assertInstanceOf(InMemoryStateStore.class, StateStores.at(WatchtowerFiles.state(server)));
        assertEquals(1, StateStores.at(WatchtowerFiles.state(server)).read().get("a").getAsInt());
        assertInstanceOf(InMemoryAuditStore.class, WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.AUDIT));
        assertEquals("api_write", WatchtowerStorage.handle(server).audit().recent(1).get(0).event());
        assertInstanceOf(InMemoryIncidentStore.class, WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.INCIDENTS));
        assertInstanceOf(InMemoryReportStore.class, WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.REPORTS));
        assertInstanceOf(InMemorySnapshotStore.class, WatchtowerStorage.handle(server).current(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.SNAPSHOTS));
        WatchtowerStorage.handle(server).incidents().write(incident("inc-1"), 50);
        assertEquals(List.of("WatchTower stopped saving to its database (Error: x). It is still watching. "
                        + "Changes from now on are lost when the server restarts. No JSON files are written.",
                "WatchTower could not copy the ops data into memory (IllegalStateException: too big)."
                        + " That part starts empty until the server restarts."), warns(log));
        assertNoDbOwnedJson(server);
    }

    @Test
    void dashboardAuditRetriesOnceWhenTheStoreWasHandedOver() throws Exception {
        Path auditPath = WatchtowerFiles.auditLog(server);
        InMemoryAuditStore replacement = new InMemoryAuditStore();
        AtomicInteger refusals = new AtomicInteger();
        dev.mcstatus.watchtower.core.storage.StorageHandles.of(server); // the audit log is read through the handle (R51 T5d)
        // a store that was handed over: it refuses, and the switch has bound the memory store in its place
        AuditStores.bind(auditPath, new dev.mcstatus.watchtower.core.audit.AuditStore() {
            @Override
            public void append(AuditEvent event) throws IOException {
                refusals.incrementAndGet();
                AuditStores.bind(auditPath, replacement);
                throw new StorageStoppedException("Error: x", new Error("x"));
            }

            @Override
            public List<AuditEvent> recent(int limit) {
                return List.of();
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        DashboardAuthServices.init(LiveMetricsServiceDegradedTest.stubServer(server));
        try {
            DashboardAudit.recordAnonymous("login_ok", "watchtower", null, "127.0.0.1", AuditEvent.OK);
        } finally {
            DashboardAuthServices.shutdown();
        }
        assertEquals(1, refusals.get());
        assertEquals("login_ok", replacement.recent(1).get(0).event());
    }

    @Test
    void dashboardAuditDoesNotThrowWhenEveryStoreRefuses() throws Exception {
        Path auditPath = WatchtowerFiles.auditLog(server);
        AtomicInteger refusals = new AtomicInteger();
        dev.mcstatus.watchtower.core.storage.StorageHandles.of(server); // the audit log is read through the handle (R51 T5d)
        AuditStores.bind(auditPath, new dev.mcstatus.watchtower.core.audit.AuditStore() {
            @Override
            public void append(AuditEvent event) throws IOException {
                refusals.incrementAndGet();
                throw new StorageStoppedException("Error: x", new Error("x"));
            }

            @Override
            public List<AuditEvent> recent(int limit) {
                return List.of();
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        DashboardAuthServices.init(LiveMetricsServiceDegradedTest.stubServer(server));
        try {
            DashboardAudit.recordAnonymous("login_ok", "watchtower", null, "127.0.0.1", AuditEvent.OK);
        } finally {
            DashboardAuthServices.shutdown();
        }
        assertEquals(2, refusals.get(), "one retry, then the row is dropped");
        assertNoDbOwnedJson(server);
    }

    @Test
    void lateSavesAfterDegradedStopWriteNoJsonAndNextOpenStartsClean() throws Exception {
        openSqlite();
        OpsStores.forServer(server).save(s -> s.document().addProperty("before", 1));
        StorageTestHooks.fail(writer(), new Error("x"));
        assertTrue(WatchtowerStorage.degraded());

        WatchtowerStorage.close();

        // a support compose or scheduler thread that outlives the stop still saves through the holders
        OpsStores.forServer(server).save(s -> s.document().addProperty("late", 1));
        JsonObject state = new JsonObject();
        state.addProperty("late", 1);
        StateStores.at(WatchtowerFiles.state(server)).write(state);
        AuditStores.at(WatchtowerFiles.auditLog(server)).append(auditEvent("late_write"));
        IncidentStores.at(WatchtowerFiles.incidentsDir(server)).write(incident("inc-late"), 50);
        ReportStores.at(WatchtowerFiles.reportDir(server)).save(ReportKind.REPORT, "20261019-150000", "{\"ok\":true}",
                "brief");
        SnapshotStores.at(WatchtowerFiles.root(server)).write("snapshot", "{\"tps\":20}");
        SnapshotStores.at(WatchtowerFiles.root(server)).write("platform", "{\"os\":\"linux\"}");
        assertNoDbOwnedJson(server);

        // a second start in the same JVM begins clean: the late saves are not carried into it
        openSqlite();
        assertFalse(WatchtowerStorage.degraded());
        assertInstanceOf(SqliteOpsStore.class, OpsStores.forServer(server));
        JsonObject doc = OpsStores.forServer(server).readDocument();
        assertEquals(1, doc.get("before").getAsInt());
        assertFalse(doc.has("late"), "a late save in memory is not carried into the next start");
        assertFalse(StateStores.at(WatchtowerFiles.state(server)).read().has("late"));
        assertTrue(AuditStores.at(WatchtowerFiles.auditLog(server)).recent(0).stream()
                .noneMatch(e -> "late_write".equals(e.event())));
        assertNoDbOwnedJson(server);
    }
}
