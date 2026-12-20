package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.SparkCollectResult;
import dev.mcstatus.watchtower.core.collect.SparkCollector;
import dev.mcstatus.watchtower.core.collect.SparkPaths;
import dev.mcstatus.watchtower.core.collect.SparkProfileBuilder;
import dev.mcstatus.watchtower.core.collect.SparkProfileEntry;
import dev.mcstatus.watchtower.core.ops.LagIssueBuilder;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.storage.ServerThreadSaves;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.SparkCommand;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Opt-in async Spark profiler capture after a critical lag incident.
 * Dispatches console commands; never uploads to lucko.me.
 */
public final class SparkAutoCaptureTrigger {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private static final long FLUSH_GRACE_SEC = 4L;
    /** After a failed attempt, allow retry sooner than the full success cooldown. */
    static final long FAILURE_COOLDOWN_SEC = 60L;
    /** If the server tick never runs the start runnable, clear inFlight. */
    static final long START_WATCHDOG_SEC = 30L;
    /** The job every capture step runs as (R49): one status line, stopped with the world. */
    static final String JOB = "spark-auto-capture";
    /** How long to wait for Spark's reply to the start command before a dispatched start counts as started. */
    static final long START_REPLY_WAIT_SEC = 10L;

    private static final SparkAutoCaptureTrigger INSTANCE = new SparkAutoCaptureTrigger();

    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    /** The capture in flight, or null. Its queued jobs are cancelled when it ends or by {@link #stop()}. */
    private volatile Capture current;

    private SparkAutoCaptureTrigger() {
    }

    public static SparkAutoCaptureTrigger get() {
        return INSTANCE;
    }

    /** Snapshot for dashboard status; capture lifecycle remains owned by this service. */
    public boolean isInFlight() {
        return inFlight.get();
    }

