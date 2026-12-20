package dev.mcstatus.watchtower.live;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.LiveHostSampler;
import dev.mcstatus.watchtower.core.live.PerformanceRollupAccumulator;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Folds each live sample into the open minute and closes the minute when the clock moves on. A closed minute goes
 * to the {@link LiveSink}; every fifth one also asks for the rollup file to be written, through the callback, so
 * the write itself stays on the disk writer thread and never runs here.
 */
public final class LiveRollups {
    private final PerformanceRollupAccumulator accumulator = new PerformanceRollupAccumulator();
    private final AtomicLong openMinute = new AtomicLong(-1);
    private final LiveSink sink;
    private final Runnable requestFlush;
    private volatile boolean enabled = true;
    private final AtomicInteger flushCounter = new AtomicInteger();

    public LiveRollups(LiveSink sink, Runnable requestFlush) {
        this.sink = sink;
        this.requestFlush = requestFlush;
    }

    public boolean enabled() {
        return enabled;
    }

    public void enabled(boolean on) {
        enabled = on;
    }

    /** Start of the minute being filled, or -1 when none is open. */
    public long openMinute() {
        return openMinute.get();
    }

    /** Drops the open minute and anything in it. Called when a server binds. */
    public void reset() {
        openMinute.set(-1);
        accumulator.reset();
    }

    /** Writes the open minute as a row, when it has samples. Drops it when rollups are off. */
    public void flushOpenMinute(long minuteEpoch) {
        if (!enabled || accumulator.isEmpty()) {
            accumulator.reset();
            return;
        }
        sink.appendRollup(accumulator.finalizeRow(minuteEpoch));
        accumulator.reset();
        if (flushCounter.incrementAndGet() >= 5) {
            flushCounter.set(0);
            requestFlush.run();
        }
    }

    /** Adds one live snapshot to the open minute, closing the last minute first when {@code now} is in a new one. */
    public void record(JsonObject snap, long now, double tpsWarn, long entities, long chunks, long unattendedChunks) {
        if (!enabled) {
            return;
        }
        long minute = floorMinuteEpoch(now);
        long open = openMinute.get();
        if (open >= 0 && minute > open) {
            flushOpenMinute(open);
            openMinute.set(minute);
        } else if (open < 0) {
            openMinute.set(minute);
        }

        Double tps = number(snap, "tps");
        Double mspt = number(snap, "mspt");
        int players = snap.has("players_online") ? snap.get("players_online").getAsInt() : 0;
        Double heapGb = null;
        Double heapPressurePct = null;
        Double heapAfterGcPct = null;
        if (snap.has(LiveKeys.HEAP_MB) && snap.get(LiveKeys.HEAP_MB).isJsonObject()) {
            JsonObject heap = snap.getAsJsonObject(LiveKeys.HEAP_MB);
            if (heap.has("used")) {
                heapGb = heap.get("used").getAsDouble() / 1024.0;
            }
            heapPressurePct = number(heap, LiveKeys.PRESSURE_PCT);
            heapAfterGcPct = number(heap, "after_gc_pct");
        }
        Double memUsed = number(snap, "mem_used_gb");
        Double cpu = number(snap, "host_cpu_pct");
        Double gcPausePct = null;
        if (snap.has(LiveKeys.JVM_GC) && snap.get(LiveKeys.JVM_GC).isJsonObject()) {
            gcPausePct = number(snap.getAsJsonObject(LiveKeys.JVM_GC), LiveKeys.PAUSE_PCT_OF_WALL);
        }
        Double diskUse = number(snap, "disk_use_pct");
        Double diskFree = number(snap, "disk_free_gb");
        Double diskWriteMbS = number(snap, "disk_write_mb_s");
        Double diskWriteAwait = number(snap, "disk_write_await_ms");
        if (diskWriteMbS == null || diskWriteAwait == null) {
            JsonObject diskIo = LiveHostSampler.diskIo();
            if (diskIo != null) {
                if (diskWriteMbS == null) {
                    diskWriteMbS = number(diskIo, "write_mb_s");
                }
                if (diskWriteAwait == null) {
                    diskWriteAwait = number(diskIo, "write_await_ms");
                }
            }
        }
        accumulator.addSample(tps, mspt, players, heapGb, memUsed, cpu, tpsWarn,
                heapPressurePct, gcPausePct, diskUse, diskFree, diskWriteMbS, diskWriteAwait,
                entities >= 0 ? (double) entities : null,
                chunks >= 0 ? (double) chunks : null,
                unattendedChunks >= 0 ? (double) unattendedChunks : null,
                heapAfterGcPct);
    }

    private static Double number(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsDouble() : null;
    }

    /** Floor epoch seconds to the start of its UTC minute. */
    public static long floorMinuteEpoch(long epochSec) {
        if (epochSec < 0) {
            return epochSec - ((epochSec % 60) + 60) % 60;
        }
        return epochSec - (epochSec % 60);
    }
}
