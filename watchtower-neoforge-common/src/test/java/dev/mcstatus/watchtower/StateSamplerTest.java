package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.core.storage.SqliteRecordCommit;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import dev.mcstatus.watchtower.core.util.ServerThread;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StateSamplerTest {

    @TempDir
    Path server;

    /**
     * Host CPU is a live reading kept in a static. On Linux an earlier test in the same JVM can leave a real one
     * there, and the sampler then adds a cpu_samples list these tests do not expect. Start each test with none.
     */
    @org.junit.jupiter.api.BeforeEach
    void noHostCpuReading() {
        LiveHostSampler.resetCpuForTest();
    }

    @AfterEach
    void tearDown() {
        LiveHostSampler.resetCpuForTest();
        WatchtowerStorage.close();
        StateStores.unbind(WatchtowerFiles.state(server));
        AuditStores.unbind(WatchtowerFiles.auditLog(server));
        IncidentStores.unbind(WatchtowerFiles.incidentsDir(server));
        ReportStores.unbind(WatchtowerFiles.reportDir(server));
        SnapshotStores.unbind(WatchtowerFiles.root(server));
        dev.mcstatus.watchtower.core.ops.OpsStores.unbindServer(server);
    }

    private static WatchtowerSample.Sample sample() {
        return new WatchtowerSample.Sample(
                12.5, 19.8, 0, -1, -1, 2, List.of(), null, null, List.of(), List.of());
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
        WatchtowerStorage.open(server, nativeDir(), realSource(), LoggerFactory.getLogger("state-sampler-test"));
        assertEquals("sqlite", WatchtowerStorage.engine() != null ? "sqlite" : "json");
    }

    @Test
    void stateSamplerJsonWriteUnchanged() throws Exception {
        ServerContext ctx = new StubServer(server);
        Path state = WatchtowerPaths.statePath(ctx);
        Files.createDirectories(state.getParent());
        Files.writeString(state, "{\"zeta\":1,\"alpha\":2}" + System.lineSeparator(), StandardCharsets.UTF_8);
        StateSampler.recordSample(ctx, sample());

        byte[] bytes = Files.readAllBytes(state);
        String text = new String(bytes, StandardCharsets.UTF_8);
        JsonObject parsed = JsonParser.parseString(text).getAsJsonObject();
        Gson pretty = new GsonBuilder().setPrettyPrinting().create();

        assertEquals(pretty.toJson(parsed) + System.lineSeparator(), text);
        assertTrue(text.contains("\n  \"tps_samples\": ["), "pretty-printed");
        assertTrue(text.endsWith("}" + System.lineSeparator()));
        assertEquals(List.of("zeta", "alpha", "tps_samples"), List.copyOf(parsed.keySet()));
        assertEquals(1, parsed.getAsJsonArray("tps_samples").size());
        try (var files = Files.list(state.getParent())) {
            assertTrue(files.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")));
        }
    }

    /**
     * R51 T5a (D30): a world with a handle and no SQLite store installed hands out a view, not a JsonStateStore. The
     * sampler must still take the JSON route: file lock, pretty-printed form, no store write.
     */
    @Test
    void stateSamplerJsonWriteUnchangedWhenAHandleOwnsTheWorld() throws Exception {
        ServerContext ctx = new StubServer(server);
        dev.mcstatus.watchtower.core.storage.StorageHandle handle = ctx.storage();
        assertEquals(dev.mcstatus.watchtower.core.storage.StorageHandle.Engine.JSON, handle.engine());
        Path state = WatchtowerPaths.statePath(ctx);
        Files.createDirectories(state.getParent());
        Files.writeString(state, "{\"zeta\":1}" + System.lineSeparator(), StandardCharsets.UTF_8);
        StateSampler.recordSample(ctx, sample());

        String text = Files.readString(state, StandardCharsets.UTF_8);
        JsonObject parsed = JsonParser.parseString(text).getAsJsonObject();
        Gson pretty = new GsonBuilder().setPrettyPrinting().create();
        assertEquals(pretty.toJson(parsed) + System.lineSeparator(), text, "still the pretty-printed file form");
        assertEquals(List.of("zeta", "tps_samples"), List.copyOf(parsed.keySet()));
    }

    /** R51 T5a (D26): after the world stops, the sampler must not make a state file in a stopped world. */
    @Test
    void stateSamplerWritesNothingAfterTheHandleClosed() throws Exception {
        ServerContext ctx = new StubServer(server);
        ctx.storage().close();
        StateSampler.recordSample(ctx, sample());

        assertFalse(Files.exists(WatchtowerPaths.statePath(ctx)), "no state file after the world stopped");
    }

    @Test
    void stateSamplerSqliteGoesThroughStore() throws Exception {
        openSqlite();
        ServerContext ctx = new StubServer(server);
        StateSampler.recordSample(ctx, sample());
        StateSampler.recordSample(ctx, sample());

        Path state = WatchtowerPaths.statePath(ctx);
        assertFalse(Files.exists(state), "no state file in SQLite mode");
        JsonObject stored = StateStores.at(state).read();
        assertEquals(2, stored.getAsJsonArray("tps_samples").size());
    }

    /** R53 T4d (A5): the sampler writes the same sample shape StateManager does. */
    @Test
    void oneStateSchema() throws Exception {
        ServerContext ctx = new StubServer(server);
        Path state = WatchtowerPaths.statePath(ctx);
        Files.createDirectories(state.getParent());
        StateSampler.recordSample(ctx, sample());
        JsonObject parsed = JsonParser.parseString(Files.readString(state, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject entry = parsed.getAsJsonArray("tps_samples").get(0).getAsJsonObject();
        assertEquals(java.util.Set.of("time", "mspt", "source"), entry.keySet());
        java.time.OffsetDateTime.parse(entry.get("time").getAsString());
        assertEquals("watchtower", entry.get("source").getAsString());
    }

    /** R53 T4d: a state file that is not JSON is kept beside, the sampler starts a new list. */
    @Test
    void brokenStateKeptBeside() throws Exception {
        ServerContext ctx = new StubServer(server);
        Path state = WatchtowerPaths.statePath(ctx);
        Files.createDirectories(state.getParent());
        Files.writeString(state, "{\"tps_samples\": [", StandardCharsets.UTF_8);
        StateSampler.recordSample(ctx, sample());
        JsonObject parsed = JsonParser.parseString(Files.readString(state, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(1, parsed.getAsJsonArray("tps_samples").size());
        try (var files = Files.list(state.getParent())) {
            var kept = files.map(f -> f.getFileName().toString())
                    .filter(n -> n.matches("state\\.broken-.+\\.json")).toList();
            assertEquals(1, kept.size(), kept.toString());
            assertEquals("{\"tps_samples\": [", Files.readString(state.getParent().resolve(kept.get(0))));
        }
    }

    /** R53 T4d: bad entries and a damaged section do not stop the good ones being kept. */
    @Test
    void partialStateKeepsGood() throws Exception {
        ServerContext ctx = new StubServer(server);
        Path state = WatchtowerPaths.statePath(ctx);
        Files.createDirectories(state.getParent());
        String text = Files.readString(Path.of("..", "samples", "collect", "partial-state", "state.json"))
                .replace("@T1@", java.time.Instant.now().minusSeconds(600).toString())
                .replace("@T2@", java.time.ZonedDateTime.now().minusMinutes(5)
                        .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        Files.writeString(state, text, StandardCharsets.UTF_8);
        StateSampler.recordSample(ctx, sample());
        JsonObject parsed = JsonParser.parseString(Files.readString(state, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(3, parsed.getAsJsonArray("tps_samples").size(), "two good old ones plus the new one");
        assertTrue(parsed.has("acknowledged_crashes"), "the rest of the file is untouched");
    }

    private static List<LogRecord> captureWarnings(Class<?> source, Body body) throws Exception {
        List<LogRecord> records = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                records.add(r);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger(source.getName());
        logger.addHandler(handler);
        try {
            body.run();
        } finally {
            logger.removeHandler(handler);
        }
        return records.stream().filter(r -> r.getLevel() == Level.WARNING).toList();
    }

    @FunctionalInterface
    private interface Body {
        void run() throws Exception;
    }

    private static void onServerThread(Body body) throws Exception {
        Throwable[] failure = new Throwable[1];
        Thread t = new Thread(() -> {
            ServerThread.bind(Thread.currentThread());
            try {
                body.run();
            } catch (Throwable e) {
                failure[0] = e;
            } finally {
                ServerThread.unbind();
            }
        }, "Server thread");
        t.start();
        t.join(30_000);
        if (failure[0] != null) {
            throw new AssertionError(failure[0]);
        }
    }

    @Test
    void sampleNowOnServerThreadDoesNotWarn() throws Exception {
        openSqlite();
        ServerContext ctx = new StubServer(server);
        List<LogRecord> warnings = captureWarnings(SqliteRecordCommit.class,
                () -> onServerThread(() -> new WatchtowerScheduler().sampleNow(ctx)));

        assertTrue(warnings.isEmpty(), "unexpected warnings: " + warnings.stream().map(LogRecord::getMessage).toList());
        assertEquals(1, StateStores.at(WatchtowerPaths.statePath(ctx)).read().getAsJsonArray("tps_samples").size());
    }

    /** R53 leftover: a damaged state file that cannot be moved aside warns once, other failures stay at debug. */
    @Test
    void anUnmovableStateFileWarnsOnce() {
        StateSampler.resetWarnedForTest();
        List<String> seen = new ArrayList<>();
        Logger log = (Logger) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {Logger.class}, (proxy, method, args) -> {
                    if (method.getName().equals("warn") || method.getName().equals("debug")) {
                        seen.add(method.getName());
                    }
                    return null;
                });
        java.io.IOException unmoved = new dev.mcstatus.watchtower.core.report.state.StateFile.NotMovedException(
                "state.json is damaged and could not be moved aside, so it was not overwritten.");
        StateSampler.logWriteFailure(log, unmoved);
        StateSampler.logWriteFailure(log, unmoved);
        StateSampler.logWriteFailure(log, new java.io.IOException("disk full"));
        assertEquals(List.of("warn", "debug", "debug"), seen);
        StateSampler.resetWarnedForTest();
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
            return LoggerFactory.getLogger("test");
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
