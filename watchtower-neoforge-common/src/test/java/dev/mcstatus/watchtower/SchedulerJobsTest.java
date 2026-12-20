package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.JobStatus;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ServerContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R49 T4a: the schedulers run on {@link Jobs} with today's timing (same delays, same rate, same fixed-rate or
 * fixed-delay), and a stop leaves nothing scheduled behind.
 */
class SchedulerJobsTest {

    @TempDir
    Path dir;

    private static void assertPlanned(JobsTestKit.Recording rec, String thread, String kind, Duration first,
                                      Duration every, boolean fixedRate) {
        List<JobsTestKit.Planned> got = rec.named(thread);
        assertEquals(List.of(new JobsTestKit.Planned(thread, kind, first, every, fixedRate)), got, thread);
    }

    private static boolean hasLine(Jobs jobs, String name) {
        return jobs.status().stream().map(JobStatus::name).anyMatch(name::equals);
    }

    @Test
    void opsLogScanKeepsItsFixedRateAndStopsOnUnbind() throws Exception {
        JobsTestKit.conf(dir, "OPS_LOG_SCAN_SEC=75\n");
        JobsTestKit.Recording rec = new JobsTestKit.Recording();
        try (AutoCloseable ignored = JobsTestKit.bound(rec.jobs())) {
            AlwaysOnOpsLogScheduler.get().bind(JobsTestKit.server(dir, null));
            assertPlanned(rec, "watchtower-ops-log", "periodic", Duration.ofSeconds(75), Duration.ofSeconds(75), true);
            assertTrue(AlwaysOnOpsLogScheduler.get().isActive());
            AlwaysOnOpsLogScheduler.get().unbind();
            assertFalse(AlwaysOnOpsLogScheduler.get().isActive());
            assertEquals(0, rec.inner.pending(), "unbind must leave nothing scheduled");
        } finally {
            AlwaysOnOpsLogScheduler.get().unbind();
        }
    }

    @Test
    void opsLogRefreshReplacesTheScheduleInsteadOfAddingOne() throws Exception {
        JobsTestKit.conf(dir, "OPS_LOG_SCAN_SEC=60\n");
        JobsTestKit.Recording rec = new JobsTestKit.Recording();
        Jobs jobs = rec.jobs();
        try (AutoCloseable ignored = JobsTestKit.bound(jobs)) {
            AlwaysOnOpsLogScheduler.get().bind(JobsTestKit.server(dir, null));
            AlwaysOnOpsLogScheduler.get().refreshSchedule();
            assertEquals(1, rec.inner.pending(), "one live schedule after a refresh");
            assertEquals(1, jobs.status().stream().filter(s -> s.name().equals("ops-log")).count());
        } finally {
            AlwaysOnOpsLogScheduler.get().unbind();
        }
    }

