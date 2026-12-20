package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.status.DerivedTps;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.live.LiveAdvice;
import dev.mcstatus.watchtower.live.LiveCensus;
import dev.mcstatus.watchtower.live.LiveConfig;
import dev.mcstatus.watchtower.live.LiveEnvironmentScans;
import dev.mcstatus.watchtower.live.LiveKeys;
import dev.mcstatus.watchtower.live.LiveRollups;
import dev.mcstatus.watchtower.live.LiveRows;
import static dev.mcstatus.watchtower.live.LiveRows.copySystemFields;
import static dev.mcstatus.watchtower.live.LiveRows.round1;
import static dev.mcstatus.watchtower.live.LiveRows.round2;
import dev.mcstatus.watchtower.live.LiveSink;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.Owner;

import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.GcAdvisor;
import dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.collect.CpuUsageSampler;
import dev.mcstatus.watchtower.core.collect.JvmHealthCollector;
import dev.mcstatus.watchtower.core.collect.LivePregenTailer;
import dev.mcstatus.watchtower.core.live.WatchtowerSelfCost;
import dev.mcstatus.watchtower.core.live.JsonMetricsStore;
import dev.mcstatus.watchtower.core.live.LiveHistoryStore;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import dev.mcstatus.watchtower.core.live.LiveRawWindow;
import dev.mcstatus.watchtower.core.live.MetricsStore;
import dev.mcstatus.watchtower.core.report.OverviewMetaBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Per-server live metrics recording and history store. The service owns the bound store and handle and the
 * public surface; the minute rollups, the entity census and the slow host scans live in the {@code live}
 * package and hand finished points back through {@link LiveSink}.
 */
public final class LiveMetricsService {
    static final String SQLITE_BIND_LOG =
            "Chart history and minute summaries are being saved in the database.";
    static final String LIVE_RAW_HOURS_CLAMP_LOG =
            "LIVE_RAW_HOURS is %d. This server keeps %d hours of full chart detail.";

    private static final LiveMetricsService INSTANCE = new LiveMetricsService();

    /** Hours of full chart detail this run keeps, after the clamp. {@code LIVE_RAW_HOURS} is only read at start. */
    static volatile int runningRawHours = 24;

    /** Hours of full chart detail the running server keeps. */
    public static int runningRawHours() {
        return runningRawHours;
    }

    private volatile MetricsStore metrics;
    private volatile ServerContext boundServer;
    /** The world's storage handle while bound. Held, never its raw stores (D31). */
    private volatile StorageHandle boundHandle;
    /** True when this service made the current store; a store handed to the constructor is never swapped. */
    private volatile boolean storeIsOwn;
    /** True when the store this service made is the JSON one. Replaces a store-class check (D30). */
    private volatile boolean ownStoreIsJson;
    private volatile double tpsWarn = 18;
    private volatile boolean dimensionStorageScan = true;
    private volatile boolean diskIoProbeEnabled = true;
    private final LivePregenTailer pregenTailer = new LivePregenTailer();
    private volatile WatchtowerSample.Sample lastSample;
    private final AtomicBoolean liveFlushQueued = new AtomicBoolean(false);
    private final AtomicBoolean rollupFlushQueued = new AtomicBoolean(false);
    /** {@link WatchtowerDiskWriter#generation()} when each flag was last set. */
    private volatile int liveFlushGeneration;
    private volatile int rollupFlushGeneration;

    /** The one place the live classes write to the store through. */
    private final LiveSink sink = new LiveSink() {
        @Override
        public void appendRollup(JsonObject row) {
            store().appendRollup(row);
        }

        @Override
        public void appendThermal(long epochSec, Double packageC, Double ambientC) {
            store().appendThermal(epochSec, packageC, ambientC);
        }

        @Override
        public void appendSystemBasics(long epochSec, Double memAvailableGb, Double memUsedGb, Double memTotalGb,
                                       Double diskUsePct) {
            store().appendSystemBasics(epochSec, memAvailableGb, memUsedGb, memTotalGb, diskUsePct);
        }
    };
    private final LiveRollups rollups = new LiveRollups(sink, this::requestRollupFlush);
    private final LiveCensus census = new LiveCensus();
    private final LiveEnvironmentScans environment = new LiveEnvironmentScans(sink, LiveMetricsService::launch);

