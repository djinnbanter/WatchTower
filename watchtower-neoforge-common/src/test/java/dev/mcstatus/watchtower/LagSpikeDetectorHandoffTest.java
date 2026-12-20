package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lag streak saves and incident captures leave the tick. The calm path queues nothing.
 */
class LagSpikeDetectorHandoffTest {

    @TempDir
    Path serverDir;

    @AfterEach
    void tearDown() {
        LagSpikeDetector.reset();
        WatchtowerDiskWriter.stop();
        WatchtowerDiskWriter.start();
    }

    @Test
    void onLiveSampleReturnsUntilTheSeedFinishes() throws Exception {
        LagSpikeDetector.reset();
        writeConf();
        writeState(0, 0, 0);
        ServerContext server = new StubContext(serverDir);
        for (int i = 0; i < 5; i++) {
            LagSpikeDetector.onLiveSample(server, 20.0, 400.0);
        }
        JsonObject state = readState();
        assertEquals(0, state.get("lag_breach_streak").getAsInt(),
                "samples before the seed must not write a streak");
        assertFalse(Files.isDirectory(serverDir.resolve("watchtower").resolve("incidents")),
                "samples before the seed must not open an incident");
    }

    @Test
    void calmServerSubmitsNothingAfterTheHealthyReset() throws Exception {
        ServerContext server = seeded(0, 11, 0);
        String before = Files.readString(statePath(), StandardCharsets.UTF_8);
        holdWriter(() -> {
            for (int i = 0; i < 5; i++) {
                LagSpikeDetector.onLiveSample(server, 20.0, 10.0);
            }
        });
        assertEquals(before, Files.readString(statePath(), StandardCharsets.UTF_8),
                "after 10 healthy samples the calm path submits nothing");
    }

