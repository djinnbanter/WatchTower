package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.ModRuntime;

import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.GcAdvisor;
import dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine;
import dev.mcstatus.watchtower.core.analyze.RamSizingAdvisor;
import dev.mcstatus.watchtower.core.collect.DimensionStorageScanner;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.collect.ExtrasCollector;
import dev.mcstatus.watchtower.core.collect.HostEnvironmentDetector;
import dev.mcstatus.watchtower.core.collect.HostMetricsCollector;
import dev.mcstatus.watchtower.core.collect.CpuUsageSampler;
import dev.mcstatus.watchtower.core.collect.JvmHealthCollector;
import dev.mcstatus.watchtower.core.collect.LivePregenTailer;
import dev.mcstatus.watchtower.core.collect.ThermalCollector;
import dev.mcstatus.watchtower.core.live.WatchtowerSelfCost;
import dev.mcstatus.watchtower.core.live.PerformanceRollupAccumulator;
import dev.mcstatus.watchtower.core.live.JsonMetricsStore;
import dev.mcstatus.watchtower.core.live.LiveHistoryStore;
import dev.mcstatus.watchtower.core.live.MetricsStore;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.panel.PanelInfo;
import dev.mcstatus.watchtower.core.panel.PanelResolver;
import dev.mcstatus.watchtower.core.report.ReportConfig;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Per-server live metrics recording and history store.
 */
public final class LiveMetricsService {
    private static final LiveMetricsService INSTANCE = new LiveMetricsService();

    private final MetricsStore metrics;
    private final PerformanceRollupAccumulator rollupAccumulator = new PerformanceRollupAccumulator();
    private ServerContext boundServer;
    private volatile long lastEntityScanEpoch;
    private long lastWorldCensusEpoch;
    private long lastStorageScanEpoch;
    private long lastThermalScanEpoch;
    private long openRollupMinuteEpoch = -1;
    private double tpsWarn = 19.5;
    private boolean l1Enabled = true;
    private boolean dimensionStorageScan = true;
    private int rollupFlushCounter;
    private boolean diskIoProbeEnabled = true;
    private final LivePregenTailer pregenTailer = new LivePregenTailer();
    private volatile long entities = -1;
    private volatile long chunks = -1;
    /**
     * The last finished entity scan, published as one object so a reader on another thread never
     * pairs one scan's entity total with another scan's chunks or rows. {@code census} is null when
     * it was the 30s light count; then {@code lightDimensions} holds that count's three vanilla rows.
     */
    private record EntityScan(JsonObject census, long entities, long chunks,
                              java.util.List<WatchtowerSample.DimensionSample> lightDimensions) {
    }

    private volatile EntityScan lastEntityScan;
    private long lastCensusUnattendedChunks = -1;
    private volatile JsonObject cachedWorldCensus;
    private final AtomicReference<JsonObject> cachedStorage = new AtomicReference<>(new JsonObject());
    private final AtomicReference<JsonObject> cachedThermal = new AtomicReference<>(new JsonObject());
    private final AtomicReference<JsonObject> cachedSystemBasics = new AtomicReference<>(new JsonObject());
    private volatile boolean systemBasicsScanRunning;
    private long lastSystemBasicsScanEpoch;
    private volatile String cachedPanelId = "unknown";
    private volatile JsonObject cachedHostEnvironment;
    private volatile boolean storageScanRunning;
    private volatile boolean thermalScanRunning;
    private final AtomicBoolean liveFlushQueued = new AtomicBoolean(false);
    private final AtomicBoolean rollupFlushQueued = new AtomicBoolean(false);
    /** {@link WatchtowerDiskWriter#generation()} when each flag was last set. */
    private volatile int liveFlushGeneration;
    private volatile int rollupFlushGeneration;

    /** Host thermal poll interval (seconds). Faster than the old 60s so Live temp charts move. */
    private static final int THERMAL_SCAN_INTERVAL_SEC = 15;

    /** Host basics poll interval (seconds). Keeps the df fork and /proc reads off the tick. */
    private static final int SYSTEM_BASICS_SCAN_INTERVAL_SEC = 15;

    private LiveMetricsService() {
        this(new JsonMetricsStore());
    }

    public LiveMetricsService(MetricsStore metrics) {
        this.metrics = metrics;
    }

    public static LiveMetricsService get() {
        return INSTANCE;
    }

    public MetricsStore metrics() {
        return metrics;
    }

