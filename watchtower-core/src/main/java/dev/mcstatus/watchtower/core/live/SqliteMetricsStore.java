package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.storage.SqliteLiveDao;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StoredPoint;
import dev.mcstatus.watchtower.core.util.ServerThread;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * SQLite {@link MetricsStore}: memory for the latest sample and recent window, database for the
 * rest. JDBC stays in {@link dev.mcstatus.watchtower.core.storage.SqliteWriter}.
 */
public final class SqliteMetricsStore implements MetricsStore, MemoryWindowSource {

    private final LiveHistoryStore live = new LiveHistoryStore();
    private volatile java.util.function.LongSupplier clock = () -> Instant.now().getEpochSecond();
    private final SqliteWriter writer;
    private int rawWindowHours = 24;
    private int rollupRetentionDays = 90;
    private boolean rollupsEnabled = true;
    private volatile JsonObject restoredLatest;
    /** Goes up at each fresh sample, so a late restore from before it cannot bring back the old "latest". */
    private final java.util.concurrent.atomic.AtomicLong appendEpoch = new java.util.concurrent.atomic.AtomicLong();
    /** The writer's last answer to "is the rollups table empty", for the server thread. Null until it has answered. */
    private volatile Boolean rollupsTableEmpty;
    private final java.util.concurrent.atomic.AtomicBoolean rollupsEmptyAsked =
            new java.util.concurrent.atomic.AtomicBoolean();
    /**
     * The windows with a read in flight, one entry per window, so two windows asked in one tick both load. A read
     * that ends or fails takes its window out, so the next tick asks again.
     */
    private final java.util.Set<Integer> rollupLoadsInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static final long ROLLUP_CACHE_NANOS = 5_000_000_000L;
    /** Ages the rollup cache. Tests move it instead of sleeping. */
    volatile java.util.function.LongSupplier nanoClock = System::nanoTime;
    private static final int ROLLUP_CACHE_MAX_WINDOWS = 4;

    private record RollupCache(long generation, long minute, long loadedNanos, List<JsonObject> rows) {
    }

    private final java.util.concurrent.ConcurrentHashMap<Integer, RollupCache> rollupCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong rollupGeneration =
            new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicInteger rollupLoads =
            new java.util.concurrent.atomic.AtomicInteger();

    public SqliteMetricsStore(SqliteWriter writer) {
        this.writer = writer;
        writer.setLiveLatestSupplier(() -> {
            if (restoredLatest != null) {
                return restoredLatest.toString();
            }
            JsonObject latest = live.getLatestWithMeta().getAsJsonObject("latest");
            return latest == null ? null : latest.toString();
        });
    }

    @Override
    public void configureLive(int sampleIntervalSec, int retentionHours, int flushIntervalSec, Path liveHistoryPath) {
        live.configure(sampleIntervalSec, retentionHours, flushIntervalSec, null);
        syncWriterWindows();
    }

    @Override
    public void configureRollups(Path rollupsPath, int retentionDays, boolean enabled) {
        rollupRetentionDays = retentionDays;
        rollupsEnabled = enabled;
        syncWriterWindows();
    }

    @Override
    public void configureRawWindow(int rawHours) {
        rawWindowHours = LiveRawWindow.clampSqlite(rawHours);
        syncWriterWindows();
    }

    private void syncWriterWindows() {
        writer.configureWindows(rawWindowHours, liveRetentionHours(), rollupRetentionDays);
    }

    private int liveRetentionHours() {
        return live.getLatestWithMeta().get("retention_hours").getAsInt();
    }

    @Override
    public void loadLive() throws IOException {
        if (ServerThread.isCurrent()) {
            // D14: the tick never waits for the writer. The restored points land when the writer has read them.
            long askedAt = appendEpoch.get();
            writer.submitJob(writer::readLiveBootstrap).done().whenComplete((boot, error) -> {
                if (error == null && boot != null) {
                    applyBootstrap(boot, askedAt);
                }
            });
            return;
        }
        applyBootstrap(writer.runOnWriter(writer::readLiveBootstrap, writer.submitTimeoutMs()), appendEpoch.get());
    }

