package dev.mcstatus.watchtower.neoforge;

import dev.mcstatus.watchtower.AlwaysOnOpsLogScheduler;
import dev.mcstatus.watchtower.BackupPollScheduler;
import dev.mcstatus.watchtower.BackupSourcePoller;
import dev.mcstatus.watchtower.BackupVerifyScheduler;
import dev.mcstatus.watchtower.BootStartupProfileScheduler;
import dev.mcstatus.watchtower.DashboardAuthServices;
import dev.mcstatus.watchtower.ActivityGapBackfillScheduler;
import dev.mcstatus.watchtower.ExternalKillPostmortemScheduler;
import dev.mcstatus.watchtower.ExternalKillSessionWriter;
import dev.mcstatus.watchtower.ModsDeepJobScheduler;
import dev.mcstatus.watchtower.ModJarMetadataCacheScheduler;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.HostCpuProbe;
import dev.mcstatus.watchtower.LiveHostSampler;
import dev.mcstatus.watchtower.LiveMetricsService;
import dev.mcstatus.watchtower.OpsPollScheduler;
import dev.mcstatus.watchtower.RulebookScheduler;
import dev.mcstatus.watchtower.PlayerDirectoryPollScheduler;
import dev.mcstatus.watchtower.PlayerRosterService;
import dev.mcstatus.watchtower.PlayerSessionService;
import dev.mcstatus.watchtower.PlayerWindowService;
import dev.mcstatus.watchtower.SupportComposeRunner;
import dev.mcstatus.watchtower.WatchtowerDiskWriter;
import dev.mcstatus.watchtower.WatchtowerPaths;
import dev.mcstatus.watchtower.WatchtowerRuntimeState;
import dev.mcstatus.watchtower.WatchtowerScheduler;
import dev.mcstatus.watchtower.WatchtowerSetup;
import dev.mcstatus.watchtower.WatchtowerBootStorage;
import dev.mcstatus.watchtower.core.fs.ProcessRunner;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import dev.mcstatus.watchtower.core.storage.ServerThreadSaves;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.StopReport;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

@EventBusSubscriber(modid = WatchtowerMod.MOD_ID)
public final class WatchtowerBootstrap {
    private static final WatchtowerRuntimeState STATE = new WatchtowerRuntimeState();
    private static final WatchtowerScheduler SCHEDULER = new WatchtowerScheduler();
    private static final DashboardHttpServer HTTP = new DashboardHttpServer();
    /** The clock this server's {@link Jobs} and its stop budget read. */
    private static final Clock JOBS_CLOCK = Clock.systemUTC();
    /** The stop line and failed stop steps go to the mod's log. */
    private static final JobsLifecycle.StopLog STOP_LOG = new JobsLifecycle.StopLog() {
        @Override
        public void info(String line) {
            WatchtowerMod.LOGGER.info(line);
        }

        @Override
        public void warn(String line) {
            WatchtowerMod.LOGGER.warn(line);
        }

        @Override
        public void warn(String line, Throwable cause) {
            WatchtowerMod.LOGGER.warn(line, cause);
        }
    };
    /** The stop runs once per start, from whichever stop event comes first. */
    private static final StopOnce STOP_ONCE = new StopOnce();
    /** This server start's jobs. Left bound (and refusing) after the stop until the next start replaces it. */
    private static volatile Jobs jobs;

    private WatchtowerBootstrap() {
    }

    public static WatchtowerRuntimeState getState() {
        return STATE;
    }

