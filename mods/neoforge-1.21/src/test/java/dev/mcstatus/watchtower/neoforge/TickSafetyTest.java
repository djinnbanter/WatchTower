package dev.mcstatus.watchtower.neoforge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.FactsReader;
import dev.mcstatus.watchtower.WatchtowerRuntimeState;
import dev.mcstatus.watchtower.core.collect.InMemorySnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.report.InMemoryReportStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.ReportKind;
import dev.mcstatus.watchtower.core.report.ReportStore;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.JobStatus;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R49 T5 (spec 3.3), the loader side: the tick-thread rules for the sample, commands, watchdog and logs. */
class TickSafetyTest {

    private static final String ID = "20261002-100000";
    private static final String FACTS = "{\"scorecard\":{\"grade_word\":\"Healthy\"},\"issues\":"
            + "[{\"id\":\"TPS\",\"severity\":\"warning\",\"message\":\"TPS dips\"}]}";

    @TempDir
    Path dir;

    @AfterEach
    void tearDown() {
        ServerThread.unbind();
        ReportStores.unbind(dir);
        StateStores.unbind(dir.resolve("state.json"));
        SnapshotStores.unbind(dir);
        HangWatchdog.stop();
    }

    @Test
    void collectSampleOffThreadThrows() throws Exception {
        // The mod's test classpath has no Minecraft classes, so the context cannot be built here: the guard is the
        // shared check, and the source must call it before anything else touches the server.
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> ServerThread.requireCurrent("collectSample()"));
        ServerThread.bind(Thread.currentThread());
        ServerThread.requireCurrent("collectSample()");

