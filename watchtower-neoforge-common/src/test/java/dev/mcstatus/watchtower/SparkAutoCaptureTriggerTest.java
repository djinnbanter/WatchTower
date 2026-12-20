package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.SparkProfileEntry;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class SparkAutoCaptureTriggerTest {

    @TempDir
    Path temp;

    Path statePath;
    Path opsCachePath;
    Path incidentsDir;
    TestJobExecutors exec;
    Jobs jobs;

    // R49 T4b: the trigger runs on Jobs. The test executor and an inline, bound server thread replace polling
    // with sleeps; the assertions are the same.
    @BeforeEach
    void setUp() throws Exception {
        exec = new TestJobExecutors();
        jobs = new Jobs(exec.clock(), exec, LoggerFactory.getLogger("SparkAutoCaptureTriggerTest"));
        jobs.bindServerExecutor(Runnable::run);
        ServerThread.bind(Thread.currentThread());
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        state.bindJobs(jobs);
        ModRuntime.bindServices(state, null);
        Path wt = temp.resolve("watchtower");
        Files.createDirectories(wt);
        statePath = wt.resolve("state.json");
        opsCachePath = wt.resolve("ops-cache.json");
        incidentsDir = wt.resolve("incidents");
        Files.createDirectories(incidentsDir);
        Files.writeString(statePath, "{}");
        Files.writeString(opsCachePath, "{\"schema_version\":1}");
        SparkAutoCaptureTrigger.get().resetInFlightForTests();
    }

    @AfterEach
    void tearDown() {
        SparkAutoCaptureTrigger.get().resetInFlightForTests();
        ModRuntime.clear();
        ServerThread.unbind();
    }

    @Test
    void topNonVanillaMods_skipsVanillaAndLimits() {
        JsonObject profile = new JsonObject();
        JsonArray rollups = new JsonArray();
        rollups.add(modRow("minecraft", 50));
        rollups.add(modRow("neoforge", 20));
        rollups.add(modRow("create", 34.2));
        rollups.add(modRow("jei", 12));
        rollups.add(modRow("forge", 5));
        rollups.add(modRow("botania", 8));
        profile.add("mod_rollups", rollups);

        JsonArray top = SparkAutoCaptureTrigger.topNonVanillaMods(profile, 3);
        assertEquals(3, top.size());
        assertEquals("create", top.get(0).getAsJsonObject().get("mod_id").getAsString());
        assertEquals("jei", top.get(1).getAsJsonObject().get("mod_id").getAsString());
        assertEquals("botania", top.get(2).getAsJsonObject().get("mod_id").getAsString());
    }

    @Test
    void topNonVanillaMods_sortsByPctWhenUnsorted() {
        JsonObject profile = new JsonObject();
        JsonArray rollups = new JsonArray();
        rollups.add(modRow("botania", 8));
        rollups.add(modRow("create", 34.2));
        rollups.add(modRow("jei", 12));
        profile.add("mod_rollups", rollups);

        JsonArray top = SparkAutoCaptureTrigger.topNonVanillaMods(profile, 2);
        assertEquals(2, top.size());
        assertEquals("create", top.get(0).getAsJsonObject().get("mod_id").getAsString());
        assertEquals("jei", top.get(1).getAsJsonObject().get("mod_id").getAsString());
    }

    @Test
    void schedule_noopWhenToggleOff() {
        FakeServer server = new FakeServer(temp, true);
        ReportConfig config = ReportConfig.builder()
                .sparkEnabled(true)
                .sparkAutoCaptureOnLag(false)
                .build();

        SparkAutoCaptureTrigger.schedule(server, "inc-1", config, statePath, opsCachePath, incidentsDir);
        assertTrue(server.commands.isEmpty());
    }

    @Test
    void schedule_noopWhenSparkNotLoaded() {
        FakeServer server = new FakeServer(temp, false);
        ReportConfig config = ReportConfig.builder()
                .sparkEnabled(true)
                .sparkAutoCaptureOnLag(true)
                .build();

        SparkAutoCaptureTrigger.schedule(server, "inc-1", config, statePath, opsCachePath, incidentsDir);
        assertTrue(server.commands.isEmpty());
    }

    @Test
    void schedule_respectsCooldown() throws Exception {
        FakeServer server = new FakeServer(temp, true);
        ReportConfig config = ReportConfig.builder()
                .sparkEnabled(true)
                .sparkAutoCaptureOnLag(true)
                .sparkAutoCaptureCooldownSec(900)
                .build();
        StateManager.setLastSparkAutoCaptureAt(statePath, java.time.Instant.now().getEpochSecond());

        SparkAutoCaptureTrigger.schedule(server, "inc-1", config, statePath, opsCachePath, incidentsDir);
        assertTrue(server.commands.isEmpty());
    }

    @Test
    void schedule_startsProfilerWhenEnabled() throws Exception {
        FakeServer server = new FakeServer(temp, true);
        ReportConfig config = ReportConfig.builder()
                .sparkEnabled(true)
                .sparkAutoCaptureOnLag(true)
                .sparkAutoCaptureWindowSec(5)
                .sparkAutoCaptureCooldownSec(1)
                .build();

        SparkAutoCaptureTrigger.schedule(server, "inc-ok", config, statePath, opsCachePath, incidentsDir);

        assertCommands(server, 1);
        assertEquals("spark profiler start", server.commands.get(0));
        assertTrue(StateManager.getLastSparkAutoCaptureAt(statePath) > 0);

        SparkAutoCaptureTrigger.get().resetInFlightForTests();
    }

    @Test
    void schedule_skipsWhenInFlight() {
        FakeServer server = new FakeServer(temp, true);
        ReportConfig config = ReportConfig.builder()
                .sparkEnabled(true)
                .sparkAutoCaptureOnLag(true)
                .sparkAutoCaptureWindowSec(5)
                .sparkAutoCaptureCooldownSec(1)
                .build();

        SparkAutoCaptureTrigger.schedule(server, "inc-a", config, statePath, opsCachePath, incidentsDir);
        SparkAutoCaptureTrigger.schedule(server, "inc-b", config, statePath, opsCachePath, incidentsDir);

        assertCommands(server, 1);
        assertEquals(1, server.commands.stream().filter(c -> c.contains("start")).count());
        SparkAutoCaptureTrigger.get().resetInFlightForTests();
    }

    @Test
    void schedule_startFailureClearsInFlight() throws Exception {
        FakeServer server = new FakeServer(temp, true);
        server.startOk.set(false);
        ReportConfig config = ReportConfig.builder()
                .sparkEnabled(true)
                .sparkAutoCaptureOnLag(true)
                .sparkAutoCaptureWindowSec(5)
                .sparkAutoCaptureCooldownSec(1)
                .build();

        Path incident = incidentsDir.resolve("inc-fail.json");
        Files.writeString(incident, "{\"id\":\"inc-fail\",\"severity\":\"critical\",\"mspt\":100,\"tps\":10}");

        SparkAutoCaptureTrigger.schedule(server, "inc-fail", config, statePath, opsCachePath, incidentsDir);
        assertCommands(server, 1);
        assertEquals("spark profiler start", server.commands.get(0));

        server.commands.clear();
        server.startOk.set(true);
        StateManager.setLastSparkAutoCaptureAt(statePath, 0); // allow immediate retry in test
        SparkAutoCaptureTrigger.schedule(server, "inc-fail-2", config, statePath, opsCachePath, incidentsDir);
        assertCommands(server, 1);
        assertEquals("spark profiler start", server.commands.get(0));
        SparkAutoCaptureTrigger.get().resetInFlightForTests();
    }

    @Test
    void schedule_startFailureAppliesShortCooldown() throws Exception {
        FakeServer server = new FakeServer(temp, true);
        server.startOk.set(false);
        ReportConfig config = ReportConfig.builder()
                .sparkEnabled(true)
                .sparkAutoCaptureOnLag(true)
                .sparkAutoCaptureWindowSec(5)
                .sparkAutoCaptureCooldownSec(900)
                .build();

        Path incident = incidentsDir.resolve("inc-fail-cd.json");
        Files.writeString(incident, "{\"id\":\"inc-fail-cd\",\"severity\":\"critical\",\"mspt\":100,\"tps\":10}");

        SparkAutoCaptureTrigger.schedule(server, "inc-fail-cd", config, statePath, opsCachePath, incidentsDir);
        assertCommands(server, 1);

        long last = StateManager.getLastSparkAutoCaptureAt(statePath);
        long now = java.time.Instant.now().getEpochSecond();
        // Failure cooldown leaves ~60s remaining against a 900s full cooldown.
        assertTrue(now - last < 900);
        assertTrue(now - last >= SparkAutoCaptureTrigger.FAILURE_COOLDOWN_SEC - 5);

        SparkAutoCaptureTrigger.get().resetInFlightForTests();
    }

    @Test
    void inMemoryStoreReceivesTheLagIncidentAndNoFileIsWritten() throws Exception {
        Files.delete(opsCachePath);
        InMemoryOpsStore memory = new InMemoryOpsStore();
        FakeServer server = new FakeServer(temp, true);
        server.startOk.set(false);
        ReportConfig config = ReportConfig.builder()
                .sparkEnabled(true)
                .sparkAutoCaptureOnLag(true)
                .sparkAutoCaptureWindowSec(5)
                .sparkAutoCaptureCooldownSec(1)
                .build();
        Files.writeString(incidentsDir.resolve("inc-mem.json"),
                "{\"id\":\"inc-mem\",\"severity\":\"critical\",\"mspt\":100,\"tps\":10}");

        SparkAutoCaptureTrigger.schedule(server, "inc-mem", config, statePath, memory, incidentsDir);
        assertCommands(server, 1);

        assertFalse(Files.exists(opsCachePath));
        assertTrue(memory.readDocument().has(OpsCacheSchema.LAG_ISSUES));
        assertTrue(memory.seq() >= 1);
        SparkAutoCaptureTrigger.get().resetInFlightForTests();
    }

    @Test
    void alreadyProfilingSkipsTheCaptureAndSaysSo() throws Exception {
        FakeServer server = new FakeServer(temp, true);
        server.startOutcome = ServerContext.SparkOutcome.ALREADY_RUNNING;
        Files.writeString(incidentsDir.resolve("inc-busy.json"),
                "{\"id\":\"inc-busy\",\"severity\":\"critical\",\"mspt\":100,\"tps\":10}");

        SparkAutoCaptureTrigger.schedule(server, "inc-busy", enabled(), statePath, opsCachePath, incidentsDir);
        exec.runAll();

        assertEquals(List.of("spark profiler start"), server.commands, "no stop: the admin's profile is left alone");
        assertFalse(SparkAutoCaptureTrigger.get().isInFlight());
        JsonObject auto = incident("inc-busy").getAsJsonObject("spark_auto_capture");
        assertEquals("skipped", auto.get("status").getAsString());
        assertEquals("Spark was already profiling, so WatchTower did not start its own capture.",
                auto.get("message").getAsString());
        assertFalse(auto.has("error"));
    }

    @Test
    void startRefusedWithNoServerEndsTheCapture() throws Exception {
        jobs.bindServerExecutor(null);
        FakeServer server = new FakeServer(temp, true);
        Files.writeString(incidentsDir.resolve("inc-gone.json"),
                "{\"id\":\"inc-gone\",\"severity\":\"critical\",\"mspt\":100,\"tps\":10}");

        SparkAutoCaptureTrigger.schedule(server, "inc-gone", enabled(), statePath, opsCachePath, incidentsDir);

        assertTrue(server.commands.isEmpty());
        assertFalse(SparkAutoCaptureTrigger.get().isInFlight());
        assertEquals("failed", incident("inc-gone").getAsJsonObject("spark_auto_capture").get("status").getAsString());
    }

    @Test
    void watchdogAfterAStartedCaptureDoesNothing() throws Exception {
        List<Runnable> serverQueue = new ArrayList<>();
        jobs.bindServerExecutor(serverQueue::add);
        FakeServer server = new FakeServer(temp, true);
        Files.writeString(incidentsDir.resolve("inc-race.json"),
                "{\"id\":\"inc-race\",\"severity\":\"critical\",\"mspt\":100,\"tps\":10}");

        SparkAutoCaptureTrigger.schedule(server, "inc-race", enabled(), statePath, opsCachePath, incidentsDir);
        serverQueue.remove(0).run();
        assertEquals(List.of("spark profiler start"), server.commands);
        SparkAutoCaptureTrigger.get().fireStartWatchdogForTests();

        assertTrue(SparkAutoCaptureTrigger.get().isInFlight(), "the capture is still running");
        assertFalse(incident("inc-race").has("spark_auto_capture"));
    }

    @Test
    void watchdogBeforeTheStartEndsItAndTheStartThenDoesNothing() throws Exception {
        List<Runnable> serverQueue = new ArrayList<>();
        jobs.bindServerExecutor(serverQueue::add);
        FakeServer server = new FakeServer(temp, true);
        Files.writeString(incidentsDir.resolve("inc-late.json"),
                "{\"id\":\"inc-late\",\"severity\":\"critical\",\"mspt\":100,\"tps\":10}");

        SparkAutoCaptureTrigger.schedule(server, "inc-late", enabled(), statePath, opsCachePath, incidentsDir);
        SparkAutoCaptureTrigger.get().fireStartWatchdogForTests();
        serverQueue.remove(0).run();

        assertTrue(server.commands.isEmpty(), "a late start must not start Spark");
        assertFalse(SparkAutoCaptureTrigger.get().isInFlight());
        assertEquals("failed", incident("inc-late").getAsJsonObject("spark_auto_capture").get("status").getAsString());
    }

    @Test
    void worldStopEndsACaptureInFlight() {
        FakeServer server = new FakeServer(temp, true);

        SparkAutoCaptureTrigger.schedule(server, "inc-stop", enabled(), statePath, opsCachePath, incidentsDir);
        assertTrue(SparkAutoCaptureTrigger.get().isInFlight());
        jobs.stopWorld(java.time.Duration.ofSeconds(1));

        assertFalse(SparkAutoCaptureTrigger.get().isInFlight());
        assertEquals(0, exec.pending(), "no capture job left queued");
    }

    @Test
    void startedCaptureStopsSparkThenLooksForTheProfile() throws Exception {
        FakeServer server = new FakeServer(temp, true);
        Files.writeString(incidentsDir.resolve("inc-run.json"),
                "{\"id\":\"inc-run\",\"severity\":\"critical\",\"mspt\":100,\"tps\":10}");

        SparkAutoCaptureTrigger.schedule(server, "inc-run", enabled(), statePath, opsCachePath, incidentsDir);
        exec.runAll(); // the window ends: stop, then the flush wait is queued
        exec.runAll(); // the flush wait ends: look for the profile

        assertEquals(List.of("spark profiler start", "spark profiler stop --save-to-file"), server.commands);
        assertFalse(SparkAutoCaptureTrigger.get().isInFlight());
        assertEquals("failed", incident("inc-run").getAsJsonObject("spark_auto_capture").get("status").getAsString(),
                "no .sparkprofile in this test server");
    }

    // --- Fix round 1 (D9 M3, M4, M5) ---

    @Test
    void alreadyRunningReplyAfterTheFallbackNeverStopsSpark() throws Exception {
        FakeServer server = new FakeServer(temp, true);
        server.pendingStart = new java.util.concurrent.CompletableFuture<>();
        Files.writeString(incidentsDir.resolve("inc-slow.json"),
                "{\"id\":\"inc-slow\",\"severity\":\"critical\",\"mspt\":100,\"tps\":10}");

        SparkAutoCaptureTrigger.schedule(server, "inc-slow", enabled(), statePath, opsCachePath, incidentsDir);
        exec.runAll(); // the 10 s reply wait ends: the start counts as started
        server.pendingStart.complete(ServerContext.SparkOutcome.ALREADY_RUNNING); // Spark answers late
        exec.runAll(); // the capture window ends
        exec.runAll();

        assertEquals(List.of("spark profiler start"), server.commands, "no stop: the profile is someone else's");
        assertFalse(SparkAutoCaptureTrigger.get().isInFlight());
        assertEquals("skipped", incident("inc-slow").getAsJsonObject("spark_auto_capture").get("status").getAsString());
    }

    /** R51 T5c (D31): a capture holds its ops store for minutes, so it must hold the handle's view, not a raw store. */
    @Test
    void aCaptureQueuedBeforeARebindWritesItsFailureToMemory() throws Exception {
        dev.mcstatus.watchtower.core.storage.StorageHandle handle =
                dev.mcstatus.watchtower.core.storage.StorageHandles.of(temp);
        Path worldState = dev.mcstatus.watchtower.core.WatchtowerFiles.state(temp); // the handle counts through this file
        try {
            handle.install(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.STATE,
                    new dev.mcstatus.watchtower.core.report.JsonStateStore(worldState));
            handle.install(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.OPS,
                    new dev.mcstatus.watchtower.core.ops.JsonOpsStore(opsCachePath, worldState));
            List<Runnable> serverQueue = new ArrayList<>();
            jobs.bindServerExecutor(serverQueue::add);
            FakeServer server = new FakeServer(temp, true);
            Files.writeString(incidentsDir.resolve("inc-rb.json"),
                    "{\"id\":\"inc-rb\",\"severity\":\"critical\",\"mspt\":100,\"tps\":10}");
            // A memory world keeps its incidents in memory: an empty slot refuses there (R65 T10 fix), so the
            // incident the capture reads lives in a memory store, as it does after a real switch to memory.
            handle.install(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.INCIDENTS,
                    dev.mcstatus.watchtower.core.incident.InMemoryIncidentStore.seeded(
                            java.util.Map.of("inc-rb", com.google.gson.JsonParser.parseString(
                                    "{\"id\":\"inc-rb\",\"severity\":\"critical\",\"mspt\":100,\"tps\":10}").getAsJsonObject()),
                            java.util.Map.of("inc-rb", 0L)));

            SparkAutoCaptureTrigger.schedule(server, "inc-rb", enabled(), worldState, opsCachePath, incidentsDir);
            String before = Files.readString(opsCachePath); // what the file holds when the rebind happens
            handle.rebindToMemory(new dev.mcstatus.watchtower.core.storage.StorageHandle.RebindListener() { });
            jobs.stopWorld(java.time.Duration.ofSeconds(1)); // the queued start is refused and the failure is saved

            assertEquals(before, Files.readString(opsCachePath), "the old file store gets no write after the rebind");
            assertTrue(handle.ops().readDocument().has(OpsCacheSchema.LAG_ISSUES),
                    "the failure reached the memory store");
        } finally {
            handle.close();
        }
    }

    @Test
    void startRefusedAtWorldStopSavesAsAServerThreadSave() throws Exception {
        List<Runnable> serverQueue = new ArrayList<>();
        jobs.bindServerExecutor(serverQueue::add);
        FakeServer server = new FakeServer(temp, true);
        Files.writeString(incidentsDir.resolve("inc-shut.json"),
                "{\"id\":\"inc-shut\",\"severity\":\"critical\",\"mspt\":100,\"tps\":10}");
        SpyOps ops = new SpyOps();

        SparkAutoCaptureTrigger.schedule(server, "inc-shut", enabled(), statePath, ops, incidentsDir);
        jobs.stopWorld(java.time.Duration.ofSeconds(1)); // the queued start is refused

        assertTrue(server.commands.isEmpty());
        assertFalse(SparkAutoCaptureTrigger.get().isInFlight());
        assertFalse(ops.saves.isEmpty(), "the failure is written");
        assertTrue(ops.saves.stream().allMatch(Boolean::booleanValue), "as a known server-thread save: " + ops.saves);
    }

    @Test
    void anAnswerOnSparksThreadWritesFromAWorldJob() throws Exception {
        FakeServer server = new FakeServer(temp, true);
        server.pendingStart = new java.util.concurrent.CompletableFuture<>();
        Files.writeString(incidentsDir.resolve("inc-hop.json"),
                "{\"id\":\"inc-hop\",\"severity\":\"critical\",\"mspt\":100,\"tps\":10}");

        SparkAutoCaptureTrigger.schedule(server, "inc-hop", enabled(), statePath, opsCachePath, incidentsDir);
        ServerThread.unbind(); // the reply arrives on Spark's own thread, not the server thread
        server.pendingStart.complete(ServerContext.SparkOutcome.ALREADY_RUNNING);

        assertFalse(incident("inc-hop").has("spark_auto_capture"), "nothing written on Spark's thread");
        exec.runAll();
        assertEquals("skipped", incident("inc-hop").getAsJsonObject("spark_auto_capture").get("status").getAsString());
        assertFalse(SparkAutoCaptureTrigger.get().isInFlight());
    }

    /** Records, per save, whether it ran as a known server-thread save. */
    static final class SpyOps implements dev.mcstatus.watchtower.core.ops.OpsStore {
        final InMemoryOpsStore inner = new InMemoryOpsStore();
        final List<Boolean> saves = new CopyOnWriteArrayList<>();

        @Override
        public JsonObject readDocument() throws java.io.IOException {
            return inner.readDocument();
        }

        @Override
        public com.google.gson.JsonElement readSection(String section) throws java.io.IOException {
            return inner.readSection(section);
        }

        @Override
        public JsonObject save(dev.mcstatus.watchtower.core.ops.OpsChange change) throws java.io.IOException {
            saves.add(dev.mcstatus.watchtower.core.storage.ServerThreadSaves.allowed());
            return inner.save(change);
        }

        @Override
        public void flush() throws java.io.IOException {
            inner.flush();
        }

        @Override
        public void close() throws java.io.IOException {
            inner.close();
        }
    }

    private static ReportConfig enabled() {
        return ReportConfig.builder()
                .sparkEnabled(true)
                .sparkAutoCaptureOnLag(true)
                .sparkAutoCaptureWindowSec(5)
                .sparkAutoCaptureCooldownSec(1)
                .build();
    }

    private JsonObject incident(String id) throws Exception {
        return com.google.gson.JsonParser.parseString(Files.readString(incidentsDir.resolve(id + ".json")))
                .getAsJsonObject();
    }

    @Test
    void applyFailureCooldown_allowsRetryAfterFailureWindow() throws Exception {
        ReportConfig config = ReportConfig.builder().sparkAutoCaptureCooldownSec(900).build();
        StateManager.setLastSparkAutoCaptureAt(statePath, java.time.Instant.now().getEpochSecond());
        SparkAutoCaptureTrigger.applyFailureCooldown(statePath, config);
        long last = StateManager.getLastSparkAutoCaptureAt(statePath);
        long now = java.time.Instant.now().getEpochSecond();
        assertTrue(now - last >= 900 - SparkAutoCaptureTrigger.FAILURE_COOLDOWN_SEC - 2);
        assertTrue(now - last < 900);
    }

    @Test
    void copyToUpload_namesAutoFileAndStaysUnderRoot() throws Exception {
        Path upload = temp.resolve("watchtower").resolve("spark-upload");
        Files.createDirectories(upload);
        Path src = upload.resolve("raw.sparkprofile");
        Files.writeString(src, "spark");
        java.time.Instant now = java.time.Instant.now();
        SparkProfileEntry entry = new SparkProfileEntry(
                "watchtower/spark-upload/raw.sparkprofile",
                "raw.sparkprofile",
                "spark_upload",
                now,
                now,
                5L,
                true
        );
        ReportConfig config = ReportConfig.builder().sparkAutoCaptureCopyToUpload(true).build();
        String rel = SparkAutoCaptureTrigger.copyToUpload(temp, config, entry, "2026-07-19T18-15-12Z");
        assertEquals("watchtower/spark-upload/auto-2026-07-19T18-15-12Z.sparkprofile", rel);
        assertTrue(Files.isRegularFile(temp.resolve(rel)));
    }

    private static JsonObject modRow(String id, double pct) {
        JsonObject o = new JsonObject();
        o.addProperty("mod_id", id);
        o.addProperty("pct", pct);
        o.addProperty("display_name", id);
        return o;
    }

    private static void assertCommands(FakeServer server, int min) {
        assertTrue(server.commands.size() >= min, "expected at least " + min + " commands, got " + server.commands);
    }

    /** Minimal ServerContext for trigger guard / start tests. */
    static final class FakeServer implements ServerContext {
        final Path root;
        final boolean sparkLoaded;
        final List<String> commands = new CopyOnWriteArrayList<>();
        final AtomicBoolean startOk = new AtomicBoolean(true);
        volatile ServerContext.SparkOutcome startOutcome;
        /** When set, the start reply is this future, answered by the test. */
        volatile java.util.concurrent.CompletableFuture<ServerContext.SparkOutcome> pendingStart;

        FakeServer(Path root, boolean sparkLoaded) {
            this.root = root;
            this.sparkLoaded = sparkLoaded;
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
        public boolean runSparkCommand(dev.mcstatus.watchtower.runtime.SparkCommand cmd) {
            String command = cmd.command();
            commands.add(command);
            if (command != null && command.contains("start") && !startOk.get()) {
                return false;
            }
            return true;
        }

        @Override
        public java.util.concurrent.CompletableFuture<ServerContext.SparkOutcome> sparkCommand(
                dev.mcstatus.watchtower.runtime.SparkCommand cmd) {
            if (pendingStart != null && cmd == dev.mcstatus.watchtower.runtime.SparkCommand.PROFILER_START) {
                commands.add(cmd.command());
                return pendingStart;
            }
            if (startOutcome != null && cmd == dev.mcstatus.watchtower.runtime.SparkCommand.PROFILER_START) {
                commands.add(cmd.command());
                return java.util.concurrent.CompletableFuture.completedFuture(startOutcome);
            }
            return ServerContext.super.sparkCommand(cmd);
        }

        @Override
        public boolean isModLoaded(String modId) {
            return sparkLoaded && "spark".equals(modId);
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
            return LoggerFactory.getLogger("SparkAutoCaptureTriggerTest");
        }

        @Override
        public WatchtowerSample.Sample collectSample() {
            return null;
        }

        @Override
        public WatchtowerSample.Sample collectSampleLight() {
            return null;
        }

        @Override
        public List<OnlinePlayerView> onlinePlayers() {
            return new ArrayList<>();
        }

        @Override
        public double smoothedMspt() {
            return 0;
        }

        @Override
        public WatchtowerSample.SessionMspt sessionMspt() {
            return null;
        }
    }
}