    private void applyBootstrap(SqliteWriter.LiveBootstrap boot, long askedAt) {
        restoredLatest = null;
        if (appendEpoch.get() != askedAt) {
            // A fresh sample came in while the writer was reading. Replaying the old points would put the old
            // "latest" back over it, so the old minute is left out.
            return;
        }
        if (boot.liveLatestJson() != null && !boot.liveLatestJson().isBlank()) {
            restoredLatest = JsonParser.parseString(boot.liveLatestJson()).getAsJsonObject();
        }
        replayBootstrapPoints(boot.pointsLastSixtySec());
        live.setClockForTest(clock);
    }

    void setClockForTest(java.util.function.LongSupplier epochSec) {
        this.clock = epochSec;
        live.setClockForTest(epochSec);
    }

    LiveHistoryStore liveForTest() {
        return live;
    }

    @Override
    public void loadRollups() {
    }

    @Override
    public void setLiveFlushListener(Runnable listener) {
        live.setFlushListener(listener);
    }

    @Override
    public void appendLive(JsonObject snapshot) {
        appendEpoch.incrementAndGet();
        restoredLatest = null;
        long epoch = live.append(snapshot);
        enqueueSnapshot(snapshot, epoch);
    }

    @Override
    public void appendThermal(long epochSec, Double packageC, Double ambientC) {
        live.appendThermal(epochSec, packageC, ambientC);
        if (packageC != null) {
            writer.enqueueLive(LiveSeriesCodes.code("thermal_package"), epochSec, packageC);
        }
        if (ambientC != null) {
            writer.enqueueLive(LiveSeriesCodes.code("thermal_ambient"), epochSec, ambientC);
        }
    }

    @Override
    public void appendSystemBasics(
            long epochSec,
            Double memAvailableGb,
            Double memUsedGb,
            Double memTotalGb,
            Double diskUsePct) {
        live.appendSystemBasics(epochSec, memAvailableGb, memUsedGb, memTotalGb, diskUsePct);
        enqueueSlow(epochSec, memAvailableGb, memUsedGb, memTotalGb, diskUsePct);
    }

    @Override
    public void appendIoMetrics(long epochSec, Double rxMbps, Double txMbps, Double readMbS, Double writeMbS) {
        live.appendIoMetrics(epochSec, rxMbps, txMbps, readMbS, writeMbS);
        if (rxMbps != null) {
            writer.enqueueLive(LiveSeriesCodes.code("net_rx_mbps"), epochSec, rxMbps);
        }
        if (txMbps != null) {
            writer.enqueueLive(LiveSeriesCodes.code("net_tx_mbps"), epochSec, txMbps);
        }
        if (readMbS != null) {
            writer.enqueueLive(LiveSeriesCodes.code("disk_read_mb_s"), epochSec, readMbS);
        }
        if (writeMbS != null) {
            writer.enqueueLive(LiveSeriesCodes.code("disk_write_mb_s"), epochSec, writeMbS);
        }
    }

    @Override
    public JsonObject latest() {
        JsonObject out = live.getLatestWithMeta();
        if (restoredLatest != null) {
            out.add("latest", restoredLatest.deepCopy());
        }
        return out;
    }

    @Override
    public JsonObject liveSamplesForHours(int hours, int maxPoints) {
        return buildSamples((long) hours * 3600L, hours, null, maxPoints);
    }

    @Override
    public JsonObject liveSamplesForMinutes(int minutes, int maxPoints) {
        return buildSamples((long) minutes * 60L, null, minutes, maxPoints);
    }