    private LiveMetricsService() {
        this(new JsonMetricsStore());
    }

    public LiveMetricsService(MetricsStore metrics) {
        this.metrics = metrics;
    }

    public static LiveMetricsService get() {
        return INSTANCE;
    }

    /**
     * The last full sample the server thread took ({@link WatchtowerScheduler}'s periodic sample, boot and stop),
     * or null until the first one of this world. Off-thread readers use this instead of calling
     * {@code collectSample()} themselves (D6).
     */
    public WatchtowerSample.Sample lastSample() {
        return lastSample;
    }

    /** Keeps {@code sample} for {@link #lastSample()}. Called on the server thread, right after it was taken. */
    void recordSample(WatchtowerSample.Sample sample) {
        if (sample != null) {
            lastSample = sample;
        }
    }

    /** World caches go when the world stops (spec 3.2): census, entity scan, storage scan, the last sample. */
    void registerWorldStop(Jobs jobs) {
        jobs.onWorldStop("live-world-caches", this::clearWorldCaches);
    }

    private void clearWorldCaches() {
        census.clear();
        environment.clear();
        lastSample = null;
    }

    void publishStorageForTest(JsonObject storage) {
        environment.publishStorage(storage);
    }

    JsonObject storageForTest() {
        return environment.storageCache();
    }

    void refreshSlowMetricsForTest(ServerContext server, long now) {
        refreshSlowMetrics(server, now);
    }

    /** Starts {@code work} as the world job {@code job}. False when Jobs refused it (stopped world, no thread). */
    private static boolean launch(String job, Runnable work) {
        try {
            CurrentJobs.get().once(job, Owner.WORLD, work);
            return true;
        } catch (RuntimeException refused) {
            ModRuntime.logger().debug("Live job {} not started: {}", job, refused.toString());
            return false;
        }
    }

    /**
     * The store the charts read and write now. Read from the handle's rollup slot each time (D31), so a rebind the
     * handle did reaches this service at once. Falls back to the store this service made while no slot is bound.
     */
    public MetricsStore metrics() {
        return store();
    }

    private MetricsStore store() {
        StorageHandle handle = boundHandle;
        if (handle != null && handle.current(Kind.ROLLUPS) instanceof MetricsStore installed) {
            return installed;
        }
        return metrics;
    }