    @Test
    void earlyJobStartsTheFirstInventoryScanAndSoTheBootModrinthScan() throws Exception {
        // beta.24: the boot Modrinth scan must not wait for the first 60 s periodic check.
        JobsTestKit.conf(dir, "OPS_LOG_SCAN_SEC=60\nMODRINTH_LOOKUP=true\nMODS_DEEP_ON_JAR_CHANGE=false\n");
        com.google.gson.JsonObject saved = new com.google.gson.JsonObject();
        saved.addProperty("completedAt", 1_700_000_000_000L);
        new SetupWizardStore(WatchtowerPaths.watchtowerRoot(dir)).write(saved);
        Path mods = dir.resolve("mods");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("a.jar"), "bytes");
        java.util.concurrent.atomic.AtomicInteger starts = new java.util.concurrent.atomic.AtomicInteger();
        OpsScanService.resetBootScanForTests();
        OpsScanService.modrinthScanStarter = s -> starts.incrementAndGet();
        JobsTestKit.Recording rec = new JobsTestKit.Recording();
        try (AutoCloseable ignored = JobsTestKit.bound(rec.jobs())) {
            AlwaysOnOpsLogScheduler.get().bind(JobsTestKit.server(dir, null));
            assertEquals(1, rec.inner.runNamed("watchtower-ops-log-early"));
            assertEquals(1, starts.get(), "the early job reaches the boot scan before any periodic check");
        } finally {
            AlwaysOnOpsLogScheduler.get().unbind();
            OpsScanService.resetBootScanForTests();
        }
    }

    @Test
    void bindQueuesTheScanScheduleAndOneEarlyCrashScanAndUnbindCancelsBoth() throws Exception {
        // 21 Nov: an unreviewed crash must show as Critical soon after boot, so the first crash scan runs a few
        // seconds after bind instead of one full interval later. Old reports are still not part of the grade.
        JobsTestKit.conf(dir, "OPS_LOG_SCAN_SEC=60\n");
        JobsTestKit.Recording rec = new JobsTestKit.Recording();
        Jobs jobs = rec.jobs();
        try (AutoCloseable ignored = JobsTestKit.bound(jobs)) {
            AlwaysOnOpsLogScheduler.get().bind(JobsTestKit.server(dir, null));
            assertTrue(hasLine(jobs, AlwaysOnOpsLogScheduler.JOB), "the scan schedule is queued at bind");
            assertTrue(hasLine(jobs, AlwaysOnOpsLogScheduler.EARLY_JOB), "the early scan is queued at bind");
            assertEquals(2, rec.inner.pending(), "the schedule and the early scan, nothing else");
            assertPlanned(rec, "watchtower-ops-log-early", "once", Duration.ofSeconds(5), null, false);
            assertPlanned(rec, "watchtower-ops-log", "periodic", Duration.ofSeconds(60), Duration.ofSeconds(60), true);
            AlwaysOnOpsLogScheduler.get().unbind();
            assertEquals(0, rec.inner.pending());
        } finally {
            AlwaysOnOpsLogScheduler.get().unbind();
        }
    }

    @Test
    void backupPollKeepsItsMinutesAtFixedRate() throws Exception {
        Path backups = Files.createDirectories(dir.resolve("backups"));
        JobsTestKit.conf(dir, "BACKUP_POLL_MIN=30\nBACKUP_DIRS="
                + backups.toAbsolutePath().toString().replace('\\', '/') + "\n");
        JobsTestKit.Recording rec = new JobsTestKit.Recording();
        try (AutoCloseable ignored = JobsTestKit.bound(rec.jobs())) {
            BackupPollScheduler.get().bind(JobsTestKit.server(dir, null));
            assertPlanned(rec, "watchtower-backup-poll", "periodic", Duration.ofMinutes(30), Duration.ofMinutes(30), true);
            BackupPollScheduler.get().unbind();
            assertEquals(0, rec.inner.pending());
        } finally {
            BackupPollScheduler.get().unbind();
        }
    }

    @Test
    void aJobBodyThatFailsIsCountedAndTheScheduleKeepsRunning() throws Exception {
        // R49 final review I1: a body that caught its own failure made the health line say "all running".
        Path backups = Files.createDirectories(dir.resolve("backups"));
        JobsTestKit.conf(dir, "BACKUP_POLL_MIN=30\nBACKUP_DIRS="
                + backups.toAbsolutePath().toString().replace('\\', '/') + "\n");
        JobsTestKit.Recording rec = new JobsTestKit.Recording();
        Jobs jobs = rec.jobs();
        try (AutoCloseable ignored = JobsTestKit.bound(jobs)) {
            ServerContext good = JobsTestKit.server(dir, null);
            java.util.concurrent.atomic.AtomicBoolean broken = new java.util.concurrent.atomic.AtomicBoolean();
            ServerContext flaky = (ServerContext) java.lang.reflect.Proxy.newProxyInstance(
                    ServerContext.class.getClassLoader(), new Class<?>[] {ServerContext.class}, (proxy, m, args) -> {
                        if (broken.get() && m.getName().equals("serverDirectory")) {
                            throw new IllegalStateException("server folder gone");
                        }
                        try {
                            return m.invoke(good, args);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
            BackupPollScheduler.get().bind(flaky);
            broken.set(true);
            rec.inner.runAll();
            JobStatus first = jobs.status().stream().filter(l -> l.name().equals("backup-poll")).findFirst().orElseThrow();
            assertEquals(1, first.failures());
            rec.inner.runAll();
            JobStatus second = jobs.status().stream().filter(l -> l.name().equals("backup-poll")).findFirst().orElseThrow();
            assertEquals(2, second.runs());
            assertEquals(2, second.failures());
        } finally {
            BackupPollScheduler.get().unbind();
        }
    }

    @Test
    void playerDirectoryKeepsItsFixedDelay() throws Exception {
        JobsTestKit.conf(dir, "PLAYER_DIRECTORY_POLL_SEC=900\n");
        JobsTestKit.Recording rec = new JobsTestKit.Recording();
        try (AutoCloseable ignored = JobsTestKit.bound(rec.jobs())) {
            PlayerDirectoryPollScheduler.get().bind(JobsTestKit.server(dir, null));
            // R65 T7: the first scan runs about 5 s after bind so the player list fills soon after boot.
            assertPlanned(rec, "watchtower-player-directory", "periodic", Duration.ofSeconds(5),
                    Duration.ofSeconds(900), false);
            PlayerDirectoryPollScheduler.get().unbind();
            assertEquals(0, rec.inner.pending());
        } finally {
            PlayerDirectoryPollScheduler.get().unbind();
        }
    }

    @Test
    void rulebookCheckKeepsItsHourlyFixedDelay() throws Exception {
        JobsTestKit.Recording rec = new JobsTestKit.Recording();
        try (AutoCloseable ignored = JobsTestKit.bound(rec.jobs())) {
            RulebookScheduler.get().start(JobsTestKit.server(dir, null));
            assertPlanned(rec, "watchtower-rulebook", "periodic", Duration.ofMinutes(1), Duration.ofMinutes(60), false);
            RulebookScheduler.get().stop();
            assertEquals(0, rec.inner.pending());
        } finally {
            RulebookScheduler.get().stop();
        }
    }

    @Test
    void bootJobsKeepTheirDelays() throws Exception {
        JobsTestKit.conf(dir, "STARTUP_PROFILE_BOOT_DELAY_SEC=40\n");
        JobsTestKit.Recording rec = new JobsTestKit.Recording();
        ServerContext server = JobsTestKit.server(dir, null);
        try (AutoCloseable ignored = JobsTestKit.bound(rec.jobs())) {
            BootStartupProfileScheduler.start(server);
            ExternalKillPostmortemScheduler.start(server);
            ModsDeepJobScheduler.startBootSeed(server);
            ActivityGapBackfillScheduler.startBootCatchup(server);
            ModJarMetadataCacheScheduler.startBootWarm(server);
            assertPlanned(rec, "watchtower-boot-startup-profile", "once", Duration.ofSeconds(40), null, false);
            assertPlanned(rec, "watchtower-external-kill-postmortem", "once", Duration.ofSeconds(45), null, false);
            assertPlanned(rec, "watchtower-mods-deep-boot", "once", Duration.ofSeconds(40), null, false);
            assertPlanned(rec, "watchtower-activity-gap-boot", "once", Duration.ofSeconds(40), null, false);
            assertPlanned(rec, "watchtower-mod-jar-meta-boot", "once", Duration.ofSeconds(5), null, false);
            BootStartupProfileScheduler.stop();
            ExternalKillPostmortemScheduler.stop();
            ModsDeepJobScheduler.stop();
            ActivityGapBackfillScheduler.stop();
            ModJarMetadataCacheScheduler.stop();
            assertEquals(0, rec.inner.pending(), "each stop cancels its boot job");
        } finally {
            BootStartupProfileScheduler.stop();
            ExternalKillPostmortemScheduler.stop();
            ModsDeepJobScheduler.stop();
            ActivityGapBackfillScheduler.stop();
            ModJarMetadataCacheScheduler.stop();
        }
    }

    @Test
    void authSweepKeepsItsMinuteAndIsAServerJob() throws Exception {
        JobsTestKit.Recording rec = new JobsTestKit.Recording();
        Jobs jobs = rec.jobs();
        try (AutoCloseable ignored = JobsTestKit.bound(jobs)) {
            DashboardAuthServices.init(new ModMutateRunnerTest.FakeServer(dir));
            assertPlanned(rec, "watchtower-auth-sweep", "periodic", Duration.ofSeconds(60), Duration.ofSeconds(60), false);
            jobs.stopWorld(Duration.ofSeconds(1));
            assertTrue(hasLine(jobs, "auth-sweep"), "a world stop leaves the server's sign-in sweep alone");
            DashboardAuthServices.shutdown();
            assertEquals(0, rec.inner.pending());
        } finally {
            DashboardAuthServices.shutdown();
        }
    }

    @Test
    void liveHostSamplerThreadComesFromJobsAndStartsAtOnce() throws Exception {
        JobsTestKit.Recording rec = new JobsTestKit.Recording();
        Jobs jobs = rec.jobs();
        try (AutoCloseable ignored = JobsTestKit.bound(jobs)) {
            LiveHostSampler.start(JobsTestKit.server(dir, null),
                    new dev.mcstatus.watchtower.core.live.InMemoryMetricsStore(), false);
            assertEquals(1, rec.named("watchtower-live-host").size());
            assertTrue(hasLine(jobs, "live-host"));
        } finally {
            LiveHostSampler.stop();
        }
        assertTrue(jobs.stopAll(Duration.ofSeconds(5)).stillRunning().isEmpty(), "the sampler thread ended at stop");
    }
}
