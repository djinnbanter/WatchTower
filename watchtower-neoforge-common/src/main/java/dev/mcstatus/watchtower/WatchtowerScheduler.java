package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.ModRuntime;

import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;

import dev.mcstatus.watchtower.core.live.WatchtowerSelfCost;
import dev.mcstatus.watchtower.core.report.engine.ReportSchedule;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.storage.ServerThreadSaves;

import dev.mcstatus.watchtower.runtime.Jobs;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

public final class WatchtowerScheduler {
    private int sampleTickCounter;
    private int liveTickCounter;
    private int reportTickCounter;
    private volatile int configuredReportMinutes = -1;
    /** -1 = use config file; 0 = disabled; >0 = override interval in minutes */
    private volatile int reportIntervalOverride = -1;
    /** The override and the effective schedule change together, so they live in one immutable value. */
    private volatile ScheduleState schedule = new ScheduleState(null, ReportSchedule.off());
    /** The schedule the conf last gave, so a world stop can drop an override and go back to it. */
    private volatile ReportSchedule confSchedule = ReportSchedule.off();
    private String lastWallClockSlotFired;
    private int wallClockCheckTickCounter;
    private LocalDateTime lastReportAt;
    /** A slot's report is asked for again every minute while it keeps failing; this many retries per slot at most. */
    static final int MAX_RETRIES_PER_SLOT = 3;
    private String retrySlot;
    private int retryCount;
    private int giveUps;
    private volatile java.util.function.BiConsumer<String, Integer> retryPersister = (slot, count) -> { };

    /** Override and effective schedule, published together so a reader never sees one without the other. */
    public record ScheduleState(ReportSchedule override, ReportSchedule effective) {
    }

    public ScheduleState schedule() {
        return schedule;
    }

    /**
     * Registers this scheduler's world-stop step with {@code jobs} (spec 3.2): a dashboard or command override of the
     * report schedule belongs to one world and is dropped when it stops. The loader calls this at server start (T4c).
     */
    public void bindJobs(Jobs jobs) {
        jobs.onWorldStop("report-schedule-override", this::clearOverride);
    }

    /** Drops the override; the schedule goes back to the one the conf gave. */
    synchronized void clearOverride() {
        reportIntervalOverride = -1;
        schedule = new ScheduleState(null, confSchedule);
        resetReportSchedule();
    }

    public synchronized void resetReportSchedule() {
        reportTickCounter = 0;
        wallClockCheckTickCounter = 0;
        ScheduleState current = schedule;
        schedule = new ScheduleState(current.override(), resolve(current));
        configuredReportMinutes = effectiveReportMinutes();
    }

    public synchronized void setReportIntervalMinutes(int minutes) {
        reportIntervalOverride = minutes;
        ReportSchedule override = minutes <= 0 ? ReportSchedule.off() : ReportSchedule.interval(minutes);
        this.schedule = new ScheduleState(override, override);
        resetReportSchedule();
    }

    public synchronized void setReportSchedule(ReportSchedule schedule) {
        this.schedule = new ScheduleState(schedule, schedule);
        if (schedule.mode() == ReportSchedule.ScheduleMode.INTERVAL) {
            reportIntervalOverride = schedule.intervalMinutes();
        } else if (schedule.mode() == ReportSchedule.ScheduleMode.OFF) {
            reportIntervalOverride = 0;
        } else {
            reportIntervalOverride = -1;
        }
        resetReportSchedule();
    }

    public ReportSchedule effectiveSchedule() {
        return resolveSchedule();
    }

    public int effectiveReportMinutes() {
        return minutesOf(resolveSchedule());
    }

    private static int minutesOf(ReportSchedule schedule) {
        if (schedule.mode() == ReportSchedule.ScheduleMode.INTERVAL) {
            return schedule.intervalMinutes();
        }
        if (schedule.mode() == ReportSchedule.ScheduleMode.WALL_CLOCK) {
            return 720;
        }
        return 0;
    }

    /** Minutes until the next scheduled report, or -1 when scheduling is off. */
    public int minutesUntilNextReport() {
        ReportSchedule schedule = resolveSchedule();
        if (!schedule.isEnabled()) {
            return -1;
        }
        if (schedule.mode() == ReportSchedule.ScheduleMode.WALL_CLOCK) {
            return schedule.minutesUntilNext(LocalDateTime.now(ReportSchedule.serverZone()), lastWallClockSlotFired);
        }
        int reportMinutes = schedule.intervalMinutes();
        if (reportMinutes <= 0) {
            return -1;
        }
        int reportTicks = reportMinutes * 60 * 20;
        int remainingTicks = Math.max(0, reportTicks - reportTickCounter);
        return Math.max(1, (int) Math.ceil(remainingTicks / (60.0 * 20.0)));
    }

