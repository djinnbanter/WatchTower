package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.WatchtowerStorageTest.Entry;
import dev.mcstatus.watchtower.WatchtowerStorageTest.RecordingLogger;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.core.storage.SqliteStartException;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
import dev.mcstatus.watchtower.core.storage.StorageOpenResult;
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
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageRecoveryTest {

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

    private Path conf() {
        return WatchtowerPaths.confPath(server);
    }

    private Path quarantineRoot() {
        return WatchtowerFiles.root(server).resolve("corrupt-quarantine");
    }

    private Path backup() {
        return WatchtowerFiles.root(server).resolve("backups").resolve("latest-safe-backup.db");
    }

    /** Writes the conf with STORAGE_ENGINE=sqlite plus the given extra lines, then opens. */
    private RecordingLogger open(String extraConf) throws Exception {
        Files.createDirectories(conf().getParent());
        Files.writeString(conf(), "STORAGE_ENGINE=sqlite\n" + extraConf, StandardCharsets.UTF_8);
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        RecordingLogger log = new RecordingLogger();
        WatchtowerStorage.open(server, nativeDir(), realSource(), log);
        return log;
    }

    private void stop() {
        WatchtowerStorage.close();
        WatchtowerStorage.forgetBindingsForTest();
    }

    /** A real database with one ops row, stopped clean so the backup is written. */
    private void healthyDatabaseWithBackup() throws Exception {
        open("");
        assertNotNull(WatchtowerStorage.engine(), "SQLite is open");
        OpsStores.forServer(server).save(s -> s.document().addProperty("marker", 7));
        stop();
        assertTrue(Files.isRegularFile(backup()), "the clean stop wrote the backup");
    }

    /** Healthy database plus backup, then the database is damaged and a boot quarantines it. */
    private void damagedWithBackup() throws Exception {
        healthyDatabaseWithBackup();
        byte[] junk = new byte[100];
        Arrays.fill(junk, (byte) 'x');
        try (FileChannel ch = FileChannel.open(db(), StandardOpenOption.WRITE)) {
            ch.write(ByteBuffer.wrap(junk), 0);
        }
        open("");
        assertTrue(WatchtowerStorage.degraded());
        assertEquals(StorageHealth.Cause.DAMAGED, WatchtowerStorage.health().orElseThrow().cause());
        stop();
        WatchtowerStorage.resetHealthForTest();
    }

    private List<Path> quarantineFolders() throws IOException {
        if (!Files.isDirectory(quarantineRoot())) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(quarantineRoot())) {
            return s.filter(Files::isDirectory).sorted().toList();
        }
    }

    private static List<String> lines(RecordingLogger log, Level level) {
        return log.entries.stream().filter(e -> e.level() == level).map(Entry::text).toList();
    }

    private String confText() throws IOException {
        return Files.readString(conf(), StandardCharsets.UTF_8);
    }

    private boolean confHasLine(String line) throws IOException {
        return Arrays.stream(confText().split("\\R")).anyMatch(l -> l.strip().equals(line));
    }

    private static boolean hasOpsMarker(dev.mcstatus.watchtower.core.ops.OpsStore ops) throws IOException {
        return ops.readDocument().has("marker");
    }

    // ---- tests -------------------------------------------------------------------------------

    @Test
    void restoreUsesLatestSafeBackup() throws Exception {
        damagedWithBackup();

        RecordingLogger log = open("STORAGE_RECOVERY=restore\n");

        assertFalse(WatchtowerStorage.degraded());
        assertNotNull(WatchtowerStorage.engine());
        assertTrue(hasOpsMarker(OpsStores.forServer(server)), "the row from the backup reads back");
        assertTrue(lines(log, Level.INFO).contains(
                "Storage recovery: restored the last backup (chosen in watchtower.conf)."));
    }

    @Test
    void restoreWithoutBackupStaysDegraded() throws Exception {
        damagedWithBackup();
        // the clean stop wrote a backup the test now removes by moving it out of the way
        Files.move(backup(), server.resolve("moved-away.db"));

        RecordingLogger log = open("STORAGE_RECOVERY=restore\n");

        assertNull(WatchtowerStorage.engine());
        assertTrue(WatchtowerStorage.degraded());
        assertEquals(StorageHealth.Cause.DAMAGED, WatchtowerStorage.health().orElseThrow().cause());
        assertTrue(confHasLine("STORAGE_RECOVERY=restore"), confText());
        String folder = quarantineFolders().get(0).getFileName().toString();
        assertEquals(List.of(
                "STORAGE_RECOVERY=restore was set, but there is no backup in watchtower/backups. Nothing was changed.",
                "A damaged WatchTower database is waiting in watchtower/corrupt-quarantine/" + folder
                        + ". WatchTower is still watching, but nothing new is saved. To recover, set STORAGE_RECOVERY"
                        + " in watchtower.conf to restore, new or json, then restart."),
                lines(log, Level.WARN));
    }

    @Test
    void restoreWithoutBackupAndNoPendingLogsOneLine() throws Exception {
        healthyDatabaseWithBackup();
        Files.move(backup(), server.resolve("moved-away.db"));

        RecordingLogger log = open("STORAGE_RECOVERY=restore\n");

        assertNull(WatchtowerStorage.engine());
        assertTrue(WatchtowerStorage.degraded());
        assertTrue(confHasLine("STORAGE_RECOVERY=restore"), confText());
        assertEquals(List.of(
                "STORAGE_RECOVERY=restore was set, but there is no backup in watchtower/backups. Nothing was changed."),
                lines(log, Level.WARN));
    }

    @Test
    void failedRecoveryDegradesInsteadOfJsonFallback() throws Exception {
        healthyDatabaseWithBackup();
        StorageQuarantine.mover = (from, to) -> {
            throw new IOException("disk full");
        };

        RecordingLogger log = open("STORAGE_RECOVERY=new\n");

        assertNull(WatchtowerStorage.engine());
        assertTrue(WatchtowerStorage.degraded());
        assertEquals(StorageHealth.Cause.STOPPED_SAVING, WatchtowerStorage.health().orElseThrow().cause());
        assertTrue(confHasLine("STORAGE_RECOVERY=new"), confText());
        assertEquals(List.of("STORAGE_RECOVERY=new could not be finished (IOException: disk full)."
                + " WatchTower is still watching, but nothing new is saved."
                + " Fix the problem in the server log, then restart."), lines(log, Level.WARN));
        assertFalse(Files.exists(WatchtowerFiles.auditLog(server)), "no JSON audit file");
    }

    @Test
    void restoreWritesAuditRow() throws Exception {
        damagedWithBackup();

        open("STORAGE_RECOVERY=restore by alex\n");

        List<AuditEvent> rows = AuditStores.at(WatchtowerFiles.auditLog(server)).recent(0);
        assertFalse(rows.isEmpty());
        assertEquals("Storage recovery: restored the last backup (chosen by alex).", rows.get(0).detail());
    }

    @Test
    void jsonFallbackWritesNoRecoveryAuditRow() throws Exception {
        damagedWithBackup();
        WatchtowerStorage.engineOpenForTest = request -> new StorageOpenResult(null,
                SqliteStartException.Reason.LOCK_HELD, "locked", false, null, null);

        RecordingLogger log = open("STORAGE_RECOVERY=new\n");

        assertNull(WatchtowerStorage.engine());
        assertFalse(WatchtowerStorage.degraded());
        assertTrue(lines(log, Level.WARN).contains("Another process has this world's database open. Stop it, then start the server again."
                + " WatchTower is using the JSON files."), lines(log, Level.WARN).toString());
        assertTrue(AuditStores.at(WatchtowerFiles.auditLog(server)).recent(0).isEmpty());
        assertFalse(Files.exists(WatchtowerFiles.auditLog(server)));
    }

    @Test
    void jsonWritesConfOnce() throws Exception {
        damagedWithBackup();

        open("STORAGE_RECOVERY=json\n");

        assertTrue(confHasLine("STORAGE_ENGINE=json"), confText());
        assertTrue(confHasLine("STORAGE_RECOVERY="), confText());
    }

    @Test
    void newStartsEmptyAndKeepsQuarantine() throws Exception {
        damagedWithBackup();
        Path folder = quarantineFolders().get(0);

        open("STORAGE_RECOVERY=new\n");

        assertFalse(WatchtowerStorage.degraded());
        assertNotNull(WatchtowerStorage.engine());
        assertFalse(hasOpsMarker(OpsStores.forServer(server)), "the new database is empty");
        assertTrue(Files.exists(folder.resolve("watchtower.db")), "the damaged file stays in quarantine");
        assertTrue(Files.exists(folder.resolve("resolved.txt")));
    }

    @Test
    void newOnHealthyFileKeepsOldFileInQuarantine() throws Exception {
        healthyDatabaseWithBackup();
        long size = Files.size(db());

        open("STORAGE_RECOVERY=new\n");

        assertFalse(WatchtowerStorage.degraded());
        assertFalse(hasOpsMarker(OpsStores.forServer(server)));
        List<Path> folders = quarantineFolders();
        assertEquals(1, folders.size(), folders.toString());
        assertTrue(Files.exists(folders.get(0).resolve("watchtower.db")));
        assertEquals(size, Files.size(folders.get(0).resolve("watchtower.db")), "the old file moved whole");
        assertTrue(Files.exists(folders.get(0).resolve("resolved.txt")));
    }

    @Test
    void restoreOnHealthyFileStillPassesOpenChecks() throws Exception {
        healthyDatabaseWithBackup();

        open("STORAGE_RECOVERY=restore by alex\n");

        assertFalse(WatchtowerStorage.degraded());
        assertNotNull(WatchtowerStorage.engine());
        assertTrue(hasOpsMarker(OpsStores.forServer(server)));
        assertEquals(1, quarantineFolders().size(), "the old file moved to quarantine first");
    }

    @Test
    void jsonWritesEngineKey() throws Exception {
        damagedWithBackup();

        RecordingLogger log = open("STORAGE_RECOVERY=json\n");

        assertTrue(confHasLine("STORAGE_ENGINE=json"), confText());
        assertNull(WatchtowerStorage.engine(), "no SQLite engine opens");
        assertFalse(WatchtowerStorage.degraded());
        List<AuditEvent> rows = AuditStores.at(WatchtowerFiles.auditLog(server)).recent(0);
        assertFalse(rows.isEmpty());
        assertEquals("Storage recovery: went back to the JSON files (chosen in watchtower.conf).",
                rows.get(0).detail());
        assertTrue(Files.exists(WatchtowerFiles.auditLog(server)), "the row is in the JSON audit log");
        assertTrue(lines(log, Level.INFO).contains(
                "Storage recovery: went back to the JSON files (chosen in watchtower.conf)."));
    }

    @Test
    void actionIsFirstAuditRow() throws Exception {
        damagedWithBackup();

        open("STORAGE_RECOVERY=new by alex\n");

        List<AuditEvent> rows = AuditStores.at(WatchtowerFiles.auditLog(server)).recent(0);
        assertFalse(rows.isEmpty());
        assertEquals("Storage recovery: started a new database (chosen by alex).",
                rows.get(rows.size() - 1).detail());
    }

    @Test
    void keyIsClearedAndResolvedWritten() throws Exception {
        damagedWithBackup();

        open("STORAGE_RECOVERY=restore\n");

        assertTrue(confHasLine("STORAGE_RECOVERY="), confText());
        for (Path folder : quarantineFolders()) {
            assertTrue(Files.exists(folder.resolve("resolved.txt")), folder.toString());
        }
        assertTrue(StorageQuarantine.pending(server).isEmpty());
    }

    @Test
    void unknownValueIsLeftAlone() throws Exception {
        damagedWithBackup();

        RecordingLogger log = open("STORAGE_RECOVERY=fix\n");

        assertTrue(confHasLine("STORAGE_RECOVERY=fix"), confText());
        assertTrue(StorageQuarantine.pending(server).isPresent(), "the quarantine is still pending");
        assertTrue(WatchtowerStorage.degraded());
        assertTrue(lines(log, Level.WARN).contains(
                "STORAGE_RECOVERY=fix is not recognised. Use restore, new or json."), lines(log, Level.WARN).toString());
    }

    @Test
    void strayWalGoesToQuarantineBeforeNewDatabase() throws Exception {
        damagedWithBackup();
        Path strayWal = db().resolveSibling("watchtower.db-wal");
        Path strayShm = db().resolveSibling("watchtower.db-shm");
        Files.writeString(strayWal, "stale-wal", StandardCharsets.UTF_8);
        Files.writeString(strayShm, "stale-shm", StandardCharsets.UTF_8);

        open("STORAGE_RECOVERY=new\n");

        assertFalse(WatchtowerStorage.degraded());
        assertNotNull(WatchtowerStorage.engine());
        boolean walAside = false;
        boolean shmAside = false;
        for (Path folder : quarantineFolders()) {
            Path w = folder.resolve("watchtower.db-wal");
            Path s = folder.resolve("watchtower.db-shm");
            walAside |= Files.exists(w) && "stale-wal".equals(Files.readString(w, StandardCharsets.UTF_8));
            shmAside |= Files.exists(s) && "stale-shm".equals(Files.readString(s, StandardCharsets.UTF_8));
        }
        assertTrue(walAside, "the stray -wal sits in a quarantine folder");
        assertTrue(shmAside, "the stray -shm sits in a quarantine folder");
        if (Files.exists(strayWal)) {
            assertFalse(Arrays.equals("stale-wal".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(strayWal)),
                    "the new database did not open beside the stale WAL");
        }
    }
}
