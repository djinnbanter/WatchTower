package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.WatchtowerStorageTest.RecordingLogger;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.SqliteBackup;
import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.core.util.ServerThread;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageBackupTest {

    @TempDir
    Path server;

    /** A started registry of its own, so an earlier test's stop cannot refuse the backup jobs (R51 D24). */
    @org.junit.jupiter.api.BeforeEach
    void bindJobs() {
        dev.mcstatus.watchtower.runtime.Jobs jobs = new dev.mcstatus.watchtower.runtime.Jobs(
                java.time.Clock.systemUTC(), dev.mcstatus.watchtower.runtime.JobExecutorFactory.real(),
                org.slf4j.LoggerFactory.getLogger("StorageBackupTest"));
        WatchtowerRuntimeState.bindServerJobs(jobs);
    }

    @AfterEach
    void tearDown() {
        WatchtowerStorage.close();
        WatchtowerRuntimeState.bindServerJobs(null);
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
        WatchtowerStorage.backupInitialDelayMs = SqliteBackup.INITIAL_DELAY_MS;
        WatchtowerStorage.backupPeriodMs = SqliteBackup.PERIOD_MS;
        SqliteBackup.backupThreadObserver = null;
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

    private void openSqlite() throws Exception {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "STORAGE_ENGINE=sqlite\n", StandardCharsets.UTF_8);
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        WatchtowerStorage.open(server, nativeDir(), realSource(), new RecordingLogger());
        assertNotNull(WatchtowerStorage.engine(), "SQLite is open");
    }

    private Path backups() {
        return WatchtowerFiles.root(server).resolve("backups");
    }

    @Test
    void cleanStopWritesLatestSafeBackup() throws Exception {
        openSqlite();
        OpsStores.forServer(server).save(s -> s.document().addProperty("marker", 7));
        Driver driver = WatchtowerStorage.engine().driver();
        WatchtowerStorage.close();

        Path latest = backups().resolve("latest-safe-backup.db");
        assertTrue(Files.isRegularFile(latest), "latest-safe-backup.db exists");
        try (Connection c = driver.connect("jdbc:sqlite:" + latest.toAbsolutePath(), new Properties());
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM meta WHERE key LIKE 'ops.%'")) {
            rs.next();
            assertTrue(rs.getInt(1) >= 1, "the saved ops data is in the backup");
        }
    }

    @Test
    void notOnWriterOrServerThread() throws Exception {
        List<String> names = new CopyOnWriteArrayList<>();
        SqliteBackup.backupThreadObserver = names::add;
        openSqlite();
        OpsStores.forServer(server).save(s -> s.document().addProperty("marker", 1));
        Thread.currentThread().setName("Server thread");
        ServerThread.bind(Thread.currentThread());
        try {
            WatchtowerStorage.close();
        } finally {
            ServerThread.unbind();
            Thread.currentThread().setName("Test worker");
        }

        assertFalse(names.isEmpty(), "the stop wrote a backup");
        for (String name : names) {
            assertFalse("watchtower-storage-writer".equals(name), name);
            assertFalse("Server thread".equals(name), name);
        }
    }

    @Test
    void dailyRunsWhenLastBackupMissing() throws Exception {
        WatchtowerStorage.backupInitialDelayMs = 50;
        WatchtowerStorage.backupPeriodMs = 50;
        openSqlite();

        Path daily = backups().resolve("daily-" + LocalDate.now() + ".db");
        long deadline = System.nanoTime() + 2_000_000_000L;
        String stamp = null;
        while (System.nanoTime() < deadline) {
            stamp = WatchtowerStorage.engine().writer().readMeta("last_backup_at");
            if (Files.isRegularFile(daily) && stamp != null) {
                break;
            }
            Thread.sleep(20);
        }
        assertTrue(Files.isRegularFile(daily), "daily backup file exists");
        assertNotNull(stamp, "meta.last_backup_at is set");
        assertTrue(Files.isRegularFile(backups().resolve("latest-safe-backup.db")));
        try (Stream<Path> files = Files.list(backups())) {
            assertEquals(1, files.filter(p -> p.getFileName().toString().startsWith("daily-")).count());
        }
    }

    @Test
    void dailyStillRunningAtStopLeavesOneValidLatestBackupAndNoTemp() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        SqliteBackup.backupThreadObserver = name -> {
            if (first.getAndSet(false)) {
                entered.countDown();
                while (true) { // the stop must not be able to interrupt this
                    try {
                        release.await();
                        return;
                    } catch (InterruptedException ignored) {
                        // keep waiting
                    }
                }
            }
        };
        List<String> warnings = new CopyOnWriteArrayList<>();
        java.util.logging.Logger jul = java.util.logging.Logger.getLogger(SqliteBackup.class.getName());
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord r) {
                if (r.getLevel().intValue() >= java.util.logging.Level.WARNING.intValue()) {
                    warnings.add(r.getMessage());
                }
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        jul.addHandler(handler);
        try {
            WatchtowerStorage.backupInitialDelayMs = 50;
            WatchtowerStorage.backupPeriodMs = 50;
            openSqlite();
            OpsStores.forServer(server).save(s -> s.document().addProperty("marker", 3));
            assertTrue(entered.await(5, TimeUnit.SECONDS), "a daily backup is running");
            Driver driver = WatchtowerStorage.engine().driver();

            Thread closer = new Thread(WatchtowerStorage::close);
            closer.start();
            Thread.sleep(6_500); // longer than the scheduler's own stop wait
            release.countDown();
            closer.join(30_000);
            assertFalse(closer.isAlive(), "close finished");
            Thread.sleep(3_500); // a tick that outlived the stop (writer wait is 2 s) would act and log in this window

            Path latest = backups().resolve("latest-safe-backup.db");
            assertTrue(Files.isRegularFile(latest));
            try (Connection c = driver.connect("jdbc:sqlite:" + latest.toAbsolutePath(), new Properties());
                 Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
                rs.next();
                assertEquals("ok", rs.getString(1));
            }
            try (Stream<Path> files = Files.list(backups())) {
                assertEquals(List.of(), files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".tmp")).toList());
            }
            assertEquals(List.of(), warnings);
        } finally {
            release.countDown();
            jul.removeHandler(handler);
        }
    }

    @Test
    void staleTempFilesAreClearedAtStart() throws Exception {
        Files.createDirectories(backups());
        Path stale = Files.writeString(backups().resolve("latest-safe-backup.db.old.tmp"), "half");
        Path other = Files.writeString(backups().resolve("notes.txt"), "keep");
        openSqlite();
        assertFalse(Files.exists(stale));
        assertTrue(Files.exists(other));
    }
}