    public void bindServer(ServerContext server) {
        this.boundServer = server;
        // A write dropped by an earlier stop never ran its finally. Start this server with both clear.
        liveFlushQueued.set(false);
        rollupFlushQueued.set(false);
        LagSpikeDetector.reset();
        LagSpikeDetector.seed(server);
        Path path = WatchtowerPaths.liveHistoryPath(server);
        int sampleSec = configInt(1, () -> ModRuntime.config().liveSampleIntervalSeconds());
        int retention = configInt(2160, () -> ModRuntime.config().liveRetentionHours());
        int flushSec = configInt(30, () -> ModRuntime.config().liveFlushIntervalSeconds());
        metrics.configureLive(sampleSec, retention, flushSec, path);
        metrics.setLiveFlushListener(() -> requestLiveHistoryFlush(path));
        ZonedDateTime started = ZonedDateTime.now(ZoneId.systemDefault());
        pregenTailer.reset(server.serverDirectory(), started);
        lastSystemBasicsScanEpoch = 0;
        WatchtowerSelfCost.get().reset();
        openRollupMinuteEpoch = -1;
        rollupAccumulator.reset();
        loadRollupConfig(server);
        MetricsStores.bind(WatchtowerPaths.performanceRollupsPath(server), metrics);
        try {
            Map<String, String> conf = WatchtowerConfWriter.readMap(WatchtowerPaths.confPath(server));
            PanelInfo panel = PanelResolver.resolve(conf, server.serverDirectory());
            cachedPanelId = panel.panelId();
            cachedHostEnvironment = HostEnvironmentDetector.detect(cachedPanelId);
        } catch (Exception e) {
            cachedPanelId = "unknown";
            cachedHostEnvironment = HostEnvironmentDetector.detect("unknown");
        }
        try {
            metrics.loadLive();
        } catch (Exception e) {
            ModRuntime.logger().warn("Failed to load live history: {}", e.toString());
        }
        try {
            metrics.loadRollups();
            maybeBackfillRollups(server);
        } catch (Exception e) {
            ModRuntime.logger().warn("Failed to load performance rollups: {}", e.toString());
        }
        refreshHostEnvironment(server);
        LiveHostSampler.start(server, metrics, diskIoProbeEnabled);
    }