    /**
     * Schedule a capture after a critical lag incident was written.
     * Safe to call from the live-sample thread — work runs async.
     */
    public static void schedule(
            ServerContext server,
            String incidentId,
            ReportConfig config,
            Path statePath,
            OpsStore ops,
            Path incidentsDir
    ) {
        get().scheduleInternal(server, incidentId, config, statePath, ops, incidentsDir);
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static void schedule(
            ServerContext server,
            String incidentId,
            ReportConfig config,
            Path statePath,
            Path opsCachePath,
            Path incidentsDir
    ) {
        schedule(server, incidentId, config, statePath, StorageHandles.opsStore(opsCachePath, statePath), incidentsDir);
    }

    void scheduleInternal(
            ServerContext server,
            String incidentId,
            ReportConfig config,
            Path statePath,
            OpsStore ops,
            Path incidentsDir
    ) {
        if (server == null || config == null || incidentId == null || incidentId.isBlank()) {
            return;
        }
        if (!config.sparkAutoCaptureOnLag() || !config.sparkEnabled()) {
            return;
        }
        if (!server.isModLoaded("spark")) {
            ModRuntime.logger().debug("Spark auto-capture skipped — spark mod not loaded");
            return;
        }
        if (!inFlight.compareAndSet(false, true)) {
            return;
        }

        long now = Instant.now().getEpochSecond();
        try {
            long last = StateManager.getLastSparkAutoCaptureAt(statePath);
            if (now - last < Math.max(1, config.sparkAutoCaptureCooldownSec())) {
                inFlight.set(false);
                return;
            }
            // Tentative cooldown for storm control while in-flight; rolled back on failure.
            StateManager.setLastSparkAutoCaptureAt(statePath, now);
        } catch (Exception e) {
            inFlight.set(false);
            ModRuntime.logger().debug("Spark auto-capture cooldown check failed: {}", e.toString());
            return;
        }

        int windowSec = Math.max(5, Math.min(300, config.sparkAutoCaptureWindowSec()));
        Instant captureStart = Instant.now();
        ModRuntime.logger().info("Watchtower Spark auto-capture starting for incident {} ({}s window)",
                incidentId, windowSec);

        Jobs jobs = WatchtowerRuntimeState.jobsOf(ModRuntime.state());
        Capture capture = new Capture(jobs, server, config, incidentId, statePath, ops, incidentsDir, captureStart,
                windowSec);
        current = capture;
        Runnable watchdog = () -> {
            if (!capture.settle()) {
                return; // the start ran first
            }
            ModRuntime.logger().warn("Spark auto-capture start watchdog fired for {} — server tick did not run start",
                    incidentId);
            finishFailed(capture, "spark profiler start timed out waiting for server tick");
        };
        capture.watchdog = watchdog;
        try {
            jobs.onWorldStop(JOB, this::stop);
            capture.later(Duration.ofSeconds(START_WATCHDOG_SEC), watchdog);
        } catch (RuntimeException e) {
            if (capture.settle()) {
                finishFailed(capture, WatchtowerRuntimeState.STOPPED_MESSAGE);
            }
            return;
        }

        jobs.onServerThread(JOB, () -> {
            if (!capture.settle()) {
                return; // the watchdog ended this capture first
            }
            try {
                CompletableFuture<ServerContext.SparkOutcome> answer = server.sparkCommand(SparkCommand.PROFILER_START);
                if (!answer.isDone()) {
                    // No telling reply in time: a dispatched start counts as started, as before D15. Spark may
                    // still answer later; that answer can only keep WatchTower off the profile (D9 M3).
                    capture.later(Duration.ofSeconds(START_REPLY_WAIT_SEC), () -> {
                        if (capture.answer()) {
                            afterStart(capture, ServerContext.SparkOutcome.STARTED, null);
                        }
                    });
                }
                answer.whenComplete((outcome, err) -> onAnswer(capture, outcome, err));
            } catch (Exception e) {
                ModRuntime.logger().warn("Spark auto-capture start threw for {}: {}", incidentId, e.toString());
                finishFailedOnServerThread(capture, e.toString());
            }
        }, () -> {
            // Refused at world stop runs on the stopping (server) thread: a known server-thread save (D9 M4).
            if (capture.settle()) {
                finishFailedOnServerThread(capture, WatchtowerRuntimeState.STOPPED_MESSAGE);
            }
        });
    }

    /** Spark answered the start command, on whichever thread it answers from. */
    private void onAnswer(Capture capture, ServerContext.SparkOutcome outcome, Throwable err) {
        if (!capture.answer()) {
            // The reply wait already counted the start as started. A late "already running" still means the
            // profile is someone else's, so the window's end must not stop it (D9 M3).
            if (err == null && outcome == ServerContext.SparkOutcome.ALREADY_RUNNING) {
                capture.foreign = true;
            }
            return;
        }
        if (ServerThread.isCurrent()) {
            afterStart(capture, outcome, err);
            return;
        }
        // Spark's own reply thread: the incident writes run as a world job instead (D9 M5).
        try {
            capture.later(Duration.ZERO, () -> afterStart(capture, outcome, err));
        } catch (RuntimeException e) {
            endCapture(capture);
        }
    }

    /** Acts on Spark's answer to the start command. Runs on the server thread or a world job. */
    private void afterStart(Capture capture, ServerContext.SparkOutcome outcome, Throwable err) {
        if (capture.ended()) {
            return;
        }
        if (err != null || outcome == null || outcome == ServerContext.SparkOutcome.FAILED) {
            finishFailedOnServerThread(capture, err != null ? err.toString()
                    : "spark profiler start failed or already profiling");
            return;
        }
        if (outcome == ServerContext.SparkOutcome.ALREADY_RUNNING) {
            finishSkipped(capture);
            return;
        }
        try {
            capture.later(Duration.ofSeconds(capture.windowSec), () -> stopSpark(capture));
        } catch (RuntimeException e) {
            finishFailedOnServerThread(capture, WatchtowerRuntimeState.STOPPED_MESSAGE);
        }
    }

    /** The window is over: stop Spark on the server thread, then give it time to write the file. */
    private void stopSpark(Capture capture) {
        Runnable thenCollect = () -> {
            try {
                capture.later(Duration.ofSeconds(FLUSH_GRACE_SEC), () -> completeCapture(capture));
            } catch (RuntimeException e) {
                endCapture(capture);
            }
        };
        capture.jobs.onServerThread(JOB, () -> {
            if (capture.foreign) {
                // Spark said, late, that it was already profiling: leave that profile alone (D9 M3).
                finishSkipped(capture);
                return;
            }
            try {
                if (!capture.server.runSparkCommand(SparkCommand.PROFILER_STOP_SAVE)) {
                    ModRuntime.logger().debug("Spark auto-capture stop returned false for {}", capture.incidentId);
                }
            } finally {
                thenCollect.run();
            }
        }, () -> {
            ModRuntime.logger().warn("Spark auto-capture stop timed out for {}", capture.incidentId);
            thenCollect.run();
        });
    }

    /** D-54: someone already runs Spark. Their profile is left alone; the incident says why there is no capture. */
    private void finishSkipped(Capture capture) {
        try {
            ServerThreadSaves.run("spark capture skipped", () -> {
                try {
                    patchIncident(capture.config, capture.incidentId, capture.incidentsDir, capture.ops,
                            capture.statePath, capture.windowSec, null, null, "skipped", null,
                            RulebookText.say("text.spark.auto_capture_already_profiling", Map.of()));
                } catch (Exception e) {
                    ModRuntime.logger().debug("Spark auto-capture skip patch: {}", e.toString());
                }
            });
        } catch (IOException e) {
            ModRuntime.logger().debug("Spark auto-capture skip save: {}", e.toString());
        } finally {
            applyFailureCooldown(capture.statePath, capture.config);
            endCapture(capture);
        }
    }

    /** The flush wait is over: find the new profile, read it and write it on the incident. */
    private void completeCapture(Capture capture) {
        ServerContext server = capture.server;
        ReportConfig config = capture.config;
        String incidentId = capture.incidentId;
        Path statePath = capture.statePath;
        OpsStore ops = capture.ops;
        Path incidentsDir = capture.incidentsDir;
        Instant captureStart = capture.captureStart;
        int windowSec = capture.windowSec;
        try {
            Instant windowEnd = Instant.now().plusSeconds(2);
            String serverDir = server.serverDirectory().toAbsolutePath().toString();
            Optional<SparkProfileEntry> found = SparkCollector.findNewestInMtimeWindow(
                    serverDir, config, captureStart.minusSeconds(2), windowEnd);

            if (found.isEmpty()) {
                patchIncident(config, incidentId, incidentsDir, ops, statePath,
                        windowSec, null, null, "failed",
                        "no new .sparkprofile found after stop");
                applyFailureCooldown(statePath, config);
                return;
            }

            SparkProfileEntry entry = found.get();
            String relativePath = entry.sourcePath();
            if (config.sparkAutoCaptureCopyToUpload()) {
                try {
                    relativePath = copyToUpload(server.serverDirectory(), config, entry, incidentId);
                } catch (Exception e) {
                    ModRuntime.logger().warn("Spark auto-capture copy failed, using original path: {}", e.toString());
                }
            }

            Optional<SparkCollectResult> collected = SparkCollector.readProfile(serverDir, config, relativePath);
            if (collected.isEmpty()) {
                patchIncident(config, incidentId, incidentsDir, ops, statePath,
                        windowSec, relativePath, null, "failed",
                        "could not parse spark profile");
                applyFailureCooldown(statePath, config);
                return;
            }

            JsonObject profile = buildProfile(collected.get(), serverDir, config);
            JsonArray topMods = topNonVanillaMods(profile, 3);
            patchIncident(config, incidentId, incidentsDir, ops, statePath,
                    windowSec, relativePath, topMods, "ok", null);
            // Success: keep full cooldown written at schedule time (or refresh to now).
            try {
                StateManager.setLastSparkAutoCaptureAt(statePath, Instant.now().getEpochSecond());
            } catch (Exception e) {
                ModRuntime.logger().debug("Spark auto-capture success cooldown write failed: {}", e.toString());
            }
            ModRuntime.logger().info("Watchtower Spark auto-capture ok for incident {} → {}",
                    incidentId, relativePath);
        } catch (Exception e) {
            ModRuntime.logger().warn("Spark auto-capture failed for {}: {}", incidentId, e.toString());
            try {
                patchIncident(config, incidentId, incidentsDir, ops, statePath,
                        windowSec, null, null, "failed", e.toString());
            } catch (Exception ignored) {
                // leave incident as-is
            }
            applyFailureCooldown(statePath, config);
        } finally {
            endCapture(capture);
        }
    }

    private void finishFailedOnServerThread(Capture capture, String error) {
        try {
            ServerThreadSaves.run("spark capture failed", () -> finishFailed(capture, error));
        } catch (IOException e) {
            ModRuntime.logger().debug("Spark auto-capture fail save: {}", e.toString());
        }
    }

    private void finishFailed(Capture capture, String error) {
        try {
            patchIncident(capture.config, capture.incidentId, capture.incidentsDir, capture.ops, capture.statePath,
                    capture.windowSec, null, null, "failed", error);
        } catch (Exception e) {
            ModRuntime.logger().debug("Spark auto-capture fail patch: {}", e.toString());
        } finally {
            applyFailureCooldown(capture.statePath, capture.config);
            endCapture(capture);
        }
    }

    /** Ends {@code capture}: its queued jobs are cancelled and a new capture may start. */
    private void endCapture(Capture capture) {
        capture.end();
        if (current == capture) {
            current = null;
        }
        inFlight.set(false);
    }

    /**
     * Ends the capture in flight, if any. Runs when world jobs stop (D15). Spark itself is not touched: a profile
     * WatchTower started ends with the server.
     */
    void stop() {
        Capture c = current;
        if (c != null) {
            endCapture(c);
        }
        inFlight.set(false);
    }

    /**
     * Shorten the remaining wait after a failed attempt so a bad start does not burn
     * the full success cooldown. Next attempt is allowed after {@link #FAILURE_COOLDOWN_SEC}.
     */
    static void applyFailureCooldown(Path statePath, ReportConfig config) {
        if (statePath == null || config == null) {
            return;
        }
        try {
            long cooldown = Math.max(1, config.sparkAutoCaptureCooldownSec());
            long adjusted = Instant.now().getEpochSecond() - cooldown + FAILURE_COOLDOWN_SEC;
            StateManager.setLastSparkAutoCaptureAt(statePath, Math.max(0L, adjusted));
        } catch (Exception e) {
            ModRuntime.logger().debug("Spark auto-capture failure cooldown write failed: {}", e.toString());
        }
    }

    /** The profile built from the live limits, so a local book moves it. */
    static JsonObject buildProfile(SparkCollectResult collected, String serverDir, ReportConfig config) {
        return SparkProfileBuilder.build(collected, serverDir, config, RulebookRuntime.limits());
    }

    static JsonArray topNonVanillaMods(JsonObject profile, int limit) {
        JsonArray out = new JsonArray();
        if (profile == null || limit <= 0) {
            return out;
        }
        JsonArray source = null;
        if (profile.has("mod_rollups") && profile.get("mod_rollups").isJsonArray()) {
            source = profile.getAsJsonArray("mod_rollups");
        } else if (profile.has("mod_hints") && profile.get("mod_hints").isJsonArray()) {
            source = profile.getAsJsonArray("mod_hints");
        }
        if (source == null) {
            return out;
        }
        java.util.List<String> vanillaMods = RulebookRuntime.limits().list("list.mods.vanilla");
        java.util.ArrayList<JsonObject> rows = new java.util.ArrayList<>();
        for (var el : source) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String modId = row.has("mod_id") ? row.get("mod_id").getAsString() : "";
            if (modId.isBlank() || vanillaMods.contains(modId.toLowerCase(Locale.ROOT))) {
                continue;
            }
            rows.add(row);
        }
        rows.sort((a, b) -> Double.compare(
                b.has("pct") ? b.get("pct").getAsDouble() : 0,
                a.has("pct") ? a.get("pct").getAsDouble() : 0));
        for (JsonObject row : rows) {
            JsonObject copy = new JsonObject();
            copy.addProperty("mod_id", row.get("mod_id").getAsString());
            if (row.has("pct")) {
                copy.addProperty("pct", row.get("pct").getAsDouble());
            }
            if (row.has("display_name")) {
                copy.addProperty("display_name", row.get("display_name").getAsString());
            }
            if (row.has("top_label")) {
                copy.addProperty("top_label", row.get("top_label").getAsString());
            } else if (row.has("summary")) {
                copy.addProperty("top_label", row.get("summary").getAsString());
            }
            out.add(copy);
            if (out.size() >= limit) {
                break;
            }
        }
        return out;
    }