    public String nextReportAtIso() {
        ReportSchedule schedule = resolveSchedule();
        if (!schedule.isEnabled()) {
            return null;
        }
        if (schedule.mode() == ReportSchedule.ScheduleMode.WALL_CLOCK) {
            LocalDateTime next = schedule.nextWallClockSlot(
                    LocalDateTime.now(ReportSchedule.serverZone()),
                    lastWallClockSlotFired
            );
            return ReportSchedule.toIso(next);
        }
        int minutes = minutesUntilNextReport();
        if (minutes <= 0) {
            return null;
        }
        return ReportSchedule.toIso(LocalDateTime.now(ReportSchedule.serverZone()).plusMinutes(minutes));
    }

    public void onReportCompleted(boolean scheduled) {
        lastReportAt = LocalDateTime.now(ReportSchedule.serverZone());
        if (scheduled && effectiveSchedule().mode() == ReportSchedule.ScheduleMode.WALL_CLOCK) {
            String due = effectiveSchedule().dueWallClockSlot(lastReportAt, lastWallClockSlotFired, null);
            if (due == null) {
                due = ReportSchedule.slotKey(lastReportAt.truncatedTo(java.time.temporal.ChronoUnit.HOURS));
            }
            lastWallClockSlotFired = due;
        }
        if (scheduled && effectiveSchedule().mode() == ReportSchedule.ScheduleMode.INTERVAL) {
            reportTickCounter = 0;
        }
    }

    public void loadPersistedScheduleState(String lastScheduledSlot, String lastScheduledReportAt) {
        lastWallClockSlotFired = lastScheduledSlot;
        lastReportAt = ReportSchedule.parseIso(lastScheduledReportAt);
    }

    /** Restores the retry counter saved with the schedule state. A missing counter is zero. */
    public synchronized void loadPersistedRetry(String slot, int count) {
        retrySlot = slot;
        retryCount = Math.max(0, count);
    }

    /** Called with the slot and count each time the counter changes, so it is saved with the schedule state. */
    public void setRetryPersister(java.util.function.BiConsumer<String, Integer> persister) {
        retryPersister = persister == null ? (slot, count) -> { } : persister;
    }

    public synchronized String retrySlot() {
        return retrySlot;
    }

    /** Slots given up on since this scheduler was built. */
    public synchronized int giveUps() {
        return giveUps;
    }

    public synchronized int retryCount() {
        return retryCount;
    }

    /** True when this slot may ask for a report now. Counts the ask. A new slot starts at zero retries. */
    private synchronized boolean allowAttempt(String dueSlot) {
        if (dueSlot.equals(retrySlot)) {
            if (retryCount >= MAX_RETRIES_PER_SLOT) {
                if (!dueSlot.equals(lastWallClockSlotFired)) {
                    // give up once: the slot stops being due, so the next-report time and the log line both move on
                    lastWallClockSlotFired = dueSlot;
                    giveUps++;
                    try {
                        ModRuntime.logger().warn(RulebookText.say("text.outbound.scheduled_pack_gave_up",
                                RulebookText.values("count", String.valueOf(MAX_RETRIES_PER_SLOT + 1))));
                    } catch (RuntimeException ignored) {
                        // the log must never reach the tick loop
                    }
                }
                return false;
            }
            retryCount++;
        } else {
            retrySlot = dueSlot;
            retryCount = 0;
        }
        try {
            retryPersister.accept(retrySlot, retryCount);
        } catch (RuntimeException e) {
            ModRuntime.logger().warn("[Watchtower] Failed to persist schedule retry count", e);
        }
        return true;
    }

    public String lastWallClockSlotFired() {
        return lastWallClockSlotFired;
    }

    private final AtomicLong tickFailures = new AtomicLong();
    private volatile Consumer<ServerContext> afterSnapshot;

    /** Runs on the disk writer after each periodic snapshot is saved: the loader refreshes what commands read. */
    public void onSnapshotWritten(Consumer<ServerContext> hook) {
        afterSnapshot = hook;
    }

    public void onServerTick(ServerContext server, WatchtowerRuntimeState state, Runnable reportTrigger) {
        long startNanos = System.nanoTime();
        try {
            tickBody(server, state, reportTrigger);
        } catch (Exception | LinkageError e) {
            // A missing class or a bad optional dependency must not reach the game's tick loop.
            tickFailed(e);
        } finally {
            WatchtowerSelfCost.get().record(System.nanoTime() - startNanos);
        }
    }

    /** Ticks that threw and were absorbed since this scheduler was built. */
    public long tickFailures() {
        return tickFailures.get();
    }

    private void tickFailed(Throwable e) {
        long n = tickFailures.incrementAndGet();
        String line = RulebookText.say("text.common.tick_failed", RulebookText.values("error", e.toString()));
        try {
            if (n == 1) {
                ModRuntime.logger().warn(line, e);
            } else {
                ModRuntime.logger().debug(line, e);
            }
        } catch (RuntimeException ignored) {
            // the logger itself failed: the count above still records it
        }
    }

