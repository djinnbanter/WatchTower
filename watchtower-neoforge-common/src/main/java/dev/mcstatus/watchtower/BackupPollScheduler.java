package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.JobFailures;
import dev.mcstatus.watchtower.runtime.ModRuntime;

import dev.mcstatus.watchtower.runtime.ServerContext;

import dev.mcstatus.watchtower.core.report.engine.ReportConfig;

import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.Owner;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Optional slow backup-folder poll while the server is running ({@code BACKUP_POLL_MIN}).
 */
public final class BackupPollScheduler {

    private static final BackupPollScheduler INSTANCE = new BackupPollScheduler();
    static final String JOB = "backup-poll";

    /** The live schedule, a periodic world job on {@link CurrentJobs}; cancelling it ends its thread. */
    private final AtomicReference<JobHandle> future = new AtomicReference<>();
    private volatile ServerContext server;
    private volatile int pollMin = 0;

    private BackupPollScheduler() {
    }

    public static BackupPollScheduler get() {
        return INSTANCE;
    }

    public synchronized void bind(ServerContext server) {
        this.server = server;
        try {
            pollMin = ModReportConfig.forServer(server).backupPollMin();
        } catch (Exception e) {
            pollMin = 0;
        }
        startIfNeeded();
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
            pollMin = ModReportConfig.forServer(s).backupPollMin();
        } catch (Exception ignored) {
        }
        stop();
        startIfNeeded();
    }

    public boolean isActive() {
        return future.get() != null && pollMin > 0;
    }

    private void startIfNeeded() {
        if (pollMin <= 0 || server == null) {
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            if (!config.hasBackupDirs() || !config.backupTrackingEnabled()) {
                return;
            }
        } catch (Exception e) {
            return;
        }
        if (future.get() != null) {
            return;
        }
        long periodSec = (long) pollMin * 60L;
        JobHandle f;
        try {
            f = CurrentJobs.get().periodicAtFixedRate(JOB, Owner.WORLD,
                    Duration.ofSeconds(periodSec), Duration.ofSeconds(periodSec), () -> {
                    ServerContext current = server;
                    if (current == null) {
                        stop();
                        return;
                    }
                    try {
                        OpsScanService.scanBackupsLive(current);
                    } catch (Exception e) {
                        ModRuntime.logger().debug("Backup folder poll failed: {}", e.toString());
                        throw JobFailures.unchecked(e);
                    }
                });
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Backup folder poll not scheduled: {}", refused.toString());
            return;
        }
        future.set(f);
    }

    private void stop() {
        JobHandle f = future.getAndSet(null);
        if (f != null) {
            f.cancel();
        }
    }
}
