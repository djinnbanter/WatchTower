package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.backup.source.BackupSourceScheduler;
import dev.mcstatus.watchtower.core.backup.source.BackupSourceStore;
import dev.mcstatus.watchtower.core.backup.source.S3SourceCheck;
import dev.mcstatus.watchtower.core.backup.source.SourceResult;
import dev.mcstatus.watchtower.core.net.Internet;
import dev.mcstatus.watchtower.runtime.JobFailures;
import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The timer for the cloud backup check. It runs {@link BackupSourceScheduler#checkAll()} every six hours, only
 * while {@code BACKUP_CLOUD_CHECK_ENABLED} and the source switch are on; with either off no job is scheduled and
 * nothing is sent. "Check now" from the Desk goes through the same scheduler, so two checks never overlap.
 */
public final class BackupSourcePoller {

    private static final BackupSourcePoller INSTANCE = new BackupSourcePoller();
    static final String JOB = "backup-sources";
    private static final Duration EVERY = Duration.ofHours(6);

    private final AtomicReference<JobHandle> future = new AtomicReference<>();
    private volatile ServerContext server;
    private volatile BackupSourceScheduler scheduler;

    private BackupSourcePoller() {
    }

    public static BackupSourcePoller get() {
        return INSTANCE;
    }

    public synchronized void bind(ServerContext ctx) {
        this.server = ctx;
        this.scheduler = new BackupSourceScheduler(
                () -> WatchtowerConfStore.forServerDir(ctx.serverDirectory()).currentFresh(), Clock.systemUTC(),
                new S3SourceCheck(Internet.outbound(), "https"),
                new BackupSourceStore(WatchtowerPaths.statePath(ctx)));
        syncCover();
        startIfNeeded();
    }

    public synchronized void unbind() {
        stop();
        server = null;
        scheduler = null;
        dev.mcstatus.watchtower.core.backup.source.BackupCloudCover.clear();
    }

    /** Call after the settings change: starts or stops the timer to match the conf. */
    public synchronized void refresh() {
        stop();
        syncCover();
        startIfNeeded();
    }

    /** One check now, for the Desk. Empty when the switches are off or a check is already running. */
    public List<SourceResult> checkNow() throws IOException {
        BackupSourceScheduler s = scheduler;
        return s == null ? List.of() : s.checkAll();
    }

    public boolean isActive() {
        return future.get() != null;
    }

    private void startIfNeeded() {
        BackupSourceScheduler s = scheduler;
        ServerContext ctx = server;
        if (s == null || ctx == null || future.get() != null) {
            return;
        }
        var conf = WatchtowerConfStore.forServerDir(ctx.serverDirectory()).currentFresh();
        if (!s.gateOpen() || !BackupSourceScheduler.s3Config(conf).enabled()) {
            return;
        }
        try {
            JobHandle h = CurrentJobs.get().periodicAtFixedRate(JOB, Owner.WORLD, EVERY, Duration.ofMinutes(2), () -> {
                try {
                    s.checkAll();
                } catch (IOException e) {
                    ModRuntime.logger().debug("Cloud backup check failed: {}", e.toString());
                    throw JobFailures.unchecked(e);
                }
            });
            future.set(h);
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Cloud backup check not scheduled: {}", refused.toString());
        }
    }

    /** No request: drops the cover when a switch is off, else takes it from the saved result and its age. */
    private void syncCover() {
        BackupSourceScheduler s = scheduler;
        if (s == null) {
            return;
        }
        try {
            s.syncCover();
        } catch (IOException e) {
            ModRuntime.logger().debug("Cloud backup cover not read: {}", e.toString());
            dev.mcstatus.watchtower.core.backup.source.BackupCloudCover.clear();
        }
    }

    private void stop() {
        JobHandle f = future.getAndSet(null);
        if (f != null) {
            f.cancel();
        }
    }
}
