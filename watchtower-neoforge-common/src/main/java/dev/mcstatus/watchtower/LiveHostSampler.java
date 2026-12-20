package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CpuUsageSampler;
import dev.mcstatus.watchtower.core.collect.snapshot.ExtrasCollector;
import dev.mcstatus.watchtower.core.collect.HostMetricsCollector;
import dev.mcstatus.watchtower.core.collect.PerCoreCpuSampler;
import dev.mcstatus.watchtower.core.live.MetricsStore;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import dev.mcstatus.watchtower.runtime.Owner;
import dev.mcstatus.watchtower.runtime.SingleFlight;

import java.time.Instant;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Background host sampler. Only {@code watchtower-live-host} calls {@link HostCpuProbe#sample()},
 * and the same thread owns the pregen log tail, disk, network, per-core CPU, Java RSS,
 * and the fsync latency probe.
 */
public final class LiveHostSampler {

    private static final CpuUsageSampler.Reading EMPTY =
            new CpuUsageSampler.Reading(null, null, null, null);

    /** A reading and the second it was taken, so a getter can tell a stuck sampler from a quiet one. */
    private record Stamped<T>(T value, long epochSec) {
    }

    private static final AtomicReference<Stamped<CpuUsageSampler.Reading>> cached =
            new AtomicReference<>(new Stamped<>(EMPTY, 0));
    private static final AtomicReference<Stamped<JsonObject>> cachedBandwidth =
            new AtomicReference<>(new Stamped<>(new JsonObject(), 0));
    private static final AtomicReference<Stamped<JsonObject>> cachedDiskIo =
            new AtomicReference<>(new Stamped<>(new JsonObject(), 0));
    private static final AtomicReference<Stamped<JsonObject>> cachedPerCoreCpu =
            new AtomicReference<>(new Stamped<>(new JsonObject(), 0));
    private static final AtomicBoolean running = new AtomicBoolean(false);
    private static volatile Thread worker;
    /** The {@code Jobs} the worker thread came from; its stop already waited for the thread (R49 T4c review I2). */
    private static volatile Jobs workerJobs;
    private static volatile ServerContext boundServer;
    private static volatile MetricsStore metrics;
    private static volatile boolean diskIoProbeEnabled = true;
    private static volatile Stamped<Double> cachedJavaRssGb = new Stamped<>(null, 0);
    private static volatile long prevRxBytes = -1;
    private static volatile long prevTxBytes = -1;
    private static volatile long prevBandwidthSampleEpoch;
    private static volatile long prevReadBytes = -1;
    private static volatile long prevWriteBytes = -1;
    private static volatile long prevWritesCompleted = -1;
    private static volatile long prevTimeWritingMs = -1;
    private static volatile long prevDiskIoSampleEpoch;
    private static final int PREGEN_TAIL_INTERVAL_SEC = 5;
    private static volatile long lastIoProbeEpoch;
    private static volatile long lastCpuSampleEpoch;
    private static volatile long lastModsFolderCheckEpoch;
    private static volatile long lastPregenTailEpoch;
    private static volatile long lastPerCoreCpuScanEpoch;
    private static volatile long lastJavaRssScanEpoch;
    private static volatile long lastBandwidthScanEpoch;
    private static volatile long lastDiskIoScanEpoch;
    private static PerCoreCpuSampler perCoreCpuSampler = new PerCoreCpuSampler();
    /** Test seam. Production leaves both on the real collectors. */
    private static volatile Function<String, JsonObject> diskIoRead = ExtrasCollector::readServerDiskIo;
    private static volatile Function<String, JsonObject> latencyProbe = ExtrasCollector::probeWriteLatency;
    /** Test seams. {@code stop()} puts both back. */
    private static volatile Supplier<CpuUsageSampler.Reading> cpuProbe = HostCpuProbe::sample;
    private static volatile LongSupplier clockSec = () -> Instant.now().getEpochSecond();
    /** A probe that has not answered by now is left running and skipped this pass. Package-visible for tests. */
    static volatile long probeTimeoutMs = 5_000;
    /** A reading older than this shows as absent. Package-visible for tests. */
    static volatile long staleAfterSec = 120;

    static final String JOB = "live-host";

    /** Test seam: runs at the end of each pass of the loop. Null in production. */
    private static volatile Runnable afterPassForTest;

    /** Package seam so a test can wait for one finished pass instead of polling. Null removes it. */
    static void setAfterPassForTest(Runnable hook) {
        afterPassForTest = hook;
    }

    private LiveHostSampler() {
    }

    private static final java.util.concurrent.atomic.AtomicInteger STOPPED_LOGS =
            new java.util.concurrent.atomic.AtomicInteger();

    static void appendIo(MetricsStore store, long now, Double rx, Double tx, Double read, Double write) {
        try {
            store.appendIoMetrics(now, rx, tx, read, write);
        } catch (IllegalStateException refused) {
            if (!dev.mcstatus.watchtower.core.storage.StorageStoppedState.isStopped(refused)) {
                // not the stopped refusal: a real fault, so say so every time
                ModRuntime.logger().warn("Live host sampler could not write IO metrics: {}", refused.toString());
                return;
            }
            // the world's storage has stopped (D34): say so once, plainly, and keep the loop alive
            if (STOPPED_LOGS.compareAndSet(0, 1)) {
                ModRuntime.logger().info(dev.mcstatus.watchtower.core.storage.SwappableStores.STOPPED_MESSAGE);
            }
        }
    }

    static void resetStoppedLogForTest() {
        STOPPED_LOGS.set(0);
    }

    static int stoppedLogCountForTest() {
        return STOPPED_LOGS.get();
    }

    /** The store the running sampler writes to; a test checks it follows a rebind. Now the handle's stable view (D31). */
    static MetricsStore metricsForTest() {
        return metrics;
    }

    public static void start(ServerContext server) {
        start(server, server.storage().metrics(), true);
    }

    public static void start(ServerContext server, MetricsStore store, boolean probeEnabled) {
        if (server == null || !running.compareAndSet(false, true)) {
            return;
        }
        boundServer = server;
        metrics = store;
        diskIoProbeEnabled = probeEnabled;
        resetCadence();
        STOPPED_LOGS.set(0);
        Thread t;
        try {
            // The thread comes from Jobs, so a jobs stop interrupts it and waits for it.
            Jobs jobs = CurrentJobs.get();
            t = jobs.threadFactory(JOB, Owner.WORLD).newThread(LiveHostSampler::runLoop);
            workerJobs = jobs;
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Live host sampler not started: {}", refused.toString());
            running.set(false);
            boundServer = null;
            metrics = null;
            return;
        }
        worker = t;
        // Started at once (T2 review M8): a made thread nobody starts would count as done at a stop.
        t.start();
    }

    private static void resetCadence() {
        perCoreCpuSampler = new PerCoreCpuSampler();
        cachedBandwidth.set(new Stamped<>(new JsonObject(), 0));
        cachedDiskIo.set(new Stamped<>(new JsonObject(), 0));
        cachedPerCoreCpu.set(new Stamped<>(new JsonObject(), 0));
        cachedJavaRssGb = new Stamped<>(null, 0);
        prevRxBytes = -1;
        prevTxBytes = -1;
        prevBandwidthSampleEpoch = 0;
        prevReadBytes = -1;
        prevWriteBytes = -1;
        prevWritesCompleted = -1;
        prevTimeWritingMs = -1;
        prevDiskIoSampleEpoch = 0;
        lastIoProbeEpoch = 0;
        lastCpuSampleEpoch = 0;
        // The boot warm counts the folder itself. The first check here is a minute in.
        lastModsFolderCheckEpoch = clockSec.getAsLong();
        lastPregenTailEpoch = 0;
        lastPerCoreCpuScanEpoch = 0;
        lastJavaRssScanEpoch = 0;
        lastBandwidthScanEpoch = 0;
        lastDiskIoScanEpoch = 0;
    }

    private static void runLoop() {
        // A loop left over from an earlier start ends here instead of sampling CPU beside the new one.
        while (running.get() && Thread.currentThread() == worker) {
            long cpuNow = clockSec.getAsLong();
            if (cpuNow - lastCpuSampleEpoch >= cpuSampleIntervalSec()) {
                lastCpuSampleEpoch = cpuNow;
                try {
                    Probed<CpuUsageSampler.Reading> cpuRead = probe("cpu", cpuProbe::get);
                    if (cpuRead.done()) {
                        cached.set(new Stamped<>(cpuRead.value(), cpuNow));
                    }
                } catch (Throwable e) {
                    logLoopFailure("Live host CPU sample failed: {}", e);
                }
            }
            // One bad pass must not end the thread: every host reading would then stay frozen.
            try {
                LagSpikeDetector.refreshConfigIfStale(boundServer);
                long now = clockSec.getAsLong();
                samplePregen(now);
                samplePerCore(now);
                sampleJavaRss(now);
                sampleBandwidth(now);
                sampleDisk(now);
                checkModsFolder(now);
            } catch (Throwable e) {
                logLoopFailure("Live host sample pass failed: {}", e);
            }
            Runnable hook = afterPassForTest;
            if (hook != null) {
                hook.run();
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    /** The CPU reading covers one live sample interval, as it did when the tick took it. Default 1s. */
    private static int cpuSampleIntervalSec() {
        try {
            return Math.max(1, ModRuntime.config().liveSampleIntervalSeconds());
        } catch (Exception e) {
            return 1;
        }
    }

    /** Once a minute, so the jar count follows the folder even with the ops log scan switched off. */
    private static void checkModsFolder(long now) {
        if (now - lastModsFolderCheckEpoch < 60 || Thread.currentThread() != worker) {
            return;
        }
        lastModsFolderCheckEpoch = now;
        ServerContext server = boundServer;
        if (server != null) {
            probe("mods-folder", () -> {
                ModJarMetadataCacheScheduler.checkFingerprint(server);
                return Boolean.TRUE;
            });
        }
    }

    private static void logLoopFailure(String message, Throwable e) {
        try {
            ModRuntime.logger().debug(message, e.toString());
        } catch (Throwable ignored) {
        }
    }

    private static void samplePregen(long now) {
        if (now - lastPregenTailEpoch < pregenTailIntervalSec()) {
            return;
        }
        lastPregenTailEpoch = now;
        try {
            probe("pregen", () -> {
                LiveMetricsService.get().tailPregen();
                return Boolean.TRUE;
            });
        } catch (Exception e) {
            try {
                ModRuntime.logger().debug("Live pregen tail failed: {}", e.toString());
            } catch (Exception ignored) {
            }
        }
    }

    /** Default 5s. A bound server config can still set {@code livePregenTailIntervalSeconds}. */
    private static int pregenTailIntervalSec() {
        try {
            return ModRuntime.config().livePregenTailIntervalSeconds();
        } catch (Exception e) {
            return PREGEN_TAIL_INTERVAL_SEC;
        }
    }

    private static void samplePerCore(long now) {
        if (now - lastPerCoreCpuScanEpoch < 30) {
            return;
        }
        lastPerCoreCpuScanEpoch = now;
        try {
            JsonObject cores = perCoreCpuSampler.sample();
            if (cores != null) {
                cachedPerCoreCpu.set(new Stamped<>(cores, now));
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("Per-core CPU sample failed: {}", e.toString());
        }
    }

    private static void sampleJavaRss(long now) {
        if (now - lastJavaRssScanEpoch < 60) {
            return;
        }
        lastJavaRssScanEpoch = now;
        ServerContext server = boundServer;
        if (server == null) {
            return;
        }
        try {
            ReportConfig cfg = ReportConfig.builder()
                    .serverDir(server.serverDirectory().toAbsolutePath().toString())
                    .build();
            JsonObject javaInfo = HostMetricsCollector.javaProcessInfo(cfg);
            if (javaInfo.has("java_rss_gb")) {
                cachedJavaRssGb = new Stamped<>(javaInfo.get("java_rss_gb").getAsDouble(), now);
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("Java RSS sample failed: {}", e.toString());
        }
    }

    private static void sampleBandwidth(long now) {
        if (now - lastBandwidthScanEpoch < 30 || Thread.currentThread() != worker) {
            return;
        }
        lastBandwidthScanEpoch = now;
        try {
            JsonObject net = ExtrasCollector.readProcNetDev();
            if (net != null) {
                long rx = net.get("rx_bytes").getAsLong();
                long tx = net.get("tx_bytes").getAsLong();
                if (prevRxBytes >= 0 && prevBandwidthSampleEpoch > 0) {
                    long dt = Math.max(1, now - prevBandwidthSampleEpoch);
                    double rxMbps = (rx - prevRxBytes) * 8.0 / dt / 1_000_000.0;
                    double txMbps = (tx - prevTxBytes) * 8.0 / dt / 1_000_000.0;
                    net.addProperty("rx_mbps", round2(rxMbps));
                    net.addProperty("tx_mbps", round2(txMbps));
                    net.addProperty("rx_mb_since_sample", round1((rx - prevRxBytes) / (1024.0 * 1024.0)));
                    net.addProperty("tx_mb_since_sample", round1((tx - prevTxBytes) / (1024.0 * 1024.0)));
                    net.addProperty("sample_age_sec", dt);
                    MetricsStore store = metrics;
                    if (store != null) {
                        appendIo(store, now, rxMbps, txMbps, null, null);
                    }
                }
                prevRxBytes = rx;
                prevTxBytes = tx;
                prevBandwidthSampleEpoch = now;
                cachedBandwidth.set(new Stamped<>(net, now));
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("Live bandwidth scan failed: {}", e.toString());
        }
    }

    private static void sampleDisk(long now) {
        if (now - lastDiskIoScanEpoch < 30 || Thread.currentThread() != worker) {
            return;
        }
        lastDiskIoScanEpoch = now;
        ServerContext server = boundServer;
        if (server == null) {
            return;
        }
        try {
            String serverDir = server.serverDirectory().toAbsolutePath().toString();
            Probed<JsonObject> ioRead = probe("disk-io", () -> diskIoRead.apply(serverDir));
            if (!ioRead.done()) {
                return;
            }
            JsonObject disk = ioRead.value();
            if (disk != null && disk.has("read_bytes")) {
                long read = disk.get("read_bytes").getAsLong();
                long write = disk.get("write_bytes").getAsLong();
                long writesCompleted = disk.has("writes_completed")
                        ? disk.get("writes_completed").getAsLong() : -1;
                long timeWritingMs = disk.has("time_writing_ms")
                        ? disk.get("time_writing_ms").getAsLong() : -1;
                boolean awaitSet = false;
                if (prevReadBytes >= 0 && prevDiskIoSampleEpoch > 0) {
                    long dt = Math.max(1, now - prevDiskIoSampleEpoch);
                    double readMbS = (read - prevReadBytes) / (1024.0 * 1024.0) / dt;
                    double writeMbS = (write - prevWriteBytes) / (1024.0 * 1024.0) / dt;
                    readMbS = round2(Math.max(0, readMbS));
                    writeMbS = round2(Math.max(0, writeMbS));
                    disk.addProperty("read_mb_s", readMbS);
                    disk.addProperty("write_mb_s", writeMbS);
                    disk.addProperty("sample_age_sec", dt);
                    MetricsStore store = metrics;
                    if (store != null) {
                        appendIo(store, now, null, null, readMbS, writeMbS);
                    }

                    if (writesCompleted >= 0 && timeWritingMs >= 0
                            && prevWritesCompleted >= 0 && prevTimeWritingMs >= 0) {
                        long dWrites = writesCompleted - prevWritesCompleted;
                        long dTime = timeWritingMs - prevTimeWritingMs;
                        if (dWrites > 0 && dTime >= 0) {
                            double awaitMs = (double) dTime / (double) dWrites;
                            disk.addProperty("write_await_ms", round1(awaitMs));
                            disk.addProperty("latency_source", "diskstats");
                            awaitSet = true;
                        }
                    }
                }
                prevReadBytes = read;
                prevWriteBytes = write;
                if (writesCompleted >= 0) {
                    prevWritesCompleted = writesCompleted;
                }
                if (timeWritingMs >= 0) {
                    prevTimeWritingMs = timeWritingMs;
                }
                prevDiskIoSampleEpoch = now;

                if (!awaitSet) {
                    maybeApplyLatencyProbe(serverDir, disk, now);
                }
                cachedDiskIo.set(new Stamped<>(disk, now));
            } else {
                JsonObject fallback = new JsonObject();
                maybeApplyLatencyProbe(serverDir, fallback, now);
                if (fallback.has("write_await_ms") || fallback.has("latency_source")) {
                    cachedDiskIo.set(new Stamped<>(fallback, now));
                }
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("Live disk I/O scan failed: {}", e.toString());
        }
    }

    private static void maybeApplyLatencyProbe(String serverDir, JsonObject disk, long now) {
        Probed<Boolean> network = probe("network-fs", () -> ExtrasCollector.isNetworkFilesystem(serverDir));
        if (!network.done()) {
            return;
        }
        if (Boolean.TRUE.equals(network.value())) {
            disk.addProperty("latency_source", "unavailable");
            disk.addProperty("latency_unavailable_reason", "network_mount");
            return;
        }
        if (!diskIoProbeEnabled) {
            if (!disk.has("latency_source")) {
                disk.addProperty("latency_source", "unavailable");
            }
            return;
        }
        if (now - lastIoProbeEpoch < 60) {
            JsonObject prev = cachedDiskIo.get().value();
            if (prev != null && prev.has("write_await_ms")
                    && "fsync_probe".equals(prev.has("latency_source")
                    ? prev.get("latency_source").getAsString() : "")) {
                disk.addProperty("write_await_ms", prev.get("write_await_ms").getAsDouble());
                disk.addProperty("latency_source", "fsync_probe");
            } else if (!disk.has("latency_source")) {
                disk.addProperty("latency_source", "unavailable");
            }
            return;
        }
        lastIoProbeEpoch = now;
        Probed<JsonObject> timed = probe("disk-latency", () -> latencyProbe.apply(serverDir));
        if (!timed.done()) {
            return;
        }
        JsonObject probe = timed.value();
        if (probe != null && probe.has("write_latency_ms")) {
            disk.addProperty("write_await_ms", probe.get("write_latency_ms").getAsDouble());
            disk.addProperty("latency_source", "fsync_probe");
        } else if (!disk.has("latency_source")) {
            disk.addProperty("latency_source", "unavailable");
        }
    }

    /**
     * Ends the sampler. When its {@code Jobs} has already stopped world jobs, that stop interrupted the thread and
     * waited for it inside the shared budget (D-52), so this does not wait again; a thread still in a pass ends at
     * its next check, since it is no longer the worker. Otherwise (no jobs stop came first) it waits up to 5 s.
     */
    public static void stop() {
        running.set(false);
        Thread t = worker;
        worker = null;
        Jobs jobs = workerJobs;
        workerJobs = null;
        if (t != null) {
            t.interrupt();
            if (jobs == null || !jobs.hasStopped(Owner.WORLD)) {
                try {
                    t.join(5000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        boundServer = null;
        metrics = null;
        setHostIoSeamsForTest(null, null);
        afterPassForTest = null;
        cpuProbe = HostCpuProbe::sample;
        clockSec = () -> Instant.now().getEpochSecond();
        warnedProbes.clear();
    }

    /** Probe names already warned about, so a stuck mount logs once and not every pass. */
    private static final java.util.Set<String> warnedProbes = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** What a probe came back with. {@code done} is false when it was skipped or ran past the timeout. */
    private record Probed<T>(boolean done, T value) {
    }

    private static <T> Probed<T> notDone() {
        return new Probed<>(false, null);
    }

    /**
     * Runs one blocking probe on its own job thread and waits up to {@link #probeTimeoutMs}. A probe that is still
     * running from an earlier pass is not started again, and an answer that comes after the timeout is dropped, so
     * one hung mount cannot stop the CPU, memory and bandwidth readings.
     */
    private static <T> Probed<T> probe(String name, Callable<T> work) {
        SingleFlight.Start<Object> start;
        try {
            SingleFlight<Object> flight = CurrentJobs.get().singleFlight("live-host-" + name, Owner.WORLD);
            start = flight.start(work::call);
        } catch (RuntimeException refused) {
            return notDone();
        }
        if (!(start instanceof SingleFlight.Started<Object> started)) {
            return notDone();
        }
        try {
            @SuppressWarnings("unchecked")
            T value = (T) started.result().get(probeTimeoutMs, TimeUnit.MILLISECONDS);
            return new Probed<>(true, value);
        } catch (TimeoutException late) {
            if (warnedProbes.add(name)) {
                try {
                    ModRuntime.logger().warn("[Watchtower] Live host probe '{}' did not answer within {} ms. "
                            + "Its readings can go stale until it does.", name, probeTimeoutMs);
                } catch (Throwable ignored) {
                }
            }
            return notDone();
        } catch (ExecutionException failed) {
            throw new IllegalStateException(failed.getCause() != null ? failed.getCause() : failed);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return notDone();
        }
    }

    private static <T> T freshOr(Stamped<T> reading, T empty) {
        if (reading == null || reading.value() == null) {
            return empty;
        }
        long age = clockSec.getAsLong() - reading.epochSec();
        return age > staleAfterSec ? empty : reading.value();
    }

    /**
     * Package seam so a test can force a diskstats miss and see which thread entered the probe.
     * Null restores {@link ExtrasCollector#readServerDiskIo} and {@link ExtrasCollector#probeWriteLatency}.
     */
    static void setHostIoSeamsForTest(Function<String, JsonObject> diskRead, Function<String, JsonObject> probe) {
        diskIoRead = diskRead != null ? diskRead : ExtrasCollector::readServerDiskIo;
        latencyProbe = probe != null ? probe : ExtrasCollector::probeWriteLatency;
    }

    /** Package seam: a test that must not see another test's host reading stops the loop and clears it. */
    static void resetCpuForTest() {
        stop();
        cached.set(new Stamped<>(EMPTY, 0));
    }

    /** Package seam: every reading back to "none yet", as a new server process has it (stopped first). */
    static void resetAllReadingsForTest() {
        resetCpuForTest();
        cachedBandwidth.set(new Stamped<>(new JsonObject(), 0));
        cachedDiskIo.set(new Stamped<>(new JsonObject(), 0));
        cachedPerCoreCpu.set(new Stamped<>(new JsonObject(), 0));
        cachedJavaRssGb = new Stamped<>(null, 0);
    }

    /** Last reading published by {@code watchtower-live-host}. Callers must not invoke {@link HostCpuProbe#sample()}. */
    public static CpuUsageSampler.Reading cpu() {
        return freshOr(cached.get(), EMPTY);
    }

    /** Latest disk counters or fsync probe, published by {@code watchtower-live-host}. */
    public static JsonObject diskIo() {
        return freshOr(cachedDiskIo.get(), new JsonObject());
    }

    /** Latest network counters, published by {@code watchtower-live-host}. */
    public static JsonObject bandwidth() {
        return freshOr(cachedBandwidth.get(), new JsonObject());
    }

    /** Latest per-core CPU sample, published by {@code watchtower-live-host}. */
    public static JsonObject perCoreCpu() {
        return freshOr(cachedPerCoreCpu.get(), new JsonObject());
    }

    /** Latest Java RSS in gigabytes, or null when {@code javaProcessInfo} has not reported one. */
    public static Double javaRssGb() {
        return freshOr(cachedJavaRssGb, null);
    }

    /** Package seam: a test stamps the three slow-moving readings with the current clock. */
    static void putReadingsForTest(JsonObject perCore, JsonObject bandwidth, Double javaRss) {
        long now = clockSec.getAsLong();
        cachedPerCoreCpu.set(new Stamped<>(perCore, now));
        cachedBandwidth.set(new Stamped<>(bandwidth, now));
        cachedJavaRssGb = new Stamped<>(javaRss, now);
    }

    /** Package seam: a test swaps the CPU probe and the clock. Null restores the real ones. */
    static void setCpuSeamsForTest(Supplier<CpuUsageSampler.Reading> probe, LongSupplier clock) {
        cpuProbe = probe != null ? probe : HostCpuProbe::sample;
        clockSec = clock != null ? clock : () -> Instant.now().getEpochSecond();
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