    private void loadRollupConfig(ServerContext server) {
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            tpsWarn = config.tpsWarn();
            l1Enabled = config.l1RollupEnabled();
            dimensionStorageScan = config.dimensionStorageScan();
            diskIoProbeEnabled = config.diskIoProbeEnabled();
            metrics.configureRollups(
                    WatchtowerPaths.performanceRollupsPath(server),
                    config.l1RetentionDays(),
                    l1Enabled);
        } catch (Exception e) {
            tpsWarn = 19.5;
            l1Enabled = true;
            dimensionStorageScan = true;
            diskIoProbeEnabled = true;
            metrics.configureRollups(WatchtowerPaths.performanceRollupsPath(server), 90, true);
        }
    }

    private void maybeBackfillRollups(ServerContext server) {
        if (!l1Enabled || !metrics.rollupsEmpty()) {
            return;
        }
        JsonObject liveHistory = LiveHistoryStore.toJson(metrics.snapshotForFlush());
        if (!liveHistory.has("series") || liveHistory.getAsJsonObject("series").size() == 0) {
            return;
        }
        try {
            int added = metrics.backfillRollups(liveHistory, tpsWarn);
            if (added > 0) {
                metrics.flushRollups();
                ModRuntime.logger().info("Backfilled {} minute rollups from live history", added);
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("L1 backfill skipped: {}", e.toString());
        }
    }

    private void refreshHostEnvironment(ServerContext server) {
        try {
            String serverDir = server.serverDirectory().toAbsolutePath().toString();
            JsonObject sys = HostMetricsCollector.collectSystemBasics(serverDir);
            cachedSystemBasics.set(sys);
            recordSystemBasics(sys, Instant.now().getEpochSecond());
            cachedHostEnvironment = HostEnvironmentDetector.detect(cachedPanelId, sys);
        } catch (Exception e) {
            cachedHostEnvironment = HostEnvironmentDetector.detect(cachedPanelId);
        }
    }

    /**
     * Queue a live-history flush. Called from {@link LiveHistoryStore}'s flush listener on the
     * server tick thread, so it only ever flips a flag and hands off — the snapshot copy and
     * the JSON write both happen on {@code watchtower-disk-writer}.
     */
    private void requestLiveHistoryFlush(Path path) {
        int generation = WatchtowerDiskWriter.generation();
        if (!liveFlushQueued.compareAndSet(false, true) && liveFlushGeneration == generation) {
            return;
        }
        // Either nothing was queued, or the writer was stopped since and may have dropped that flush.
        liveFlushGeneration = generation;
        if (!WatchtowerDiskWriter.submit("live-history", () -> {
            try {
                metrics.writeLiveSnapshot();
            } finally {
                liveFlushQueued.set(false);
            }
        })) {
            liveFlushQueued.set(false);
        }
    }

    public void unbindServer() {
        ServerContext bound = boundServer;
        Path rollupsPath = bound != null ? WatchtowerPaths.performanceRollupsPath(bound) : null;
        try {
            long minute = openRollupMinuteEpoch >= 0
                    ? openRollupMinuteEpoch
                    : floorMinuteEpoch(Instant.now().getEpochSecond());
            flushOpenRollupMinute(minute);
            metrics.flushRollups();
        } catch (Exception e) {
            ModRuntime.logger().debug("Performance rollup flush on stop: {}", e.toString());
        }
        // Detach first so the final flush below is synchronous and guaranteed, then drain
        // anything the tick thread already queued.
        metrics.setLiveFlushListener(null);
        WatchtowerDiskWriter.stop();
        try {
            metrics.flushLive();
        } catch (Exception e) {
            ModRuntime.logger().debug("Live history flush on stop: {}", e.toString());
        }
        if (rollupsPath != null) {
            MetricsStores.unbind(rollupsPath);
        }
        boundServer = null;
    }

    /**
     * Cached entity total, chunk total, census JSON, and age in seconds.
     * Reads memory only. Does not walk the world.
     */
    public record EntitySnapshot(long entities, long chunks, JsonObject census, long ageSec,
                                 java.util.List<WatchtowerSample.DimensionSample> lightDimensions) {
        public EntitySnapshot(long entities, long chunks, JsonObject census, long ageSec) {
            this(entities, chunks, census, ageSec, java.util.List.of());
        }
    }

    /** Last census or 30s light count. {@code entities == -1} until the first one. */
    public EntitySnapshot entitySnapshot() {
        long scannedAt = lastEntityScanEpoch;
        long ageSec = scannedAt <= 0 ? -1L : Math.max(0L, Instant.now().getEpochSecond() - scannedAt);
        EntityScan scan = lastEntityScan;
        if (scan == null) {
            return new EntitySnapshot(entities, chunks, null, ageSec);
        }
        if (!configBool(true, () -> ModRuntime.config().countEntities())) {
            // Counting was switched off after a scan. Do not keep serving that scan as current.
            return new EntitySnapshot(-1, -1, null, -1L);
        }
        if (scan.census() == null) {
            return new EntitySnapshot(scan.entities(), scan.chunks(), null, ageSec, scan.lightDimensions());
        }
        JsonObject copy = scan.census().deepCopy();
        long entityTotal = 0;
        long chunkTotal = 0;
        if (copy != null && copy.has("dimensions") && copy.get("dimensions").isJsonArray()) {
            for (JsonElement el : copy.getAsJsonArray("dimensions")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject();
                if (row.has("entities") && !row.get("entities").isJsonNull()) {
                    entityTotal += row.get("entities").getAsLong();
                }
                if (row.has("loaded_chunks") && !row.get("loaded_chunks").isJsonNull()) {
                    chunkTotal += row.get("loaded_chunks").getAsLong();
                }
            }
        }
        return new EntitySnapshot(entityTotal, chunkTotal, copy, ageSec);
    }

    private static boolean configBool(boolean fallback, java.util.function.BooleanSupplier value) {
        try {
            return value.getAsBoolean();
        } catch (Exception e) {
            return fallback;
        }
    }

    /** Test only. Records a finished 30s light count with its own dimension rows. */
    void publishLightScanForTest(long entityTotal, long chunkTotal,
                                 java.util.List<WatchtowerSample.DimensionSample> rows) {
        this.entities = entityTotal;
        this.chunks = chunkTotal;
        this.lastEntityScan = new EntityScan(null, entityTotal, chunkTotal, java.util.List.copyOf(rows));
        if (lastEntityScanEpoch <= 0) {
            lastEntityScanEpoch = 1;
        }
    }

    /** Test only. Records a finished entity scan without walking the world. */
    void publishEntityScanForTest(long entityTotal, long chunkTotal, JsonObject census, boolean fromCensus) {
        this.entities = entityTotal;
        this.chunks = chunkTotal;
        if (census != null) {
            this.cachedWorldCensus = census;
        }
        this.lastEntityScan = new EntityScan(fromCensus ? this.cachedWorldCensus : null,
                entityTotal, chunkTotal, java.util.List.of());
        if (lastEntityScanEpoch <= 0) {
            lastEntityScanEpoch = 1;
        }
    }

    /** Latest world-pressure census JSON, or null if none yet. Safe to read off-thread. */
    public JsonObject latestWorldCensus() {
        JsonObject c = cachedWorldCensus;
        return c != null ? c.deepCopy() : null;
    }

    /** Latest DH pregen peek, or null. Safe to read off-thread. */
    public JsonObject latestDhPregen() {
        JsonObject dh = pregenTailer.getDhPregen();
        return dh != null ? dh.deepCopy() : null;
    }

    /** Latest Chunky pregen peek, or null. Safe to read off-thread. */
    public JsonObject latestChunkyPregen() {
        JsonObject chunky = pregenTailer.getChunkyPregen();
        return chunky != null ? chunky.deepCopy() : null;
    }

    /** Latest disk I/O probe peek ({@code write_await_ms} / {@code write_mb_s}), or null. */
    public JsonObject latestDiskIo() {
        JsonObject diskIo = LiveHostSampler.diskIo();
        return diskIo != null ? diskIo.deepCopy() : null;
    }

    public JsonObject getLiveResponse() {
        JsonObject body = metrics.latest();
        JsonObject dh = pregenTailer.getDhPregen();
        if (dh != null) {
            body.add("dh_pregen", dh.deepCopy());
        }
        JsonObject chunky = pregenTailer.getChunkyPregen();
        if (chunky != null) {
            body.add("chunky_pregen", chunky.deepCopy());
        }
        if (cachedHostEnvironment != null) {
            body.add("host_environment", cachedHostEnvironment.deepCopy());
        }
        JsonObject storage = cachedStorage.get();
        if (storage != null && !storage.entrySet().isEmpty()) {
            body.add("storage", storage.deepCopy());
        }
        JsonObject thermal = cachedThermal.get();
        if (thermal != null && !thermal.entrySet().isEmpty()) {
            body.add("thermal", thermal.deepCopy());
        }
        JsonObject bandwidth = LiveHostSampler.bandwidth();
        if (bandwidth != null && bandwidth.has("interface")) {
            body.add("bandwidth", bandwidth.deepCopy());
        }
        JsonObject diskIo = LiveHostSampler.diskIo();
        if (diskIo != null && diskIo.has("device")) {
            body.add("disk_io", diskIo.deepCopy());
        }
        JsonObject perCore = LiveHostSampler.perCoreCpu();
        if (perCore != null && perCore.has("cores")) {
            body.add("cpu_cores", perCore.getAsJsonArray("cores").deepCopy());
            if (perCore.has("cpu_count")) {
                body.addProperty("cpu_count", perCore.get("cpu_count").getAsInt());
            }
        }
        Double javaRssGb = LiveHostSampler.javaRssGb();
        if (javaRssGb != null) {
            body.addProperty("java_rss_gb", javaRssGb);
        }
        attachRamEnvelope(body);
        return body;
    }

    private static void attachRamEnvelope(JsonObject body) {
        if (body == null) {
            return;
        }
        JsonObject latest = body.has("latest") && body.get("latest").isJsonObject()
                ? body.getAsJsonObject("latest") : body;
        double hostMem = Double.NaN;
        double xmx = Double.NaN;
        String ramSource = null;
        if (latest.has("mem_total_gb") && !latest.get("mem_total_gb").isJsonNull()) {
            hostMem = latest.get("mem_total_gb").getAsDouble();
        }
        if (latest.has("ram_source") && !latest.get("ram_source").isJsonNull()) {
            ramSource = latest.get("ram_source").getAsString();
        }
        if (latest.has("java_xmx_gb") && !latest.get("java_xmx_gb").isJsonNull()) {
            xmx = latest.get("java_xmx_gb").getAsDouble();
        }
        if (Double.isNaN(xmx) && latest.has("jvm_health_live") && latest.get("jvm_health_live").isJsonObject()) {
            JsonObject jh = latest.getAsJsonObject("jvm_health_live");
            if (jh.has("xmx_gb") && !jh.get("xmx_gb").isJsonNull()) {
                xmx = jh.get("xmx_gb").getAsDouble();
            } else if (jh.has("heap_max_gb") && !jh.get("heap_max_gb").isJsonNull()) {
                xmx = jh.get("heap_max_gb").getAsDouble();
            }
        }
        if (Double.isNaN(xmx) && latest.has("heap_mb") && latest.get("heap_mb").isJsonObject()) {
            JsonObject heap = latest.getAsJsonObject("heap_mb");
            if (heap.has("max") && !heap.get("max").isJsonNull()) {
                xmx = heap.get("max").getAsDouble() / 1024.0;
            }
        }
        JsonObject snap = RamSizingAdvisor.envelopeSnapshot(hostMem, xmx, ramSource);
        if (snap.has("envelope")
                && !RamSizingAdvisor.ENVELOPE_UNKNOWN.equals(snap.get("envelope").getAsString())) {
            body.add("ram_envelope", snap);
        }
    }

    public void recordTick(ServerContext server) {
        long now = Instant.now().getEpochSecond();
        refreshSlowMetrics(server, now);

        JsonObject snap = buildFastSnapshot(server, now);
        metrics.appendLive(snap);
        recordRollupSample(snap, now);
        if (snap.has("tps") && snap.has("mspt")) {
            LagSpikeDetector.onLiveSample(server, snap.get("tps").getAsDouble(), snap.get("mspt").getAsDouble());
        }
    }

    private void recordRollupSample(JsonObject snap, long now) {
        if (!l1Enabled) {
            return;
        }
        long minute = floorMinuteEpoch(now);
        if (openRollupMinuteEpoch >= 0 && minute > openRollupMinuteEpoch) {
            flushOpenRollupMinute(openRollupMinuteEpoch);
            openRollupMinuteEpoch = minute;
        } else if (openRollupMinuteEpoch < 0) {
            openRollupMinuteEpoch = minute;
        }

        Double tps = snap.has("tps") && !snap.get("tps").isJsonNull() ? snap.get("tps").getAsDouble() : null;
        Double mspt = snap.has("mspt") && !snap.get("mspt").isJsonNull() ? snap.get("mspt").getAsDouble() : null;
        int players = snap.has("players_online") ? snap.get("players_online").getAsInt() : 0;
        Double heapGb = null;
        Double heapPressurePct = null;
        if (snap.has("heap_mb") && snap.get("heap_mb").isJsonObject()) {
            JsonObject heap = snap.getAsJsonObject("heap_mb");
            if (heap.has("used")) {
                heapGb = heap.get("used").getAsDouble() / 1024.0;
            }
            if (heap.has("pressure_pct") && !heap.get("pressure_pct").isJsonNull()) {
                heapPressurePct = heap.get("pressure_pct").getAsDouble();
            }
        }
        Double memUsed = snap.has("mem_used_gb") && !snap.get("mem_used_gb").isJsonNull()
                ? snap.get("mem_used_gb").getAsDouble() : null;
        Double cpu = snap.has("host_cpu_pct") && !snap.get("host_cpu_pct").isJsonNull()
                ? snap.get("host_cpu_pct").getAsDouble() : null;
        Double gcPausePct = null;
        if (snap.has("jvm_gc") && snap.get("jvm_gc").isJsonObject()) {
            JsonObject gc = snap.getAsJsonObject("jvm_gc");
            if (gc.has("pause_pct_of_wall") && !gc.get("pause_pct_of_wall").isJsonNull()) {
                gcPausePct = gc.get("pause_pct_of_wall").getAsDouble();
            }
        }
        Double diskUse = snap.has("disk_use_pct") && !snap.get("disk_use_pct").isJsonNull()
                ? snap.get("disk_use_pct").getAsDouble() : null;
        Double diskFree = snap.has("disk_free_gb") && !snap.get("disk_free_gb").isJsonNull()
                ? snap.get("disk_free_gb").getAsDouble() : null;
        Double diskWriteMbS = snap.has("disk_write_mb_s") && !snap.get("disk_write_mb_s").isJsonNull()
                ? snap.get("disk_write_mb_s").getAsDouble() : null;
        Double diskWriteAwait = snap.has("disk_write_await_ms") && !snap.get("disk_write_await_ms").isJsonNull()
                ? snap.get("disk_write_await_ms").getAsDouble() : null;
        if (diskWriteMbS == null || diskWriteAwait == null) {
            JsonObject diskIo = LiveHostSampler.diskIo();
            if (diskIo != null) {
                if (diskWriteMbS == null && diskIo.has("write_mb_s") && !diskIo.get("write_mb_s").isJsonNull()) {
                    diskWriteMbS = diskIo.get("write_mb_s").getAsDouble();
                }
                if (diskWriteAwait == null && diskIo.has("write_await_ms") && !diskIo.get("write_await_ms").isJsonNull()) {
                    diskWriteAwait = diskIo.get("write_await_ms").getAsDouble();
                }
            }
        }
        rollupAccumulator.addSample(tps, mspt, players, heapGb, memUsed, cpu, tpsWarn,
                heapPressurePct, gcPausePct, diskUse, diskFree, diskWriteMbS, diskWriteAwait,
                entities >= 0 ? (double) entities : null,
                chunks >= 0 ? (double) chunks : null,
                lastCensusUnattendedChunks >= 0 ? (double) lastCensusUnattendedChunks : null);
    }

    private void flushOpenRollupMinute(long minuteEpoch) {
        if (!l1Enabled || rollupAccumulator.isEmpty()) {
            rollupAccumulator.reset();
            return;
        }
        metrics.appendRollup(rollupAccumulator.finalizeRow(minuteEpoch));
        rollupAccumulator.reset();
        rollupFlushCounter++;
        if (rollupFlushCounter >= 5) {
            rollupFlushCounter = 0;
            requestRollupFlush();
        }
    }

    /**
     * Queue the periodic rollup write. Called on the server tick thread when a minute closes, so
     * it only flips a flag and hands off. Serializing the rollup document (tens of megabytes at
     * 90 days), the sticky-lag pass and its ops-cache write all happen on
     * {@code watchtower-disk-writer}.
     */
    private void requestRollupFlush() {
        int generation = WatchtowerDiskWriter.generation();
        if (!rollupFlushQueued.compareAndSet(false, true) && rollupFlushGeneration == generation) {
            return;
        }
        rollupFlushGeneration = generation;
        if (!WatchtowerDiskWriter.submit("performance-rollups", () -> {
            try {
                metrics.flushRollups();
                maybeRecordStickyLagEpisodes();
            } finally {
                rollupFlushQueued.set(false);
            }
        })) {
            rollupFlushQueued.set(false);
        }
    }

    private void maybeRecordStickyLagEpisodes() {
        ServerContext server = boundServer;
        if (server == null || !l1Enabled) {
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            // Memory is the live copy. Re-reading the file would parse the whole document.
            List<com.google.gson.JsonObject> rows = metrics.rollupsForHours(24);
            JsonObject insights = PerformanceInsightEngine.analyze(
                    rows, "7d", config.msptWarn(), config.tpsWarn());
            if (insights.has("sticky_lag")) {
                OpsCacheWriter.applyPerformanceSpikeEvents(
                        WatchtowerStores.ops(server),
                        insights.getAsJsonArray("sticky_lag"));
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("Sticky lag activity hook failed: {}", e.toString());
        }
    }

    /** Pregen log tail. {@code watchtower-live-host} calls this; the server tick must not. */
    void tailPregen() {
        try {
            pregenTailer.tail();
        } catch (Exception e) {
            ModRuntime.logger().debug("Live pregen tail failed: {}", e.toString());
        }
    }

    private void refreshSlowMetrics(ServerContext server, long now) {
        int censusInterval = configInt(60, () -> ModRuntime.config().liveWorldCensusIntervalSeconds());
        long censusAge = now - lastWorldCensusEpoch;
        // Back off the full world census while Watchtower is over its own tick budget, but never
        // starve it for more than four intervals.
        boolean censusDue = ModRuntime.config().countEntities()
                && censusAge >= censusInterval
                && (!WatchtowerSelfCost.get().isOverBudget() || censusAge >= censusInterval * 4L);
        if (censusDue) {
            lastWorldCensusEpoch = now;
            try {
                WatchtowerSample.WorldCensus census = server.collectWorldCensus();
                cachedWorldCensus = worldCensusToJson(census);
                long entitySum = 0;
                long chunkSum = 0;
                long unattended = 0;
                for (WatchtowerSample.DimensionCensus d : census.dimensions()) {
                    entitySum += d.entities();
                    chunkSum += d.loadedChunks();
                    if (d.players() == 0) {
                        unattended += d.loadedChunks();
                    }
                }
                entities = entitySum;
                chunks = chunkSum;
                lastCensusUnattendedChunks = unattended;
                lastEntityScan = new EntityScan(cachedWorldCensus, entitySum, chunkSum, java.util.List.of());
                lastEntityScanEpoch = now; // supersede plain entity scan, only once the census has finished
            } catch (Exception e) {
                ModRuntime.logger().debug("Live world census failed: {}", e.toString());
            }
        } else {
            int entityInterval = configInt(30, () -> ModRuntime.config().liveCountEntitiesIntervalSeconds());
            if (now - lastEntityScanEpoch >= entityInterval && ModRuntime.config().countEntities()) {
                lastEntityScanEpoch = now;
                try {
                    WatchtowerSample.Sample sample = server.collectSampleLight();
                    entities = sample.entities();
                    chunks = sample.chunks();
                    lastEntityScan = new EntityScan(null, sample.entities(), sample.chunks(),
                            sample.dimensions() == null
                                    ? java.util.List.of() : java.util.List.copyOf(sample.dimensions()));
                } catch (Exception e) {
                    ModRuntime.logger().debug("Live entity scan failed: {}", e.toString());
                }
            }
        }

        int storageInterval = configInt(300, () -> ModRuntime.config().liveStorageIntervalSeconds());
        if (now - lastStorageScanEpoch >= storageInterval && !storageScanRunning) {
            lastStorageScanEpoch = now;
            storageScanRunning = true;
            String serverDir = server.serverDirectory().toAbsolutePath().toString();
            boolean dimScan = dimensionStorageScan;
            Thread.ofVirtual().name("watchtower-live-storage").start(() -> {
                try {
                    JsonObject storage = dimScan
                            ? DimensionStorageScanner.scan(serverDir, true)
                            : ExtrasCollector.collectStorage(serverDir);
                    cachedStorage.set(storage);
                } catch (Exception e) {
                    ModRuntime.logger().debug("Live storage scan failed: {}", e.toString());
                } finally {
                    storageScanRunning = false;
                }
            });
        }

        if (now - lastThermalScanEpoch >= THERMAL_SCAN_INTERVAL_SEC && !thermalScanRunning) {
            lastThermalScanEpoch = now;
            thermalScanRunning = true;
            // lm-sensors can block briefly — keep it off the live tick thread.
            Thread.ofVirtual().name("watchtower-live-thermal").start(() -> {
                try {
                    JsonObject thermal = ThermalCollector.collect();
                    cachedThermal.set(thermal);
                    Double packageC = thermal.has("package_c") && !thermal.get("package_c").isJsonNull()
                            ? thermal.get("package_c").getAsDouble() : null;
                    Double ambientC = thermal.has("ambient_c") && !thermal.get("ambient_c").isJsonNull()
                            ? thermal.get("ambient_c").getAsDouble() : null;
                    if (packageC != null || ambientC != null) {
                        metrics.appendThermal(now, packageC, ambientC);
                    }
                } catch (Exception e) {
                    ModRuntime.logger().debug("Live thermal scan failed: {}", e.toString());
                } finally {
                    thermalScanRunning = false;
                }
            });
        }

        if (now - lastSystemBasicsScanEpoch >= SYSTEM_BASICS_SCAN_INTERVAL_SEC && !systemBasicsScanRunning) {
            lastSystemBasicsScanEpoch = now;
            systemBasicsScanRunning = true;
            String basicsDir = server.serverDirectory().toAbsolutePath().toString();
            // collectSystemBasics forks df and reads /proc — never on the server tick thread.
            Thread.ofVirtual().name("watchtower-live-system").start(() -> {
                try {
                    JsonObject basics = HostMetricsCollector.collectSystemBasics(basicsDir);
                    cachedSystemBasics.set(basics);
                    // The epoch is when the reading finished, not when this thread was started.
                    recordSystemBasics(basics, Instant.now().getEpochSecond());
                } catch (Exception e) {
                    ModRuntime.logger().debug("Live system basics scan failed: {}", e.toString());
                } finally {
                    systemBasicsScanRunning = false;
                }
            });
        }
    }

    /** One chart-history point per finished host reading (memory and disk), not one per second. */
    void recordSystemBasics(JsonObject sys, long epochSec) {
        Double memAvailable = readNumber(sys, "mem_available_gb");
        Double memUsed = readNumber(sys, "mem_used_gb");
        Double memTotal = readNumber(sys, "mem_total_gb");
        Double diskUse = readNumber(sys, "disk_use_pct");
        if (memAvailable == null && memUsed == null && memTotal == null && diskUse == null) {
            return;
        }
        metrics.appendSystemBasics(epochSec, memAvailable, memUsed, memTotal, diskUse);
    }

    private static Double readNumber(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return null;
        }
        return o.get(key).getAsDouble();
    }

    private JsonObject buildFastSnapshot(ServerContext server, long now) {
        JsonObject o = new JsonObject();
        o.addProperty("polled_at", Instant.now().toString());
        o.addProperty("source", "watchtower");
        o.add("watchtower_self", WatchtowerSelfCost.get().toJson());

        double mspt = server.smoothedMspt();
        double tps = Math.min(20.0, 1000.0 / Math.max(mspt, 0.001));
        o.addProperty("tps", round2(tps));
        o.addProperty("mspt", round1(mspt));
        o.addProperty("players_online", server.playerCount());

        WatchtowerSample.HeapMb heap = WatchtowerSample.sampleHeapOnly();
        Double xmxHint = null;
        if (heap != null) {
            JsonObject heapMb = new JsonObject();
            heapMb.addProperty("used", heap.used());
            heapMb.addProperty("max", heap.max());
            if (heap.max() > 0) {
                double pressure = Math.min(100.0, (heap.used() * 100.0) / heap.max());
                heapMb.addProperty("pressure_pct", round1(pressure));
            }
            o.add("heap_mb", heapMb);
            if (heap.max() > 0) {
                xmxHint = heap.max() / 1024.0;
            }
        }

        try {
            JsonObject jvmSample = JvmHealthCollector.sampleLive(xmxHint);
            if (jvmSample.has("jvm_gc")) {
                o.add("jvm_gc", jvmSample.get("jvm_gc"));
            }
            // Prefer MemoryMXBean pressure when available.
            if (jvmSample.has("heap") && jvmSample.get("heap").isJsonObject()) {
                JsonObject h = jvmSample.getAsJsonObject("heap");
                if (o.has("heap_mb") && h.has("pressure_pct")) {
                    o.getAsJsonObject("heap_mb").addProperty("pressure_pct", h.get("pressure_pct").getAsDouble());
                }
                if (h.has("max_mb") && h.get("max_mb").getAsDouble() > 0) {
                    xmxHint = h.get("max_mb").getAsDouble() / 1024.0;
                }
            }
            JsonObject advisorIn = new JsonObject();
            if (jvmSample.has("java_major")) {
                advisorIn.add("java_major", jvmSample.get("java_major"));
            }
            if (jvmSample.has("flags") && jvmSample.get("flags").isJsonObject()) {
                JsonObject flags = jvmSample.getAsJsonObject("flags");
                if (flags.has("flags_profile")) {
                    advisorIn.add("flags_profile", flags.get("flags_profile"));
                }
                if (flags.has("xms_equals_xmx")) {
                    advisorIn.add("xms_equals_xmx", flags.get("xms_equals_xmx"));
                }
                if (flags.has("large_heap_overrides_ok")) {
                    advisorIn.add("large_heap_overrides_ok", flags.get("large_heap_overrides_ok"));
                }
                if (flags.has("xmx_gb")) {
                    advisorIn.add("xmx_gb", flags.get("xmx_gb"));
                } else if (xmxHint != null) {
                    advisorIn.addProperty("xmx_gb", round2(xmxHint));
                }
                if (flags.has("missing_flags")) {
                    advisorIn.add("missing_flags", flags.get("missing_flags").deepCopy());
                }
                if (flags.has("flags_coverage")) {
                    advisorIn.add("flags_coverage", flags.get("flags_coverage").deepCopy());
                }
            }
            if (o.has("heap_mb") && o.getAsJsonObject("heap_mb").has("pressure_pct")) {
                advisorIn.add("heap_pressure_pct", o.getAsJsonObject("heap_mb").get("pressure_pct"));
            }
            if (o.has("jvm_gc") && o.getAsJsonObject("jvm_gc").has("pause_pct_of_wall")) {
                advisorIn.add("gc_pause_pct_of_wall", o.getAsJsonObject("jvm_gc").get("pause_pct_of_wall"));
            }
            if (o.has("jvm_gc") && o.getAsJsonObject("jvm_gc").has("pause_source")) {
                advisorIn.add("pause_source", o.getAsJsonObject("jvm_gc").get("pause_source"));
            }
            advisorIn.addProperty("mspt", mspt);
            if (o.has("cpu_count") && !o.get("cpu_count").isJsonNull()) {
                advisorIn.add("cpu_count", o.get("cpu_count"));
            }
            if (server != null) {
                String mcVer = server.minecraftVersion();
                if (mcVer != null && !mcVer.isBlank()) {
                    advisorIn.addProperty("mc_version", mcVer);
                }
            }
            advisorIn.addProperty("loader", "neoforge");
            // Same payload shape as report optional.jvm_health (avoid live/report drift).
            JsonObject liveHealth = GcAdvisor.buildJvmHealth(jvmSample, advisorIn);
            o.add("jvm_health_live", liveHealth);
            if (o.has("jvm_gc") && jvmSample.getAsJsonObject("jvm_gc").has("pause_pct_of_wall")) {
                o.addProperty("gc_pause_pct",
                        jvmSample.getAsJsonObject("jvm_gc").get("pause_pct_of_wall").getAsDouble());
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("Live JVM health sample failed: {}", e.toString());
        }

        CpuUsageSampler.Reading cpu = LiveHostSampler.cpu();
        if (cpu.hostCpuPct() != null) {
            o.addProperty("host_cpu_pct", round1(cpu.hostCpuPct()));
        }
        if (cpu.coresUsed() != null) {
            o.addProperty("cpu_cores_used", round2(cpu.coresUsed()));
        }
        if (cpu.cpuSource() != null && !cpu.cpuSource().isBlank()) {
            o.addProperty("cpu_source", cpu.cpuSource());
        }
        if (cpu.limitCores() != null) {
            o.addProperty("cpu_limit_cores", round2(cpu.limitCores()));
        }

        JsonObject sys = cachedSystemBasics.get();
        copySystemFields(o, sys);
        if (cpu.cpuSource() != null && !cpu.cpuSource().isBlank()) {
            o.addProperty("cpu_source", cpu.cpuSource());
        }
        if (cpu.limitCores() != null && !o.has("cpu_limit_cores")) {
            o.addProperty("cpu_limit_cores", round2(cpu.limitCores()));
        }
        String javaVersion = System.getProperty("java.version");
        if (javaVersion != null && !javaVersion.isBlank()) {
            o.addProperty("java_version", javaVersion);
        }
        Double javaRssGb = LiveHostSampler.javaRssGb();
        if (javaRssGb != null) {
            o.addProperty("java_rss_gb", javaRssGb);
        }
        JsonObject metricStates = new JsonObject();
        if (sys.has("disk_available") && !sys.get("disk_available").getAsBoolean()) {
            JsonObject diskState = new JsonObject();
            diskState.addProperty("status", "unavailable");
            diskState.addProperty("reason", "could_not_read_filesystem");
            metricStates.add("disk_use_pct", diskState);
        }
        if (!metricStates.entrySet().isEmpty()) {
            o.add("metric_states", metricStates);
        }

        if (entities >= 0) {
            o.addProperty("entities", entities);
            o.addProperty("entities_age_sec", Math.max(0, now - lastEntityScanEpoch));
        }
        if (chunks >= 0) {
            o.addProperty("chunks", chunks);
        }

        JsonObject storage = cachedStorage.get();
        if (storage.has("world_gb")) {
            o.add("world_gb", storage.get("world_gb"));
        }
        if (storage.has("server_dir_gb")) {
            o.add("server_dir_gb", storage.get("server_dir_gb"));
        }
        if (storage.has("by_dimension")) {
            o.add("by_dimension", storage.getAsJsonArray("by_dimension").deepCopy());
        }
        if (storage.has("by_mods")) {
            o.add("by_mods", storage.getAsJsonArray("by_mods").deepCopy());
        }
        if (storage.has("mods_gb")) {
            o.add("mods_gb", storage.get("mods_gb"));
        }
        if (lastStorageScanEpoch > 0) {
            o.addProperty("storage_age_sec", Math.max(0, now - lastStorageScanEpoch));
        }

        return o;
    }

    private static void copySystemFields(JsonObject target, JsonObject sys) {
        for (String key : List.of(
                "mem_available_gb", "disk_use_pct", "disk_free_gb", "disk_total_gb", "disk_available",
                "load_avg", "cpu_count", "load_1m_per_core", "mem_used_gb", "mem_total_gb",
                "cpu_limit_cores", "ram_source", "cpu_source", "java_uptime_sec", "java_xmx_gb")) {
            if (sys.has(key) && !sys.get(key).isJsonNull()) {
                target.add(key, sys.get(key));
            }
        }
    }

    private static int configInt(int fallback, java.util.function.Supplier<Integer> supplier) {
        try {
            return supplier.get();
        } catch (IllegalStateException e) {
            return fallback;
        }
    }

    /** Map glue census DTO → JSON for ops-cache / analyzer (no Minecraft types). */
    static JsonObject worldCensusToJson(WatchtowerSample.WorldCensus census) {
        JsonObject out = new JsonObject();
        if (census == null) {
            out.add("dimensions", new JsonArray());
            return out;
        }
        if (census.takenAt() != null) {
            out.addProperty("census_at", census.takenAt().toString());
        }
        JsonArray dims = new JsonArray();
        for (WatchtowerSample.DimensionCensus d : census.dimensions()) {
            JsonObject row = new JsonObject();
            row.addProperty("id", d.id());
            row.addProperty("entities", d.entities());
            row.addProperty("items", d.items());
            row.addProperty("living", d.living());
            row.addProperty("loaded_chunks", d.loadedChunks());
            row.addProperty("forced_chunks", d.forcedChunks());
            row.addProperty("spawn_chunks", d.spawnChunks());
            row.addProperty("mod_forced_chunks", d.modForcedChunks());
            row.addProperty("players", d.players());
            row.addProperty("unattended", d.players() == 0 && d.loadedChunks() > 0);
            JsonArray top = new JsonArray();
            if (d.topTypes() != null) {
                for (WatchtowerSample.TypeCount tc : d.topTypes()) {
                    JsonObject t = new JsonObject();
                    t.addProperty("type", tc.type());
                    t.addProperty("count", tc.count());
                    top.add(t);
                }
            }
            row.add("top_types", top);
            dims.add(row);
        }
        out.add("dimensions", dims);
        return out;
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    /** Floor epoch seconds to the start of its UTC minute. */
    static long floorMinuteEpoch(long epochSec) {
        if (epochSec < 0) {
            return epochSec - ((epochSec % 60) + 60) % 60;
        }
        return epochSec - (epochSec % 60);
    }
}
