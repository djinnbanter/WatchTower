package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.intel.IntelligencePackBodies;
import dev.mcstatus.watchtower.core.intel.IntelligencePackUpdate;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Periodic intelligence pack update check (off server tick).
 */
public final class IntelligencePackScheduler {

    private static final IntelligencePackScheduler INSTANCE = new IntelligencePackScheduler();
    private static final long INITIAL_DELAY_MINUTES = 1L;
    private static final long PERIOD_MINUTES = 60L;

    private final AtomicReference<ScheduledFuture<?>> future = new AtomicReference<>();
    private volatile ScheduledExecutorService executor;
    private volatile ServerContext server;

    private IntelligencePackScheduler() {
    }

    public static IntelligencePackScheduler get() {
        return INSTANCE;
    }

    public void start(ServerContext ctx) {
        stopSchedule();
        if (executor == null || executor.isShutdown()) {
            executor = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "watchtower-intel-pack");
                t.setDaemon(true);
                return t;
            });
        }
        server = ctx;
        Path serverDir = ctx.serverDirectory();
        IntelligencePackUpdate.loadInstalled(serverDir);
        ScheduledExecutorService exec = executor;
        future.set(exec.scheduleWithFixedDelay(() -> {
            try {
                wake();
            } catch (Exception e) {
                ModRuntime.logger().warn("Intelligence pack check failed");
            }
        }, INITIAL_DELAY_MINUTES, PERIOD_MINUTES, TimeUnit.MINUTES));
    }

    public void stop() {
        stopSchedule();
        ScheduledExecutorService exec = executor;
        if (exec != null) {
            exec.shutdown();
            executor = null;
        }
        server = null;
    }

    private void stopSchedule() {
        ScheduledFuture<?> f = future.getAndSet(null);
        if (f != null) {
            f.cancel(false);
        }
    }

    private void wake() {
        ServerContext ctx = server;
        if (ctx == null) {
            return;
        }
        Path serverDir = ctx.serverDirectory();
        IntelligencePackUpdate.loadInstalled(serverDir);
        Instant now = Instant.now();
        if (!IntelligencePackUpdate.due(serverDir, now)) {
            return;
        }
        IntelligencePackUpdate.attempt(serverDir, now, IntelligencePackBodies.standard());
    }
}
