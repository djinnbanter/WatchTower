package dev.mcstatus.watchtower.core.live;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * In-memory live metric history with tiered retention and periodic disk flush.
 *
 * <p>On disk the history is two files (see {@link LiveHistoryFiles}). Every flush interval,
 * {@link #persist()} appends the points recorded since the last write to the tail file. The main
 * file is rewritten in full, and thinned, only every {@link #FULL_REWRITE_INTERVAL_SEC} seconds,
 * when a rewrite is marked due, and at stop ({@link #persistFull()}).
 */
public final class LiveHistoryStore {

    public static final int SCHEMA = 1;
    public static final int MAX_SERIES_POINTS = 150_000;
    /** Seconds between full rewrites of the main file. */
    public static final int FULL_REWRITE_INTERVAL_SEC = 600;
    /** Most points the pending list holds before it is dropped and a full rewrite is marked due. */
    static final int PENDING_CAP = 200_000;

    private static final Gson GSON = new GsonBuilder().create();

    private static final Logger LOG = Logger.getLogger(LiveHistoryStore.class.getName());

    /**
     * Every series, in file order. This order is the order of the {@code series} object in
     * {@code live-history.json}, of the samples API and of every snapshot. A new series is added here
     * (and in {@code LiveSeriesCodes}), then given a field below and a place in an append method.
     */
    static final List<String> SERIES_NAMES = List.of(
            "mspt", "tps", "host_cpu", "cpu_cores", "players", "heap_mb", "gc_pause_pct",
            "mem_available_gb", "mem_used_gb", "mem_total_gb", "disk_use_pct", "net_rx_mbps",
            "net_tx_mbps", "disk_read_mb_s", "disk_write_mb_s", "thermal_package", "thermal_ambient");

    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    /** Name to live list, in {@link #SERIES_NAMES} order. The map never changes; the lists are guarded by {@code lock}. */
    private final Map<String, List<LiveSeriesRetention.Point>> seriesByName = newSeriesMap();
    private final List<List<LiveSeriesRetention.Point>> allSeries = List.copyOf(seriesByName.values());
    private final List<LiveSeriesRetention.Point> msptSeries = seriesByName.get("mspt");
    private final List<LiveSeriesRetention.Point> tpsSeries = seriesByName.get("tps");
    private final List<LiveSeriesRetention.Point> hostCpuSeries = seriesByName.get("host_cpu");
    private final List<LiveSeriesRetention.Point> cpuCoresSeries = seriesByName.get("cpu_cores");
    private final List<LiveSeriesRetention.Point> playersSeries = seriesByName.get("players");
    private final List<LiveSeriesRetention.Point> heapMbSeries = seriesByName.get("heap_mb");
    private final List<LiveSeriesRetention.Point> gcPausePctSeries = seriesByName.get("gc_pause_pct");
    private final List<LiveSeriesRetention.Point> memAvailableSeries = seriesByName.get("mem_available_gb");
    private final List<LiveSeriesRetention.Point> memUsedSeries = seriesByName.get("mem_used_gb");
    private final List<LiveSeriesRetention.Point> memTotalSeries = seriesByName.get("mem_total_gb");
    private final List<LiveSeriesRetention.Point> diskUseSeries = seriesByName.get("disk_use_pct");
    private final List<LiveSeriesRetention.Point> netRxMbpsSeries = seriesByName.get("net_rx_mbps");
    private final List<LiveSeriesRetention.Point> netTxMbpsSeries = seriesByName.get("net_tx_mbps");
    private final List<LiveSeriesRetention.Point> diskReadMbSSeries = seriesByName.get("disk_read_mb_s");
    private final List<LiveSeriesRetention.Point> diskWriteMbSSeries = seriesByName.get("disk_write_mb_s");
    private final List<LiveSeriesRetention.Point> thermalPackageSeries = seriesByName.get("thermal_package");
    private final List<LiveSeriesRetention.Point> thermalAmbientSeries = seriesByName.get("thermal_ambient");

    private static Map<String, List<LiveSeriesRetention.Point>> newSeriesMap() {
        Map<String, List<LiveSeriesRetention.Point>> m = new LinkedHashMap<>();
        for (String name : SERIES_NAMES) {
            m.put(name, new ArrayList<>());
        }
        return java.util.Collections.unmodifiableMap(m);
    }

    private JsonObject latest = new JsonObject();
    private int sampleIntervalSec = 1;
    private int retentionHours = 24;
    private Path diskPath;
    private long lastFlushEpochSec;
    private int flushIntervalSec = 30;
    private volatile Runnable flushListener;
    /** Test seam. Runs after the copy and before the prune, outside the lock. Null in production. */
    private volatile Runnable beforePrune;

    /** Points recorded since the last tail append, in the order they were recorded. Guarded by {@code lock}. */
    private List<LiveHistoryFiles.TailPoint> pending = new ArrayList<>();
    /** True when the next persist must rewrite the main file. The first one after boot always does. */
    private boolean fullRewriteDue = true;
    private long lastFullRewriteEpochSec;
    private int fullRewriteIntervalSec = FULL_REWRITE_INTERVAL_SEC;
    /** Time source for the rewrite timer and for the time {@link #append} stamps on its points. */
    private volatile LongSupplier clock = () -> Instant.now().getEpochSecond();
    /** Test seam. Runs after the main file's atomic move and before the tail is deleted. Null in production. */
    private volatile Runnable afterMainMove;
    /** Test seam. Runs after each tail line is written. Null in production. */
    private volatile LiveHistoryFiles.LineHook tailLineHook;
    /** One persist at a time, so a tail append can never land between another persist's move and tail delete. */
    private final Object persistLock = new Object();

    /**
     * Immutable copy of every series, taken under the read lock so the expensive JSON
     * serialization can happen off the server tick thread.
     */
    public record FlushSnapshot(
            int schema,
            int sampleIntervalSec,
            int retentionHours,
            JsonObject latest,
            Map<String, List<LiveSeriesRetention.Point>> series) {
    }

    /**
     * Called when a flush becomes due. The listener runs while the write lock is held and
     * must not block — it should hand the write to a background thread.
     */
    public void setFlushListener(Runnable listener) {
        this.flushListener = listener;
    }

    /** Test seam. Production leaves this null so compact never waits. */
    void setBeforePruneForTest(Runnable beforePrune) {
        this.beforePrune = beforePrune;
    }

    /** Test seam: the clock for the rewrite timer and for the time {@link #append} gives its points. */
    void setClockForTest(LongSupplier epochSec) {
        this.clock = epochSec;
    }

    /** The clock a window read counts back from. Separate from {@link #clock}, which stamps appended points. */
    private volatile LongSupplier windowClock = () -> Instant.now().getEpochSecond();

    /** Test seam: the time a window read counts back from. */
    void setWindowClockForTest(LongSupplier epochSec) {
        this.windowClock = epochSec;
    }

    /** Test seam: seconds between full rewrites. */
    void setFullRewriteIntervalForTest(int sec) {
        lock.writeLock().lock();
        try {
            this.fullRewriteIntervalSec = sec;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** Test seam: how many points wait for the next tail append. */
    int pendingCountForTest() {
        lock.readLock().lock();
        try {
            return pending.size();
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Test seam: runs after the main file's atomic move and before the tail is deleted. */
    void setAfterMainMoveForTest(Runnable r) {
        this.afterMainMove = r;
    }

    /** Test seam: runs after each tail line is written. It runs under the file lock and must not touch this store. */
    void setTailLineHookForTest(LiveHistoryFiles.LineHook hook) {
        this.tailLineHook = hook;
    }

    /**
     * Copy under the lock, prune outside it, then swap the lists back.
     * Samples appended during the prune sit past the copied length and are merged on the swap,
     * including a second sample that shares the tail's epoch.
     */
    public void compactForFlush() {
        // One at a time. A second pass that copied before the first swapped would merge by a stale length.
        synchronized (compactLock) {
            compactLocked();
        }
    }

    private final Object compactLock = new Object();

    private void compactLocked() {
        List<List<LiveSeriesRetention.Point>> live = allSeries;
        int seriesCount = live.size();
        List<List<LiveSeriesRetention.Point>> copies = new ArrayList<>(seriesCount);
        int[] copiedCount = new int[seriesCount];
        int retention;
        lock.readLock().lock();
        try {
            retention = retentionHours;
            for (int i = 0; i < seriesCount; i++) {
                List<LiveSeriesRetention.Point> series = live.get(i);
                copies.add(new ArrayList<>(series));
                copiedCount[i] = series.size();
            }
        } finally {
            lock.readLock().unlock();
        }

        Runnable pause = beforePrune;
        if (pause != null) {
            pause.run();
        }

        List<List<LiveSeriesRetention.Point>> pruned = new ArrayList<>(seriesCount);
        for (List<LiveSeriesRetention.Point> copy : copies) {
            pruned.add(new ArrayList<>(LiveSeriesRetention.pruneAndDownsample(
                    copy, retention, MAX_SERIES_POINTS)));
        }

        lock.writeLock().lock();
        try {
            for (int i = 0; i < seriesCount; i++) {
                List<LiveSeriesRetention.Point> series = live.get(i);
                List<LiveSeriesRetention.Point> merged = pruned.get(i);
                int copied = copiedCount[i];
                if (series.size() > copied) {
                    merged.addAll(series.subList(copied, series.size()));
                }
                series.clear();
                series.addAll(merged);
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    public Path diskPath() {
        lock.readLock().lock();
        try {
            return diskPath;
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Counts full-series copies, so a test can show a hot path does not make one. */
    final java.util.concurrent.atomic.AtomicInteger snapshotCopiesForTest = new java.util.concurrent.atomic.AtomicInteger();

    public FlushSnapshot snapshotForFlush() {
        snapshotCopiesForTest.incrementAndGet();
        lock.readLock().lock();
        try {
            return snapshotUnlocked();
        } finally {
            lock.readLock().unlock();
        }
    }

    private FlushSnapshot snapshotUnlocked() {
        Map<String, List<LiveSeriesRetention.Point>> series = new LinkedHashMap<>();
        for (Map.Entry<String, List<LiveSeriesRetention.Point>> e : seriesByName.entrySet()) {
            series.put(e.getKey(), List.copyOf(e.getValue()));
        }
        return new FlushSnapshot(SCHEMA, sampleIntervalSec, retentionHours, latest.deepCopy(), series);
    }

    /** Same shape as the historic inline flush — {@code SupportComposer} and L1 backfill read this. */
    public static JsonObject toJson(FlushSnapshot snap) {
        JsonObject root = new JsonObject();
        root.addProperty("schema", snap.schema());
        root.addProperty("sample_interval_sec", snap.sampleIntervalSec());
        root.addProperty("retention_hours", snap.retentionHours());
        root.add("latest", snap.latest());
        JsonObject series = new JsonObject();
        for (Map.Entry<String, List<LiveSeriesRetention.Point>> e : snap.series().entrySet()) {
            series.add(e.getKey(), seriesArray(e.getValue(), 0));
        }
        root.add("series", series);
        return root;
    }

    /**
     * Serialize and write a snapshot with no locks held. Streams straight to the file so a
     * multi-megabyte history never has to exist as one String, and moves atomically so readers
     * (support packs, L1 backfill) never see a torn file.
     */
    public static void writeSnapshot(Path diskPath, FlushSnapshot snap) throws IOException {
        if (diskPath == null) {
            return;
        }
        // One writer at a time. SafeFiles gives each write its own temp name; a rebuildable cache skips the fsync.
        synchronized (WRITE_LOCK) {
            SafeFiles.writeStream(diskPath, out -> {
                try (Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
                    writeTo(writer, snap);
                }
            }, Durability.NO_SYNC);
        }
    }

    /**
     * Streams a snapshot as {@code live-history.json} text, ending with the line separator, without
     * building a JSON tree. The caller owns the writer and closes it.
     */
    public static void writeTo(Writer writer, FlushSnapshot snap) throws IOException {
        JsonWriter out = GSON.newJsonWriter(writer);
        out.beginObject();
        out.name("schema").value(snap.schema());
        out.name("sample_interval_sec").value(snap.sampleIntervalSec());
        out.name("retention_hours").value(snap.retentionHours());
        out.name("latest");
        GSON.toJson(snap.latest(), out);
        out.name("series").beginObject();
        for (Map.Entry<String, List<LiveSeriesRetention.Point>> e : snap.series().entrySet()) {
            out.name(e.getKey()).beginArray();
            for (LiveSeriesRetention.Point p : e.getValue()) {
                out.beginObject();
                out.name("t").value(Instant.ofEpochSecond(p.epochSec()).toString());
                out.name("v").value(roundForFile(p.value()));
                out.endObject();
            }
            out.endArray();
        }
        out.endObject();
        out.endObject();
        out.flush();
        writer.write(System.lineSeparator());
    }

    private static final Object WRITE_LOCK = new Object();

    public void configure(int sampleIntervalSec, int retentionHours, int flushIntervalSec, Path diskPath) {
        lock.writeLock().lock();
        try {
            this.sampleIntervalSec = sampleIntervalSec;
            this.retentionHours = retentionHours;
            this.flushIntervalSec = flushIntervalSec;
            this.diskPath = diskPath;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** Replaces every series and the latest sample with a copy of {@code snap}. */
    public void restoreFrom(FlushSnapshot snap) {
        lock.writeLock().lock();
        try {
            sampleIntervalSec = snap.sampleIntervalSec();
            retentionHours = snap.retentionHours();
            latest = snap.latest().deepCopy();
            for (Map.Entry<String, List<LiveSeriesRetention.Point>> e : seriesByName.entrySet()) {
                e.getValue().clear();
                List<LiveSeriesRetention.Point> points = snap.series().get(e.getKey());
                if (points != null) {
                    e.getValue().addAll(points);
                }
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void loadFromDisk() throws IOException {
        loadFromDisk(null);
    }

    /**
     * Loads the main file, then adds the tail. With {@code tailLines} null the tail file is read after
     * the main file, as at boot. Otherwise those lines, read by the caller beforehand, stand in for it.
     */
    void loadFromDisk(List<String> tailLines) throws IOException {
        if (diskPath == null) {
            return;
        }
        Path tail = LiveHistoryFiles.tailOf(diskPath);
        if (!Files.isRegularFile(diskPath)) {
            // No full file yet (a crash before the first rewrite): the tail alone is the history.
            if (tailLines != null || Files.isRegularFile(tail)) {
                applyTailLocked(tail, tailLines);
            }
            return;
        }
        Integer newInterval = null;
        Integer newRetention = null;
        JsonObject newLatest = null;
        Map<String, List<LiveSeriesRetention.Point>> parsed = new LinkedHashMap<>();
        // Parse the whole file first. The in-memory lists change only if all of it was readable.
        try (BufferedReader reader = Files.newBufferedReader(diskPath, StandardCharsets.UTF_8);
             JsonReader in = new JsonReader(reader)) {
            in.beginObject();
            while (in.hasNext()) {
                String key = in.nextName();
                switch (key) {
                    case "sample_interval_sec" -> newInterval = in.nextInt();
                    case "retention_hours" -> newRetention = in.nextInt();
                    case "latest" -> newLatest = JsonParser.parseReader(in).getAsJsonObject();
                    case "series" -> readSeriesObject(in, parsed);
                    default -> in.skipValue();
                }
            }
            in.endObject();
        } catch (IOException | RuntimeException e) {
            // The main file is unusable. Start empty, keep what the tail has, and report the failure.
            // One lock for both steps, so no reader sees the emptied lists before the tail is in.
            lock.writeLock().lock();
            try {
                for (List<LiveSeriesRetention.Point> list : allSeries) {
                    list.clear();
                }
                applyTailLocked(tail, tailLines);
            } catch (IOException tailFailure) {
                e.addSuppressed(tailFailure);
            } finally {
                lock.writeLock().unlock();
            }
            if (e instanceof IOException io) {
                throw io;
            }
            throw new IOException("Could not read " + diskPath + ": " + e.getMessage(), e);
        }
        lock.writeLock().lock();
        try {
            if (newInterval != null) {
                sampleIntervalSec = newInterval;
            }
            if (newRetention != null) {
                retentionHours = newRetention;
            }
            if (newLatest != null) {
                latest = newLatest;
            }
            for (Map.Entry<String, List<LiveSeriesRetention.Point>> e : seriesByName.entrySet()) {
                List<LiveSeriesRetention.Point> target = e.getValue();
                target.clear();
                List<LiveSeriesRetention.Point> points = parsed.get(e.getKey());
                if (points != null) {
                    target.addAll(points);
                }
            }
        } finally {
            lock.writeLock().unlock();
        }
        applyTailLocked(tail, tailLines);
    }

    /**
     * Adds the tail's newer points to the lists and logs how many lines were unreadable. Reads the
     * tail file unless {@code tailLines} is given. Takes the write lock; a caller may already hold it.
     */
    private void applyTailLocked(Path tail, List<String> tailLines) throws IOException {
        lock.writeLock().lock();
        try {
            int skipped = tailLines == null
                    ? LiveHistoryFiles.applyTail(tail, seriesByName, retentionHours)
                    : LiveHistoryFiles.applyTailLines(tailLines, seriesByName, retentionHours);
            LiveHistoryFiles.logSkipped(tail, skipped);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private static void readSeriesObject(JsonReader in, Map<String, List<LiveSeriesRetention.Point>> out)
            throws IOException {
        in.beginObject();
        while (in.hasNext()) {
            String name = in.nextName();
            if (!SERIES_NAMES.contains(name) || in.peek() != JsonToken.BEGIN_ARRAY) {
                in.skipValue();
                continue;
            }
            List<LiveSeriesRetention.Point> points = new ArrayList<>();
            in.beginArray();
            while (in.hasNext()) {
                points.add(readPoint(in));
            }
            in.endArray();
            out.put(name, points);
        }
        in.endObject();
    }

    private static LiveSeriesRetention.Point readPoint(JsonReader in) throws IOException {
        String t = null;
        Double v = null;
        in.beginObject();
        while (in.hasNext()) {
            switch (in.nextName()) {
                case "t" -> t = in.nextString();
                case "v" -> v = in.nextDouble();
                default -> in.skipValue();
            }
        }
        in.endObject();
        if (t == null || v == null) {
            throw new IOException("Point is missing t or v");
        }
        return new LiveSeriesRetention.Point(Instant.parse(t).getEpochSecond(), v);
    }

    /** Stamps every in-memory series with one clock reading and returns that epoch second. */
    public long append(JsonObject snapshot) {
        long epoch = clock.getAsLong();
        lock.writeLock().lock();
        try {
            latest = snapshot.deepCopy();
            if (snapshot.has("mspt") && !snapshot.get("mspt").isJsonNull()) {
                double mspt = snapshot.get("mspt").getAsDouble();
                LiveSeriesRetention.appendPoint(msptSeries, epoch, mspt, retentionHours, MAX_SERIES_POINTS, false);
                queuePending("mspt", epoch, mspt);
            }
            if (snapshot.has("tps") && !snapshot.get("tps").isJsonNull()) {
                double v = snapshot.get("tps").getAsDouble();
                LiveSeriesRetention.appendPoint(tpsSeries, epoch, v, retentionHours, MAX_SERIES_POINTS, false);
                queuePending("tps", epoch, v);
            }
            if (snapshot.has("host_cpu_pct") && !snapshot.get("host_cpu_pct").isJsonNull()) {
                double v = snapshot.get("host_cpu_pct").getAsDouble();
                LiveSeriesRetention.appendPoint(hostCpuSeries, epoch, v, retentionHours, MAX_SERIES_POINTS, false);
                queuePending("host_cpu", epoch, v);
            }
            if (snapshot.has("cpu_cores_used") && !snapshot.get("cpu_cores_used").isJsonNull()) {
                double v = snapshot.get("cpu_cores_used").getAsDouble();
                LiveSeriesRetention.appendPoint(cpuCoresSeries, epoch, v, retentionHours, MAX_SERIES_POINTS, false);
                queuePending("cpu_cores", epoch, v);
            }
            if (snapshot.has("players_online")) {
                double v = snapshot.get("players_online").getAsInt();
                LiveSeriesRetention.appendPoint(playersSeries, epoch, v, retentionHours, MAX_SERIES_POINTS, false);
                queuePending("players", epoch, v);
            }
            if (snapshot.has("heap_mb") && snapshot.get("heap_mb").isJsonObject()) {
                JsonObject heap = snapshot.getAsJsonObject("heap_mb");
                if (heap.has("used")) {
                    double v = heap.get("used").getAsDouble();
                    LiveSeriesRetention.appendPoint(heapMbSeries, epoch, v, retentionHours, MAX_SERIES_POINTS, false);
                    queuePending("heap_mb", epoch, v);
                }
            }
            appendOptionalPoint(snapshot, "gc_pause_pct", gcPausePctSeries, epoch);
            // Host memory and disk are not stored here: they are read every 15 seconds and
            // arrive through appendSystemBasics, one point per reading.
            appendOptionalPoint(snapshot, "net_rx_mbps", netRxMbpsSeries, epoch);
            appendOptionalPoint(snapshot, "net_tx_mbps", netTxMbpsSeries, epoch);
            appendOptionalPoint(snapshot, "disk_read_mb_s", diskReadMbSSeries, epoch);
            appendOptionalPoint(snapshot, "disk_write_mb_s", diskWriteMbSSeries, epoch);
            maybeFlush(epoch);
        } finally {
            lock.writeLock().unlock();
        }
        return epoch;
    }

    /**
     * Record host thermal readings (sampled ~every 15s on the server).
     */
    public void appendThermal(long epoch, Double packageC, Double ambientC) {
        lock.writeLock().lock();
        try {
            if (packageC != null) {
                LiveSeriesRetention.appendPoint(thermalPackageSeries, epoch, packageC, retentionHours, MAX_SERIES_POINTS, false);
                queuePending("thermal_package", epoch, packageC);
            }
            if (ambientC != null) {
                LiveSeriesRetention.appendPoint(thermalAmbientSeries, epoch, ambientC, retentionHours, MAX_SERIES_POINTS, false);
                queuePending("thermal_ambient", epoch, ambientC);
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Record host memory and disk readings (measured about every 15s on the server): one point
     * per finished reading. A null value adds no point.
     */
    public void appendSystemBasics(long epoch, Double memAvailableGb, Double memUsedGb, Double memTotalGb, Double diskUsePct) {
        lock.writeLock().lock();
        try {
            if (memAvailableGb != null) {
                putSlowReading(memAvailableSeries, "mem_available_gb", epoch, memAvailableGb);
            }
            if (memUsedGb != null) {
                putSlowReading(memUsedSeries, "mem_used_gb", epoch, memUsedGb);
            }
            if (memTotalGb != null) {
                putSlowReading(memTotalSeries, "mem_total_gb", epoch, memTotalGb);
            }
            if (diskUsePct != null) {
                putSlowReading(diskUseSeries, "disk_use_pct", epoch, diskUsePct);
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Adds one slow reading. Two readings in the same second (the bind-time reading and the first
     * live one) keep one point with the newer value. Its queued tail point is replaced too while it
     * still waits; once it is in the tail, a second line is queued and the tail reader keeps the first.
     * Called with the write lock held.
     */
    private void putSlowReading(List<LiveSeriesRetention.Point> series, String name, long epoch, double value) {
        int last = series.size() - 1;
        if (last < 0 || series.get(last).epochSec() != epoch) {
            LiveSeriesRetention.appendPoint(series, epoch, value, retentionHours, MAX_SERIES_POINTS, false);
            queuePending(name, epoch, value);
            return;
        }
        series.set(last, new LiveSeriesRetention.Point(epoch, value));
        // The series' newest queued point is the only one that can share this second.
        for (int i = pending.size() - 1; i >= 0; i--) {
            LiveHistoryFiles.TailPoint p = pending.get(i);
            if (p.series().equals(name)) {
                if (p.epochSec() == epoch) {
                    pending.set(i, new LiveHistoryFiles.TailPoint(name, epoch, value));
                    return;
                }
                break;
            }
        }
        queuePending(name, epoch, value);
    }

    /**
     * Record network and disk I/O rates (sampled ~every 30s on the server).
     */
    public void appendIoMetrics(long epoch, Double rxMbps, Double txMbps, Double readMbS, Double writeMbS) {
        lock.writeLock().lock();
        try {
            if (rxMbps != null) {
                LiveSeriesRetention.appendPoint(netRxMbpsSeries, epoch, rxMbps, retentionHours, MAX_SERIES_POINTS, false);
                queuePending("net_rx_mbps", epoch, rxMbps);
            }
            if (txMbps != null) {
                LiveSeriesRetention.appendPoint(netTxMbpsSeries, epoch, txMbps, retentionHours, MAX_SERIES_POINTS, false);
                queuePending("net_tx_mbps", epoch, txMbps);
            }
            if (readMbS != null) {
                LiveSeriesRetention.appendPoint(diskReadMbSSeries, epoch, readMbS, retentionHours, MAX_SERIES_POINTS, false);
                queuePending("disk_read_mb_s", epoch, readMbS);
            }
            if (writeMbS != null) {
                LiveSeriesRetention.appendPoint(diskWriteMbSSeries, epoch, writeMbS, retentionHours, MAX_SERIES_POINTS, false);
                queuePending("disk_write_mb_s", epoch, writeMbS);
            }
            maybeFlush(epoch);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** The snapshot key is also the series name for every optional series. */
    private void appendOptionalPoint(JsonObject snapshot, String key, List<LiveSeriesRetention.Point> series,
                                     long epoch) {
        if (snapshot.has(key) && !snapshot.get(key).isJsonNull()) {
            double v = snapshot.get(key).getAsDouble();
            LiveSeriesRetention.appendPoint(series, epoch, v, retentionHours, MAX_SERIES_POINTS, false);
            queuePending(key, epoch, v);
        }
    }

    /**
     * Queues a point just stored for the next tail append, when the history is saved to disk.
     * Called with the write lock held. A full pending list is dropped and a full rewrite marked due:
     * memory still holds every point, so the rewrite saves them all.
     */
    private void queuePending(String name, long epoch, double value) {
        if (diskPath == null) {
            return;
        }
        if (pending.size() >= PENDING_CAP) {
            pending = new ArrayList<>();
            fullRewriteDue = true;
        }
        pending.add(new LiveHistoryFiles.TailPoint(name, epoch, value));
    }

    private void maybeFlush(long epoch) {
        if (diskPath == null) {
            return;
        }
        if (epoch - lastFlushEpochSec < flushIntervalSec) {
            return;
        }
        lastFlushEpochSec = epoch;
        Runnable listener = flushListener;
        if (listener != null) {
            listener.run();
            return;
        }
        try {
            writeInlineUnlocked();
        } catch (IOException ignored) {
        }
    }

    /**
     * The no-listener write, on the caller's thread with the write lock held. Every point in memory
     * goes to the main file, so the tail and the pending list are no longer needed. No thinning.
     */
    private void writeInlineUnlocked() throws IOException {
        writeSnapshot(diskPath, snapshotUnlocked());
        synchronized (WRITE_LOCK) {
            Files.deleteIfExists(LiveHistoryFiles.tailOf(diskPath));
        }
        pending = new ArrayList<>();
        // A full write, like the full branch of persist: the next persist within the interval only appends.
        lastFullRewriteEpochSec = clock.getAsLong();
        fullRewriteDue = false;
    }

    /**
     * The periodic write, run on the disk writer every flush interval. Appends the points recorded
     * since the last call to the tail file, and rewrites the main file when a rewrite is due: every
     * {@link #FULL_REWRITE_INTERVAL_SEC} seconds, after a failure, after the pending list filled, or
     * when the clock went back. The tick waits only while the pending list is swapped.
     */
    public void persist() throws IOException {
        synchronized (persistLock) {
            persistLocked(false);
        }
    }

    /**
     * The stop write: pending points appended to the tail, a full rewrite, thinned, then the tail
     * deleted. If the rewrite fails, the tail still holds every point recorded since the last one.
     */
    public void persistFull() throws IOException {
        synchronized (persistLock) {
            persistLocked(true);
        }
    }

    private void persistLocked(boolean stopWrite) throws IOException {
        Path path;
        long now;
        List<LiveHistoryFiles.TailPoint> taken;
        boolean full;
        lock.writeLock().lock();
        try {
            path = diskPath;
            if (path == null) {
                return;
            }
            now = clock.getAsLong();
            // The stop write appends too, so a failed rewrite at stop still leaves these points in the tail.
            taken = pending;
            pending = new ArrayList<>();
            full = stopWrite
                    || fullRewriteDue
                    || now - lastFullRewriteEpochSec >= fullRewriteIntervalSec
                    || now < lastFullRewriteEpochSec;
            if (full) {
                // Cleared here rather than after the rewrite, so a pending overflow during it still counts.
                fullRewriteDue = false;
            }
        } finally {
            lock.writeLock().unlock();
        }

        Path tail = LiveHistoryFiles.tailOf(path);
        Exception appendFailure = null;
        try {
            synchronized (WRITE_LOCK) {
                LiveHistoryFiles.appendTail(tail, taken, tailLineHook);
            }
        } catch (IOException | RuntimeException e) {
            if (!full) {
                restorePending(taken);
                throw e;
            }
            // The rewrite below saves these points from memory, so only its own failure matters.
            appendFailure = e;
        }
        if (!full) {
            return;
        }

        try {
            compactForFlush();
            writeSnapshot(path, snapshotForFlush());
            Runnable hook = afterMainMove;
            if (hook != null) {
                hook.run();
            }
            synchronized (WRITE_LOCK) {
                Files.deleteIfExists(tail);
            }
        } catch (IOException | RuntimeException e) {
            // The tail stays, so a crash before the next try still has its points.
            if (appendFailure != null) {
                e.addSuppressed(appendFailure);
                restorePending(taken);
            } else {
                markRewriteDue();
            }
            throw e;
        }
        if (appendFailure != null) {
            LOG.log(Level.FINE, "Tail append failed before a full rewrite; the rewrite saved those points: {0}",
                    appendFailure.toString());
        }

        lock.writeLock().lock();
        try {
            lastFullRewriteEpochSec = now;
            if (stopWrite) {
                lastFlushEpochSec = now;
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** Puts points that did not reach the tail back in front of the newer ones, and marks a rewrite due. */
    private void restorePending(List<LiveHistoryFiles.TailPoint> taken) {
        lock.writeLock().lock();
        try {
            fullRewriteDue = true;
            if (taken.isEmpty()) {
                return;
            }
            List<LiveHistoryFiles.TailPoint> merged = new ArrayList<>(taken.size() + pending.size());
            merged.addAll(taken);
            merged.addAll(pending);
            // Over the cap, memory alone carries the points until the rewrite.
            pending = merged.size() > PENDING_CAP ? new ArrayList<>() : merged;
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void markRewriteDue() {
        lock.writeLock().lock();
        try {
            fullRewriteDue = true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** The stop write. Same as {@link #persistFull()}. */
    public void flushToDisk() throws IOException {
        persistFull();
    }

    public JsonObject getLatestWithMeta() {
        lock.readLock().lock();
        try {
            JsonObject out = new JsonObject();
            out.addProperty("schema", SCHEMA);
            out.addProperty("sample_interval_sec", sampleIntervalSec);
            out.addProperty("retention_hours", retentionHours);
            out.add("latest", latest.deepCopy());
            return out;
        } finally {
            lock.readLock().unlock();
        }
    }

    public JsonObject getSamples(int hours) {
        return getSamplesForWindow((long) hours * 3600L, hours, null, 2000);
    }

    public JsonObject getSamples(int hours, int maxPoints) {
        return getSamplesForWindow((long) hours * 3600L, hours, null, maxPoints);
    }

    public JsonObject getSamplesForMinutes(int minutes) {
        return getSamplesForWindow((long) minutes * 60L, null, minutes, 2000);
    }

    public JsonObject getSamplesForMinutes(int minutes, int maxPoints) {
        return getSamplesForWindow((long) minutes * 60L, null, minutes, maxPoints);
    }

    private JsonObject getSamplesForWindow(long windowSec, Integer hoursLabel, Integer minutesLabel, int maxPoints) {
        int cap = Math.max(100, Math.min(5000, maxPoints));
        int width = LiveBuckets.widthSec(windowSec, cap);
        long cutoff = LiveBuckets.alignedCutoff(windowClock.getAsLong(), windowSec, width);
        Map<String, List<LiveSeriesRetention.Point>> slices = new java.util.LinkedHashMap<>();
        lock.readLock().lock();
        try {
            for (Map.Entry<String, List<LiveSeriesRetention.Point>> e : seriesByName.entrySet()) {
                slices.put(e.getKey(), sliceFrom(e.getValue(), cutoff));
            }
        } finally {
            lock.readLock().unlock();
        }
        Runnable hook = afterSliceHookForTest;
        if (hook != null) {
            hook.run();
        }
        JsonObject out = new JsonObject();
        for (Map.Entry<String, List<LiveSeriesRetention.Point>> e : slices.entrySet()) {
            LiveBuckets.Accumulator acc = new LiveBuckets.Accumulator(width);
            for (LiveSeriesRetention.Point p : e.getValue()) {
                acc.addRaw(p.epochSec(), p.value());
            }
            out.add(e.getKey(), acc.toJson());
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

    /** First index whose point is at or after the cutoff; series are kept in time order. */
    private static List<LiveSeriesRetention.Point> sliceFrom(List<LiveSeriesRetention.Point> series, long cutoff) {
        int lo = 0;
        int hi = series.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (series.get(mid).epochSec() < cutoff) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return new ArrayList<>(series.subList(lo, series.size()));
    }

    /** Test seam: runs after the slice is copied and the read lock is released. */
    volatile Runnable afterSliceHookForTest;

    /**
     * Slice live series in {@code [endEpoch - minutes, endEpoch]} for pre-crash context.
     */
    public JsonObject getWindowBefore(long endEpochSec, int minutes) {
        lock.readLock().lock();
        try {
            return windowBefore(endEpochSec, minutes, retentionHours, tpsSeries, msptSeries, playersSeries);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * The pre-crash window built from time-ordered points, so a store that keeps its history elsewhere
     * gives the same shape as {@link #getWindowBefore}.
     */
    public static JsonObject windowBefore(
            long endEpochSec,
            int minutes,
            int retentionHours,
            List<LiveSeriesRetention.Point> tpsPoints,
            List<LiveSeriesRetention.Point> msptPoints,
            List<LiveSeriesRetention.Point> playersPoints) {
        long startEpoch = endEpochSec - (long) minutes * 60L;
        JsonObject out = new JsonObject();
        out.addProperty("window_minutes", minutes);
        out.addProperty("retention_hours", retentionHours);
        JsonObject tps = windowSeriesStats(tpsPoints, startEpoch, endEpochSec, 60, true);
        JsonObject mspt = windowSeriesStats(msptPoints, startEpoch, endEpochSec, 0, false);
        JsonObject players = windowLastStats(playersPoints, startEpoch, endEpochSec);
        out.add("tps", tps);
        out.add("mspt", mspt);
        out.add("players", players);
        boolean hasSamples = tps.has("points") && tps.getAsJsonArray("points").size() > 0;
        if (!hasSamples) {
            out.addProperty("unavailable_reason", "no_live_samples");
        }
        return out;
    }

    private static JsonObject windowSeriesStats(
            List<LiveSeriesRetention.Point> series,
            long startEpoch,
            long endEpoch,
            int maxPoints,
            boolean includeMin) {
        JsonObject out = new JsonObject();
        List<LiveSeriesRetention.Point> window = new ArrayList<>();
        for (LiveSeriesRetention.Point p : series) {
            if (p.epochSec() >= startEpoch && p.epochSec() <= endEpoch) {
                window.add(p);
            }
        }
        if (window.isEmpty()) {
            out.add("points", new JsonArray());
            return out;
        }
        double min = Double.MAX_VALUE;
        double max = Double.MIN_VALUE;
        double last = window.get(window.size() - 1).value();
        for (LiveSeriesRetention.Point p : window) {
            min = Math.min(min, p.value());
            max = Math.max(max, p.value());
        }
        if (includeMin) {
            out.addProperty("min", round2(min));
        }
        out.addProperty("max", round2(max));
        out.addProperty("last", round2(last));
        out.add("points", downsamplePoints(window, maxPoints));
        return out;
    }

    private static JsonObject windowLastStats(
            List<LiveSeriesRetention.Point> series,
            long startEpoch,
            long endEpoch) {
        JsonObject out = new JsonObject();
        LiveSeriesRetention.Point last = null;
        for (LiveSeriesRetention.Point p : series) {
            if (p.epochSec() >= startEpoch && p.epochSec() <= endEpoch) {
                last = p;
            }
        }
        if (last != null) {
            out.addProperty("last", (int) Math.round(last.value()));
        }
        return out;
    }

    private static JsonArray downsamplePoints(List<LiveSeriesRetention.Point> window, int maxPoints) {
        JsonArray arr = new JsonArray();
        if (window.isEmpty()) {
            return arr;
        }
        int step = maxPoints > 0 && window.size() > maxPoints
                ? (int) Math.ceil((double) window.size() / maxPoints) : 1;
        for (int i = 0; i < window.size(); i += step) {
            LiveSeriesRetention.Point p = window.get(i);
            JsonObject o = new JsonObject();
            o.addProperty("t", Instant.ofEpochSecond(p.epochSec()).toString());
            o.addProperty("v", round2(p.value()));
            arr.add(o);
        }
        LiveSeriesRetention.Point tail = window.get(window.size() - 1);
        JsonObject lastObj = arr.size() > 0 ? arr.get(arr.size() - 1).getAsJsonObject() : null;
        String tailT = Instant.ofEpochSecond(tail.epochSec()).toString();
        if (lastObj == null || !tailT.equals(lastObj.get("t").getAsString())) {
            JsonObject o = new JsonObject();
            o.addProperty("t", tailT);
            o.addProperty("v", round2(tail.value()));
            arr.add(o);
        }
        return arr;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static JsonArray seriesArray(List<LiveSeriesRetention.Point> series, long cutoff) {
        JsonArray arr = new JsonArray();
        for (LiveSeriesRetention.Point p : series) {
            if (p.epochSec() < cutoff) {
                continue;
            }
            JsonObject o = new JsonObject();
            o.addProperty("t", Instant.ofEpochSecond(p.epochSec()).toString());
            o.addProperty("v", roundForFile(p.value()));
            arr.add(o);
        }
        return arr;
    }

    /** The two-decimal rounding every history file uses for a value. */
    static double roundForFile(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