    static String copyToUpload(Path serverRoot, ReportConfig config, SparkProfileEntry entry, String incidentId)
            throws Exception {
        Path root = serverRoot.toAbsolutePath().normalize();
        Path src = root.resolve(entry.sourcePath().replace('\\', '/')).normalize();
        if (!src.startsWith(root) || !Files.isRegularFile(src)) {
            throw new IllegalStateException("source missing or outside server root: " + entry.sourcePath());
        }
        Path uploadDir = SparkPaths.uploadDir(root, config);
        if (!uploadDir.startsWith(root)) {
            throw new IllegalStateException("upload dir escapes server root: " + uploadDir);
        }
        Files.createDirectories(uploadDir);
        String safeId = incidentId.replaceAll("[^A-Za-z0-9._-]", "_");
        Path dest = uploadDir.resolve("auto-" + safeId + ".sparkprofile").normalize();
        if (!dest.startsWith(uploadDir)) {
            throw new IllegalStateException("dest escapes upload dir");
        }
        SafeFiles.copy(src, dest, Durability.NO_SYNC);
        return root.relativize(dest).toString().replace('\\', '/');
    }

    private void patchIncident(
            ReportConfig config,
            String incidentId,
            Path incidentsDir,
            OpsStore ops,
            Path statePath,
            int windowSec,
            String profilePath,
            JsonArray topMods,
            String status,
            String error
    ) throws Exception {
        patchIncident(config, incidentId, incidentsDir, ops, statePath, windowSec, profilePath, topMods, status,
                error, null);
    }

