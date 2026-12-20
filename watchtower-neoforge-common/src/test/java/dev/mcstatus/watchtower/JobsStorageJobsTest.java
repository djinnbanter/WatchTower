package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.WatchtowerStorageTest.RecordingLogger;
import dev.mcstatus.watchtower.core.storage.StorageJobs;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.JobStatus;
import dev.mcstatus.watchtower.runtime.Jobs;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** R51 fix round: storage's jobs on a real, started {@link Jobs}. */
class JobsStorageJobsTest {

    private final RecordingLogger log = new RecordingLogger();

    private Jobs newJobs() {
        Jobs jobs = new Jobs(Clock.systemUTC(), JobExecutorFactory.real(), LoggerFactory.getLogger("JobsStorageJobsTest"));
        jobs.start();
        return jobs;
    }

    @Test
    void aDailyJobRunsUnderItsOwnNameAndCancelStopsIt() throws Exception {
        Jobs jobs = newJobs();
        try {
            JobsStorageJobs seam = new JobsStorageJobs(() -> jobs, log);
            AtomicReference<String> thread = new AtomicReference<>();
            CountDownLatch ran = new CountDownLatch(1);
            StorageJobs.Handle h = seam.repeat("storage-backup", 0, 60_000, () -> {
                thread.set(Thread.currentThread().getName());
                ran.countDown();
            });
            assertTrue(ran.await(5, TimeUnit.SECONDS), "the daily job ran");
            assertEquals("watchtower-storage-backup", thread.get());
            assertTrue(jobs.status().stream().anyMatch(s -> s.name().equals("storage-backup")), "listed under its own name");
            h.cancel();
            assertTrue(h.awaitDone(2_000));
        } finally {
            jobs.stopAll(Duration.ofSeconds(2));
        }
    }

    @Test
    void aRefusedRepeatLogsAWarnAndReturnsAnIdleHandle() {
        Jobs jobs = newJobs();
        jobs.stopAll(Duration.ofSeconds(2));
        JobsStorageJobs seam = new JobsStorageJobs(() -> jobs, log);
        StorageJobs.Handle h = seam.repeat("storage-backup", 0, 1_000, () -> { });
        h.cancel();
        assertTrue(h.awaitDone(100));
        assertTrue(log.entries.stream().anyMatch(e -> e.level() == org.slf4j.event.Level.WARN
                && e.text().contains("storage-backup")), "one WARN names the refused job: " + log.entries);
    }

    @Test
    void aOneOffRunsOnADaemonThreadWithTheNameAsGivenEvenAfterTheJobsStopped() throws Exception {
        Jobs jobs = newJobs();
        jobs.stopAll(Duration.ofSeconds(2));
        JobsStorageJobs seam = new JobsStorageJobs(() -> jobs, log);
        AtomicReference<Thread> seen = new AtomicReference<>();
        StorageJobs.Handle h = seam.once("watchtower-storage-stop-backup", () -> seen.set(Thread.currentThread()));
        assertTrue(h.awaitDone(5_000));
        assertEquals("watchtower-storage-stop-backup", seen.get().getName());
        assertTrue(seen.get().isDaemon());
        assertFalse(jobs.status().stream().map(JobStatus::name).anyMatch(n -> n.contains("stop-backup")),
                "not a Jobs job");
    }
}