    @Test
    void streakChangeIsQueuedInsteadOfWrittenInline() throws Exception {
        ServerContext server = seeded(0, 0, 0);
        AtomicBoolean sawStale = new AtomicBoolean(false);
        holdWriter(() -> {
            LagSpikeDetector.onLiveSample(server, 20.0, 10.0);
            try {
                sawStale.set(readState().get("lag_healthy_streak").getAsInt() == 0);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        assertTrue(sawStale.get(), "the streak must still be the old value while the writer is busy");
        assertEquals(1, readState().get("lag_healthy_streak").getAsInt(),
                "the queued task re-loads state and stores the new healthy streak");
    }

    @Test
    void minuteSnapshotDoesNotWalkEntities() throws Exception {
        String text = Files.readString(Path.of(
                "../mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerSampler.java"),
                StandardCharsets.UTF_8);
        String collect = method(text, "public static WatchtowerSample.Sample collect(MinecraftServer server)");
        String light = method(text, "public static WatchtowerSample.Sample collectLight(MinecraftServer server)");
        assertFalse(collect.contains("getAllEntities"),
                "the minute snapshot copies entitySnapshot() and does not iterate entities");
        assertTrue(collect.contains("entitySnapshot()"));
        assertTrue(light.contains("getAllEntities"),
                "collectLight still walks entities on the tick");
        int lightTotals = collect.indexOf("cached.census() == null");
        int censusRows = collect.indexOf("dimensionsFromCensus");
        assertTrue(lightTotals >= 0 && censusRows > lightTotals,
                "dimension rows are copied only when the last scan was the census");
        assertTrue(collect.contains("lightDimensions()"),
                "after a light count the snapshot keeps that count's own dimension rows");
    }

    @Test
    void autoCaptureCopiesPlayersOnTheTick() throws Exception {
        AtomicBoolean playersReadOnWriter = new AtomicBoolean();
        ServerContext server = new StubContext(serverDir) {
            @Override
            public int playerCount() {
                if ("watchtower-disk-writer".equals(Thread.currentThread().getName())) {
                    playersReadOnWriter.set(true);
                }
                return 4;
            }

            @Override
            public List<OnlinePlayerView> onlinePlayers() {
                if ("watchtower-disk-writer".equals(Thread.currentThread().getName())) {
                    playersReadOnWriter.set(true);
                }
                return List.of(new OnlinePlayerView("Ada", "u1", 12, "minecraft:overworld"));
            }

            @Override
            public double smoothedMspt() {
                // The spike is over by the time the writer runs.
                return "watchtower-disk-writer".equals(Thread.currentThread().getName()) ? 10 : 80;
            }
        };
        LagSpikeDetector.reset();
        writeConf();
        writeState(0, 0, 0);
        LagSpikeDetector.seed(server);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        for (int i = 0; i < 3; i++) {
            // The live sample says 90. The incident records the smoothed 80 copied on the tick, as it always has.
            LagSpikeDetector.onLiveSample(server, 20.0, 90.0);
        }
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));

        assertFalse(playersReadOnWriter.get(),
                "the writer must not call onlinePlayers() or playerCount()");
        JsonObject incident = readIncident();
        assertEquals(4, incident.get("players_online").getAsInt());
        assertEquals("Ada", incident.getAsJsonArray("players").get(0).getAsJsonObject().get("name").getAsString());
        assertEquals("auto_mspt", incident.get("trigger").getAsString());
        assertEquals(80.0, incident.get("mspt").getAsDouble(),
                "the incident records the tick time that opened it, not a later read on the writer");
        assertEquals(12.5, incident.get("tps").getAsDouble());

        String detector = Files.readString(
                Path.of("src/main/java/dev/mcstatus/watchtower/LagSpikeDetector.java"),
                StandardCharsets.UTF_8);
        String writer = method(detector, "private static void writeCapturedIncident");
        assertFalse(writer.contains("onlinePlayers("));
        assertFalse(writer.contains("playerCount("));
        assertFalse(writer.contains("smoothedMspt("));
        String tick = method(detector, "private static void maybeCapture");
        int copy = tick.indexOf("List.copyOf");
        int submit = tick.indexOf("WatchtowerDiskWriter.submit");
        assertTrue(copy >= 0 && submit > copy, "the player list is copied on the tick, before submit");
        assertTrue(tick.contains("playerCount()"));
        assertTrue(tick.contains("onlinePlayers()"));
        assertTrue(tick.contains("smoothedMspt()"));
    }

    @Test
    void failedCaptureStillSavesTheCooldownAndClearsTheBreach() throws Exception {
        ServerContext server = seeded(0, 0, 0);
        // A plain file where the incidents folder should be makes the incident write fail.
        Path blocked = serverDir.resolve(WatchtowerFiles.ROOT).resolve(WatchtowerFiles.INCIDENTS_DIR);
        Files.writeString(blocked, "not a folder", StandardCharsets.UTF_8);

        for (int i = 0; i < 3; i++) {
            LagSpikeDetector.onLiveSample(server, 20.0, 80.0);
        }
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));