    public void bindServer(ServerContext server) {
        // Server start: the disk writer stopped by the last server takes writes again (T4c moves this to the loader).
        WatchtowerDiskWriter.start();
        registerWorldStop(CurrentJobs.get());
        lastSample = null;
        this.boundServer = server;
        StorageHandle handle = server.storage();
        this.boundHandle = handle;
        handle.memoryObserver(this::rebindToMemory); // a degraded switch moves the charts too (no static hop)
        // A write dropped by an earlier stop never ran its finally. Start this server with both clear.
        liveFlushQueued.set(false);
        rollupFlushQueued.set(false);
        LagSpikeDetector.reset();
        LagSpikeDetector.seed(server);
        MetricsStore made = handle.newMetricsStore();
        if (made != null) {
            // SQLITE gets the database store; MEMORY (degraded at boot) keeps charts in memory and writes no JSON (spec 4.5)
            metrics = made;
            storeIsOwn = true;
            ownStoreIsJson = false;
            if (handle.engine() == StorageHandle.Engine.SQLITE) {
                ModRuntime.logger().info(SQLITE_BIND_LOG);
            }
        } else if (storeIsOwn && !ownStoreIsJson) {
            // a second world on the JSON engine must not keep the memory or SQLite store the last world left behind
            metrics = new JsonMetricsStore();
            storeIsOwn = true;
            ownStoreIsJson = true;
        }
        Path path = WatchtowerPaths.liveHistoryPath(server);
        int sampleSec = LiveConfig.configInt(1, () -> ModRuntime.config().liveSampleIntervalSeconds());
        int retention = LiveConfig.configInt(2160, () -> ModRuntime.config().liveRetentionHours());
        int flushSec = LiveConfig.configInt(30, () -> ModRuntime.config().liveFlushIntervalSeconds());
        metrics.configureLive(sampleSec, retention, flushSec, path);
        metrics.setLiveFlushListener(() -> requestLiveHistoryFlush(path));
        ZonedDateTime started = ZonedDateTime.now(ZoneId.systemDefault());
        pregenTailer.reset(server.serverDirectory(), started);
        environment.resetBasicsScan();
        WatchtowerSelfCost.get().reset();
        rollups.reset();
        loadRollupConfig(server);
        handle.install(Kind.ROLLUPS, metrics);
        Map<String, String> conf = Map.of();
        runningRawHours = 24;
        try {
            WatchtowerConf confNow = WatchtowerConfStore.forServerDir(server.serverDirectory()).currentFresh();
            conf = confNow.present();
            if (confNow.raw(ConfKeys.LIVE_RAW_HOURS.name()).isPresent()) {
                int stored = confNow.integer(ConfKeys.LIVE_RAW_HOURS);
                metrics.configureRawWindow(stored);
                int clamped = handle.engine() == StorageHandle.Engine.SQLITE
                        ? LiveRawWindow.clampSqlite(stored)
                        : LiveRawWindow.clampJson(stored);
                runningRawHours = clamped;
                if (stored != clamped) {
                    ModRuntime.logger().info(String.format(Locale.ROOT, LIVE_RAW_HOURS_CLAMP_LOG, stored, clamped));
                }
            }
            environment.resolvePanel(conf, server.serverDirectory());
        } catch (Exception e) {
            environment.panelUnknown();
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
        LiveHostSampler.start(server, handle.metrics(), diskIoProbeEnabled);
    }

    /**
     * Degraded mode: moves the live charts to an in-memory store, copying the current points and minute rollups
     * when {@code copy} is true, and starts empty when it is false. The sampler and the rollups path follow the
     * new store. A copy that throws changes nothing; the caller then asks again with {@code copy} false.
     */
    public synchronized void rebindToMemory(boolean copy) {
        ServerContext server = boundServer;
        if (server == null) {
            return;
        }
        MetricsStore old = metrics;
        InMemoryMetricsStore memory = new InMemoryMetricsStore();
        if (copy) {
            memory.copyFrom(old);
        }
        Path path = WatchtowerPaths.liveHistoryPath(server);
        memory.configureLive(LiveConfig.configInt(1, () -> ModRuntime.config().liveSampleIntervalSeconds()),
                LiveConfig.configInt(2160, () -> ModRuntime.config().liveRetentionHours()),
                LiveConfig.configInt(30, () -> ModRuntime.config().liveFlushIntervalSeconds()), path);
        memory.setLiveFlushListener(() -> requestLiveHistoryFlush(path));
        old.setLiveFlushListener(null);
        metrics = memory;
        storeIsOwn = true;
        ownStoreIsJson = false;
        loadRollupConfig(server);
        StorageHandle handle = boundHandle;
        if (handle != null) {
            handle.install(Kind.ROLLUPS, memory); // the sampler holds the handle's view, so it follows
        }
    }

    /** The TPS warn line the rollups count against: conf first, then the live book, then the value read at bind. */
    private double tpsWarnNow() {
        double v = RulebookRuntime.limits().value("limit.band.tps.warn");
        return Double.isNaN(v) ? tpsWarn : v;
    }

    private void loadRollupConfig(ServerContext server) {
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            tpsWarn = config.tpsWarn(); // fallback only; the live band is read by tpsWarnNow()
            rollups.enabled(config.l1RollupEnabled());
            dimensionStorageScan = config.dimensionStorageScan();
            diskIoProbeEnabled = config.diskIoProbeEnabled();
            metrics.configureRollups(
                    WatchtowerPaths.performanceRollupsPath(server),
                    config.l1RetentionDays(),
                    rollups.enabled());
        } catch (Exception e) {
            tpsWarn = 18;
            rollups.enabled(true);
            dimensionStorageScan = true;
            diskIoProbeEnabled = true;
            metrics.configureRollups(WatchtowerPaths.performanceRollupsPath(server), 90, true);
        }
    }

