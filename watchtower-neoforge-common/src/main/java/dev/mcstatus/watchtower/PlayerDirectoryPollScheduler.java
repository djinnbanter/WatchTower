package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.runtime.JobFailures;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Slow poll for player directory / window stats into ops-cache (no full report).
 */
public final class PlayerDirectoryPollScheduler {

    private static final PlayerDirectoryPollScheduler INSTANCE = new PlayerDirectoryPollScheduler();
    static final String JOB = "player-directory";

    /** First tick after bind, so the player list fills soon after boot. Tests shorten it. */
    static volatile Duration firstTickDelay = Duration.ofSeconds(5);
    /** Test hook: runs after the scan and before the publish. */
    static volatile Runnable afterScanForTest;

    /** The live schedule, a periodic world job on {@link CurrentJobs}; cancelling it ends its thread. */
    private final AtomicReference<JobHandle> future = new AtomicReference<>();
    private volatile ServerContext server;

    private PlayerDirectoryPollScheduler() {
    }

    public static PlayerDirectoryPollScheduler get() {
        return INSTANCE;
    }

    public synchronized void bind(ServerContext server) {
        this.server = server;
        refreshSchedule();
    }

    public synchronized void unbind() {
        stop();
        server = null;
    }

    public synchronized void refreshSchedule() {
        stop();
        ServerContext s = server;
        if (s == null) {
            return;
        }
        int sec = 900;
        try {
            ReportConfig config = ModReportConfig.forServer(s);
            sec = config.playerDirectoryPollSec();
        } catch (Exception ignored) {
        }
        try {
            future.set(CurrentJobs.get().periodic(JOB, Owner.WORLD,
                    Duration.ofSeconds(sec), firstDelay(sec), () -> {
                        try {
                            tick();
                        } catch (Exception e) {
                            ModRuntime.logger().debug("Player directory poll failed: {}", e.toString());
                            throw JobFailures.unchecked(e);
                        }
                    }));
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Player directory poll not scheduled: {}", refused.toString());
        }
    }

    private static Duration firstDelay(int sec) {
        Duration every = Duration.ofSeconds(sec);
        Duration first = firstTickDelay;
        return first.compareTo(every) < 0 ? first : every;
    }

    private void stop() {
        JobHandle f = future.getAndSet(null);
        if (f != null) {
            f.cancel();
        }
    }

    void tick() throws Exception {
        ServerContext s = server;
        if (s == null) {
            return;
        }
        JsonObject directory = PlayerRosterService.scanRoster(s);
        // collect() always adds the header fields today; an empty answer is never published over a good list.
        if (directory == null || directory.size() == 0) {
            return;
        }
        Runnable hook = afterScanForTest;
        if (hook != null) {
            hook.run();
        }
        if (server != s) {
            return;
        }
        PlayerRosterService.get().publish(directory);
        OpsCacheWriter.mutate(StorageHandles.opsStoreForServer(s.serverDirectory()), cache -> cache.add("player_directory", directory));
    }
}