        JsonObject state = readState();
        assertEquals(0, state.get("lag_breach_streak").getAsInt(),
                "memory cleared the breach when it queued the capture, so the file must not keep 3");
        assertTrue(state.get("last_lag_incident_at").getAsLong() > 0,
                "memory is in cooldown, so the file must record the same incident time");
    }

    @Test
    void diskWriterSaysWhetherATaskWasQueued() {
        assertTrue(WatchtowerDiskWriter.submit("queued", () -> { }));
        assertFalse(WatchtowerDiskWriter.submit("nothing", null));
    }

    @Test
    void stoppingTheDiskWriterStartsANewGeneration() {
        WatchtowerDiskWriter.submit("first", () -> { });
        int before = WatchtowerDiskWriter.generation();
        WatchtowerDiskWriter.stop();
        assertEquals(before + 1, WatchtowerDiskWriter.generation(),
                "a caller holding a queued flag must be able to tell its task may have been dropped");
    }

    @Test
    void streakReadsZeroWhenTheLagCheckIsOff() throws Exception {
        // Behaviour test (T16): replaces the source-text check. A live streak is zeroed once the check is off.
        ServerContext server = seeded(3, 0, 0);
        assertEquals(3, LagSpikeDetector.breachStreak(), "the seeded streak is live");
        Path conf = serverDir.resolve("watchtower").resolve("watchtower.conf");
        Files.writeString(conf, Files.readString(conf, StandardCharsets.UTF_8)
                .replace("LAG_INCIDENT_ENABLED=true", "LAG_INCIDENT_ENABLED=false"), StandardCharsets.UTF_8);
        LagSpikeDetector.refreshConfig(server);
        LagSpikeDetector.onLiveSample(server, 20.0, 80.0);
        assertEquals(0, LagSpikeDetector.breachStreak(), "with the lag check off lag.streak_seconds reads 0");
    }

    @Test
    void lagConfigLoadsOffTheTickAndWaitsForTheTtl() throws Exception {
        LagSpikeDetector.reset();
        writeConf();
        ServerContext server = new StubContext(serverDir);
        assertEquals(null, LagSpikeDetector.config(server), "the tick accessor never loads");

        LagSpikeDetector.refreshConfigIfStale(server);
        assertEquals(50.0, LagSpikeDetector.config(server).msptWarn(), "a null config recovers on the host thread");

        Path conf = serverDir.resolve("watchtower").resolve("watchtower.conf");
        Files.writeString(conf, Files.readString(conf, StandardCharsets.UTF_8).replace("MSPT_WARN=50", "MSPT_WARN=70"),
                StandardCharsets.UTF_8);
        // The edit has the same length as the old text. The conf store tells a changed file by its mtime and size, and
        // Linux filesystems stamp mtime in coarse ticks, so two writes a few ms apart can look alike. A person's edit
        // comes later than that: move the stamp on the way a later edit would.
        Files.setLastModifiedTime(conf, java.nio.file.attribute.FileTime.fromMillis(
                Files.getLastModifiedTime(conf).toMillis() + 5_000L));
        LagSpikeDetector.refreshConfigIfStale(server);
        assertEquals(50.0, LagSpikeDetector.config(server).msptWarn(), "no reload inside the 10s window");
        LagSpikeDetector.refreshConfig(server);
        assertEquals(70.0, LagSpikeDetector.config(server).msptWarn());
    }

    @Test
    void failedSeedUsesDefaultsAndStillDetectsLag() throws Exception {
        LagSpikeDetector.reset();
        writeConf();
        writeState(4, 3, 50);
        ServerContext server = new StubContext(serverDir);
        LagSpikeDetector.failSeedsForTest(new IllegalStateException("state unreadable"), 3);
        LagSpikeDetector.seed(server);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        LagSpikeDetector.onLiveSample(server, 20.0, 10.0);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        JsonObject state = readState();
        assertEquals(1, state.get("lag_healthy_streak").getAsInt(),
                "a failed seed must not leave detection off, and must not keep the unread streak");
        assertEquals(0, state.get("lag_breach_streak").getAsInt(),
                "the defaults a failed seed runs on are the ones the next boot reads");
    }

    @Test
    void seedReadIsRetriedBeforeFallingBackToDefaults() throws Exception {
        LagSpikeDetector.reset();
        writeConf();
        writeState(0, 7, 0);
        ServerContext server = new StubContext(serverDir);
        LagSpikeDetector.failSeedsForTest(new IllegalStateException("busy for a moment"), 1);
        LagSpikeDetector.seed(server);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        LagSpikeDetector.onLiveSample(server, 20.0, 10.0);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        assertEquals(8, readState().get("lag_healthy_streak").getAsInt(),
                "one failed read must not throw away the saved streak");
    }

    @Test
    void clearedLagIssueIsMarkedResolvedAfterTheWait() throws Exception {
        LagSpikeDetector.reset();
        writeConf();
        long now = Instant.now().getEpochSecond();
        writeState(0, 11, now - 500);
        JsonObject entry = new JsonObject();
        entry.addProperty("id", "LAG-test");
        entry.addProperty("resolved", false);
        entry.addProperty("resolved_at_epoch", now - 120);
        com.google.gson.JsonArray entries = new com.google.gson.JsonArray();
        entries.add(entry);
        JsonObject lag = new JsonObject();
        lag.add("entries", entries);
        lag.addProperty("active_count", 0);
        JsonObject cache = new JsonObject();
        cache.add("lag_issues", lag);
        Path ops = serverDir.resolve(WatchtowerFiles.ROOT).resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        Files.writeString(ops, cache.toString(), StandardCharsets.UTF_8);

        ServerContext server = new StubContext(serverDir);
        LagSpikeDetector.setResolveConfirmDelayForTest(0);
        LagSpikeDetector.seed(server);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        LagSpikeDetector.onLiveSample(server, 20.0, 10.0);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));

        JsonObject after = JsonParser.parseString(Files.readString(ops, StandardCharsets.UTF_8)).getAsJsonObject();
        assertTrue(after.getAsJsonObject("lag_issues").getAsJsonArray("entries").get(0).getAsJsonObject()
                        .get("resolved").getAsBoolean(),
                "an issue that cleared and then stayed healthy must end up resolved");

        String settled = Files.readString(ops, StandardCharsets.UTF_8);
        for (int i = 0; i < 5; i++) {
            LagSpikeDetector.onLiveSample(server, 20.0, 10.0);
        }
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        assertEquals(settled, Files.readString(ops, StandardCharsets.UTF_8),
                "once every issue is resolved the calm path goes back to writing nothing");
    }

    @Test
    void incidentInputsAreCopiedOnceAndBuiltLater() throws Exception {
        writeConf();
        Thread caller = Thread.currentThread();
        AtomicBoolean readElsewhere = new AtomicBoolean();
        ServerContext server = new StubContext(serverDir) {
            @Override
            public double smoothedMspt() {
                if (Thread.currentThread() != caller) {
                    readElsewhere.set(true);
                    return 99;
                }
                return 10;
            }

            @Override
            public int playerCount() {
                if (Thread.currentThread() != caller) {
                    readElsewhere.set(true);
                }
                return 3;
            }
        };
        OpsScanService.IncidentInputs inputs = OpsScanService.captureIncidentInputs(server);
        assertEquals(10.0, inputs.mspt());
        assertEquals(3, inputs.playersOnline());

        java.util.concurrent.atomic.AtomicReference<JsonObject> built = new java.util.concurrent.atomic.AtomicReference<>();
        Thread builder = new Thread(() -> built.set(OpsScanService.buildManualIncident(server, "note", "manual", inputs)));
        builder.start();
        builder.join(10_000);
        assertFalse(readElsewhere.get(), "building from copied inputs must not read the live server again");
        assertEquals(10.0, built.get().get("mspt").getAsDouble());
        assertEquals(3, built.get().get("players_online").getAsInt());
        assertEquals("note", built.get().get("note").getAsString());
    }

    @Test
    void stampThenConfirmGoesThroughTheTaskReArm() throws Exception {
        LagSpikeDetector.reset();
        writeConf();
        long now = Instant.now().getEpochSecond();
        writeState(0, 11, now - 500);
        Path ops = writeLagEntry(null);
        ServerContext server = new StubContext(serverDir);
        LagSpikeDetector.setResolveConfirmDelayForTest(0);
        LagSpikeDetector.seed(server);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));

        // First pass: stamps when the issue cleared. It is not resolved yet.
        LagSpikeDetector.onLiveSample(server, 20.0, 10.0);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        JsonObject stamped = lagEntry(ops);
        assertTrue(stamped.has("resolved_at_epoch"), "the first pass stamps the clear time");
        assertFalse(stamped.get("resolved").getAsBoolean());

        // A minute passes (the stamp is moved back instead of waiting).
        writeLagEntry(now - 120);
        LagSpikeDetector.onLiveSample(server, 20.0, 10.0);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        assertTrue(lagEntry(ops).get("resolved").getAsBoolean(),
                "the first pass must ask for the second one, or the issue stays open until restart");
    }

    @Test
    void aManualPinArmsTheResolveConfirm() throws Exception {
        ServerContext server = seeded(0, 11, 0);
        LagSpikeDetector.setResolveConfirmDelayForTest(0);
        JsonObject incident = OpsScanService.buildManualIncident(server, "pin", "manual");
        OpsScanService.writeIncident(server, incident);
        Path ops = serverDir.resolve(WatchtowerFiles.ROOT).resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        assertFalse(lagEntry(ops).has("resolved_at_epoch"));

        LagSpikeDetector.onLiveSample(server, 20.0, 10.0);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        assertTrue(lagEntry(ops).has("resolved_at_epoch"),
                "a pinned incident on a calm server must not stay an open lag issue until restart");
    }

    @Test
    void aManualPinIsResolvedWhenTheLagCheckIsOff() throws Exception {
        // RC A8 (tidy-up L89): with LAG_INCIDENT_ENABLED=false the pinned incident's lag issue stayed open for good.
        ServerContext server = seededWithTheLagCheckOff();
        JsonObject incident = OpsScanService.buildManualIncident(server, "pin", "manual");
        OpsScanService.writeIncident(server, incident);
        Path ops = serverDir.resolve(WatchtowerFiles.ROOT).resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        assertFalse(lagEntry(ops).has("resolved_at_epoch"));

        LagSpikeDetector.onLiveSample(server, 20.0, 10.0);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        assertTrue(lagEntry(ops).has("resolved_at_epoch"),
                "a pinned incident on a calm server resolves even with the lag check off");
        assertEquals(0, LagSpikeDetector.breachStreak(), "the check stays off: no streak");
    }

    @Test
    void aManualPinStaysOpenWhileLaggingWithTheLagCheckOff() throws Exception {
        ServerContext server = seededWithTheLagCheckOff();
        JsonObject incident = OpsScanService.buildManualIncident(server, "pin", "manual");
        OpsScanService.writeIncident(server, incident);
        Path ops = serverDir.resolve(WatchtowerFiles.ROOT).resolve(WatchtowerFiles.OPS_CACHE_FILENAME);

        for (int i = 0; i < 5; i++) {
            LagSpikeDetector.onLiveSample(server, 20.0, 400.0);
        }
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        assertFalse(lagEntry(ops).has("resolved_at_epoch"), "a lagging server does not resolve the pin");
        assertEquals(0, LagSpikeDetector.breachStreak(), "the check stays off: no streak");
        try (Stream<Path> files = Files.list(serverDir.resolve(WatchtowerFiles.ROOT)
                .resolve(WatchtowerFiles.INCIDENTS_DIR))) {
            assertEquals(1, files.filter(p -> p.getFileName().toString().endsWith(".json")).count(),
                    "the check stays off: no auto incident");
        }
    }

    private ServerContext seededWithTheLagCheckOff() throws Exception {
        ServerContext server = seeded(0, 11, 0);
        Path conf = serverDir.resolve("watchtower").resolve("watchtower.conf");
        Files.writeString(conf, Files.readString(conf, StandardCharsets.UTF_8)
                .replace("LAG_INCIDENT_ENABLED=true", "LAG_INCIDENT_ENABLED=false"), StandardCharsets.UTF_8);
        LagSpikeDetector.refreshConfig(server);
        LagSpikeDetector.setResolveConfirmDelayForTest(0);
        return server;
    }

    private Path writeLagEntry(Long resolvedAtEpoch) throws Exception {
        JsonObject entry = new JsonObject();
        entry.addProperty("id", "LAG-test");
        entry.addProperty("resolved", false);
        if (resolvedAtEpoch != null) {
            entry.addProperty("resolved_at_epoch", resolvedAtEpoch);
        }
        com.google.gson.JsonArray entries = new com.google.gson.JsonArray();
        entries.add(entry);
        JsonObject lag = new JsonObject();
        lag.add("entries", entries);
        lag.addProperty("active_count", 0);
        JsonObject cache = new JsonObject();
        cache.add("lag_issues", lag);
        Path ops = serverDir.resolve(WatchtowerFiles.ROOT).resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        Files.createDirectories(ops.getParent());
        Files.writeString(ops, cache.toString(), StandardCharsets.UTF_8);
        return ops;
    }

    private static JsonObject lagEntry(Path ops) throws Exception {
        return JsonParser.parseString(Files.readString(ops, StandardCharsets.UTF_8)).getAsJsonObject()
                .getAsJsonObject("lag_issues").getAsJsonArray("entries").get(0).getAsJsonObject();
    }

    @Test
    void bindSubmitsOneSeedRead() throws Exception {
        String text = Files.readString(
                Path.of("src/main/java/dev/mcstatus/watchtower/LiveMetricsService.java"),
                StandardCharsets.UTF_8);
        String bind = method(text, "public void bindServer");
        int first = bind.indexOf("LagSpikeDetector.seed(");
        int second = bind.indexOf("LagSpikeDetector.seed(", first + 1);
        assertTrue(first >= 0, "bind submits one seed read");
        assertTrue(second < 0, "bind submits one seed read");

        String detector = Files.readString(
                Path.of("src/main/java/dev/mcstatus/watchtower/LagSpikeDetector.java"),
                StandardCharsets.UTF_8);
        String seed = method(detector, "public static void seed");
        assertEquals(1, count(seed, "WatchtowerDiskWriter.submit"),
                "the seed is one disk-writer task");
        assertTrue(method(detector, "private static void loadSeed").contains("readSeed(server)")
                        && method(detector, "private static void readSeed").contains("StateManager.getLagBreachStreak"),
                "the seed task re-loads state");
    }

    private ServerContext seeded(int breach, int healthy, long lastIncident) throws Exception {
        LagSpikeDetector.reset();
        writeConf();
        writeState(breach, healthy, lastIncident);
        ServerContext server = new StubContext(serverDir);
        LagSpikeDetector.seed(server);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        return server;
    }

    private void holdWriter(Runnable whileHeld) throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        WatchtowerDiskWriter.submit("hold", () -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
        });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        try {
            whileHeld.run();
        } finally {
            release.countDown();
            WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        }
    }

    private void writeConf() throws Exception {
        Path conf = serverDir.resolve("watchtower").resolve("watchtower.conf");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, """
                LOOKBACK_HOURS=24
                INCREMENTAL=true
                LAG_INCIDENT_ENABLED=true
                MSPT_WARN=50
                TPS_WARN=19.5
                SPARK_AUTO_CAPTURE_ON_LAG=false
                """, StandardCharsets.UTF_8);
    }

    private void writeState(int breach, int healthy, long lastIncident) throws Exception {
        Path state = statePath();
        Files.createDirectories(state.getParent());
        JsonObject json = new JsonObject();
        json.addProperty("lag_breach_streak", breach);
        json.addProperty("lag_healthy_streak", healthy);
        json.addProperty("last_lag_incident_at", lastIncident);
        Files.writeString(state, json.toString(), StandardCharsets.UTF_8);
    }

    private JsonObject readState() throws Exception {
        return JsonParser.parseString(Files.readString(statePath(), StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private Path statePath() {
        return serverDir.resolve(WatchtowerFiles.ROOT).resolve(WatchtowerFiles.STATE_FILENAME);
    }

    private JsonObject readIncident() throws Exception {
        Path dir = serverDir.resolve(WatchtowerFiles.ROOT).resolve(WatchtowerFiles.INCIDENTS_DIR);
        assertTrue(Files.isDirectory(dir), "capture wrote an incident");
        try (Stream<Path> files = Files.list(dir)) {
            Path incident = files.filter(p -> p.getFileName().toString().endsWith(".json")).findFirst()
                    .orElseThrow(() -> new AssertionError("capture wrote an incident"));
            return JsonParser.parseString(Files.readString(incident, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static int count(String text, String needle) {
        int n = 0;
        int from = 0;
        while (true) {
            int at = text.indexOf(needle, from);
            if (at < 0) {
                return n;
            }
            n++;
            from = at + needle.length();
        }
    }

    private static String method(String text, String signature) {
        int start = text.indexOf(signature);
        assertTrue(start >= 0, "missing " + signature);
        int brace = text.indexOf('{', start);
        int depth = 0;
        for (int i = brace; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return text.substring(start, i + 1);
                }
            }
        }
        throw new AssertionError("unclosed " + signature);
    }

    private static class StubContext implements ServerContext {
        private final Path dir;

        StubContext(Path dir) {
            this.dir = dir;
        }

        @Override
        public Path serverDirectory() {
            return dir;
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
            return LoggerFactory.getLogger(LagSpikeDetectorHandoffTest.class);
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
            return 10;
        }

        @Override
        public WatchtowerSample.SessionMspt sessionMspt() {
            return new WatchtowerSample.SessionMspt(0, 0, 0, 0, Instant.EPOCH);
        }
    }
}