    @Override
    public JsonObject liveWindowBefore(long endEpochSec, int minutes) {
        // Memory holds only this run, and a crash ended the run before it, so the window is read from the
        // database, with queued and in-memory points on top for a window that reaches into this run.
        long fromSec = endEpochSec - (long) minutes * 60L;
        List<List<LiveSeriesRetention.Point>> windows = new ArrayList<>();
        try {
            LiveHistoryStore.FlushSnapshot memorySnap = live.snapshotForFlush();
            for (String name : List.of("tps", "mspt", "players")) {
                int code = LiveSeriesCodes.code(name);
                TreeMap<Long, Double> points = new TreeMap<>();
                for (StoredPoint p : writer.readPoints(code, fromSec, endEpochSec)) {
                    points.put(p.epochSec(), p.value());
                }
                for (StoredPoint p : writer.peekBufferedLive(code)) {
                    if (p.epochSec() >= fromSec && p.epochSec() <= endEpochSec) {
                        points.put(p.epochSec(), p.value());
                    }
                }
                for (LiveSeriesRetention.Point p : memorySnap.series().get(name)) {
                    if (p.epochSec() >= fromSec && p.epochSec() <= endEpochSec) {
                        points.put(p.epochSec(), p.value());
                    }
                }
                List<LiveSeriesRetention.Point> window = new ArrayList<>(points.size());
                for (Map.Entry<Long, Double> e : points.entrySet()) {
                    window.add(new LiveSeriesRetention.Point(e.getKey(), e.getValue()));
                }
                windows.add(window);
            }
        } catch (IllegalStateException e) {
            // The read pool refuses the Server thread and a closed pool; memory still answers for this run.
            return live.getWindowBefore(endEpochSec, minutes);
        }
        return LiveHistoryStore.windowBefore(
                endEpochSec, minutes, liveRetentionHours(), windows.get(0), windows.get(1), windows.get(2));
    }

    @Override
    public JsonObject memoryWindowBefore(long endEpochSec, int minutes) {
        return live.getWindowBefore(endEpochSec, minutes);
    }

    @Override
    public LiveHistoryStore.FlushSnapshot snapshotForFlush() {
        return live.snapshotForFlush();
    }

    @Override
    public void appendRollup(JsonObject row) {
        if (!rollupsEnabled) {
            return;
        }
        rollupGeneration.incrementAndGet();
        writer.enqueueRollup(row);
        rollupGeneration.incrementAndGet();
    }

    @Override
    public int backfillRollups(JsonObject liveHistory, double tpsWarn) {
        PerformanceRollupWriter scratch = new PerformanceRollupWriter();
        scratch.configure(null, rollupRetentionDays, true);
        int count = scratch.backfillFromLiveHistory(liveHistory, tpsWarn);
        for (JsonObject row : scratch.loadRowsForHours(Math.max(1, rollupRetentionDays * 24))) {
            writer.enqueueRollup(row);
        }
        rollupGeneration.incrementAndGet();
        return count;
    }

    @Override
    public long droppedRollups() {
        return writer.droppedRollups();
    }

    @Override
    public boolean rollupsReady(int hours) {
        if (!rollupsEnabled || !ServerThread.isCurrent()) {
            return true;
        }
        if (freshRollupCache(hours) != null) {
            return true;
        }
        mergeRollups(hours); // asks the writer for the rows; the next read finds them
        return false;
    }

    /** The cached rows for a window while they are still good: same generation, same minute, under the age limit. */
    private RollupCache freshRollupCache(int hours) {
        RollupCache hit = rollupCache.get(hours);
        if (hit != null && hit.generation == rollupGeneration.get() && hit.minute == epochSec() / 60L
                && nanoClock.getAsLong() - hit.loadedNanos < ROLLUP_CACHE_NANOS) {
            return hit;
        }
        return null;
    }