    private void patchIncident(
            ReportConfig config,
            String incidentId,
            Path incidentsDir,
            OpsStore ops,
            Path statePath,
            int windowSec,
            String profilePath,
            JsonArray topMods,
            String status,
            String error,
            String message
    ) throws Exception {
        JsonObject incident = StorageHandles.incidentStore(incidentsDir).load(incidentId);
        if (incident == null) {
            return;
        }

        JsonObject auto = new JsonObject();
        auto.addProperty("status", status);
        auto.addProperty("window_sec", windowSec);
        auto.addProperty("captured_at", Instant.now().atOffset(ZoneOffset.UTC).format(ISO));
        if (profilePath != null) {
            auto.addProperty("spark_profile_path", profilePath);
            incident.addProperty("spark_profile_path", profilePath);
        }
        if (topMods != null) {
            auto.add("top_mods", topMods);
            incident.add("top_mods", topMods);
            if (!topMods.isEmpty()) {
                JsonObject top = topMods.get(0).getAsJsonObject();
                String modId = top.has("mod_id") ? top.get("mod_id").getAsString() : "";
                double pct = top.has("pct") ? top.get("pct").getAsDouble() : 0;
                String name = top.has("display_name") && !top.get("display_name").getAsString().isBlank()
                        ? top.get("display_name").getAsString()
                        : modId;
                // Match LagIssueBuilder.primarySuspect auto-profiled format
                incident.addProperty("primary_suspect",
                        String.format(Locale.ROOT, "%s ~%.0f%% (auto-profiled)", name, pct));
            }
        }
        if (error != null && !error.isBlank()) {
            auto.addProperty("error", error);
        }
        if (message != null && !message.isBlank()) {
            auto.addProperty("message", message);
        }
        incident.add("spark_auto_capture", auto);

        StorageHandles.incidentStore(incidentsDir).write(incident, config.incidentMaxFiles());

        JsonObject lagIssue = LagIssueBuilder.buildPeekEntry(incident, RulebookRuntime.limits());
        OpsCacheWriter.applyLagIncident(ops, incident, lagIssue, null);
    }