    private void maybeBackfillRollups(ServerContext server) {
        if (!rollups.enabled()) {
            return;
        }
        if (dev.mcstatus.watchtower.core.util.ServerThread.isCurrent()) {
            // On the Server thread the database answers "empty?" only from its cache, so the check is a world job.
            if (!launch("live-rollup-backfill", () -> backfillRollupsNow())) {
                ModRuntime.logger().debug("L1 backfill check not started");
            }
            return;
        }
        backfillRollupsNow();
    }

    void backfillRollupsNow() {
        MetricsStore target = store(); // the slot, so a rebind between launch and run is followed (D31)
        if (!target.rollupsEmpty()) {
            return;
        }
        JsonObject liveHistory = LiveHistoryStore.toJson(target.snapshotForFlush());
        if (!liveHistory.has("series") || liveHistory.getAsJsonObject("series").size() == 0) {
            return;
        }
        try {
            int added = target.backfillRollups(liveHistory, tpsWarnNow());
            if (added > 0) {
                target.flushRollups();
                ModRuntime.logger().info("Backfilled {} minute rollups from live history", added);
            }
        } catch (Exception e) {
            ModRuntime.logger().debug("L1 backfill skipped: {}", e.toString());
        }
    }

    private void refreshHostEnvironment(ServerContext server) {
        environment.refreshHostEnvironment(server);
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
                store().writeLiveSnapshot();
            } finally {
                liveFlushQueued.set(false);
            }
        })) {
            liveFlushQueued.set(false);
        }
    }

    public void unbindServer() {
        StorageHandle handle = boundHandle;
        try {
            long open = rollups.openMinute();
            long minute = open >= 0 ? open : floorMinuteEpoch(Instant.now().getEpochSecond());
            rollups.flushOpenMinute(minute);
            store().flushRollups();
        } catch (Exception e) {
            ModRuntime.logger().debug("Performance rollup flush on stop: {}", e.toString());
        }
        // Detach first so the final flush below is synchronous and guaranteed, then drain
        // anything the tick thread already queued.
        store().setLiveFlushListener(null);
        WatchtowerDiskWriter.flush(java.time.Duration.ofSeconds(10));
        try {
            store().flushLive();
        } catch (Exception e) {
            ModRuntime.logger().debug("Live history flush on stop: {}", e.toString());
        }
        if (handle != null) {
            handle.unbind(Kind.ROLLUPS);
        }
        boundServer = null;
        boundHandle = null;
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
        long scannedAt = census.scannedAt();
        long ageSec = scannedAt <= 0 ? -1L : Math.max(0L, Instant.now().getEpochSecond() - scannedAt);
        LiveCensus.Scan scan = census.scan();
        if (scan == null) {
            return new EntitySnapshot(census.entities(), census.chunks(), null, ageSec);
        }
        if (!LiveConfig.configBool(true, () -> ModRuntime.config().countEntities())) {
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

    /** Test only. Records a finished 30s light count with its own dimension rows. */
    void publishLightScanForTest(long entityTotal, long chunkTotal,
                                 java.util.List<WatchtowerSample.DimensionSample> rows) {
        census.publishLight(entityTotal, chunkTotal, rows);
    }

    /** Test only. Records a finished entity scan without walking the world. */
    void publishEntityScanForTest(long entityTotal, long chunkTotal, JsonObject worldCensus, boolean fromCensus) {
        census.publishScan(entityTotal, chunkTotal, worldCensus, fromCensus);
    }

    /** Latest world-pressure census JSON, or null if none yet. Safe to read off-thread. */
    public JsonObject latestWorldCensus() {
        return census.latest();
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
        JsonObject body = store().latest();
        JsonObject dh = pregenTailer.getDhPregen();
        if (dh != null) {
            body.add("dh_pregen", dh.deepCopy());
        }
        JsonObject chunky = pregenTailer.getChunkyPregen();
        if (chunky != null) {
            body.add("chunky_pregen", chunky.deepCopy());
        }
        JsonObject hostEnvironment = environment.hostEnvironment();
        if (hostEnvironment != null) {
            body.add("host_environment", hostEnvironment.deepCopy());
        }
        JsonObject storage = environment.storageCache();
        if (storage != null && !storage.entrySet().isEmpty()) {
            body.add("storage", storage.deepCopy());
        }
        JsonObject thermal = environment.thermal();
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
        // The fsync probe works without a device, so the latency goes out on its own as well.
        if (diskIo != null && diskIo.has("write_await_ms") && diskIo.get("write_await_ms").isJsonPrimitive()) {
            body.addProperty("disk_write_latency_ms", diskIo.get("write_await_ms").getAsDouble());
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
        LiveAdvice.attachRamEnvelope(body);
        return body;
    }

    public void recordTick(ServerContext server) {
        long now = Instant.now().getEpochSecond();
        refreshSlowMetrics(server, now);

        JsonObject snap = buildFastSnapshot(server, now);
        store().appendLive(snap);
        recordRollupSample(snap, now);
        if (snap.has("tps") && snap.has("mspt")) {
            LagSpikeDetector.onLiveSample(server, snap.get("tps").getAsDouble(), snap.get("mspt").getAsDouble());
        }
    }

    private void recordRollupSample(JsonObject snap, long now) {
        rollups.record(snap, now, tpsWarnNow(), census.entities(), census.chunks(), census.unattendedChunks());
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
                store().flushRollups();
                maybeRecordStickyLagEpisodes();
            } finally {
                rollupFlushQueued.set(false);
            }
        })) {
            rollupFlushQueued.set(false);
        }
    }

    /**
     * The analysis the sticky-lag hook reads, for the running server: the live limits and the server's scope
     * (R15b spec 5.9). The hook only reads {@code sticky_lag}; the cards in it follow the same rules as the route's.
     */
    static JsonObject stickyLagAnalysis(List<JsonObject> rows, ReportConfig config, ServerContext server) {
        return PerformanceInsightEngine.analyze(
                rows, "7d", OverviewMetaBuilder.msptBand(RulebookRuntime.limits(), config),
                OverviewMetaBuilder.tpsBand(RulebookRuntime.limits(), config), Instant.now(), RulebookRuntime.limits(),
                PerformanceInsightEngine.metaOf(RuleCards.scopeOf(server)));
    }

    private void maybeRecordStickyLagEpisodes() {
        ServerContext server = boundServer;
        if (server == null || !rollups.enabled()) {
            return;
        }
        try {
            ReportConfig config = ModReportConfig.forServer(server);
            // Memory is the live copy. Re-reading the file would parse the whole document.
            List<com.google.gson.JsonObject> rows = store().rollupsForHours(24);
            JsonObject insights = stickyLagAnalysis(rows, config, server);
            if (insights.has("sticky_lag")) {
                OpsCacheWriter.applyPerformanceSpikeEvents(
                        server.storage().ops(),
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
        census.refresh(server, now);
        environment.refresh(server, now, dimensionStorageScan);
    }

    /** Test only. Records one finished host reading the way the system scan does. */
    void recordSystemBasics(JsonObject sys, long epochSec) {
        environment.recordSystemBasics(sys, epochSec);
    }

    private JsonObject buildFastSnapshot(ServerContext server, long now) {
        JsonObject o = new JsonObject();
        o.addProperty("polled_at", Instant.now().toString());
        o.addProperty("source", "watchtower");
        o.add("watchtower_self", WatchtowerSelfCost.get().toJson());

        double mspt = server.smoothedMspt();
        if (!Double.isNaN(mspt)) {
            // No reading yet means no tps and no mspt in the snapshot: a missing value is never drawn as a number.
            double tps = DerivedTps.fromMspt(mspt);
            o.addProperty("tps", round2(tps));
            o.addProperty("mspt", round1(mspt));
        }
        o.addProperty("players_online", server.playerCount());
        int maxPlayers = server.maxPlayers();
        if (maxPlayers > 0) {
            o.addProperty("max_players", maxPlayers);
        }

        WatchtowerSample.HeapMb heap = WatchtowerSample.sampleHeapOnly();
        Double xmxHint = null;
        if (heap != null) {
            JsonObject heapMb = new JsonObject();
            heapMb.addProperty("used", heap.used());
            heapMb.addProperty("max", heap.max());
            if (heap.max() > 0) {
                double pressure = Math.min(100.0, (heap.used() * 100.0) / heap.max());
                heapMb.addProperty(LiveKeys.PRESSURE_PCT, round1(pressure));
            }
            o.add(LiveKeys.HEAP_MB, heapMb);
            if (heap.max() > 0) {
                xmxHint = heap.max() / 1024.0;
            }
        }

        try {
            JsonObject jvmSample = JvmHealthCollector.sampleLive(xmxHint, RulebookRuntime.limits());
            if (jvmSample.has(LiveKeys.JVM_GC)) {
                o.add(LiveKeys.JVM_GC, jvmSample.get(LiveKeys.JVM_GC));
            }
            // Prefer MemoryMXBean pressure when available.
            if (jvmSample.has("heap") && jvmSample.get("heap").isJsonObject()) {
                JsonObject h = jvmSample.getAsJsonObject("heap");
                if (o.has(LiveKeys.HEAP_MB) && h.has(LiveKeys.PRESSURE_PCT)) {
                    o.getAsJsonObject(LiveKeys.HEAP_MB)
                            .addProperty(LiveKeys.PRESSURE_PCT, h.get(LiveKeys.PRESSURE_PCT).getAsDouble());
                }
                // The minute rollup averages this reading (heap_after_gc_pct_avg); absent when the JVM gave none.
                if (o.has(LiveKeys.HEAP_MB) && h.has("after_gc_pct") && !h.get("after_gc_pct").isJsonNull()) {
                    o.getAsJsonObject(LiveKeys.HEAP_MB).addProperty("after_gc_pct", h.get("after_gc_pct").getAsDouble());
                }
                if (h.has("max_mb") && h.get("max_mb").getAsDouble() > 0) {
                    xmxHint = h.get("max_mb").getAsDouble() / 1024.0;
                }
            }
            String mcVer = server == null ? null : server.minecraftVersion();
            JsonObject advisorIn = advisorInputFor(environment.systemBasics(), jvmSample, o, xmxHint, mspt, mcVer);
            // Same payload shape as report optional.jvm_health (avoid live/report drift).
            JsonObject liveHealth = GcAdvisor.buildJvmHealth(jvmSample, advisorIn, RulebookRuntime.limits());
            o.add("jvm_health_live", liveHealth);
            if (o.has(LiveKeys.JVM_GC) && jvmSample.getAsJsonObject(LiveKeys.JVM_GC).has(LiveKeys.PAUSE_PCT_OF_WALL)) {
                o.addProperty("gc_pause_pct",
                        jvmSample.getAsJsonObject(LiveKeys.JVM_GC).get(LiveKeys.PAUSE_PCT_OF_WALL).getAsDouble());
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

        JsonObject sys = environment.systemBasics();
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

        LiveRows.addWorldFields(o, census, environment, now);

        return o;
    }

    /** The GC advisor's input for the live snapshot; same shape the report path builds. */
    static JsonObject advisorInputFor(JsonObject sys, JsonObject jvmSample, JsonObject o, Double xmxHint,
                                      double mspt, String mcVer) {
        return LiveAdvice.advisorInput(sys, jvmSample, o, xmxHint, mspt, mcVer);
    }

    /** Floor epoch seconds to the start of its UTC minute. */
    static long floorMinuteEpoch(long epochSec) {
        return LiveRollups.floorMinuteEpoch(epochSec);
    }
}
