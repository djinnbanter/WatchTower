package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.JobStatus;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.JobsStopped;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.StopReport;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** R49 T4b: the dashboard's HTTP pool and its Overview meta refresh belong to Jobs (D11). */
class DashboardJobsTest {

    @TempDir
    Path serverDir;

    private DashboardHttpServer dashboard;

    @AfterEach
    void tearDown() {
        if (dashboard != null) {
            dashboard.stop();
        }
        DashboardAuthServices.shutdown();
        ModRuntime.clear();
    }

    private Jobs bind(Jobs jobs) {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        state.bindJobs(jobs);
        ModRuntime.bindServices(state, null);
        return jobs;
    }

    @Test
    void httpPoolIsAServerPoolJobStoppedWithTheServer() throws Exception {
        Jobs jobs = bind(new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), LoggerFactory.getLogger("DashboardJobsTest")));
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        FakeServerContext context = new FakeServerContext(serverDir);
        ModRuntime.set(context, null);
        DashboardAuthServices.init(context);
        dashboard = new DashboardHttpServer();
        dashboard.start(context, "127.0.0.1", 0);
        assertTrue(dashboard.boundPort() > 0, "dashboard did not bind");

        JobStatus pool = jobs.status().stream().filter(s -> s.name().equals(DashboardHttpServer.HTTP_POOL))
                .findFirst().orElseThrow(() -> new AssertionError("no http pool line in " + jobs.status()));
        assertEquals(JobStatus.Kind.POOL, pool.kind());
        assertEquals(Owner.SERVER, pool.owner());

        StopReport report = jobs.stopAll(Duration.ofSeconds(5));
        assertTrue(report.stopped().contains(DashboardHttpServer.HTTP_POOL), report.toString());
        assertTrue(report.stillRunning().isEmpty(), report.toString());
    }

    @Test
    void startingTheDashboardKeepsLocksTakenBeforeIt() throws Exception {
        bind(new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), LoggerFactory.getLogger("DashboardJobsTest")));
        WatchtowerRuntimeState state = ModRuntime.state();
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        FakeServerContext context = new FakeServerContext(serverDir);
        ModRuntime.set(context, null);
        DashboardAuthServices.init(context);
        assertTrue(state.tryBeginModrinthScan());
        dev.mcstatus.watchtower.core.collect.ModMutateJob job = dev.mcstatus.watchtower.core.collect.ModMutateJob
                .newSwap("acc_1", "owner", "foo", "foo-1.0.jar", "proj", "ver_abc", "sha", "fp1");
        assertTrue(state.tryBeginMutate(job));

        dashboard = new DashboardHttpServer();
        dashboard.start(context, "127.0.0.1", 0);

        assertTrue(state.isModrinthScanRunning(), "a boot-time scan keeps its lock when the dashboard starts");
        assertTrue(state.isMutateBusy());
        dashboard.stop();
        dashboard = null;
        assertFalse(state.isModrinthScanRunning(), "the dashboard stop ends it");
        assertFalse(state.isMutateBusy());
    }

    @Test
    void startAfterJobsStoppedLeavesNoBoundServerAndDoesNotThrow() throws Exception {
        Jobs jobs = bind(new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), LoggerFactory.getLogger("DashboardJobsTest")));
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        FakeServerContext context = new FakeServerContext(serverDir);
        ModRuntime.set(context, null);
        DashboardAuthServices.init(context);
        jobs.stopAll(Duration.ZERO); // the pool can no longer be had
        int port;
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0, 0, java.net.InetAddress.getByName("127.0.0.1"))) {
            port = probe.getLocalPort();
        }

        dashboard = new DashboardHttpServer();
        dashboard.start(context, "127.0.0.1", port); // must not throw into server start

        assertEquals(-1, dashboard.boundPort(), "no half-started server is left");
        try (java.net.ServerSocket again = new java.net.ServerSocket(port, 0, java.net.InetAddress.getByName("127.0.0.1"))) {
            assertEquals(port, again.getLocalPort(), "the port was let go");
        }
    }

    @Test
    void aFailureAfterTheBindLetsThePortAndPoolGo() throws Exception {
        Jobs jobs = bind(new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), LoggerFactory.getLogger("DashboardJobsTest")));
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        FakeServerContext context = new FakeServerContext(serverDir);
        ModRuntime.set(context, null);
        DashboardAuthServices.init(context);
        int port;
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0, 0, java.net.InetAddress.getByName("127.0.0.1"))) {
            port = probe.getLocalPort();
        }
        DashboardHttpServer.beforeStartForTests = () -> {
            throw new IllegalStateException("bound but not started");
        };
        try {
            dashboard = new DashboardHttpServer();
            dashboard.start(context, "127.0.0.1", port); // must not throw into server start
        } finally {
            DashboardHttpServer.beforeStartForTests = null;
        }

        assertEquals(-1, dashboard.boundPort(), "no half-started server is left");
        try (java.net.ServerSocket again = new java.net.ServerSocket(port, 0, java.net.InetAddress.getByName("127.0.0.1"))) {
            assertEquals(port, again.getLocalPort(), "the bound port was let go");
        }
        StopReport report = jobs.stopAll(Duration.ofSeconds(5));
        assertTrue(report.stillRunning().isEmpty(), "the pool was shut: " + report);
    }

    @Test
    void overviewMetaRefreshIsAServerSingleFlight() {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = bind(new Jobs(exec.clock(), exec, LoggerFactory.getLogger("DashboardJobsTest")));
        AtomicInteger built = new AtomicInteger();

        DashboardHttpServer.refreshOverviewMeta(built::incrementAndGet);
        assertThrows(RejectedExecutionException.class, () -> DashboardHttpServer.refreshOverviewMeta(built::incrementAndGet));
        exec.runAll();

        assertEquals(1, built.get());
        JobStatus line = jobs.status().stream().filter(s -> s.name().equals(DashboardHttpServer.OVERVIEW_META_JOB))
                .findFirst().orElseThrow();
        assertEquals(Owner.SERVER, line.owner());
        assertEquals(JobStatus.Kind.SINGLE_FLIGHT, line.kind());

        jobs.stopAll(Duration.ZERO);
        assertThrows(JobsStopped.class, () -> DashboardHttpServer.refreshOverviewMeta(built::incrementAndGet));
    }
}
