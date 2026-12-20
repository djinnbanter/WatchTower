package dev.mcstatus.watchtower.core.live;


import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Size and write-time probe for the two metric files. Skipped unless WATCHTOWER_SIZE_PROBE=1.
 *
 * <p><b>Heap.</b> Gradle fixes the test JVM at 512 MB and this probe needs far more. The floor is
 * for feeding the generated data: up to about two million points held in the store at once. The write
 * itself is streamed; its measured peak is at most about 611 MB. {@code -Xmx6g} is a safe setting.
 * The working way to give it that is
 * {@code _JAVA_OPTIONS=-Xmx6g} in the shell. {@code JAVA_TOOL_OPTIONS} does not work,
 * because the worker's own -Xmx512m wins over it. From PowerShell at the repo root:
 * <pre>
 * $env:WATCHTOWER_SIZE_PROBE='1'; $env:_JAVA_OPTIONS='-Xmx6g'
 * .\gradlew.bat :watchtower-core:test --rerun --tests "dev.mcstatus.watchtower.core.live.MetricsSizeProbeTest"
 * Remove-Item Env:WATCHTOWER_SIZE_PROBE; Remove-Item Env:_JAVA_OPTIONS
 * </pre>
 * The probe stops at the start with that message if the JVM has less than 4 GiB.
 *
 * <p><b>What it does.</b> Live history: for each span (1, 7, 30, 90 days) three scenarios ("upper",
 * "lower", "linux") are fed oldest first through the real {@link LiveHistoryStore} append methods with
 * a driven clock. Then {@link LiveHistoryStore#persistFull()} is timed (the main file) and three 30-second
 * {@link LiveHistoryStore#persist()} tail appends are measured. "upper" fills all 17 series every second;
 * "lower" fills what a Windows server fills; "linux" matches the Linux server's real cadence. Rollups: one
 * row per minute from {@link PerformanceRollupAccumulator#finalizeRow}, written with the real
 * {@link PerformanceRollupWriter#flushToDisk}. Nothing is thinned or extrapolated beyond what the store does.
 */
@EnabledIfEnvironmentVariable(named = "WATCHTOWER_SIZE_PROBE", matches = "1")
class MetricsSizeProbeTest {

    private static final int[] SPANS = {1, 7, 30, 90};
    private static final int RETENTION_HOURS = 2160;
    private static final long DAY = 86_400L;
    private static final long MIN_HEAP_BYTES = 4L * 1024 * 1024 * 1024;

    private static final String HEAP_MESSAGE =
            "MetricsSizeProbeTest needs a large heap; the Gradle test JVM is fixed at 512 MB. "
                    + "The floor is for feeding the generated data; the streamed write peaks at most about 611 MB. "
                    + "-Xmx6g is a safe setting. "
                    + "Set _JAVA_OPTIONS=-Xmx6g in the shell (JAVA_TOOL_OPTIONS does not work). PowerShell:\n"
                    + "$env:WATCHTOWER_SIZE_PROBE='1'; $env:_JAVA_OPTIONS='-Xmx6g'; "
                    + ".\\gradlew.bat :watchtower-core:test --rerun --tests "
                    + "\"dev.mcstatus.watchtower.core.live.MetricsSizeProbeTest\"; "
                    + "Remove-Item Env:WATCHTOWER_SIZE_PROBE; Remove-Item Env:_JAVA_OPTIONS";

    private record LiveResult(String scenario, int days, long offeredPerSeries, int heldMin, int heldMax,
                              long heldTotal, int raw, int mid, int old, long bytes, long feedMs, long writeMs,
                              long peakHeapMb, long feedPeakMb, long tailBytes,
                              long tailMs) {
    }

    private record RollupResult(int days, int rows, long bytes, long buildMs, long writeMs, long peakHeapMb) {
    }

    @Test
    void measure() throws Exception {
        if (Runtime.getRuntime().maxMemory() < MIN_HEAP_BYTES) {
            throw new IllegalStateException(HEAP_MESSAGE);
        }
        Path tmp = Files.createTempDirectory("wt-size-probe");
        List<LiveResult> live = new ArrayList<>();
        List<RollupResult> rolls = new ArrayList<>();
        try {
            warmUp(tmp);
            for (int days : SPANS) {
                live.add(probeLive("upper", days, tmp.resolve("live-upper-" + days + ".json")));
                live.add(probeLive("lower", days, tmp.resolve("live-lower-" + days + ".json")));
                live.add(probeLive("linux", days, tmp.resolve("live-linux-" + days + ".json")));
            }
            for (int days : SPANS) {
                rolls.add(probeRollups(days, tmp.resolve("rollups-" + days + ".json")));
            }
        } finally {
            deleteQuietly(tmp);
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Metrics size probe, ").append(Instant.now()).append('\n');
        sb.append("JVM ").append(System.getProperty("java.version")).append(", max heap ")
                .append(Runtime.getRuntime().maxMemory() / 1048576).append(" MiB, ")
                .append(Runtime.getRuntime().availableProcessors()).append(" cpus, os ")
                .append(System.getProperty("os.name")).append('\n');
        sb.append("CAVEATS\n");
        sb.append(" - Live \"upper\": all 17 series get a sample every second. An upper bound for size: the other two scenarios fill fewer series, or fill them less often.\n");
        sb.append(" - Live \"lower\": the 6 series a Windows server fills (mspt, tps, players, heap_mb, gc_pause_pct at 1 point/s;\n");
        sb.append("   disk_use_pct at 2 points per 3 s); the other 11 series present and empty.\n");
        sb.append(" - Live \"linux\": what a Linux server was seen to write: mspt, tps, host_cpu, cpu_cores, players, heap_mb, gc_pause_pct every second;\n");
        sb.append("   mem_available/used/total and disk_use every 15 s; net_rx/tx and disk_read/write every 30 s; thermal package/ambient every 15 s.\n");
        sb.append(" - Live history is fed through the real LiveHistoryStore (append, appendSystemBasics, appendIoMetrics, appendThermal)\n");
        sb.append("   with a driven clock, oldest first. Then persistFull() is timed 3 times (median) for the main file,\n");
        sb.append("   then three 30-second persist() tail appends are timed (median) and measured (bytes added per append).\n");
        sb.append(" - Rollup rows fill every optional field: about 715 B/row here against 513.7 on the test server,\n");
        sb.append("   so rollup bytes are an upper bound.\n");
        sb.append(" - One development machine, NVMe SSD, large heap. Writes go to the page cache with no fsync.\n");
        sb.append(" - Values are a seeded random walk, not real server data.\n");
        sb.append(" - GB written/day (live) = main-file bytes x 144 full rewrites (one per 10 min) + tail bytes per append x 2880 appends\n");
        sb.append("   (one per 30 s). Rollups: file bytes x 288 writes/day (one per 5 minutes), whole file each time.\n");
        sb.append(" - Write peak heap MB = sum of the heap memory pools' peak usage (peaks may not coincide) over the 3 persistFull calls,\n");
        sb.append("   after a System.gc() and a peak reset; it includes the live store itself and uncollected garbage, so it is an upper bound.\n");
        sb.append("   Feed peak MB is the same measure over the feed alone.\n");
        sb.append("Live: retention ").append(RETENTION_HOURS).append(" h, cap ")
                .append(LiveHistoryStore.MAX_SERIES_POINTS).append(" (never binds at these spans).\n\n");
        sb.append(String.format("%-6s %-5s %-11s %-12s %-9s %-13s %-10s %-9s %-26s %-8s %-9s %-16s%n",
                "mix", "days", "held total", "main bytes", "full ms", "write peak MB", "feed peak", "tail B/ap",
                "raw/60s/300s (series 0)", "tail ms", "feed ms", "GB written/day"));
        for (LiveResult r : live) {
            double gb = (r.bytes * 144.0 + r.tailBytes * 2880.0) / 1e9;
            sb.append(String.format("%-6s %-5d %-11d %-12d %-9d %-13d %-10d %-9d %-26s %-8d %-9d %-16.2f%n",
                    r.scenario, r.days, r.heldTotal, r.bytes, r.writeMs, r.peakHeapMb, r.feedPeakMb, r.tailBytes,
                    r.raw + "/" + r.mid + "/" + r.old, r.tailMs, r.feedMs, gb));
        }
        sb.append('\n');
        sb.append(String.format("%-5s %-9s %-12s %-9s %-9s %-12s %-16s%n",
                "days", "rows", "file bytes", "write ms", "build ms", "peak heap MB", "GB rewritten/day"));
        for (RollupResult r : rolls) {
            sb.append(String.format("%-5d %-9d %-12d %-9d %-9d %-12d %-16.2f%n",
                    r.days, r.rows, r.bytes, r.writeMs, r.buildMs, r.peakHeapMb, r.bytes * 288.0 / 1e9));
        }
        String table = sb.toString();
        System.out.println(table);
        Path out = Path.of("build", "metrics-size-probe.txt");
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.writeString(out, table);
        assertTrue(Files.size(out) > 0);
    }

    /** One untimed write of a small snapshot and a small rollup file (it also flushes a one-row rollup file), so the first timed write is not cold. */
    private static void warmUp(Path tmp) throws IOException {
        long now = Instant.now().getEpochSecond();
        Map<String, List<LiveSeriesRetention.Point>> series = new LinkedHashMap<>();
        for (String key : new LiveHistoryStore().snapshotForFlush().series().keySet()) {
            List<LiveSeriesRetention.Point> pts = new ArrayList<>();
            for (int k = 2000; k >= 0; k--) {
                LiveSeriesRetention.appendPoint(pts, now - k, 1.5 + k * 0.01, RETENTION_HOURS,
                        LiveHistoryStore.MAX_SERIES_POINTS, false);
            }
            series.put(key, pts);
        }
        LiveHistoryStore.writeSnapshot(tmp.resolve("warm-live.json"), new LiveHistoryStore.FlushSnapshot(
                LiveHistoryStore.SCHEMA, 1, RETENTION_HOURS, new JsonObject(), series));
        PerformanceRollupWriter w = new PerformanceRollupWriter();
        w.configure(tmp.resolve("warm-rollups.json"), 90, true);
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        acc.addSample(19.9, 31.5, 2, 3.4, 9.7, 22.2, 19.5);
        w.appendRow(acc.finalizeRow(now - now % 60));
        w.flushToDisk();
    }

    private static final int SERIES_COUNT = 17;

    /** Generated readings: a seeded random walk per series, same shape as the 24b probe used. */
    private static final class Feeder {
        final String scenario;
        final LiveHistoryStore store;
        final long[] clock;
        final Random[] rnd = new Random[SERIES_COUNT];
        final double[] walk = new double[SERIES_COUNT];
        final JsonObject snap = new JsonObject();
        final JsonObject heap = new JsonObject();

        Feeder(String scenario, LiveHistoryStore store, long[] clock) {
            this.scenario = scenario;
            this.store = store;
            this.clock = clock;
            for (int i = 0; i < SERIES_COUNT; i++) {
                rnd[i] = new Random(1000L + i);
                walk[i] = 5 + i * 3.7;
            }
            snap.add("heap_mb", heap);
        }

        double v(int i) {
            walk[i] += (rnd[i].nextDouble() - 0.5) * 0.8;
            if (walk[i] < 0.1) {
                walk[i] = 0.1 + rnd[i].nextDouble();
            }
            return walk[i] + rnd[i].nextDouble() * 0.37 + 0.0123;
        }

        /** One second of readings at epoch {@code e}, through the real public append methods. */
        void second(long e) {
            clock[0] = e;
            boolean lower = scenario.equals("lower");
            snap.addProperty("mspt", v(0));
            snap.addProperty("tps", v(1));
            if (!lower) {
                snap.addProperty("host_cpu_pct", v(2));
                snap.addProperty("cpu_cores_used", v(3));
            }
            snap.addProperty("players_online", (int) Math.round(v(4)));
            heap.addProperty("used", v(5));
            snap.addProperty("gc_pause_pct", v(6));
            store.append(snap);
            switch (scenario) {
                case "upper" -> {
                    store.appendSystemBasics(e, v(7), v(8), v(9), v(10));
                    store.appendIoMetrics(e, v(11), v(12), v(13), v(14));
                    store.appendThermal(e, v(15), v(16));
                }
                case "lower" -> {
                    if (e % 3 != 0) {
                        store.appendSystemBasics(e, null, null, null, v(10));
                    }
                }
                default -> {
                    if (e % 15 == 0) {
                        store.appendSystemBasics(e, v(7), v(8), v(9), v(10));
                        store.appendThermal(e, v(15), v(16));
                    }
                    if (e % 30 == 0) {
                        store.appendIoMetrics(e, v(11), v(12), v(13), v(14));
                    }
                }
            }
        }
    }

    private static LiveResult probeLive(String scenario, int days, Path file) throws IOException {
        long now = Instant.now().getEpochSecond();
        long offered = days * DAY;
        resetHeapPeak();
        long[] clock = {now};
        LiveHistoryStore store = new LiveHistoryStore();
        store.setClockForTest(() -> clock[0]);
        store.configure(1, RETENTION_HOURS, 30, null);
        Feeder feeder = new Feeder(scenario, store, clock);
        long feedStart = System.nanoTime();
        for (long k = offered - 1; k >= 0; k--) {
            feeder.second(now - k);
        }
        long feedMs = (System.nanoTime() - feedStart) / 1_000_000L;
        long feedPeak = peakHeapMb();

        // Writing starts here: the path is set late so the feed does not queue millions of tail points.
        store.configure(1, RETENTION_HOURS, 30, file);
        store.setFlushListener(() -> { });
        clock[0] = now;
        resetHeapPeak();
        long[] times = new long[3];
        for (int i = 0; i < 3; i++) {
            long t0 = System.nanoTime();
            store.persistFull();
            times[i] = (System.nanoTime() - t0) / 1_000_000L;
        }
        Arrays.sort(times);
        long writePeak = peakHeapMb();
        long mainBytes = Files.size(file);

        // Held counts after the stop write (it thins like a real stop).
        int min = Integer.MAX_VALUE;
        int max = 0;
        long total = 0;
        int raw = 0;
        int mid = 0;
        int old = 0;
        boolean first = true;
        for (List<LiveSeriesRetention.Point> p : store.snapshotForFlush().series().values()) {
            min = Math.min(min, p.size());
            max = Math.max(max, p.size());
            total += p.size();
            if (first) {
                first = false;
                for (LiveSeriesRetention.Point pt : p) {
                    long age = now - pt.epochSec();
                    if (age < DAY) {
                        raw++;
                    } else if (age < 7 * DAY) {
                        mid++;
                    } else {
                        old++;
                    }
                }
            }
        }

        // Three 30-second tail appends. The tail grows, so bytes per append is the size change.
        Path tail = LiveHistoryFiles.tailOf(file);
        long[] tailMs = new long[3];
        long[] tailBytes = new long[3];
        long epoch = now;
        for (int round = 0; round < 3; round++) {
            for (int s = 0; s < 30; s++) {
                feeder.second(++epoch);
            }
            long before = Files.exists(tail) ? Files.size(tail) : 0;
            long t0 = System.nanoTime();
            store.persist();
            tailMs[round] = (System.nanoTime() - t0) / 1_000_000L;
            tailBytes[round] = Files.size(tail) - before;
        }
        Arrays.sort(tailMs);
        Arrays.sort(tailBytes);
        Files.deleteIfExists(tail);
        return new LiveResult(scenario, days, offered, min, max, total, raw, mid, old,
                mainBytes, feedMs, times[1], writePeak, feedPeak, tailBytes[1], tailMs[1]);
    }

    private static RollupResult probeRollups(int days, Path file) throws IOException {
        long now = Instant.now().getEpochSecond();
        long lastMinute = now - (now % 60) - 60;
        int count = days * 1440;
        resetHeapPeak();
        PerformanceRollupWriter writer = new PerformanceRollupWriter();
        writer.configure(file, 90, true);
        Random rnd = new Random(77);
        double tpsBase = 19.9;
        long b0 = System.nanoTime();
        for (int i = count - 1; i >= 0; i--) {
            long minute = lastMinute - (long) i * 60;
            PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
            for (int s = 0; s < 3; s++) {
                double tps = Math.min(20.0, tpsBase - rnd.nextDouble() * (rnd.nextInt(40) == 0 ? 6.0 : 0.3));
                double mspt = 18 + rnd.nextDouble() * 22 + (tps < 19.5 ? 30 : 0);
                acc.addSample(tps, mspt, rnd.nextInt(12), 3.1 + rnd.nextDouble() * 1.7,
                        9.4 + rnd.nextDouble(), 12 + rnd.nextDouble() * 40, 19.5,
                        38.0 + rnd.nextDouble() * 25, rnd.nextDouble() * 1.9,
                        61.0 + rnd.nextDouble() * 0.9, 212.0 + rnd.nextDouble() * 3,
                        rnd.nextDouble() * 14, 1.0 + rnd.nextDouble() * 4,
                        1800.0 + rnd.nextInt(900), 420.0 + rnd.nextInt(300), 40.0 + rnd.nextInt(80));
            }
            writer.appendRow(acc.finalizeRow(minute));
        }
        long buildMs = (System.nanoTime() - b0) / 1_000_000L;
        long[] times = new long[3];
        for (int i = 0; i < 3; i++) {
            long t0 = System.nanoTime();
            writer.flushToDisk();
            times[i] = (System.nanoTime() - t0) / 1_000_000L;
        }
        Arrays.sort(times);
        long peak = peakHeapMb();
        int held = writer.loadRowsForHours(90 * 24).size();
        return new RollupResult(days, held, Files.size(file), buildMs, times[1], peak);
    }

    private static void resetHeapPeak() {
        System.gc();
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP) {
                pool.resetPeakUsage();
            }
        }
    }

    private static long peakHeapMb() {
        long sum = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP && pool.getPeakUsage() != null) {
                sum += pool.getPeakUsage().getUsed();
            }
        }
        return sum / 1048576L;
    }

    private static void deleteQuietly(Path dir) {
        try (var s = Files.list(dir)) {
            for (Path p : s.toList()) {
                Files.deleteIfExists(p);
            }
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
        }
    }
}