    @Override
    public boolean rollupsEmpty() {
        if (!rollupsEnabled) {
            return true;
        }
        if (!writer.queuedRollups().isEmpty()) {
            return false;
        }
        if (ServerThread.isCurrent()) {
            // D14: no wait on the tick. Ask the writer, and answer "not empty" (no backfill) until it has said.
            Boolean known = rollupsTableEmpty;
            if (known == null && rollupsEmptyAsked.compareAndSet(false, true)) {
                writer.submitJob(writer::rollupsTableEmptyOnWriter).done().whenComplete((empty, error) -> {
                    if (error == null && empty != null) {
                        rollupsTableEmpty = empty;
                    }
                    rollupsEmptyAsked.set(false);
                });
            }
            return known != null && known;
        }
        try {
            boolean empty = writer.runOnWriter(writer::rollupsTableEmptyOnWriter, writer.submitTimeoutMs());
            rollupsTableEmpty = empty;
            return empty;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public JsonObject rollupApiResponse(int hours) {
        PerformanceRollupWriter scratch = scratchForHours(hours);
        return scratch.buildApiResponse(hours);
    }

    @Override
    public List<JsonObject> rollupsForHours(int hours) {
        List<JsonObject> merged = mergeRollups(hours);
        List<JsonObject> copies = new ArrayList<>(merged.size());
        for (JsonObject row : merged) {
            copies.add(row.deepCopy());
        }
        return copies;
    }

    @Override
    public JsonObject rollupSummary(int hours) {
        PerformanceRollupWriter scratch = scratchForHours(hours);
        return scratch.summarizeForHours(hours);
    }

    @Override
    public void writeLiveSnapshot() throws IOException {
        writer.submitAndWait();
    }

    @Override
    public void flushLive() throws IOException {
        writer.submitAndWait();
    }

    @Override
    public void flushRollups() throws IOException {
        writer.submitAndWait();
    }

    @Override
    public long droppedPoints() {
        return writer.droppedPoints();
    }

    @Override
    public void close() throws IOException {
        writer.submitAndWait();
    }

    private PerformanceRollupWriter scratchForHours(int hours) {
        PerformanceRollupWriter scratch = new PerformanceRollupWriter();
        scratch.configure(null, rollupRetentionDays, rollupsEnabled);
        for (JsonObject row : mergeRollups(hours)) {
            scratch.appendRow(row);
        }
        return scratch;
    }

    /**
     * Rollup rows change once a minute, but one Overview poll reads the same window several times. Each read
     * parses every row, so the merged list is kept for a few seconds. A new row, or a new minute, ends it early.
     */
    private List<JsonObject> mergeRollups(int hours) {
        if (!rollupsEnabled) {
            return List.of();
        }
        long minute = epochSec() / 60L;
        long gen = rollupGeneration.get();
        long nowNanos = nanoClock.getAsLong();
        RollupCache hit = rollupCache.get(hours);
        // Expired windows go on every call, not only on a miss. This window's own expired entry stays: the server
        // thread answers with its old rows while fresh ones load.
        rollupCache.values().removeIf(e -> e != hit && nowNanos - e.loadedNanos >= ROLLUP_CACHE_NANOS);
        if (hit != null && hit.generation == gen && hit.minute == minute
                && nowNanos - hit.loadedNanos < ROLLUP_CACHE_NANOS) {
            return hit.rows;
        }
        if (ServerThread.isCurrent()) {
            return mergeRollupsOnServerThread(hours, gen, minute, hit);
        }
        List<JsonObject> rows = loadRollups(hours);
        rollupLoads.incrementAndGet();
        // Windows come from callers (Support asks for 90 days, the chart route takes any 1..2160), so the cache
        // never holds more than a few windows.
        if (rollupCache.size() >= ROLLUP_CACHE_MAX_WINDOWS) {
            rollupCache.clear();
        }
        rollupCache.put(hours, new RollupCache(gen, minute, nowNanos, rows));
        return rows;
    }

    /**
     * D14: the tick cannot wait for the stored rows. It answers with the last rows it had (or only the rows still
     * queued) and asks the writer for fresh ones; the next read finds them in the cache.
     */
    private List<JsonObject> mergeRollupsOnServerThread(int hours, long gen, long minute, RollupCache stale) {
        long nowSec = epochSec();
        long fromSec = nowSec - (long) hours * 3600L;
        if (rollupLoadsInFlight.add(hours)) {
            writer.readRollupsAsync(fromSec, nowSec, stored -> {
                try {
                    List<JsonObject> rows = overlayQueued(stored, fromSec, nowSec);
                    rollupLoads.incrementAndGet();
                    rollupCache.put(hours, new RollupCache(gen, minute, nanoClock.getAsLong(), rows));
                } finally {
                    rollupLoadsInFlight.remove(hours);
                }
            }, failure -> rollupLoadsInFlight.remove(hours));
        }
        if (stale != null) {
            return stale.rows;
        }
        return overlayQueued(List.of(), fromSec, nowSec);
    }

    boolean rollupLoadAskedForTest() {
        return !rollupLoadsInFlight.isEmpty();
    }

    int rollupCacheSizeForTest() {
        return rollupCache.size();
    }

    int rollupLoadsForTest() {
        return rollupLoads.get();
    }

    private List<JsonObject> loadRollups(int hours) {
        long nowSec = epochSec();
        long fromSec = nowSec - (long) hours * 3600L;
        List<JsonObject> queuedCopy = writer.queuedRollups();
        return overlay(writer.readRollups(fromSec, nowSec), queuedCopy, fromSec, nowSec);
    }

    private List<JsonObject> overlayQueued(List<JsonObject> stored, long fromSec, long nowSec) {
        return overlay(stored, writer.queuedRollups(), fromSec, nowSec);
    }

    private static List<JsonObject> overlay(List<JsonObject> stored, List<JsonObject> queuedCopy, long fromSec,
            long nowSec) {
        Map<Long, JsonObject> byMinute = new LinkedHashMap<>();
        for (JsonObject row : stored) {
            long minute = Instant.parse(row.get("ts").getAsString()).getEpochSecond();
            byMinute.put(minute, row.deepCopy());
        }
        for (JsonObject row : queuedCopy) {
            long minute = Instant.parse(row.get("ts").getAsString()).getEpochSecond();
            if (minute >= fromSec && minute <= nowSec) {
                byMinute.put(minute, row.deepCopy());
            }
        }
        return byMinute.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(Map.Entry::getValue)
                .toList();
    }

    private JsonObject buildSamples(long windowSec, Integer hoursLabel, Integer minutesLabel, int maxPoints) {
        long nowSec = epochSec();
        int cap = Math.max(100, Math.min(5000, maxPoints));
        int width = LiveBuckets.widthSec(windowSec, cap);
        long cutoff = LiveBuckets.alignedCutoff(nowSec, windowSec, width);
        boolean memoryOnly = windowSec <= 60;
        long memoryCutoff = nowSec - 60;

        LiveHistoryStore.FlushSnapshot memorySnap = live.snapshotForFlush();
        Map<String, List<StoredPoint>> bufferSnap = snapshotBufferedLive();

        JsonObject out = new JsonObject();
        for (String name : LiveSeriesCodes.NAMES) {
            int code = LiveSeriesCodes.code(name);
            TreeMap<Long, Double> overlay = new TreeMap<>();
            long memFrom = memoryOnly ? cutoff : Math.max(cutoff, memoryCutoff + 1);
            for (LiveSeriesRetention.Point p : memorySnap.series().get(name)) {
                if (p.epochSec() >= memFrom && p.epochSec() <= nowSec) {
                    overlay.put(p.epochSec(), p.value());
                }
            }
            for (StoredPoint p : bufferSnap.getOrDefault(name, List.of())) {
                if (p.epochSec() >= cutoff && p.epochSec() <= nowSec) {
                    overlay.put(p.epochSec(), p.value());
                }
            }

            LiveBuckets.Accumulator acc = new LiveBuckets.Accumulator(width);
            if (!memoryOnly && cutoff <= memoryCutoff) {
                long dbTo = Math.min(nowSec, memoryCutoff);
                // A point still queued for the database is in the overlay; keep the stored rows from counting it twice.
                if (!overlay.isEmpty() && overlay.firstKey() <= dbTo) {
                    dbTo = overlay.firstKey() - 1;
                }
                if (dbTo >= cutoff) {
                    for (SqliteLiveDao.BucketRow row : writer.readBuckets(code, cutoff, dbTo, width)) {
                        acc.addAggregate(row.startSec(), row.sum(), row.count(), row.max());
                    }
                }
            }
            for (Map.Entry<Long, Double> e : overlay.entrySet()) {
                acc.addRaw(e.getKey(), e.getValue());
            }
            out.add(name, acc.toJson());
        }
        out.addProperty("bucket_sec", width);
        out.addProperty("max_points", cap);
        if (minutesLabel != null) {
            out.addProperty("minutes", minutesLabel);
        }
        if (hoursLabel != null) {
            out.addProperty("hours", hoursLabel);
        }
        return out;
    }

    private void enqueueSnapshot(JsonObject snapshot, long epoch) {
        if (snapshot.has("mspt") && !snapshot.get("mspt").isJsonNull()) {
            writer.enqueueLive(LiveSeriesCodes.code("mspt"), epoch, snapshot.get("mspt").getAsDouble());
        }
        if (snapshot.has("tps") && !snapshot.get("tps").isJsonNull()) {
            writer.enqueueLive(LiveSeriesCodes.code("tps"), epoch, snapshot.get("tps").getAsDouble());
        }
        if (snapshot.has("host_cpu_pct") && !snapshot.get("host_cpu_pct").isJsonNull()) {
            writer.enqueueLive(LiveSeriesCodes.code("host_cpu"), epoch, snapshot.get("host_cpu_pct").getAsDouble());
        }
        if (snapshot.has("cpu_cores_used") && !snapshot.get("cpu_cores_used").isJsonNull()) {
            writer.enqueueLive(
                    LiveSeriesCodes.code("cpu_cores"), epoch, snapshot.get("cpu_cores_used").getAsDouble());
        }
        if (snapshot.has("players_online")) {
            writer.enqueueLive(
                    LiveSeriesCodes.code("players"), epoch, snapshot.get("players_online").getAsInt());
        }
        if (snapshot.has("heap_mb") && snapshot.get("heap_mb").isJsonObject()) {
            JsonObject heap = snapshot.getAsJsonObject("heap_mb");
            if (heap.has("used")) {
                writer.enqueueLive(LiveSeriesCodes.code("heap_mb"), epoch, heap.get("used").getAsDouble());
            }
        }
        enqueueOptional(snapshot, "gc_pause_pct", epoch);
        enqueueOptional(snapshot, "net_rx_mbps", epoch);
        enqueueOptional(snapshot, "net_tx_mbps", epoch);
        enqueueOptional(snapshot, "disk_read_mb_s", epoch);
        enqueueOptional(snapshot, "disk_write_mb_s", epoch);
    }

    private void enqueueOptional(JsonObject snapshot, String key, long epoch) {
        if (snapshot.has(key) && !snapshot.get(key).isJsonNull()) {
            writer.enqueueLive(LiveSeriesCodes.code(key), epoch, snapshot.get(key).getAsDouble());
        }
    }

    private void enqueueSlow(
            long epoch,
            Double memAvailableGb,
            Double memUsedGb,
            Double memTotalGb,
            Double diskUsePct) {
        if (memAvailableGb != null) {
            writer.enqueueLive(LiveSeriesCodes.code("mem_available_gb"), epoch, memAvailableGb);
        }
        if (memUsedGb != null) {
            writer.enqueueLive(LiveSeriesCodes.code("mem_used_gb"), epoch, memUsedGb);
        }
        if (memTotalGb != null) {
            writer.enqueueLive(LiveSeriesCodes.code("mem_total_gb"), epoch, memTotalGb);
        }
        if (diskUsePct != null) {
            writer.enqueueLive(LiveSeriesCodes.code("disk_use_pct"), epoch, diskUsePct);
        }
    }

    private Map<String, List<StoredPoint>> snapshotBufferedLive() {
        Map<String, List<StoredPoint>> out = new HashMap<>();
        for (String name : LiveSeriesCodes.NAMES) {
            out.put(name, writer.peekBufferedLive(LiveSeriesCodes.code(name)));
        }
        return out;
    }

    private void replayBootstrapPoints(List<StoredPoint> points) {
        Map<Long, Map<String, Double>> byEpoch = new LinkedHashMap<>();
        for (StoredPoint point : points) {
            LiveSeriesCodes.name(point.series()).ifPresent(name -> byEpoch
                    .computeIfAbsent(point.epochSec(), e -> new LinkedHashMap<>())
                    .put(name, point.value()));
        }
        List<Long> epochs = new ArrayList<>(byEpoch.keySet());
        epochs.sort(Long::compareTo);
        for (long epoch : epochs) {
            Map<String, Double> at = byEpoch.get(epoch);
            Double thermalPackage = at.get("thermal_package");
            Double thermalAmbient = at.get("thermal_ambient");
            if (thermalPackage != null || thermalAmbient != null) {
                live.appendThermal(epoch, thermalPackage, thermalAmbient);
            }
            live.appendSystemBasics(
                    epoch,
                    at.get("mem_available_gb"),
                    at.get("mem_used_gb"),
                    at.get("mem_total_gb"),
                    at.get("disk_use_pct"));
            live.appendIoMetrics(
                    epoch,
                    at.get("net_rx_mbps"),
                    at.get("net_tx_mbps"),
                    at.get("disk_read_mb_s"),
                    at.get("disk_write_mb_s"));
            if (hasFastSeries(at)) {
                live.setClockForTest(() -> epoch);
                live.append(buildAppendLiveSnapshot(at));
            }
        }
    }

    /** A second with no MSPT still carries players, heap or cpu points; only the MSPT point is left out. */
    private static boolean hasFastSeries(Map<String, Double> at) {
        for (String name : List.of("mspt", "tps", "host_cpu", "cpu_cores", "players", "heap_mb", "gc_pause_pct")) {
            if (at.containsKey(name)) {
                return true;
            }
        }
        return false;
    }

    private static JsonObject buildAppendLiveSnapshot(Map<String, Double> at) {
        JsonObject snap = new JsonObject();
        if (at.containsKey("mspt")) {
            snap.addProperty("mspt", at.get("mspt"));
        }
        if (at.containsKey("tps")) {
            snap.addProperty("tps", at.get("tps"));
        }
        if (at.containsKey("host_cpu")) {
            snap.addProperty("host_cpu_pct", at.get("host_cpu"));
        }
        if (at.containsKey("cpu_cores")) {
            snap.addProperty("cpu_cores_used", at.get("cpu_cores"));
        }
        if (at.containsKey("players")) {
            snap.addProperty("players_online", (int) Math.round(at.get("players")));
        }
        if (at.containsKey("heap_mb")) {
            JsonObject heap = new JsonObject();
            heap.addProperty("used", at.get("heap_mb"));
            snap.add("heap_mb", heap);
        }
        if (at.containsKey("gc_pause_pct")) {
            snap.addProperty("gc_pause_pct", at.get("gc_pause_pct"));
        }
        return snap;
    }

    private long epochSec() {
        return clock.getAsLong();
    }
}
