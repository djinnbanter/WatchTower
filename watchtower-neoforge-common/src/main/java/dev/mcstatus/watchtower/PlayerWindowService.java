package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.PlayerWindowScanner;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Live player window stats (unique players, player-hours) from a log pass over the report window.
 * The scan runs in its own single flight, at most once every 600 s. A caller never waits for it:
 * {@link #latest} answers from the last result and starts a scan when that result is old or missing.
 */
public final class PlayerWindowService {

    static final String JOB = "player-window";
    private static final Duration INTERVAL = Duration.ofSeconds(600);
    private static volatile PlayerWindowService INSTANCE = new PlayerWindowService();

    public record Result(JsonObject stats, Instant computedAt) {
    }

    private final Function<ServerContext, JsonObject> scanner;
    private final Supplier<Instant> clock;
    private final Executor runner;
    private final AtomicBoolean scanning = new AtomicBoolean();
    private volatile Result last;
    private volatile Instant lastAttempt;
    private final AtomicInteger generation = new AtomicInteger();

    private PlayerWindowService() {
        this(PlayerWindowService::liveScan, Instant::now, PlayerWindowService::singleFlightRunner);
    }

    PlayerWindowService(Function<ServerContext, JsonObject> scanner, Supplier<Instant> clock, Executor runner) {
        this.scanner = scanner;
        this.clock = clock;
        this.runner = runner;
    }

    public static PlayerWindowService get() {
        return INSTANCE;
    }

    private static JsonObject liveScan(ServerContext server) {
        try {
            ReportConfig cfg = ModReportConfig.forServer(server);
            PlayerWindowScanner.Scan scan = PlayerWindowScanner.scanAll(
                    server.serverDirectory().toAbsolutePath().toString(),
                    cfg.windowStartEpoch(),
                    cfg.logGzipCount(),
                    Instant.now());
            PlayerSessionService.get().topUp(server, scan.sessions());
            return scan.stats();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void singleFlightRunner(Runnable task) {
        var started = CurrentJobs.get().<Void>singleFlight(JOB, Owner.WORLD).start(() -> {
            task.run();
            return null;
        });
        if (started instanceof dev.mcstatus.watchtower.runtime.SingleFlight.AlreadyRunning<?>) {
            throw new RejectedExecutionException("player-window scan already running");
        }
    }

    /** The last result, if any. Starts a background scan when the last one is 600 s old or missing. */
    public Optional<Result> latest(ServerContext server) {
        Instant now = clock.get();
        Instant attempt = lastAttempt;
        boolean due = attempt == null || Duration.between(attempt, now).compareTo(INTERVAL) >= 0;
        if (due && scanning.compareAndSet(false, true)) {
            lastAttempt = now;
            try {
                int gen = generation.get();
                runner.execute(() -> runScan(server, gen));
            } catch (RuntimeException refused) {
                scanning.set(false);
                ModRuntime.logger().debug("Player window scan not started: {}", refused.toString());
            }
        }
        return Optional.ofNullable(last);
    }

    private void runScan(ServerContext server, int gen) {
        try {
            JsonObject stats = scanner.apply(server);
            if (gen == generation.get()) {
                last = new Result(stats, clock.get());
            }
        } catch (RuntimeException e) {
            ModRuntime.logger().debug("Player window scan failed: {}", e.toString());
        } finally {
            scanning.set(false);
        }
    }

    /** Adds {@code window_stats} and {@code window_stats_at} to a players roster once a scan has finished. */
    public void addTo(JsonObject roster, ServerContext server) {
        latest(server).ifPresent(r -> {
            roster.add("window_stats", r.stats().deepCopy());
            roster.addProperty("window_stats_at", r.computedAt().toString());
        });
    }

    /** A world stop: the next server start must not show this world's numbers. */
    public void resetForStop() {
        generation.incrementAndGet();
        last = null;
        lastAttempt = null;
    }

    public static void resetInstanceForStop() {
        INSTANCE.resetForStop();
    }

    /** Test only: swaps the shared instance so a test controls when a scan runs. */
    static void installForTest(PlayerWindowService replacement) {
        INSTANCE = replacement;
    }

    /** Test only: back to the live instance. */
    static void restoreForTest() {
        INSTANCE = new PlayerWindowService();
    }
}
