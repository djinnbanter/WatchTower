package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.ActivityGapBackfill;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.runtime.JobFailures;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.Owner;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Async Activity ledger gap backfill — never on the 60s ops tick body.
 */
public final class ActivityGapBackfillScheduler {

    static final String BOOT_JOB = "activity-gap-boot";
    static final String RUN_JOB = "activity-gap";

    private static final AtomicReference<JsonObject> LAST_STATUS = new AtomicReference<>(null);
    private static final AtomicBoolean BOOT_STARTED = new AtomicBoolean(false);
    /** True from {@link #stop()} until the next boot: no run may start (inventory row 2, revive after stop). */
    private static final AtomicBoolean STOPPED = new AtomicBoolean(false);
    private static volatile JobHandle bootJob;

    private ActivityGapBackfillScheduler() {
    }

    public static void startBootCatchup(ServerContext server) {
        // A boot call starts a new world: runs may start again.
        STOPPED.set(false);
        if (server == null || !BOOT_STARTED.compareAndSet(false, true)) {
            return;
        }
        ReportConfig config;
        try {
            config = ModReportConfig.forServer(server);
        } catch (Exception e) {
            return;
        }
        if (!config.activityGapBackfillEnabled()) {
            return;
        }
        int delaySec = Math.max(30, config.startupProfileBootDelaySec());
        try {
            bootJob = CurrentJobs.get().once(BOOT_JOB, Owner.WORLD, Duration.ofSeconds(delaySec), () -> {
                try {
                    if (ActivityGapBackfill.shouldEnqueue(
                            server.serverDirectory().toAbsolutePath().toString(),
                            WatchtowerPaths.statePath(server),
                            config)) {
                        enqueue(server, "boot_gap");
                    }
                } catch (Exception e) {
                    ModRuntime.logger().debug("Activity gap boot catchup failed: {}", e.toString());
                    throw JobFailures.unchecked(e);
                }
            });
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Activity gap boot catchup not scheduled: {}", refused.toString());
        }
    }

    /** Cancels the boot catch-up and refuses new runs until the next boot. A run in progress ends at the jobs stop. */
    public static void stop() {
        STOPPED.set(true);
        BOOT_STARTED.set(false);
        JobHandle boot = bootJob;
        bootJob = null;
        if (boot != null) {
            boot.cancel();
        }
    }

    public static void maybeEnqueue(ServerContext server, ReportConfig config) {
        try {
            if (config == null || !config.activityGapBackfillEnabled()) {
                return;
            }
            String serverDir = server.serverDirectory().toAbsolutePath().toString();
            if (ActivityGapBackfill.shouldEnqueue(serverDir, WatchtowerPaths.statePath(server), config)) {
                enqueue(server, "ops_gap");
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("Activity gap enqueue check failed: {}", e.toString());
        }
    }

    public static void enqueue(ServerContext server, String trigger) {
        if (server == null || STOPPED.get()) {
            return;
        }
        LaunchStatus.start(LAST_STATUS, RUN_JOB, trigger, () -> {
            runOnce(server, trigger);
            return null;
        }, "Activity gap backfill");
    }

    static void runOnce(ServerContext server, String trigger) {
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            String serverDir = server.serverDirectory().toAbsolutePath().toString();
            ActivityGapBackfill.WakeResult result = ActivityGapBackfill.runWake(
                    serverDir,
                    WatchtowerPaths.statePath(server),
                    StorageHandles.opsStoreForServer(server.serverDirectory()),
                    config);
            JsonObject status = new JsonObject();
            status.addProperty("status", result.complete() ? "ok" : "partial");
            status.addProperty("trigger", trigger);
            status.addProperty("chunks", result.chunksRun());
            status.addProperty("events_merged", result.eventsMerged());
            status.addProperty("complete", result.complete());
            if (result.complete()) {
                StateManager.clearActivityBackfillState(WatchtowerPaths.statePath(server));
            }
            LAST_STATUS.set(status);
            ModRuntime.logger().info(
                    "[WatchTower] Activity gap backfill ({}) chunks={} events={} complete={}",
                    trigger, result.chunksRun(), result.eventsMerged(), result.complete());
        } catch (Exception e) {
            JsonObject err = new JsonObject();
            err.addProperty("status", "error");
            err.addProperty("trigger", trigger);
            err.addProperty("reason", e.getMessage() != null ? e.getMessage() : e.toString());
            LAST_STATUS.set(err);
            ModRuntime.logger().warn("[WatchTower] Activity gap backfill failed: {}", e.toString());
        }
    }

    public static boolean isRunning() {
        try {
            return CurrentJobs.get().singleFlight(RUN_JOB, Owner.WORLD).isRunning();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static JsonObject lastStatus() {
        JsonObject s = LAST_STATUS.get();
        return s != null ? s.deepCopy() : null;
    }
}
