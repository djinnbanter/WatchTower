package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.report.engine.ReportSchedule;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class WatchtowerSchedulerTest {

    @Test
    void tickSeesConsistentSchedule() throws Exception {
        WatchtowerScheduler scheduler = new WatchtowerScheduler();
        ReportSchedule a = ReportSchedule.interval(10);
        ReportSchedule b = ReportSchedule.interval(20);
        ReportSchedule c = ReportSchedule.off();
        AtomicBoolean stop = new AtomicBoolean();
        Thread writer = new Thread(() -> {
            ReportSchedule[] cycle = {a, b, c};
            int i = 0;
            while (!stop.get()) {
                scheduler.setReportSchedule(cycle[i++ % cycle.length]);
            }
        }, "schedule-writer");
        writer.start();
        AtomicReference<String> torn = new AtomicReference<>();
        try {
            for (int i = 0; i < 1_000_000 && torn.get() == null; i++) {
                WatchtowerScheduler.ScheduleState s = scheduler.schedule();
                if (s.override() != null && s.effective() != s.override()) {
                    torn.set("read " + i + ": override=" + s.override() + " effective=" + s.effective());
                }
            }
        } finally {
            stop.set(true);
            writer.join();
        }
        assertNull(torn.get(), torn.get());
    }

    @Test
    void effectiveScheduleFollowsOverrideThenConf() {
        WatchtowerScheduler scheduler = new WatchtowerScheduler();
        scheduler.applyScheduleFromConf(ReportSchedule.interval(30));
        assertEquals(ReportSchedule.interval(30), scheduler.effectiveSchedule());
        scheduler.setReportSchedule(ReportSchedule.interval(5));
        assertEquals(ReportSchedule.interval(5), scheduler.effectiveSchedule());
    }

    @Test
    void intervalSwitchingToOffNeverFiresAReport() throws Exception {
        WatchtowerScheduler scheduler = new WatchtowerScheduler();
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        ReportSchedule on = ReportSchedule.interval(100_000);
        ReportSchedule off = ReportSchedule.off();
        scheduler.setReportSchedule(on);
        java.util.concurrent.atomic.AtomicInteger fired = new java.util.concurrent.atomic.AtomicInteger();
        AtomicBoolean stop = new AtomicBoolean();
        Thread writer = new Thread(() -> {
            int i = 0;
            while (!stop.get()) {
                scheduler.setReportSchedule(i++ % 2 == 0 ? off : on);
            }
        }, "schedule-writer");
        writer.start();
        try {
            for (int i = 0; i < 2_000_000 && fired.get() == 0; i++) {
                scheduler.reportStep(state, fired::incrementAndGet);
            }
        } finally {
            stop.set(true);
            writer.join();
        }
        assertEquals(0, fired.get(), "a tick that sees the interval going off must not fire a report");
    }

    @Test
    void tickSampleIsKeptForOffThreadReaders(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        // R49 T4a (D6): off-thread readers get the sample the tick took, instead of collecting their own.
        WatchtowerScheduler scheduler = new WatchtowerScheduler();
        dev.mcstatus.watchtower.runtime.WatchtowerSample.Sample sample = JobsTestKit.sample(42.0);
        try {
            scheduler.sampleForTest(JobsTestKit.server(dir, sample));
            assertSame(sample, LiveMetricsService.get().lastSample());
        } finally {
            WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        }
    }

    /** A wall-clock schedule whose slot started 30 minutes ago and has not fired, so every check finds it due. */
    private static WatchtowerScheduler dueScheduler() {
        WatchtowerScheduler scheduler = new WatchtowerScheduler();
        java.time.LocalDateTime now = java.time.LocalDateTime.now(ReportSchedule.serverZone());
        scheduler.setReportSchedule(ReportSchedule.wallClock(java.util.List.of(now.minusMinutes(30).getHour())));
        scheduler.loadPersistedScheduleState(null, ReportSchedule.toIso(now.minusDays(1)));
        return scheduler;
    }

    /** One minute-check of the scheduler: 1,200 ticks. Returns how many times it asked for a report. */
    private static int check(WatchtowerScheduler scheduler) {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        java.util.concurrent.atomic.AtomicInteger fired = new java.util.concurrent.atomic.AtomicInteger();
        for (int i = 0; i < 20 * 60; i++) {
            scheduler.reportStep(state, fired::incrementAndGet);
        }
        return fired.get();
    }

    @Test
    void retryStopsAtThree() {
        WatchtowerScheduler scheduler = dueScheduler();
        java.util.List<String> saved = new java.util.ArrayList<>();
        scheduler.setRetryPersister((slot, count) -> saved.add(slot + "=" + count));
        int fired = 0;
        for (int i = 0; i < 8; i++) {
            fired += check(scheduler);
        }
        assertEquals(4, fired, "one first try and three retries, then nothing");
        assertEquals(3, scheduler.retryCount());
        String slot = scheduler.retrySlot();
        assertEquals(java.util.List.of(slot + "=0", slot + "=1", slot + "=2", slot + "=3"), saved);
    }

    /** Points the scheduler at a second slot, within the two-hour grace and not the one {@code dueScheduler} uses. */
    private static void scheduleSecondSlot(WatchtowerScheduler scheduler) {
        java.time.LocalDateTime now = java.time.LocalDateTime.now(ReportSchedule.serverZone());
        int first = now.minusMinutes(30).getHour();
        int second = first == now.getHour() ? now.minusHours(1).getHour() : now.getHour();
        scheduler.setReportSchedule(ReportSchedule.wallClock(java.util.List.of(second)));
        scheduler.loadPersistedScheduleState(null, ReportSchedule.toIso(now.minusDays(1)));
    }

    @Test
    void retryCounterResetsOnNewSlot() {
        WatchtowerScheduler scheduler = dueScheduler();
        int first = 0;
        for (int i = 0; i < 8; i++) {
            first += check(scheduler);
        }
        assertEquals(4, first);
        String slotOne = scheduler.retrySlot();
        assertEquals(3, scheduler.retryCount());

        scheduleSecondSlot(scheduler);
        assertEquals(1, check(scheduler), "slot 2 gets a fresh first try after slot 1 was capped");
        assertEquals(0, scheduler.retryCount());
        assertNotEquals(slotOne, scheduler.retrySlot());
        assertEquals(1, check(scheduler), "and its retries are allowed again");
        assertEquals(1, scheduler.retryCount());
    }

    @Test
    void afterTheCapTheSlotIsGivenUpOnceAndNextReportMovesOn() {
        WatchtowerScheduler scheduler = dueScheduler();
        for (int i = 0; i < 8; i++) {
            check(scheduler);
        }
        assertEquals(1, scheduler.giveUps(), "one line, once");
        String next = scheduler.nextReportAtIso();
        assertNotNull(next);
        assertTrue(ReportSchedule.parseIso(next).isAfter(java.time.LocalDateTime.now(ReportSchedule.serverZone())));
        assertNotNull(scheduler.lastWallClockSlotFired(), "the slot is marked as handled");
    }

    @Test
    void successAfterTwoFailuresStopsTheSlotAndNextSlotStartsAtZero() {
        WatchtowerScheduler scheduler = dueScheduler();
        int fired = 0;
        for (int i = 0; i < 3; i++) {
            fired += check(scheduler);
        }
        assertEquals(3, fired);
        assertEquals(2, scheduler.retryCount());
        scheduler.onReportCompleted(true);
        assertEquals(0, check(scheduler), "a finished slot does not run again");
        scheduleSecondSlot(scheduler);
        assertEquals(1, check(scheduler));
        assertEquals(0, scheduler.retryCount());
    }

    @Test
    void aManualComposeIsNeverCapped() {
        WatchtowerScheduler scheduler = dueScheduler();
        for (int i = 0; i < 8; i++) {
            check(scheduler);
        }
        assertEquals(3, scheduler.retryCount());
        // a manual run never goes through the scheduler's retry gate and leaves the counter alone
        scheduler.onReportCompleted(false);
        assertEquals(3, scheduler.retryCount());
        assertEquals(0, check(scheduler));
    }

    @Test
    void retryCounterSurvivesRestart(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path statePath = dir.resolve(dev.mcstatus.watchtower.core.WatchtowerFiles.STATE_FILENAME);
        WatchtowerScheduler first = dueScheduler();
        first.setRetryPersister((slot, count) -> {
            try {
                dev.mcstatus.watchtower.core.report.state.StateManager.setScheduledRetry(statePath, slot, count);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        int fired = 0;
        for (int i = 0; i < 3; i++) {
            fired += check(first);
        }
        assertEquals(3, fired);

        WatchtowerScheduler second = dueScheduler();
        second.loadPersistedRetry(
                dev.mcstatus.watchtower.core.report.state.StateManager.getScheduledRetrySlot(statePath),
                dev.mcstatus.watchtower.core.report.state.StateManager.getScheduledRetryCount(statePath));
        int after = 0;
        for (int i = 0; i < 5; i++) {
            after += check(second);
        }
        assertEquals(1, after, "the restart must not hand out three fresh retries");
    }
}
