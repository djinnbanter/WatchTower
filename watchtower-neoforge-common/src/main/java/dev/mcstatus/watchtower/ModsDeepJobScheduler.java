package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ModsDeepAnalyzer;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.runtime.JobFailures;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.Owner;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Async Mods deep (forensics) delta — never on the 60s ops tick body.
 * Jar-change and empty-ledger boot seed enqueue work here.
 */
public final class ModsDeepJobScheduler {

    static final String BOOT_JOB = "mods-deep-boot";
    static final String RUN_JOB = "mods-deep";

    private static final AtomicReference<JsonObject> LAST_STATUS = new AtomicReference<>(null);
    private static final AtomicBoolean BOOT_STARTED = new AtomicBoolean(false);
    /** True from {@link #stop()} until the next boot: no run may start (inventory row 22, revive after stop). */
    private static final AtomicBoolean STOPPED = new AtomicBoolean(false);
    private static volatile JobHandle bootJob;

    private ModsDeepJobScheduler() {
    }

    public static void startBootSeed(ServerContext server) {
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
        if (!config.modsDeepSeedOnBoot() || !config.modForensicsScan()) {
            return;
        }
        int delaySec = Math.max(20, config.startupProfileBootDelaySec());
        try {
            bootJob = CurrentJobs.get().once(BOOT_JOB, Owner.WORLD, Duration.ofSeconds(delaySec), () -> {
                try {
                    JsonObject cache = StorageHandles.opsStoreForServer(server.serverDirectory()).readDocument();
                    if (cache != null && cache.has(OpsCacheSchema.MODS_DEEP)
                            && cache.get(OpsCacheSchema.MODS_DEEP).isJsonObject()) {
                        JsonObject existing = cache.getAsJsonObject(OpsCacheSchema.MODS_DEEP);
                        if ("ok".equals(existing.has("status") ? existing.get("status").getAsString() : "")) {
                            return;
                        }
                    }
                    enqueue(server, "boot_seed");
                } catch (Exception e) {
                    ModRuntime.logger().debug("Mods deep boot seed failed: {}", e.toString());
                    throw JobFailures.unchecked(e);
                }
            });
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Mods deep boot seed not scheduled: {}", refused.toString());
        }
    }

    /** Cancels the boot seed and refuses new runs until the next boot. A run in progress ends at the jobs stop. */
    public static void stop() {
        STOPPED.set(true);
        BOOT_STARTED.set(false);
        JobHandle boot = bootJob;
        bootJob = null;
        if (boot != null) {
            boot.cancel();
        }
    }

    /** Enqueue jar-change deep delta when kill-switch allows. */
    public static void enqueueOnJarChange(ServerContext server) {
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            if (!config.modsDeepOnJarChange() || !config.modForensicsScan()) {
                return;
            }
            enqueue(server, "jar_change");
        } catch (Exception e) {
            ModRuntime.logger().debug("Mods deep jar-change enqueue failed: {}", e.toString());
        }
    }

    public static void enqueue(ServerContext server, String trigger) {
        if (server == null || STOPPED.get()) {
            return;
        }
        LaunchStatus.start(LAST_STATUS, RUN_JOB, trigger, () -> {
            runOnce(server, trigger);
            return null;
        }, "Mods deep");
    }

    static void runOnce(ServerContext server, String trigger) {
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            String serverDir = server.serverDirectory().toAbsolutePath().toString();
            JsonObject deep = ModsDeepAnalyzer.analyze(serverDir, config, trigger);
            LAST_STATUS.set(deep.deepCopy());
            OpsCacheWriter.applyModsDeep(StorageHandles.opsStoreForServer(server.serverDirectory()), deep);
            ModRuntime.logger().info("[WatchTower] Mods deep ({}) status={}", trigger,
                    deep.has("status") ? deep.get("status").getAsString() : "?");
        } catch (Exception e) {
            JsonObject err = new JsonObject();
            err.addProperty("status", "error");
            err.addProperty("trigger", trigger);
            err.addProperty("reason", e.getMessage() != null ? e.getMessage() : e.toString());
            LAST_STATUS.set(err);
            ModRuntime.logger().warn("[WatchTower] Mods deep failed: {}", e.toString());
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