    private void tickBody(ServerContext server, WatchtowerRuntimeState state, Runnable reportTrigger) {
        int liveIntervalSec = liveIntervalSeconds();
        int liveTicks = Math.max(20, liveIntervalSec * 20);
        liveTickCounter++;
        if (liveTickCounter >= liveTicks) {
            liveTickCounter = 0;
            try {
                LiveMetricsService.get().recordTick(server);
                PlayerRosterService.recordOnline(server);
            } catch (Exception e) {
                ModRuntime.logger().debug("Live metrics tick failed: {}", e.toString());
            }
        }

        int sampleIntervalSeconds = ModRuntime.config().sampleIntervalSeconds();
        int sampleTicks = Math.max(20, sampleIntervalSeconds * 20);
        sampleTickCounter++;
        if (sampleTickCounter >= sampleTicks) {
            sampleTickCounter = 0;
            sample(server);
        }

        reportStep(state, reportTrigger);
    }

    /** The report half of a tick. Reads the schedule once, so the mode and the minutes always match. */
    void reportStep(WatchtowerRuntimeState state, Runnable reportTrigger) {
        ReportSchedule schedule = resolveSchedule();
        int reportMinutes = minutesOf(schedule);
        if (reportMinutes != configuredReportMinutes) {
            configuredReportMinutes = reportMinutes;
            reportTickCounter = 0;
        }

        if (!schedule.isEnabled()) {
            return;
        }

        if (schedule.mode() == ReportSchedule.ScheduleMode.WALL_CLOCK) {
            wallClockCheckTickCounter++;
            if (wallClockCheckTickCounter < 20 * 60) {
                return;
            }
            wallClockCheckTickCounter = 0;
            LocalDateTime now = LocalDateTime.now(ReportSchedule.serverZone());
            String dueSlot = schedule.dueWallClockSlot(now, lastWallClockSlotFired, lastReportAt);
            if (dueSlot != null && !state.isReportRunning() && allowAttempt(dueSlot)) {
                reportTrigger.run();
            }
            return;
        }

        int reportTicks = reportMinutes * 60 * 20;
        reportTickCounter++;
        if (reportTickCounter >= reportTicks) {
            reportTickCounter = 0;
            if (!state.isReportRunning()) {
                reportTrigger.run();
            }
        }
    }

    private ReportSchedule resolveSchedule() {
        return resolve(schedule);
    }

    private static ReportSchedule resolve(ScheduleState state) {
        return state.override() != null ? state.override() : state.effective();
    }

    public synchronized void applyScheduleFromConf(ReportSchedule fromConf) {
        ScheduleState current = schedule;
        confSchedule = fromConf == null ? ReportSchedule.off() : fromConf;
        schedule = new ScheduleState(current.override(), confSchedule);
        if (current.override() == null) {
            configuredReportMinutes = effectiveReportMinutes();
            reportTickCounter = 0;
            wallClockCheckTickCounter = 0;
        }
    }

    private static int liveIntervalSeconds() {
        try {
            return ModRuntime.config().liveSampleIntervalSeconds();
        } catch (IllegalStateException e) {
            return 1;
        }
    }

    /** Test entry for the tick's periodic sample. */
    void sampleForTest(ServerContext server) {
        sample(server);
    }

    private void sample(ServerContext server) {
        final WatchtowerSample.Sample sample;
        try {
            sample = server.collectSample();
        } catch (Exception e) {
            ModRuntime.logger().warn("Failed to collect watchtower sample: {}", e.toString());
            return;
        }
        LiveMetricsService.get().recordSample(sample);
        // Collection needs the tick thread (ModList + live world); serializing does not.
        WatchtowerDiskWriter.submit("snapshot", () -> {
            writeSampleToDisk(server, sample);
            Consumer<ServerContext> hook = afterSnapshot;
            if (hook != null) {
                hook.accept(server);
            }
        });
    }

    private void sampleBlocking(ServerContext server) {
        try {
            WatchtowerSample.Sample sample = server.collectSample();
            LiveMetricsService.get().recordSample(sample);
            writeSampleToDisk(server, sample);
        } catch (Exception e) {
            ModRuntime.logger().warn("Failed to write watchtower snapshot: {}", e.toString());
        }
    }

    private static void writeSampleToDisk(ServerContext server, WatchtowerSample.Sample sample) throws Exception {
        SnapshotWriter.write(server, sample);
        StateSampler.recordSample(server, sample);
    }

    public void sampleNow(ServerContext server) {
        // Waits for queued snapshot writes and keeps the writer (D4); stop() would end it.
        WatchtowerDiskWriter.flush(Duration.ofSeconds(10));
        try {
            ServerThreadSaves.run("sample", () -> sampleBlocking(server));
        } catch (IOException e) {
            ModRuntime.logger().debug("Sample save failed: {}", e.toString());
        }
        LiveMetricsService.get().recordTick(server);
        PlayerRosterService.recordOnline(server);
    }
}