    public static WatchtowerScheduler getScheduler() {
        return SCHEDULER;
    }

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        WatchtowerCommands.register(event.getDispatcher(), STATE, SCHEDULER);
    }

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        // First: a start that throws part way still gets its stop from either stop event.
        STOP_ONCE.arm();
        MinecraftServer server = event.getServer();
        // First: storage opened below checks ServerThread.isCurrent().
        ServerThread.bind(server.getRunningThread());
        // The explainer checks a missing item id against the server's own registry (beta.3, §12 case D).
        dev.mcstatus.watchtower.core.analyze.ModLogExplainer.setItemRegistry(id -> {
            net.minecraft.resources.ResourceLocation key = net.minecraft.resources.ResourceLocation.tryParse(id);
            return key == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(key);
        });
        WatchtowerMod.LOGGER.info(RulebookText.say("text.common.server_thread_bound",
                RulebookText.values("name", server.getRunningThread().getName())));
        // The disk writer runs outside Jobs (D-52). A stop ended it; it takes writes again from here.
        WatchtowerDiskWriter.start();
        JulBridge.install(JulBridge.logger(), JulBridge.toModLogger());
        ServerContext ctx = new NeoForgeServerContext(server);
        // Crash page for a dying process: the hook covers crash files from this JVM run.
        DyingCrashPage.installShutdownHook(ctx.serverDirectory(),
                Instant.ofEpochMilli(java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime()));
        // One Jobs per server start, bound before any scheduler, cache or route asks for one (D6).
        jobs = JobsLifecycle.bind(STATE, SCHEDULER, ctx::execute, JOBS_CLOCK, JobExecutorFactory.real());
        // Host probes (pgrep, df, du, journalctl) read their output on Jobs threads: one name, many newThread
        // calls. After a stop the factory refuses and a probe run returns failed (R50 D14).
        ProcessRunner.useShared(new ProcessRunner(jobs.threadFactory("process-output", Owner.SERVER),
                ProcessRunner.systemLauncher()));
        ModRuntime.set(ctx, new NeoForgeModRuntimeConfig());
        ModRuntime.bindServices(STATE, SCHEDULER);
        try {
            WatchtowerSetup.ensureReady(ctx);
        } catch (Exception e) {
            WatchtowerMod.LOGGER.error("Watchtower setup failed: {}", e.toString(), e);
        }
        // ensureReady writes the conf the open reads; the schedule read must come after the open
        WatchtowerBootStorage.openThenLoadSchedule(ctx.serverDirectory(), name -> {
            InputStream in = WatchtowerMod.class.getResourceAsStream("/" + name);
            if (in == null) {
                throw new IOException("missing resource " + name);
            }
            return in;
        }, WatchtowerMod.LOGGER, SCHEDULER);
        // after the stores are open and the boot import is done: switches and saved history come from the store in use
        WatchtowerBootStorage.startRulebook(ctx.serverDirectory(), WatchtowerMod.LOGGER, ctx.modVersion());
        TickMetrics.reset();
        TickMetrics.setPhase("loading_world");
        HostCpuProbe.reset();
        SCHEDULER.resetReportSchedule();
        LiveMetricsService.get().bindServer(ctx);
        OpsPollScheduler.get().bind(ctx);
        RulebookScheduler.get().start(ctx);
        AlwaysOnOpsLogScheduler.get().bind(ctx);
        BackupPollScheduler.get().bind(ctx);
        BackupSourcePoller.get().bind(ctx);
        BackupVerifyScheduler.get().bind(ctx);
        PlayerDirectoryPollScheduler.get().bind(ctx);
        BootStartupProfileScheduler.start(ctx);
        ExternalKillPostmortemScheduler.start(ctx);
        HangWatchdog.start(ctx);
        ModsDeepJobScheduler.startBootSeed(ctx);
        ActivityGapBackfillScheduler.startBootCatchup(ctx);
        ModJarMetadataCacheScheduler.startBootWarm(ctx);
        SCHEDULER.sampleNow(ctx);
        SCHEDULER.onSnapshotWritten(written -> CommandStatusCache.refresh(written, STATE));
        // Every ops cache save refreshes the copy the commands read, off the tick (R46, maintainer Q-2).
        StatusStamp.onSaved(saved -> CommandStatusCache.requestRefresh(ctx, STATE));
        // Prime the copy the commands read, off the tick.
        WatchtowerDiskWriter.submit("command-cache", () -> CommandStatusCache.refresh(ctx, STATE));
        TickMetrics.setPhase("ticking");
        try {
            if (ModRuntime.config().dashboardEnabled()) {
                DashboardAuthServices.init(ctx);
            }
        } catch (IOException e) {
            WatchtowerMod.LOGGER.error("Dashboard auth init failed: {}", e.toString(), e);
            DashboardAuthServices.markUnavailable(e.toString());
        }
        HTTP.start(ctx);
        if (WatchtowerSetup.isReady()) {
            WatchtowerMod.LOGGER.info(
                    "Watchtower ready. Reports: {}",
                    WatchtowerPaths.reportDir(ctx)
            );
        } else {
            WatchtowerMod.LOGGER.warn(
                    "Watchtower initialized with reports disabled: {}",
                    WatchtowerSetup.getMessage()
            );
        }
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        ServerContext ctx = ModRuntime.context();
        if (ctx == null) {
            return;
        }
        SCHEDULER.onServerTick(ctx, STATE, () ->
                SupportComposeRunner.runAsync(
                        ctx,
                        STATE,
                        msg -> WatchtowerCommands.sendFeedback(event.getServer(), null, msg),
                        true
                )
        );
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        stopEverything(true);
    }

    /**
     * The crash path. NeoForge posts {@link ServerStoppingEvent} only when the tick loop ends normally; a tick
     * crash skips it and posts only this event. Without a stop here the dashboard's HTTP dispatcher (a non-daemon
     * JDK thread) kept the JVM up until the server watchdog wrote a second crash report 60 s later.
     * After an orderly stop this does nothing: the stopping event already ran the stop.
     */
    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        stopEverything(false);
    }

    /**
     * Stops what {@link #onServerStarted} started, once per start.
     *
     * @param orderly false on the crash path: the clean-stop marker is skipped there, so the next boot does not
     *                read a crash as a clean stop
     */
    private static void stopEverything(boolean orderly) {
        if (!STOP_ONCE.claim()) {
            return;
        }
        ServerContext ctx = ModRuntime.context();
        try {
            // First (D-52): every WatchTower job stops inside one 10 s budget. The disk-writer flush and the
            // storage close below keep their own limits and run after it.
            Jobs stopping = jobs;
            if (stopping != null) {
                try {
                    JobsLifecycle.stop(stopping, JOBS_CLOCK, STOP_LOG);
                } catch (RuntimeException e) {
                    // The flush and close below still run.
                    WatchtowerMod.LOGGER.warn(RulebookText.say("text.common.jobs_stop_failed",
                            RulebookText.values("error", e.toString())), e);
                }
            }
            // After the budget: each step on its own, so one that throws cannot skip the storage close (review I1).
            JobsLifecycle.runSteps(STOP_LOG,
                    JobsLifecycle.step("locks", () -> STATE.releaseRunningLocksOnStop()),
                    JobsLifecycle.step("dashboard", () -> HTTP.stop()),
                    JobsLifecycle.step("rulebook", () -> RulebookScheduler.get().stop()),
                    JobsLifecycle.step("ops poll", () -> OpsPollScheduler.get().unbind()),
                    JobsLifecycle.step("ops log", () -> AlwaysOnOpsLogScheduler.get().unbind()),
                    JobsLifecycle.step("backup poll", () -> BackupPollScheduler.get().unbind()),
                    JobsLifecycle.step("backup sources", () -> BackupSourcePoller.get().unbind()),
                    JobsLifecycle.step("backup verify", () -> BackupVerifyScheduler.get().unbind()),
                    JobsLifecycle.step("player directory", () -> PlayerDirectoryPollScheduler.get().unbind()),
                    JobsLifecycle.step("startup profile", () -> BootStartupProfileScheduler.stop()),
                    JobsLifecycle.step("external kill", () -> ExternalKillPostmortemScheduler.stop()),
                    JobsLifecycle.step("soft hang", () -> HangWatchdog.stop()),
                    JobsLifecycle.step("mods deep", () -> ModsDeepJobScheduler.stop()),
                    // Before the jar cache: the host sampler asks it to check the mods folder.
                    JobsLifecycle.step("host sampler", () -> LiveHostSampler.stop()),
                    JobsLifecycle.step("mod jar cache", () -> ModJarMetadataCacheScheduler.stop()),
                    JobsLifecycle.step("activity gap", () -> ActivityGapBackfillScheduler.stop()),
                    JobsLifecycle.step("auth", () -> DashboardAuthServices.shutdown()),
                    JobsLifecycle.step("clean stop marker", () -> {
                        if (ctx != null && orderly) {
                            try {
                                ServerThreadSaves.run("clean stop", () ->
                                        ExternalKillSessionWriter.cleanStop(WatchtowerPaths.statePath(ctx), Instant.now()));
                            } catch (Exception e) {
                                WatchtowerMod.LOGGER.warn("[clean stop marker] External-kill clean-stop marker failed, so the next boot may read this stop as a kill: {}",
                                        e.toString());
                            }
                        }
                    }),
                    JobsLifecycle.step("disk writer", () -> {
                        if (ctx != null) {
                            WatchtowerDiskWriter.stop();
                        }
                    }),
                    JobsLifecycle.step("final sample", () -> {
                        if (ctx != null) {
                            SCHEDULER.sampleNow(ctx);
                        }
                    }),
                    JobsLifecycle.step("live metrics", () -> LiveMetricsService.get().unbindServer()),
                    JobsLifecycle.step("command caches", () -> {
                        StatusStamp.onSaved(null);
                        CommandStatusCache.reset();
                        PlayerRosterService.resetForStop();
                        PlayerWindowService.resetInstanceForStop();
                        PlayerSessionService.resetInstanceForStop();
                    }),
                    JobsLifecycle.step("storage close", () -> {
                        try {
                            WatchtowerBootStorage.close();
                        } catch (Throwable t) {
                            WatchtowerMod.LOGGER.warn("SQLite storage close failed: {}", t.toString());
                        }
                    }));
        } finally {
            TickMetrics.setPhase("unknown");
            JulBridge.uninstall(JulBridge.logger());
            // The Jobs-backed runner refuses after the stop; static callers go back to the daemon default.
            ProcessRunner.useShared(null);
            ModRuntime.clear();
            ServerThread.unbind();
        }
    }

    /**
     * Start and stop of one server's {@link Jobs} (R49 T4c), kept free of Minecraft and logger types in its
     * signatures so the mod's tests can drive it.
     */
    static final class JobsLifecycle {

        /** Where the stop line goes: INFO when every job stopped, WARN when one was left running. */
        interface StopLog {
            void info(String line);

            void warn(String line);

            /** A failed step: the line and the stack trace. Logs only the line unless a log keeps the cause. */
            default void warn(String line, Throwable cause) {
                warn(line);
            }
        }

        /** WatchTower's own jobs get this long, in all, to stop (D-52). */
        static final Duration STOP_BUDGET = Duration.ofSeconds(10);
        /** The jobs' own log lines (failures, the test-build warning) go under this name. */
        static final String LOG_NAME = "dev.mcstatus.watchtower.jobs";

        private JobsLifecycle() {
        }

        /**
         * Builds this server start's {@code Jobs} (its constructor logs the test-build WARN) and binds it: the
         * fallback for callers with no state, the one holder on {@code state}, the scheduler's world-stop step, and
         * the server thread for handoffs.
         */
        static Jobs bind(WatchtowerRuntimeState state, WatchtowerScheduler scheduler, Executor serverExecutor,
                         Clock clock, JobExecutorFactory executors) {
            Jobs started = new Jobs(clock, executors, LoggerFactory.getLogger(LOG_NAME));
            // Late callers after the stop (ModRuntime.clear()) read this one too, and it refuses then (D12 item 2).
            WatchtowerRuntimeState.bindServerJobs(started);
            state.bindJobs(started);
            scheduler.bindJobs(started);
            started.bindServerExecutor(serverExecutor);
            return started;
        }

        /**
         * Stops every job inside {@link #STOP_BUDGET} and logs the one stop line, naming any job still running.
         * {@code jobs} stays bound and refuses new work until the next start binds a new one.
         */
        static StopReport stop(Jobs jobs, Clock clock, StopLog log) {
            Instant began = clock.instant();
            StopReport report = jobs.stopAll(STOP_BUDGET);
            jobs.bindServerExecutor(null);
            String line = stopLine(report, Duration.between(began, clock.instant()));
            if (report.clean()) {
                log.info(line);
            } else {
                log.warn(line);
            }
            return report;
        }

        /** One named step of the stop that runs after the jobs budget. */
        record Step(String name, Runnable work) {
        }

        static Step step(String name, Runnable work) {
            return new Step(name, work);
        }

        /**
         * Runs the steps in order. A step that throws is logged at WARN with its name and the rest still run, so
         * the writer drain, the final sample and the storage close happen whatever came before (review I1).
         */
        static void runSteps(StopLog log, Step... steps) {
            for (Step s : steps) {
                try {
                    s.work().run();
                } catch (RuntimeException | LinkageError e) {
                    log.warn(RulebookText.say("text.common.stop_step_failed",
                            RulebookText.values("step", s.name(), "error", e.toString())), e);
                }
            }
        }

        static String stopLine(StopReport report, Duration took) {
            long ms = Math.max(0L, took.toMillis());
            if (report.clean()) {
                return RulebookText.say("text.common.jobs_stopped",
                        RulebookText.values("count", report.stopped().size(), "ms", ms));
            }
            return RulebookText.say("text.common.jobs_stopped_some_still_running",
                    RulebookText.values("count", report.stopped().size(), "ms", ms,
                            "left", report.stillRunning().size(), "names", String.join(", ", report.stillRunning())));
        }
    }

    /**
     * One stop per server start. Armed when the server starts; the first stop event after that claims the stop,
     * and later ones (the stopped event after an orderly stop) do nothing.
     */
    static final class StopOnce {
        private final AtomicBoolean pending = new AtomicBoolean();

        /** A server started: the next claim runs the stop. */
        void arm() {
            pending.set(true);
        }

        /** True for the first claim after {@link #arm()}, false until the next arm. */
        boolean claim() {
            return pending.getAndSet(false);
        }
    }
}
