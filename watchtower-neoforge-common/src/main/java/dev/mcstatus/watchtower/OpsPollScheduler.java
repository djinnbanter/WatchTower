package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.ServerContext;

import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Session-gated extra crash folder polling while dashboard is open ({@code OPS_POLL_SEC}).
 * Unified log tail, activity, mod errors, and baseline crash scans run via {@link AlwaysOnOpsLogScheduler}.
 */
public final class OpsPollScheduler {

    private static final OpsPollScheduler INSTANCE = new OpsPollScheduler();
    static final String JOB = "ops-poll";

    /** The live schedule, a periodic world job on {@link CurrentJobs}; cancelling it ends its thread. */
    private final AtomicReference<JobHandle> future = new AtomicReference<>();
    private volatile ServerContext server;
    private volatile int pollSec = 60;
    private WatchtowerConfStore.Registration confChanges;

    private OpsPollScheduler() {
    }

    public static OpsPollScheduler get() {
        return INSTANCE;
    }

    public void bind(ServerContext server) {
        this.server = server;
        try {
            pollSec = ModReportConfig.forServer(server).opsPollSec();
        } catch (Exception e) {
            pollSec = 60;
        }
        closeConfChanges();
        confChanges = WatchtowerConfStore.forServerDir(server.serverDirectory())
                .onChange(conf -> refreshSchedule());
    }

    public void unbind() {
        closeConfChanges();
        stop();
        server = null;
    }

    private void closeConfChanges() {
        WatchtowerConfStore.Registration registration = confChanges;
        confChanges = null;
        if (registration != null) {
            registration.close();
        }
    }

    public synchronized void refreshSchedule() {
        ServerContext s = server;
        if (s == null) {
            stop();
            return;
        }
        try {
            pollSec = ModReportConfig.forServer(s).opsPollSec();
        } catch (Exception ignored) {
        }
        if (pollSec <= 0 || !hasAuthenticatedSession()) {
            stop();
            return;
        }
        if (future.get() != null) {
            return;
        }
        JobHandle f;
        try {
            f = CurrentJobs.get().periodicAtFixedRate(JOB, Owner.WORLD,
                    Duration.ofSeconds(pollSec), Duration.ofSeconds(pollSec), () -> {
                        ServerContext current = server;
                        if (current == null || !hasAuthenticatedSession()) {
                            stop();
                            return;
                        }
                        OpsScanService.runRoutinePoll(current);
                    });
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Ops poll not scheduled: {}", refused.toString());
            return;
        }
        future.set(f);
    }

    public void stop() {
        JobHandle f = future.getAndSet(null);
        if (f != null) {
            f.cancel();
        }
    }

    public boolean isPollActive() {
        return future.get() != null;
    }

    private boolean hasAuthenticatedSession() {
        try {
            return DashboardAuthServices.sessions().fullyAuthenticatedCount() > 0;
        } catch (Exception e) {
            return false;
        }
    }
}
