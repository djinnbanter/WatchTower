package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.StartupProfileScanner;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.nio.file.Files;
import java.nio.file.Path;
import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.JobFailures;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Once per server start: after settle delay, scan latest.log for boot profile into ops-cache
 * (no full ReportEngine).
 */
public final class BootStartupProfileScheduler {

    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    static final String JOB = "boot-startup-profile";

    private static volatile JobHandle job;

    private BootStartupProfileScheduler() {
    }

    public static void start(ServerContext server) {
        if (server == null || !STARTED.compareAndSet(false, true)) {
            return;
        }
        ReportConfig config;
        try {
            config = ModReportConfig.forServer(server);
        } catch (Exception e) {
            return;
        }
        if (!config.startupProfileOnBoot()) {
            return;
        }
        int delaySec = Math.max(15, config.startupProfileBootDelaySec());
        try {
            job = CurrentJobs.get().once(JOB, Owner.WORLD, Duration.ofSeconds(delaySec), () -> {
                try {
                    runOnce(server);
                } catch (Exception e) {
                    ModRuntime.logger().debug("Boot startup profile scan failed ({}): {}", JOB, e.toString());
                    throw JobFailures.unchecked(e);
                }
            });
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Boot startup profile scan not scheduled: {}", refused.toString());
        }
    }

    public static void stop() {
        STARTED.set(false);
        JobHandle j = job;
        job = null;
        if (j != null) {
            j.cancel();
        }
    }

    static void runOnce(ServerContext server) throws Exception {
        Path latest = server.serverDirectory().resolve("logs").resolve("latest.log");
        if (!Files.isRegularFile(latest)) {
            return;
        }
        OpsCacheWriter.mutate(StorageHandles.opsStoreForServer(server.serverDirectory()), cache -> {
            JsonObject previous = cache.has("startup_profile") && cache.get("startup_profile").isJsonObject()
                    ? cache.getAsJsonObject("startup_profile")
                    : null;
            Double prevTotal = null;
            if (previous != null && previous.has("total_sec") && !previous.get("total_sec").isJsonNull()) {
                try {
                    prevTotal = previous.get("total_sec").getAsDouble();
                } catch (Exception ignored) {
                    prevTotal = null;
                }
            }
            JsonObject profile;
            try {
                profile = StartupProfileScanner.scanLastBootFromLog(latest, prevTotal);
            } catch (Exception e) {
                return;
            }
            if (profile == null || profile.size() == 0) {
                return;
            }
            StartupProfileScanner.attachBootHistory(profile, previous);
            cache.add("startup_profile", profile);
        });
    }
}
