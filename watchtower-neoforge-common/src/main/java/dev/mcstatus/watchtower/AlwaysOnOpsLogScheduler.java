package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.JobFailures;
import dev.mcstatus.watchtower.runtime.ModRuntime;

import dev.mcstatus.watchtower.runtime.ServerContext;

import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.Owner;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Always-on unified ops log tail scan while the Minecraft server is running.
 */
public final class AlwaysOnOpsLogScheduler {

    private static final AlwaysOnOpsLogScheduler INSTANCE = new AlwaysOnOpsLogScheduler();
    static final String JOB = "ops-log";
    /** The one early crash scan after bind, so an unreviewed crash grades Critical within seconds of boot. */
    static final String EARLY_JOB = "ops-log-early";
    private static final Duration EARLY_DELAY = Duration.ofSeconds(5);

    /** The live schedule, a periodic world job on {@link CurrentJobs}; cancelling it ends its thread. */
    private final AtomicReference<JobHandle> future = new AtomicReference<>();
    private final AtomicReference<JobHandle> early = new AtomicReference<>();
    private volatile ServerContext server;
    private volatile int scanSec = 60;

    private AlwaysOnOpsLogScheduler() {
    }

    public static AlwaysOnOpsLogScheduler get() {
        return INSTANCE;
    }

    public synchronized void bind(ServerContext server) {
        this.server = server;
        OpsScanService.noteRotatedCatchUpStart(server);
        try {
            scanSec = ModReportConfig.forServer(server).opsLogScanSec();
        } catch (Exception e) {
            scanSec = 60;
        }
        startIfNeeded();
        startEarlyScan();
    }

    public synchronized void unbind() {
        stop();
        server = null;
    }

    public synchronized void refreshSchedule() {
        ServerContext s = server;
        if (s == null) {
            stop();
            return;
        }
        try {
            scanSec = ModReportConfig.forServer(s).opsLogScanSec();
        } catch (Exception ignored) {
        }
        stop();
        startIfNeeded();
    }

    public boolean isActive() {
        return future.get() != null && scanSec > 0;
    }

    private void startIfNeeded() {
        if (scanSec <= 0 || server == null) {
            return;
        }
        if (future.get() != null) {
            return;
        }
        JobHandle f;
        try {
            f = CurrentJobs.get().periodicAtFixedRate(JOB, Owner.WORLD,
                    Duration.ofSeconds(scanSec), Duration.ofSeconds(scanSec), () -> {
                    ServerContext current = server;
                    if (current == null) {
                        stop();
                        return;
                    }
                    try {
                        ModJarMetadataCacheScheduler.checkFingerprint(current);
                        OpsScanService.scanOpsLog(current, true);
                        OpsScanService.scanRunningMods(current);
                        OpsScanService.scanCrashes(current);
                    } catch (Exception e) {
                        ModRuntime.logger().debug("Always-on ops log scan failed: {}", e.toString());
                        throw JobFailures.unchecked(e);
                    }
                });
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Always-on ops log scan not scheduled: {}", refused.toString());
            return;
        }
        future.set(f);
    }

    /** Runs the crash scan and the first mods inventory scan once, a few seconds after bind, off the tick thread. Later scans keep the normal interval. */
    private void startEarlyScan() {
        if (scanSec <= 0 || server == null) {
            return;
        }
        JobHandle old = early.getAndSet(null);
        if (old != null) {
            old.cancel();
        }
        try {
            early.set(CurrentJobs.get().once(EARLY_JOB, Owner.WORLD, EARLY_DELAY, () -> {
                ServerContext current = server;
                if (current == null) {
                    return;
                }
                try {
                    OpsScanService.scanCrashes(current);
                    // First inventory scan now, so the start-up Modrinth scan begins about 5 s after start, not after the first 60 s check.
                    OpsScanService.scanRunningMods(current);
                } catch (Exception e) {
                    ModRuntime.logger().debug("Early crash scan failed: {}", e.toString());
                    throw JobFailures.unchecked(e);
                }
            }));
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Early crash scan not scheduled: {}", refused.toString());
        }
    }

    private void stop() {
        JobHandle e = early.getAndSet(null);
        if (e != null) {
            e.cancel();
        }
        JobHandle f = future.getAndSet(null);
        if (f != null) {
            f.cancel();
        }
    }
}