    /**
     * Reads one line of Spark's reply to {@code spark profiler start}: {@code ALREADY_RUNNING} for "Profiler is
     * already running!", {@code STARTED} for "... is now running!", empty for any other line (keep waiting).
     */
    public static Optional<ServerContext.SparkOutcome> classifyStartReply(String line) {
        if (line == null) {
            return Optional.empty();
        }
        String l = line.toLowerCase(Locale.ROOT);
        if (l.contains("already running")) {
            return Optional.of(ServerContext.SparkOutcome.ALREADY_RUNNING);
        }
        if (l.contains("is now running")) {
            return Optional.of(ServerContext.SparkOutcome.STARTED);
        }
        return Optional.empty();
    }

    /** Test seam: run the start watchdog of the capture in flight now (unit tests only). */
    void fireStartWatchdogForTests() {
        Capture c = current;
        if (c != null && c.watchdog != null) {
            c.watchdog.run();
        }
    }

    /** Test seam: reset in-flight (unit tests only). */
    void resetInFlightForTests() {
        stop();
    }

    /** One capture: its inputs, its queued jobs, and the once-only choice between the start and the watchdog. */
    private static final class Capture {
        final Jobs jobs;
        final ServerContext server;
        final ReportConfig config;
        final String incidentId;
        final Path statePath;
        final OpsStore ops;
        final Path incidentsDir;
        final Instant captureStart;
        final int windowSec;
        /** Taken by whichever of the start and the watchdog acts first; the other then does nothing. */
        private final AtomicBoolean settled = new AtomicBoolean();
        /** Taken by whichever of Spark's answer and the reply wait acts first (D9 M3). */
        private final AtomicBoolean answered = new AtomicBoolean();
        /** Spark said it was already profiling after the reply wait ran out: the profile is not WatchTower's. */
        volatile boolean foreign;
        private final AtomicBoolean ended = new AtomicBoolean();
        private final List<JobHandle> handles = new CopyOnWriteArrayList<>();
        volatile Runnable watchdog;

        Capture(Jobs jobs, ServerContext server, ReportConfig config, String incidentId, Path statePath, OpsStore ops,
                Path incidentsDir, Instant captureStart, int windowSec) {
            this.jobs = jobs;
            this.server = server;
            this.config = config;
            this.incidentId = incidentId;
            this.statePath = statePath;
            this.ops = ops;
            this.incidentsDir = incidentsDir;
            this.captureStart = captureStart;
            this.windowSec = windowSec;
        }

        boolean settle() {
            return !ended.get() && settled.compareAndSet(false, true);
        }

        boolean ended() {
            return ended.get();
        }

        boolean answer() {
            return !ended.get() && answered.compareAndSet(false, true);
        }

        /** Runs {@code step} after {@code delay} as a world job, unless the capture has ended by then. */
        void later(Duration delay, Runnable step) {
            if (ended.get()) {
                return;
            }
            handles.add(jobs.once(JOB, Owner.WORLD, delay, () -> {
                if (!ended.get()) {
                    step.run();
                }
            }));
        }

        void end() {
            ended.set(true);
            for (JobHandle h : handles) {
                h.cancel();
            }
            handles.clear();
        }
    }
}