        String src = Files.readString(Path.of("src/main/java/dev/mcstatus/watchtower/neoforge/NeoForgeServerContext.java"));
        int method = src.indexOf("public WatchtowerSample.Sample collectSample()");
        int guard = src.indexOf("ServerThread.requireCurrent(\"collectSample()\")", method);
        int body = src.indexOf("WatchtowerSampler.collect(server)", method);
        assertTrue(method >= 0 && guard > method && guard < body, "collectSample() checks the thread first");
    }

    @Test
    void watchdogStartsWhenEnabledLater() throws Exception {
        Path conf = dir.resolve("watchtower").resolve("watchtower.conf");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "SOFT_HANG_ENABLED=false\n", StandardCharsets.UTF_8);
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        Jobs jobs = WatchtowerBootstrap.JobsLifecycle.bind(state, new dev.mcstatus.watchtower.WatchtowerScheduler(),
                Runnable::run, Clock.systemUTC(), JobExecutorFactory.real());
        WatchtowerRuntimeState before = ModRuntime.state();
        var beforeScheduler = ModRuntime.scheduler();
        ModRuntime.bindServices(state, beforeScheduler);
        try {
            HangWatchdog.start(stubServer());

            List<String> names = jobs.status().stream().map(JobStatus::name).toList();
            assertTrue(names.contains(HangWatchdog.JOB),
                    "the poll is scheduled even while the switch is off, so turning it on needs no restart");
        } finally {
            HangWatchdog.stop();
            jobs.stopAll(Duration.ofSeconds(2));
            ModRuntime.bindServices(before, beforeScheduler);
            WatchtowerRuntimeState.bindServerJobs(null);
        }
    }

    private static dev.mcstatus.watchtower.runtime.ServerContext stubServer() {
        return (dev.mcstatus.watchtower.runtime.ServerContext) Proxy.newProxyInstance(
                dev.mcstatus.watchtower.runtime.ServerContext.class.getClassLoader(),
                new Class<?>[] {dev.mcstatus.watchtower.runtime.ServerContext.class}, (p, m, a) -> null);
    }

    /** Wraps a store so every call is counted. */
    @SuppressWarnings("unchecked")
    private static <T> T counting(Class<T> type, T real, AtomicInteger calls) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            calls.incrementAndGet();
            try {
                return method.invoke(real, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
            }
        });
    }

    @Test
    void statusCommandNoDiskIo() throws Exception {
        AtomicInteger reads = new AtomicInteger();
        InMemoryReportStore reports = new InMemoryReportStore();
        reports.save(ReportKind.REPORT, ID, FACTS, "brief");
        ReportStores.bind(dir, counting(ReportStore.class, reports, reads));
        JsonObject doc = new JsonObject();
        doc.add("tps_samples", new com.google.gson.JsonArray());
        StateStores.bind(dir.resolve("state.json"), counting(StateStore.class, InMemoryStateStore.seeded(doc), reads));
        SnapshotStores.bind(dir, counting(SnapshotStore.class,
                InMemorySnapshotStore.seeded(Map.of("snapshot", "{}"), Map.of("snapshot", 1000L)), reads));
        String factsPath = dir.resolve("watchtower-facts-" + ID + ".json").toString();

        // The refresh is the one place that reads.
        // The live ops document carries the status block and the open issue; remembered facts are not read.
        JsonObject ops = com.google.gson.JsonParser.parseString("{\"status\":{\"grade_word\":\"Healthy\"},"
                + "\"issues_live\":[{\"id\":\"TPS\",\"severity\":\"warning\",\"status\":\"open\",\"message\":\"TPS dips\"}]}").getAsJsonObject();
        CommandStatusCache.Snapshot cache = CommandStatusCache.compute(dir, dir.resolve("state.json"),
                () -> ops);
        assertTrue(reads.get() > 0, "the refresh reads the stores");
        assertEquals("Healthy", cache.gradeWord());

        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        state.finishReport(true, "ok", "", factsPath, "", FactsReader.IssueCounts.empty());
        int afterRefresh = reads.get();

        String tail = CommandStatusCache.statusTail(state, cache, 5000L,
                DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC));
        List<FactsReader.IssueSummary> issues = CommandStatusCache.issues(state, cache);

        assertEquals(afterRefresh, reads.get(), "/watchtower status and issues read memory only");
        assertTrue(tail.contains("Healthy") && tail.contains("Snapshot 4s ago") && tail.contains("Trend samples 0"), tail);
        assertEquals(1, issues.size());
    }

    @Test
    void failedStopStepKeepsItsStackTrace() {
        List<Throwable> causes = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        WatchtowerBootstrap.JobsLifecycle.StopLog log = new WatchtowerBootstrap.JobsLifecycle.StopLog() {
            @Override
            public void info(String line) {
            }

            @Override
            public void warn(String line) {
                lines.add(line);
            }

            @Override
            public void warn(String line, Throwable cause) {
                causes.add(cause);
                warn(line);
            }
        };
        RuntimeException boom = new RuntimeException("boom");
        List<String> ran = new ArrayList<>();

        WatchtowerBootstrap.JobsLifecycle.runSteps(log,
                WatchtowerBootstrap.JobsLifecycle.step("one", () -> {
                    throw boom;
                }),
                WatchtowerBootstrap.JobsLifecycle.step("two", () -> ran.add("two")));

        assertEquals(1, causes.size());
        assertSame(boom, causes.get(0), "the exception itself reaches the log, so it has a stack trace");
        assertTrue(lines.get(0).contains("one"));
        assertEquals(List.of("two"), ran, "the rest of the stop still ran");
    }

    @Test
    void julRecordsReachTheModLogger() {
        Logger jul = Logger.getLogger("dev.mcstatus.watchtower.t5test");
        List<String> got = new ArrayList<>();
        List<Level> levels = new ArrayList<>();
        List<Throwable> thrown = new ArrayList<>();
        assertTrue(jul.getUseParentHandlers(), "starts with its parent handlers on");
        JulBridge.install(jul, (level, message, t) -> {
            levels.add(level);
            got.add(message);
            thrown.add(t);
        });
        try {
            RuntimeException cause = new RuntimeException("x");
            jul.log(Level.WARNING, "pool {0} full", "http");
            jul.log(Level.SEVERE, "bad", cause);

            assertEquals(List.of(Level.WARNING, Level.SEVERE), levels);
            assertTrue(got.get(0).contains("pool http full"), got.get(0));
            assertSame(cause, thrown.get(1));
            // Installing again replaces the bridge instead of doubling it.
            JulBridge.install(jul, (l, m, t) -> { });
            int handlers = 0;
            for (var h : jul.getHandlers()) {
                if (h.getClass().getEnclosingClass() == JulBridge.class) {
                    handlers++;
                }
            }
            assertEquals(1, handlers);

            // A record with no message prints no "null".
            got.clear();
            JulBridge.install(jul, (l, m, t) -> got.add(m));
            java.util.logging.LogRecord bare = new java.util.logging.LogRecord(Level.INFO, null);
            bare.setLoggerName(jul.getName());
            jul.log(bare);
            assertEquals(1, got.size());
            assertTrue(!got.get(0).contains("null"), got.get(0));
        } finally {
            JulBridge.uninstall(jul);
        }
        assertTrue(jul.getUseParentHandlers(), "uninstall gives the parent handlers back");
    }
}
