package dev.mcstatus.watchtower;

import java.util.Locale;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.incident.IncidentWriter;
import dev.mcstatus.watchtower.core.ops.ActivityLedgerScanner;
import dev.mcstatus.watchtower.core.ops.LagIssueBuilder;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.OverviewMetaBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.util.List;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Always-on lag spike detection hooked from live metrics ticks.
 */
public final class LagSpikeDetector {

    private static final int SUSTAINED_SAMPLES = 3;
    private static final int HEALTHY_RESET_SAMPLES = 10;
    private static final long CONFIG_TTL_MS = 10_000L;
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private static volatile ReportConfig cachedConfig;
    private static volatile long cachedConfigAtMs;
    /** -1 until seeded from state.json on the bind seed task. */
    private static volatile int breachStreak = -1;
    private static int healthyStreak;
    private static boolean lagIssueOpen;
    private static long lastIncidentAtEpoch = -1;
    /** False until the bind seed task has loaded state. The tick returns while this is false. */
    private static volatile boolean seeded;
    /** Test only. Seed reads throw this while {@link #seedFailuresLeftForTest} is above zero. */
    private static volatile RuntimeException seedFailureForTest;
    private static volatile int seedFailuresLeftForTest;
    private static final int SEED_ATTEMPTS = 3;
    private static final long SEED_RETRY_PAUSE_MS = 200L;
    /**
     * {@code updateResolvedFlags} marks an issue resolved once it has stayed healthy for 60 seconds
     * after it cleared. This is when to ask it again. 0 means nothing is waiting.
     */
    private static volatile long confirmResolveAtEpoch;
    private static final long RESOLVE_CONFIRM_DELAY_SEC = 65L;
    private static volatile long resolveConfirmDelaySec = RESOLVE_CONFIRM_DELAY_SEC;

    private LagSpikeDetector() {
    }

    /** The live breach counter: -1 before the seed task has run, 0 when healthy. Read by {@code LagStreak}. */
    public static int breachStreak() {
        return breachStreak;
    }

    /** Drop cached config and streaks so the next bind re-seeds from disk. */
    public static void reset() {
        cachedConfig = null;
        cachedConfigAtMs = 0L;
        breachStreak = -1;
        healthyStreak = 0;
        lagIssueOpen = false;
        lastIncidentAtEpoch = -1;
        seeded = false;
        seedFailureForTest = null;
        seedFailuresLeftForTest = 0;
        confirmResolveAtEpoch = 0L;
        resolveConfirmDelaySec = RESOLVE_CONFIRM_DELAY_SEC;
    }

    /** Test only. The next {@code times} seed reads fail. */
    static void failSeedsForTest(RuntimeException failure, int times) {
        seedFailureForTest = failure;
        seedFailuresLeftForTest = times;
    }

    /** Test only. */
    static void setResolveConfirmDelayForTest(long seconds) {
        resolveConfirmDelaySec = seconds;
    }

    /**
     * One state read, queued at bind. {@link #onLiveSample} returns until the task finishes.
     * The task loads {@code .watchtower-state.json} itself.
     */
    public static void seed(ServerContext server) {
        if (server == null) {
            return;
        }
        WatchtowerDiskWriter.submit("lag-seed", () -> loadSeed(server));
    }

