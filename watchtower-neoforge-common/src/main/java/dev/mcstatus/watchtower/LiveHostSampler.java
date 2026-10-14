package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CpuUsageSampler;
import dev.mcstatus.watchtower.core.collect.ExtrasCollector;
import dev.mcstatus.watchtower.core.collect.HostMetricsCollector;
import dev.mcstatus.watchtower.core.collect.PerCoreCpuSampler;
import dev.mcstatus.watchtower.core.live.MetricsStore;
import dev.mcstatus.watchtower.core.report.ReportConfig;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * Background host sampler. Only {@code watchtower-live-host} calls {@link HostCpuProbe#sample()},
 * and the same thread owns the pregen log tail, disk, network, per-core CPU, Java RSS,
 * and the fsync latency probe.
 */
public final class LiveHostSampler {

    private static final CpuUsageSampler.Reading EMPTY =
            new CpuUsageSampler.Reading(null, null, null, null);

    private static final AtomicReference<CpuUsageSampler.Reading> cached = new AtomicReference<>(EMPTY);
    private static final AtomicReference<JsonObject> cachedBandwidth = new AtomicReference<>(new JsonObject());
    private static final AtomicReference<JsonObject> cachedDiskIo = new AtomicReference<>(new JsonObject());
    private static final AtomicReference<JsonObject> cachedPerCoreCpu = new AtomicReference<>(new JsonObject());
    private static final AtomicBoolean running = new AtomicBoolean(false);
    private static volatile Thread worker;
    private static volatile ServerContext boundServer;
    private static volatile MetricsStore metrics;
    private static volatile boolean diskIoProbeEnabled = true;
    private static volatile Double cachedJavaRssGb;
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

    private LiveHostSampler() {
    }

    public static void start(ServerContext server) {
        start(server, LiveMetricsService.get().metrics(), true);
    }

    public static void start(ServerContext server, MetricsStore store, boolean probeEnabled) {
        if (server == null || !running.compareAndSet(false, true)) {
            return;
        }
        boundServer = server;
        metrics = store;
        diskIoProbeEnabled = probeEnabled;
        resetCadence();
        Thread t = new Thread(LiveHostSampler::runLoop, "watchtower-live-host");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    private static void resetCadence() {
        perCoreCpuSampler = new PerCoreCpuSampler();
        cachedBandwidth.set(new JsonObject());
        cachedDiskIo.set(new JsonObject());
        cachedPerCoreCpu.set(new JsonObject());
        cachedJavaRssGb = null;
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
        lastModsFolderCheckEpoch = Instant.now().getEpochSecond();
        lastPregenTailEpoch = 0;
        lastPerCoreCpuScanEpoch = 0;
        lastJavaRssScanEpoch = 0;
        lastBandwidthScanEpoch = 0;
        lastDiskIoScanEpoch = 0;
    }

    private static void runLoop() {
        // A loop left over from an earlier start ends here instead of sampling CPU beside the new one.
        while (running.get() && Thread.currentThread() == worker) {
            long cpuNow = Instant.now().getEpochSecond();
            if (cpuNow - lastCpuSampleEpoch >= cpuSampleIntervalSec()) {
                lastCpuSampleEpoch = cpuNow;
                try {
                    cached.set(HostCpuProbe.sample());
                } catch (Throwable e) {
                    logLoopFailure("Live host CPU sample failed: {}", e);
                }
            }
            // One bad pass must not end the thread: every host reading would then stay frozen.
            try {
                LagSpikeDetector.refreshConfigIfStale(boundServer);
                long now = Instant.now().getEpochSecond();
                samplePregen(now);
                samplePerCore(now);
                sampleJavaRss(now);
                sampleBandwidth(now);
                sampleDisk(now);
                checkModsFolder(now);
            } catch (Throwable e) {
                logLoopFailure("Live host sample pass failed: {}", e);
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
            ModJarMetadataCacheScheduler.checkFingerprint(server);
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
            LiveMetricsService.get().tailPregen();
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
                cachedPerCoreCpu.set(cores);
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
                cachedJavaRssGb = javaInfo.get("java_rss_gb").getAsDouble();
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
                        store.appendIoMetrics(now, rxMbps, txMbps, null, null);
                    }
                }
                prevRxBytes = rx;
                prevTxBytes = tx;
                prevBandwidthSampleEpoch = now;
                cachedBandwidth.set(net);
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
            JsonObject disk = diskIoRead.apply(serverDir);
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
                        store.appendIoMetrics(now, null, null, readMbS, writeMbS);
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
                cachedDiskIo.set(disk);
            } else {
                JsonObject fallback = new JsonObject();
                maybeApplyLatencyProbe(serverDir, fallback, now);
                if (fallback.has("write_await_ms") || fallback.has("latency_source")) {
                    cachedDiskIo.set(fallback);
                }
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("Live disk I/O scan failed: {}", e.toString());
        }
    }

    private static void maybeApplyLatencyProbe(String serverDir, JsonObject disk, long now) {
        if (ExtrasCollector.isNetworkFilesystem(serverDir)) {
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
            JsonObject prev = cachedDiskIo.get();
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
        JsonObject probe = latencyProbe.apply(serverDir);
        if (probe != null && probe.has("write_latency_ms")) {
            disk.addProperty("write_await_ms", probe.get("write_latency_ms").getAsDouble());
            disk.addProperty("latency_source", "fsync_probe");
        } else if (!disk.has("latency_source")) {
            disk.addProperty("latency_source", "unavailable");
        }
    }

    public static void stop() {
        running.set(false);
        Thread t = worker;
        worker = null;
        if (t != null) {
            t.interrupt();
            try {
                t.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        boundServer = null;
        metrics = null;
        setHostIoSeamsForTest(null, null);
    }

    /**
     * Package seam so a test can force a diskstats miss and see which thread entered the probe.
     * Null restores {@link ExtrasCollector#readServerDiskIo} and {@link ExtrasCollector#probeWriteLatency}.
     */
    static void setHostIoSeamsForTest(Function<String, JsonObject> diskRead, Function<String, JsonObject> probe) {
        diskIoRead = diskRead != null ? diskRead : ExtrasCollector::readServerDiskIo;
        latencyProbe = probe != null ? probe : ExtrasCollector::probeWriteLatency;
    }

    /** Last reading published by {@code watchtower-live-host}. Callers must not invoke {@link HostCpuProbe#sample()}. */
    public static CpuUsageSampler.Reading cpu() {
        return cached.get();
    }

    /** Latest disk counters or fsync probe, published by {@code watchtower-live-host}. */
    public static JsonObject diskIo() {
        return cachedDiskIo.get();
    }

    /** Latest network counters, published by {@code watchtower-live-host}. */
    public static JsonObject bandwidth() {
        return cachedBandwidth.get();
    }

    /** Latest per-core CPU sample, published by {@code watchtower-live-host}. */
    public static JsonObject perCoreCpu() {
        return cachedPerCoreCpu.get();
    }

    /** Latest Java RSS in gigabytes, or null when {@code javaProcessInfo} has not reported one. */
    public static Double javaRssGb() {
        return cachedJavaRssGb;
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
