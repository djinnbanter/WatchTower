package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditStore;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.incident.IncidentStore;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.ReportKind;
import dev.mcstatus.watchtower.core.report.ReportStore;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.helpers.NOPLogger;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Sprint 29 adds its files here.
class NoHybridArchitectureTest {

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        WatchtowerStorage.close();
        OpsStores.unbindServer(server);
        StateStores.unbind(WatchtowerFiles.state(server));
        AuditStores.unbind(WatchtowerFiles.auditLog(server));
        IncidentStores.unbind(WatchtowerFiles.incidentsDir(server));
        ReportStores.unbind(WatchtowerFiles.reportDir(server));
        SnapshotStores.unbind(WatchtowerFiles.root(server));
    }

    private static SqliteDriverLoader.ResourceSource realSource() throws Exception {
        byte[] jar = SqliteJarBytes.get();
        byte[] props = ("version=3.46.1.3\nsha256=" + hash(jar) + "\n").getBytes(StandardCharsets.UTF_8);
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

    private static String hash(byte[] bytes) throws Exception {
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    @Test
    void sqliteModeNeverTouchesOpsCacheJson() throws Exception {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "STORAGE_ENGINE=sqlite\n", StandardCharsets.UTF_8);
        Path file = WatchtowerFiles.opsCache(server);
        Files.writeString(file, "{\"schema_version\":1,\"planted_section\":{\"a\":1}}", StandardCharsets.UTF_8);
        FileTime planted = FileTime.fromMillis(1_000_000_000_000L);
        Files.setLastModifiedTime(file, planted);
        byte[] before = Files.readAllBytes(file);

        WatchtowerStorage.open(server, Path.of(System.getProperty("watchtower.test.nativeDir")), realSource(),
                NOPLogger.NOP_LOGGER);
        var store = WatchtowerStorage.handle(server).ops();
        assertFalse(store.readDocument().has("planted_section"));
        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "examplemod");
        mods.add(mod);
        OpsCacheWriter.applyRunningMods(store, mods);
        OpsCacheWriter.applyIssuesLive(store, java.util.List.of());
        JsonObject after = store.readDocument();
        assertFalse(after.has("planted_section"));
        assertEquals(1, after.getAsJsonObject("running_mods").getAsJsonArray("mods").size());
        assertEquals(0, after.getAsJsonArray("issues_live").size());
        WatchtowerStorage.close();

        assertArrayEquals(before, Files.readAllBytes(file));
        assertEquals(planted, Files.getLastModifiedTime(file));
    }

    private record Planted(byte[] bytes, FileTime modified) {
    }

    private static Path plant(Map<Path, Planted> planted, Path file, String text) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        FileTime time = FileTime.fromMillis(1_000_000_000_000L);
        Files.setLastModifiedTime(file, time);
        planted.put(file, new Planted(Files.readAllBytes(file), time));
        return file;
    }

    /** Relative path to SHA-256 of every file under watchtower/ except the database files and the native driver folder. */
    private Map<String, String> filesOtherThanDatabase() throws Exception {
        Path root = WatchtowerFiles.root(server);
        Map<String, String> found = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.filter(Files::isRegularFile).toList()) {
                Path rel = root.relativize(p);
                if (p.getFileName().toString().startsWith(WatchtowerFiles.DATABASE_FILENAME)
                        || rel.startsWith(WatchtowerFiles.NATIVE_DIR)
                        || rel.startsWith("backups")) { // database copies, not record files
                    continue;
                }
                found.put(rel.toString().replace('\\', '/'), hash(Files.readAllBytes(p)));
            }
        }
        return found;
    }

    @Test
    void sqliteModeNeverTouchesRecordFiles() throws Exception {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "STORAGE_ENGINE=sqlite\n", StandardCharsets.UTF_8);

        Map<Path, Planted> planted = new HashMap<>();
        Path state = plant(planted, WatchtowerFiles.state(server), "{\"planted_state\":1}");
        plant(planted, WatchtowerFiles.snapshot(server), "{\"planted_snapshot\":1}");
        plant(planted, WatchtowerFiles.platform(server), "{\"planted_platform\":1}");
        plant(planted, WatchtowerFiles.auditLog(server),
                "{\"at\":\"2026-01-01T00:00:00Z\",\"event\":\"planted_event\",\"actor\":\"planted\",\"result\":\"ok\"}\n");
        plant(planted, WatchtowerFiles.incidentsDir(server).resolve("planted-incident.json"),
                "{\"id\":\"planted-incident\"}\n");
        plant(planted, WatchtowerFiles.reportDir(server).resolve("watchtower-facts-planted.json"),
                "{\"planted_facts\":1}");
        plant(planted, WatchtowerFiles.reportDir(server).resolve("watchtower-brief-planted.txt"), "planted brief");
        Map<String, String> filesBefore = filesOtherThanDatabase();

        WatchtowerStorage.open(server, Path.of(System.getProperty("watchtower.test.nativeDir")), realSource(),
                NOPLogger.NOP_LOGGER);
        assertNotNull(WatchtowerStorage.engine(), "the SQLite engine must be open for this guard");

        Path root = WatchtowerFiles.root(server);
        assertFalse(StateStores.at(state).read().has("planted_state"));
        assertNull(SnapshotStores.at(root).read("snapshot"));
        assertNull(SnapshotStores.at(root).read("platform"));
        AuditStore audit = AuditStores.at(WatchtowerFiles.auditLog(server));
        assertTrue(audit.recent(0).isEmpty());
        IncidentStore incidents = IncidentStores.at(WatchtowerFiles.incidentsDir(server));
        assertNull(incidents.load("planted-incident"));
        assertTrue(incidents.listSummaries(10).isEmpty());
        ReportStore reports = ReportStores.at(WatchtowerFiles.reportDir(server));
        assertNull(reports.factsJson("planted"));
        assertNull(reports.brief("planted"));
        assertTrue(reports.listEveryFactsFile().isEmpty());

        JsonObject doc = StateStores.at(state).read();
        doc.addProperty("written_by_guard", true);
        StateStores.at(state).write(doc);
        ServerContext ctx = new StubServer(server);
        StateSampler.recordSample(ctx, sample());
        for (String id : List.of("inc-guard-1", "inc-guard-2", "inc-guard-3")) {
            JsonObject incident = new JsonObject();
            incident.addProperty("id", id);
            incident.addProperty("pinned_at", "2026-10-17T10:00:00+00:00");
            incidents.write(incident, 2);
        }
        incidents.trim(1);
        reports.save(ReportKind.REPORT, "guard-1", "{\"guard\":1}", "guard brief 1");
        reports.save(ReportKind.REPORT, "guard-2", "{\"guard\":2}", "guard brief 2");
        reports.prune(1, 90);
        SnapshotWriter.write(ctx, sample());
        SnapshotStores.at(root).write("platform", "{\"guard\":true}");
        audit.append(AuditEvent.of("guard_event", "guard", "guard-id", null, "target", "detail", "127.0.0.1",
                AuditEvent.OK));
        audit.flush();

        assertEquals(1, incidents.listSummaries(10).size());
        assertEquals(1, reports.listReports().size());
        assertEquals("guard_event", audit.recent(0).get(0).event());
        JsonObject stored = StateStores.at(state).read();
        assertTrue(stored.has("written_by_guard"));
        assertTrue(stored.has("tps_samples"));
        assertTrue(SnapshotStores.at(root).read("snapshot").contains("\"source\""));
        WatchtowerStorage.close();

        assertEquals(filesBefore, filesOtherThanDatabase(), "SQLite mode must not add, change or remove a record file");
        for (Map.Entry<Path, Planted> e : planted.entrySet()) {
            assertArrayEquals(e.getValue().bytes(), Files.readAllBytes(e.getKey()), e.getKey().toString());
            assertEquals(e.getValue().modified(), Files.getLastModifiedTime(e.getKey()), e.getKey().toString());
        }
        List<String> temps = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(p -> p.getFileName().toString().endsWith(".tmp")).forEach(p -> temps.add(p.toString()));
        }
        assertTrue(temps.isEmpty(), "no temp files: " + temps);
    }

    /** Files that may name both a Json*Store and a Sqlite*Store/Dao. Anything else is a hybrid reader. */
    private static final java.util.Set<String> CROSS_ENGINE_ALLOWED = java.util.Set.of(
            "StorageImport.java", "StorageExport.java",
            // binds the JSON or the SQLite ops store; never reads both
            "OpsStores.java",
            // reuses the JSON ops store's Gson settings so both engines write the same text
            "SqliteOpsStore.java",
            // builds the JSON metrics store for its default constructor; the SQLite one is handed in
            "LiveMetricsService.java");

    @Test
    void jsonModeNeverOpensTheDatabase() throws Exception {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "STORAGE_ENGINE=json\n", StandardCharsets.UTF_8);
        Path root = WatchtowerFiles.root(server);
        Path db = root.resolve(WatchtowerFiles.DATABASE_FILENAME);
        Files.createDirectories(root);
        Files.write(db, new byte[] {1, 2, 3, 4, 5});
        FileTime planted = FileTime.fromMillis(1_000_000_000_000L);
        Files.setLastModifiedTime(db, planted);

        WatchtowerStorage.open(server, Path.of(System.getProperty("watchtower.test.nativeDir")), realSource(),
                NOPLogger.NOP_LOGGER);
        assertNull(WatchtowerStorage.engine(), "JSON mode must not start the SQLite engine");

        Path state = WatchtowerFiles.state(server);
        JsonObject doc = StateStores.at(state).read();
        doc.addProperty("written_by_guard", true);
        StateStores.at(state).write(doc);
        AuditStore audit = AuditStores.at(WatchtowerFiles.auditLog(server));
        audit.append(AuditEvent.of("guard_event", "guard", "guard-id", null, "target", "detail", "127.0.0.1",
                AuditEvent.OK));
        audit.flush();
        IncidentStore incidents = IncidentStores.at(WatchtowerFiles.incidentsDir(server));
        JsonObject incident = new JsonObject();
        incident.addProperty("id", "inc-guard-1");
        incident.addProperty("pinned_at", "2026-10-17T10:00:00+00:00");
        incidents.write(incident, 2);
        ReportStores.at(WatchtowerFiles.reportDir(server)).save(ReportKind.REPORT, "guard-1", "{\"guard\":1}", "brief");
        SnapshotStores.at(root).write("platform", "{\"guard\":true}");
        WatchtowerStorage.handle(server).ops();
        StateSampler.recordSample(new StubServer(server), sample());
        WatchtowerStorage.close();

        assertArrayEquals(new byte[] {1, 2, 3, 4, 5}, Files.readAllBytes(db));
        assertEquals(planted, Files.getLastModifiedTime(db));
        List<String> dbFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(p -> p.getFileName().toString().startsWith(WatchtowerFiles.DATABASE_FILENAME)
                    && !p.equals(db)).forEach(p -> dbFiles.add(p.toString()));
        }
        assertTrue(dbFiles.isEmpty(), "JSON mode must not create database side files: " + dbFiles);
        assertTrue(StateStores.at(state).read().has("written_by_guard"));
    }

    @Test
    void importAndExportAreTheOnlyCrossEngineReaders() throws Exception {
        Path repo = Path.of("..").toAbsolutePath().normalize();
        if (!Files.isDirectory(repo.resolve("watchtower-core/src/main/java"))) {
            repo = Path.of(".").toAbsolutePath().normalize();
        }
        java.util.regex.Pattern json = java.util.regex.Pattern.compile("\\bJson[A-Za-z]*Store\\b");
        java.util.regex.Pattern sqlite = java.util.regex.Pattern.compile("\\bSqlite[A-Za-z]*(Store|Dao)\\b");
        List<String> roots = List.of("watchtower-core/src/main/java", "watchtower-neoforge-common/src/main/java",
                "watchtower-cli/src/main/java", "mods/neoforge-1.21/src/main/java");
        List<String> offenders = new ArrayList<>();
        for (String r : roots) {
            Path dir = repo.resolve(r);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path f : walk.filter(x -> x.toString().endsWith(".java")).toList()) {
                    String text = Files.readString(f, StandardCharsets.UTF_8);
                    if (json.matcher(text).find() && sqlite.matcher(text).find()
                            && !CROSS_ENGINE_ALLOWED.contains(f.getFileName().toString())) {
                        offenders.add(repo.relativize(f).toString().replace('\\', '/'));
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(), "reads both engines outside import/export: " + offenders);
    }

    private static WatchtowerSample.Sample sample() {
        return new WatchtowerSample.Sample(
                12.5, 19.8, 0, -1, -1, 2, List.of(), null, null, List.of(), List.of());
    }

    private static final class StubServer implements ServerContext {
        private final Path root;

        StubServer(Path root) {
            this.root = root;
        }

        @Override
        public Path serverDirectory() {
            return root;
        }

        @Override
        public void execute(Runnable task) {
            task.run();
        }

        @Override
        public boolean runSparkCommand(dev.mcstatus.watchtower.runtime.SparkCommand command) {
            return false;
        }

        @Override
        public boolean isModLoaded(String modId) {
            return false;
        }

        @Override
        public int playerCount() {
            return 0;
        }

        @Override
        public String modId() {
            return "watchtower";
        }

        @Override
        public String modVersion() {
            return "test";
        }

        @Override
        public String minecraftVersion() {
            return "1.21.1";
        }

        @Override
        public Logger logger() {
            return NOPLogger.NOP_LOGGER;
        }

        @Override
        public WatchtowerSample.Sample collectSample() {
            return sample();
        }

        @Override
        public WatchtowerSample.Sample collectSampleLight() {
            return sample();
        }

        @Override
        public List<OnlinePlayerView> onlinePlayers() {
            return List.of();
        }

        @Override
        public double smoothedMspt() {
            return 0;
        }

        @Override
        public WatchtowerSample.SessionMspt sessionMspt() {
            return new WatchtowerSample.SessionMspt(0, 0, 0, 0, java.time.Instant.EPOCH);
        }
    }
}