    private static void loadSeed(ServerContext server) {
        try {
            refreshConfig(server);
        } catch (Exception e) {
            ModRuntime.logger().debug("Lag config load failed: {}", e.toString());
        }
        Exception failure = null;
        for (int attempt = 1; attempt <= SEED_ATTEMPTS; attempt++) {
            try {
                readSeed(server);
                return;
            } catch (Exception e) {
                failure = e;
                if (attempt < SEED_ATTEMPTS) {
                    try {
                        Thread.sleep(SEED_RETRY_PAUSE_MS);
                    } catch (InterruptedException interrupted) {
                        // The writer is being stopped. Leave the state file alone.
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
        if (Thread.currentThread().isInterrupted()) {
            // The writer is being stopped. Leave the state file alone.
            return;
        }
        useSeedDefaults(server, failure);
    }

    private static void readSeed(ServerContext server) throws Exception {
        if (seedFailuresLeftForTest > 0) {
            seedFailuresLeftForTest--;
            throw seedFailureForTest;
        }
        PathRefs paths = new PathRefs(server);
        int breach = StateManager.getLagBreachStreak(paths.statePath);
        int healthy = StateManager.getLagHealthyStreak(paths.statePath);
        long last = StateManager.getLastLagIncidentAt(paths.statePath);
        breachStreak = breach;
        healthyStreak = healthy;
        lastIncidentAtEpoch = last;
        lagIssueOpen = breachStreak >= SUSTAINED_SAMPLES
                || (lastIncidentAtEpoch > 0 && healthyStreak < HEALTHY_RESET_SAMPLES);
        // An issue that cleared before the last stop may still be waiting for its second look.
        if (hasUnresolvedLagIssue(paths.ops)) {
            confirmResolveAtEpoch = Instant.now().getEpochSecond() + resolveConfirmDelaySec;
        }
        seeded = true;
    }

    private static boolean hasUnresolvedLagIssue(OpsStore ops) {
        try {
            JsonObject doc = ops.readDocument();
            return doc != null && hasUnresolvedLagIssue(doc);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean hasUnresolvedLagIssue(JsonObject doc) {
        if (!doc.has("lag_issues") || !doc.get("lag_issues").isJsonObject()) {
            return false;
        }
        JsonObject lag = doc.getAsJsonObject("lag_issues");
        if (!lag.has("entries") || !lag.get("entries").isJsonArray()) {
            return false;
        }
        for (com.google.gson.JsonElement el : lag.getAsJsonArray("entries")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject entry = el.getAsJsonObject();
            if (!entry.has("resolved") || !entry.get("resolved").getAsBoolean()) {
                return true;
            }
        }
        return false;
    }

    private static void useSeedDefaults(ServerContext server, Exception e) {
        breachStreak = 0;
        healthyStreak = 0;
        lagIssueOpen = false;
        lastIncidentAtEpoch = -1;
        seeded = true;
        ModRuntime.logger().debug("Lag streak seed failed, using in-memory defaults: {}", String.valueOf(e));
        persistSeedDefaults(server);
    }

    /** Best effort. Without it the next boot would seed from the streak this boot could not read. */
    private static void persistSeedDefaults(ServerContext server) {
        try {
            java.nio.file.Path statePath = WatchtowerPaths.statePath(server);
            StateManager.batch(statePath, edit -> {
                edit.setLagBreachStreak(0);
                edit.setLagHealthyStreak(0);
            });
        } catch (Exception e) {
            ModRuntime.logger().debug("Lag streak defaults not saved: {}", e.toString());
        }
    }

    /**
     * The tick reads the cached field and nothing else. Loading reads {@code watchtower.conf} and
     * resolves the host panel, which can launch a process, so it happens in {@link #refreshConfig}.
     * Null until the bind seed has loaded it.
     */
    static ReportConfig config(ServerContext server) {
        return cachedConfig;
    }

    static void refreshConfig(ServerContext server) throws IOException {
        cachedConfigAtMs = System.currentTimeMillis();
        cachedConfig = ModReportConfig.forServer(server);
    }

    /** Called from {@code watchtower-live-host}. Reloads at most every {@link #CONFIG_TTL_MS}. */
    static void refreshConfigIfStale(ServerContext server) {
        if (server == null || System.currentTimeMillis() - cachedConfigAtMs < CONFIG_TTL_MS) {
            return;
        }
        try {
            refreshConfig(server);
        } catch (Exception e) {
            ModRuntime.logger().debug("Lag config reload failed, keeping the last one: {}", e.toString());
        }
    }

    public static void onLiveSample(ServerContext server, double tps, double mspt) {
        if (server == null || !seeded) {
            return;
        }
        try {
            ReportConfig config = config(server);
            if (config == null) {
                if (breachStreak > 0) {
                    breachStreak = 0;
                }
                return;
            }
            // With the check off nothing is captured and no streak is kept, but a lag issue added outside the
            // detector (a manual pin, a report) still resolves after a calm minute, the same wait as with it on.
            boolean checkOn = config.lagIncidentEnabled();
            if (!checkOn && breachStreak > 0) {
                // The check is off, so there is no streak to report.
                breachStreak = 0;
            }

            PathRefs paths = new PathRefs(server);
            boolean breached = breached(config, tps, mspt);

            if (breached) {
                if (confirmResolveAtEpoch > 0) {
                    // Not healthy for a full minute yet. Start the wait again.
                    confirmResolveAtEpoch = Instant.now().getEpochSecond() + resolveConfirmDelaySec;
                }
                if (!checkOn) {
                    return;
                }
                boolean writeHealthy = healthyStreak != 0;
                if (writeHealthy) {
                    healthyStreak = 0;
                }
                breachStreak++;
                boolean writeBreach = breachStreak == SUSTAINED_SAMPLES;
                if (writeHealthy || writeBreach) {
                    int breach = breachStreak;
                    int healthy = healthyStreak;
                    WatchtowerDiskWriter.submit("lag-streak", () ->
                            persistStreaks(paths.statePath, breach, healthy, writeBreach, writeHealthy));
                }
                if (breachStreak >= SUSTAINED_SAMPLES) {
                    lagIssueOpen = true;
                    maybeCapture(server, config, paths, tps, mspt);
                }
                return;
            }

            if (checkOn && breachStreak != 0) {
                breachStreak = 0;
                int healthy = healthyStreak;
                WatchtowerDiskWriter.submit("lag-streak", () ->
                        persistStreaks(paths.statePath, 0, healthy, true, false));
            }
            if (checkOn) {
                healthyStreak++;
            }
            long confirmAt = confirmResolveAtEpoch;
            if (confirmAt > 0 && Instant.now().getEpochSecond() >= confirmAt) {
                confirmResolveAtEpoch = 0L;
                submitLagResolution("lag-resolve", server, paths, tps, mspt, tpsBand(config), msptBand(config));
            }
            if (!checkOn || healthyStreak > HEALTHY_RESET_SAMPLES) {
                // Off, or already resolved and still calm: nothing left to persist or refresh.
                return;
            }
            int breach = breachStreak;
            int healthy = healthyStreak;
            WatchtowerDiskWriter.submit("lag-streak", () ->
                    persistStreaks(paths.statePath, breach, healthy, false, true));
            if (healthyStreak < HEALTHY_RESET_SAMPLES || !lagIssueOpen) {
                return;
            }
            queueLagClear(server, paths, tps, mspt, tpsBand(config), msptBand(config));
        } catch (Exception e) {
            ModRuntime.logger().debug("Lag spike detector tick failed: {}", e.toString());
        }
    }

    private static double msptBand(ReportConfig config) {
        return OverviewMetaBuilder.msptBand(RulebookRuntime.limits(), config);
    }

    private static double tpsBand(ReportConfig config) {
        return OverviewMetaBuilder.tpsBand(RulebookRuntime.limits(), config);
    }

    /** True when this sample is over a lag band. Package-private so a test can pin which bands it reads. */
    static boolean breached(ReportConfig config, double tps, double mspt) {
        var limits = RulebookRuntime.limits();
        return mspt > OverviewMetaBuilder.msptBand(limits, config) || tps < OverviewMetaBuilder.tpsBand(limits, config);
    }

    private static void maybeCapture(ServerContext server, ReportConfig config, PathRefs paths,
                                     double tps, double mspt) {
        long now = Instant.now().getEpochSecond();
        if (lastIncidentAtEpoch >= 0 && now - lastIncidentAtEpoch < config.lagIncidentCooldownSec()) {
            return;
        }

        String trigger = mspt > msptBand(config) ? "auto_mspt" : "auto_tps";
        LiveMetricsService.EntitySnapshot entities = LiveMetricsService.get().entitySnapshot();
        int playersOnline = server.playerCount();
        List<OnlinePlayerView> livePlayers = server.onlinePlayers();
        List<OnlinePlayerView> players = livePlayers == null || livePlayers.isEmpty()
                ? List.of()
                : List.copyOf(livePlayers);
        // The incident's own MSPT. Read here so the file records the spike, not the writer's later tick.
        double incidentMspt = server.smoothedMspt();
        lastIncidentAtEpoch = now;
        breachStreak = 0;
        WatchtowerDiskWriter.submit("lag-capture", () ->
                writeCapturedIncident(server, config, paths, tps, mspt, trigger, entities,
                        playersOnline, players, incidentMspt, now));
    }

    private static void writeCapturedIncident(ServerContext server, ReportConfig config, PathRefs paths,
                                              double tps, double mspt, String trigger,
                                              LiveMetricsService.EntitySnapshot entities,
                                              int playersOnline, List<OnlinePlayerView> players,
                                              double incidentMspt, long now) throws IOException {
        // First, and on its own. Memory already holds the cooldown and a cleared breach; if the
        // incident build below fails, the file must not keep a breach of 3 for the next boot.
        try {
            StateManager.batch(paths.statePath, edit -> {
                edit.setLastLagIncidentAt(now);
                edit.setLagBreachStreak(0);
            });
        } catch (Exception e) {
            ModRuntime.logger().debug("Lag capture state not saved: {}", e.toString());
        }
        JsonObject incident = OpsScanService.buildManualIncident(
                server, null, trigger, entities, playersOnline, players, incidentMspt,
                msptBand(config), RulebookRuntime.limits(), config.tickLagThrottleMs());
        incident.addProperty("source", "auto");
        String severity = severity(mspt, tps, msptBand(config), RulebookRuntime.limits());
        incident.addProperty("severity", severity);

        incident.addProperty("narrative", LagIssueBuilder.buildNarrative(incident));
        incident.add("findings", LagIssueBuilder.buildFindings(incident, RulebookRuntime.limits()));
        String suspect = LagIssueBuilder.primarySuspect(incident, RulebookRuntime.limits());
        if (suspect != null) {
            incident.addProperty("primary_suspect", suspect);
        }

        String id = incident.has("id") ? incident.get("id").getAsString() : IncidentWriter.newIncidentId(Instant.now());
        incident.addProperty("id", id);
        incident.addProperty("pinned_at", ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));

        StorageHandles.incidentStore(paths.incidentsDir).write(incident, config.incidentMaxFiles());

        JsonObject lagIssue = LagIssueBuilder.buildPeekEntry(incident, RulebookRuntime.limits());
        JsonObject lagEvent = ActivityLedgerScanner.lagIncidentEvent(id, Instant.now());
        OpsCacheWriter.applyLagIncident(paths.ops, incident, lagIssue, lagEvent);
        OpsScanService.rebuildIncidentStories(server);
        try {
            OpsScanService.refreshIssuesLive(server);
        } catch (Exception refreshErr) {
            ModRuntime.logger().debug("Issues live refresh after lag capture failed: {}",
                    refreshErr.toString());
        }

        ModRuntime.logger().info("Watchtower auto-captured lag incident {} (MSPT {}, TPS {})",
                id, String.format(Locale.ROOT, "%.1f", mspt), String.format(Locale.ROOT, "%.1f", tps));

        if (shouldScheduleAutoSpark(severity) && config.sparkAutoCaptureOnLag()) {
            SparkAutoCaptureTrigger.schedule(
                    server, id, config, paths.statePath, paths.ops, paths.incidentsDir);
        }
    }

    private static void persistStreaks(java.nio.file.Path statePath, int breach, int healthy,
                                        boolean writeBreach, boolean writeHealthy) throws IOException {
        if (writeBreach && writeHealthy) {
            StateManager.batch(statePath, edit -> {
                edit.setLagBreachStreak(breach);
                edit.setLagHealthyStreak(healthy);
            });
            return;
        }
        if (writeBreach) {
            StateManager.setLagBreachStreak(statePath, breach);
        }
        if (writeHealthy) {
            StateManager.setLagHealthyStreak(statePath, healthy);
        }
    }

    private static void queueLagClear(ServerContext server, PathRefs paths, double tps, double mspt,
                                       double tpsWarn, double msptWarn) {
        if (!lagIssueOpen) {
            return;
        }
        lagIssueOpen = false;
        submitLagResolution("lag-clear", server, paths, tps, mspt, tpsWarn, msptWarn);
    }

    /**
     * The first pass stamps when the issue cleared. A second pass at least a minute later marks it
     * resolved. The task asks for another pass only while an issue is still unresolved, so a calm
     * server goes back to writing nothing.
     */
    private static void submitLagResolution(String label, ServerContext server, PathRefs paths,
                                            double tps, double mspt, double tpsWarn, double msptWarn) {
        WatchtowerDiskWriter.submit(label, () -> {
            // Ask again while an issue is unresolved, and also if this write fails.
            boolean again = true;
            try {
                JsonObject doc = OpsCacheWriter.updateLagIssueResolution(paths.ops, tps, mspt, tpsWarn, msptWarn);
                again = doc != null && hasUnresolvedLagIssue(doc);
            } finally {
                if (again) {
                    armResolveConfirm();
                }
            }
            try {
                OpsScanService.refreshIssuesLive(server);
            } catch (Exception refreshErr) {
                ModRuntime.logger().debug("Issues live refresh after lag resolve failed: {}",
                        refreshErr.toString());
            }
        });
    }

    /**
     * Ask for a resolution pass once the server has been healthy for a minute. Called after anything
     * that adds an unresolved lag issue outside the detector, such as a manual pin.
     */
    public static void armResolveConfirm() {
        confirmResolveAtEpoch = Instant.now().getEpochSecond() + resolveConfirmDelaySec;
    }

    /** Critical lag only — warning incidents never start auto-Spark. */
    static boolean shouldScheduleAutoSpark(String severity) {
        return "critical".equals(severity);
    }

    /** The critical-TPS limit, or 15 (the old fixed value) when the book has no such limit. */
    private static double criticalTps(dev.mcstatus.watchtower.core.rulebook.LimitResolver limits) {
        double v = limits.value("limit.lag.critical_tps");
        return Double.isNaN(v) ? 15.0 : v;
    }

    static String severity(double mspt, double tps, double msptWarn,
            dev.mcstatus.watchtower.core.rulebook.LimitResolver limits) {
        if (mspt > msptWarn * 2 || tps < criticalTps(limits)) {
            return "critical";
        }
        return "warning";
    }

    /** The paths and stores one detector pass uses. Package-private so a test can check it follows a rebind (D31). */
    record PathRefs(
            java.nio.file.Path statePath,
            OpsStore ops,
            java.nio.file.Path incidentsDir
    ) {
        PathRefs(ServerContext server) {
            this(
                    WatchtowerPaths.statePath(server),
                    StorageHandles.opsStoreForServer(server.serverDirectory()),
                    WatchtowerPaths.incidentsDir(server)
            );
        }
    }
}
