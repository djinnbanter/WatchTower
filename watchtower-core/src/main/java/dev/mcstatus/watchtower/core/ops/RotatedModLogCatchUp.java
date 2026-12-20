package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ModLogAnalyzer;
import dev.mcstatus.watchtower.core.collect.log.LogScanner;
import dev.mcstatus.watchtower.core.collect.log.GzipLineReader;
import dev.mcstatus.watchtower.core.collect.log.StartupProfileScanner;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.util.LogReader;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;

/**
 * Reads the rotated logs inside the lookback window, so mod errors from the sessions before this boot reach the live
 * mod error rows. It uses the report's file lister ({@link GzipLineReader}) and the report's mod error parser
 * ({@link ModLogAnalyzer}), so a row has the same keys as one from {@code latest.log} and merges with it. A catch-up
 * row carries one {@code top_category} for its whole batch, where {@code latest.log} rows split it by scan.
 *
 * <p>State keeps a record of the rotated files already read: name, size and mtime. Each pass lists
 * {@code logs/*.log.gz} inside the window and compares it with the record (kept in memory after the first read), so
 * a quiet scan costs one folder listing. A file that is new or whose size or mtime changed is read; a file that
 * left the window is dropped from the record. Raising LOOKBACK_HOURS therefore reads the files that came into the
 * window, and nothing is read twice.
 *
 * <p>The first pass on a server (no record yet) also removes the mod error rows an older version took from the
 * report, so the same files are not counted twice. If the live tail has run here before (its cursor exists, or the ops
 * cache carries its marks), this is an upgrade and the tail already counted those sessions: every file in the window is recorded as read and none
 * is read. With no cursor it is a fresh install and the files are read.
 *
 * <p>The newest rotation is the file the live tail was reading. When the tail's saved cursor proves that (the
 * cursor points at {@code latest.log}, {@code latest.log} is now smaller than the cursor's size, and the archive is
 * at least that big), only the part after the cursor's offset is read: the lines the tail missed before the
 * rotation. When the cursor cannot prove it, the file is recorded as read and nothing is read from it. A caller
 * should run this before the tail scan of the same round, because the tail resets the cursor on rotation.
 *
 * <p>Reads are streamed with {@link LogReader#readLine(int, long)}: a line is cut at {@link #MAX_LINE_CHARS}, a file
 * stops at its cap and the pass at {@link #MAX_BYTES_TOTAL}. Characters stand for bytes (exact for English logs).
 * A file the total cap kept back is read on a later pass. {@code latest.log} and {@code debug.log} are left to the
 * live tail.
 *
 * <p>The record is written before the merge, so a failed write cannot make the next pass count a file twice; a failed
 * merge puts the files back out of the record. A failure is warned about once per server and the pass backs off
 * (10 minutes, doubling to 6 hours) instead of reading again on every scan.
 */
public final class RotatedModLogCatchUp {

    /** State key for the record of files read. */
    public static final String STATE_KEY = "rotated_mod_log_catch_up";

    static final long MAX_BYTES_PER_FILE = 32L * 1024 * 1024;
    static final long MAX_BYTES_TOTAL = 128L * 1024 * 1024;
    static final int MAX_LINE_CHARS = 64 * 1024;

    private static final long BACKOFF_FIRST_MS = 10L * 60_000L;
    private static final long BACKOFF_MAX_MS = 6L * 3_600_000L;
    private static final Logger LOG = Logger.getLogger(RotatedModLogCatchUp.class.getName());
    private static final Map<Path, Tracker> TRACKERS = new ConcurrentHashMap<>();

    private RotatedModLogCatchUp() {
    }

    /** What one pass did. {@code ran} is false when there was nothing new to read or the pass is backing off. */
    public record Result(boolean ran, int files, int modRows) {
    }

    private record Stamp(long size, long mtime) {
    }

    /** Per state file: the record of files read, loaded once, and the failure back-off. */
    private static final class Tracker {
        Map<String, Stamp> known;
        boolean recordPresent;
        /** Whether the tail had run here before this process scanned anything; null until noted. */
        Boolean ranBefore;
        int failures;
        long retryAtMs;
    }

    /** Forgets the in-memory record and back-off of every server (tests, and a storage switch). */
    public static void resetForTest() {
        TRACKERS.clear();
    }

    /**
     * Takes the "did the tail run here before" reading once per server, and call it before this process scans
     * anything. The tail scans of this same process leave a cursor and marks too, and those do not show that an earlier
     * WatchTower ran, so a route scan in the first minutes of a fresh install must not turn it into an upgrade. Later
     * calls change nothing. Without a call, the reading is taken at the first catch-up.
     */
    public static void noteStart(OpsStore store, Path statePath) {
        Tracker tracker = TRACKERS.computeIfAbsent(statePath.toAbsolutePath().normalize(), k -> new Tracker());
        synchronized (tracker) {
            if (tracker.ranBefore == null) {
                try {
                    tracker.ranBefore = tailRanBefore(store, statePath);
                } catch (IOException | RuntimeException unread) {
                    // Left unset: the first catch-up reads the signs then.
                    LOG.log(Level.FINE, "Rotated log catch-up could not read the start signs: " + unread);
                }
            }
        }
    }

    public static Result catchUp(OpsStore store, Path statePath, String serverDir, int lookbackHours, int gzipCount,
            LimitResolver limits) throws IOException {
        return catchUp(store, statePath, serverDir, lookbackHours, gzipCount, limits,
                MAX_BYTES_PER_FILE, MAX_BYTES_TOTAL, System.currentTimeMillis());
    }

    /** Same, with the caps and the clock passed in so a test can use small caps. */
    static Result catchUp(OpsStore store, Path statePath, String serverDir, int lookbackHours, int gzipCount,
            LimitResolver limits, long perFileCap, long totalCap, long nowMs) throws IOException {
        Tracker tracker = TRACKERS.computeIfAbsent(statePath.toAbsolutePath().normalize(), k -> new Tracker());
        synchronized (tracker) {
            if (nowMs < tracker.retryAtMs) {
                return new Result(false, 0, 0);
            }
            try {
                Result result = pass(tracker, store, statePath, serverDir, lookbackHours, gzipCount, limits,
                        perFileCap, totalCap, nowMs);
                tracker.failures = 0;
                tracker.retryAtMs = 0L;
                return result;
            } catch (IOException | RuntimeException failed) {
                tracker.failures++;
                long wait = Math.min(BACKOFF_MAX_MS, BACKOFF_FIRST_MS << Math.min(tracker.failures - 1, 10));
                tracker.retryAtMs = nowMs + wait;
                tracker.known = null;
                Level level = tracker.failures == 1 ? Level.WARNING : Level.FINE;
                LOG.log(level, "Rotated log catch-up failed, trying again in " + (wait / 60_000L) + " minutes: "
                        + failed);
                return new Result(false, 0, 0);
            }
        }
    }

    private static Result pass(Tracker tracker, OpsStore store, Path statePath, String serverDir, int lookbackHours,
            int gzipCount, LimitResolver limits, long perFileCap, long totalCap, long nowMs) throws IOException {
        if (tracker.known == null) {
            loadRecord(tracker, statePath);
        }
        double cutoff = nowMs / 1000.0 - lookbackHours * 3600.0;
        List<Path> listed = GzipLineReader.iterLogFiles(serverDir, gzipCount, cutoff).stream()
                .filter(p -> p.getFileName().toString().endsWith(".log.gz"))
                .toList();
        Map<String, Stamp> current = new LinkedHashMap<>();
        for (Path file : listed) {
            current.put(file.getFileName().toString(), stampOf(file));
        }
        boolean first = !tracker.recordPresent;
        // An upgrade: the live tail has run here before, so it already counted these files. Record them, read none.
        boolean upgrade = first && (tracker.ranBefore != null ? tracker.ranBefore : tailRanBefore(store, statePath));
        boolean pruned = tracker.known.keySet().retainAll(current.keySet());
        List<Path> pending = new ArrayList<>();
        for (Path file : listed) {
            Stamp seen = tracker.known.get(file.getFileName().toString());
            if (!current.get(file.getFileName().toString()).equals(seen)) {
                pending.add(file);
            }
        }
        if (pending.isEmpty() && !first) {
            if (pruned) {
                writeRecord(statePath, tracker.known);
            }
            return new Result(false, 0, 0);
        }

        Path newestRotation = listed.isEmpty() ? null : listed.get(0);
        ModLogAnalyzer analyzer = new ModLogAnalyzer(LogScanner.installedIds(serverDir))
                .knownMods(LogScanner.knownMods(serverDir));
        Map<String, Stamp> readNow = new LinkedHashMap<>();
        long[] spent = {0L};
        for (Path file : pending) {
            if (spent[0] >= totalCap) {
                break;
            }
            long from = upgrade ? SKIP : file.equals(newestRotation) ? tailOffset(statePath, serverDir, file) : 0L;
            if (from != SKIP) {
                readFile(file, from, cutoff, analyzer, spent, perFileCap, totalCap);
            }
            analyzer.finish();
            readNow.put(file.getFileName().toString(), current.get(file.getFileName().toString()));
        }
        JsonArray rows = analyzer.toJsonArray();

        Map<String, Stamp> before = new LinkedHashMap<>(tracker.known);
        tracker.known.putAll(readNow);
        try {
            writeRecord(statePath, tracker.known);
            tracker.recordPresent = true;
        } catch (IOException | RuntimeException e) {
            tracker.known = null;
            throw e;
        }
        try {
            OpsCacheWriter.applyRotatedModErrors(store, rows, limits, first,
                    dev.mcstatus.watchtower.core.collect.log.LogScanner.installedIds(serverDir));
        } catch (IOException | RuntimeException e) {
            tracker.known = before;
            tracker.recordPresent = !first;
            try {
                if (first) {
                    removeRecord(statePath);
                } else {
                    writeRecord(statePath, before);
                }
            } catch (IOException | RuntimeException undo) {
                tracker.known = null;
            }
            throw e;
        }
        return new Result(true, readNow.size(), rows.size());
    }

    /**
     * True when the live tail has run on this server before. The tail cursor is the best sign and is read through the
     * same state seam the tail uses, on either engine. The tail also leaves marks in the ops cache: the live scan time on
     * the mod error block, or a mod error row that is not from a report. The activity scan time is not one: the
     * discovery report, the CLI and the lag and spike writers set it too. A row from a report
     * does not count: a report read the rotated files, not the tail. The cursor can be missing when the tail deferred
     * a large gap to the backfill, so the cache marks cover that.
     */
    private static boolean tailRanBefore(OpsStore store, Path statePath) throws IOException {
        if (StateManager.getOpsLogOffset(statePath).has("file")) {
            return true;
        }
        JsonObject cache = store.readDocument();
        if (cache == null) {
            return false;
        }
        JsonElement mod = cache.get(OpsCacheSchema.MOD_LOG_ERRORS);
        if (mod != null && mod.isJsonObject()) {
            JsonObject block = mod.getAsJsonObject();
            if (block.has(OpsCacheSchema.MOD_LOG_LIVE_SCANNED_AT)) {
                return true;
            }
            JsonElement rows = block.get(OpsCacheSchema.MOD_LOG_ENTRIES);
            if (rows != null && rows.isJsonArray()) {
                for (JsonElement row : rows.getAsJsonArray()) {
                    if (row.isJsonObject() && !"report".equals(sourceOf(row.getAsJsonObject()))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static String sourceOf(JsonObject row) {
        return row.has("source") && row.get("source").isJsonPrimitive() ? row.get("source").getAsString() : "";
    }

    /** Marker: the file is recorded as read and nothing is read from it. */
    private static final long SKIP = -1L;

    /**
     * Where to start in the newest rotation: 0 to read it all, the tail's saved offset when the cursor proves this
     * archive is the file the tail was reading, or {@link #SKIP} when the cursor shows the tail was reading it but
     * cannot be trusted to say how far.
     */
    private static long tailOffset(Path statePath, String serverDir, Path newest) throws IOException {
        JsonObject cursor = StateManager.getOpsLogOffset(statePath);
        Path latest = Path.of(serverDir, "logs", "latest.log");
        if (!cursor.has("file") || !latest.toString().equals(cursor.get("file").getAsString())) {
            return 0L;
        }
        long size = cursor.has("size") ? cursor.get("size").getAsLong() : 0L;
        long offset = cursor.has("byte_offset") ? cursor.get("byte_offset").getAsLong() : 0L;
        if (size <= 0L) {
            return 0L;
        }
        long currentLatest = Files.isRegularFile(latest) ? Files.size(latest) : -1L;
        long archived = gzipInputSize(newest);
        boolean rotated = currentLatest < size;
        if (rotated && archived >= size && offset <= archived) {
            return offset >= archived ? SKIP : offset;
        }
        return SKIP;
    }

    /** The uncompressed size a gzip file states in its last four bytes (exact below 4 GB). */
    private static long gzipInputSize(Path gz) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(gz.toFile(), "r")) {
            long len = raf.length();
            if (len < 4) {
                return 0L;
            }
            raf.seek(len - 4);
            long b0 = raf.read();
            long b1 = raf.read();
            long b2 = raf.read();
            long b3 = raf.read();
            return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
        }
    }

    private static void readFile(Path file, long from, double cutoff, ModLogAnalyzer analyzer, long[] spent,
            long perFileCap, long totalCap) {
        long limit = Math.min(perFileCap, totalCap - spent[0]);
        long[] lastEpoch = {stampOf(file).mtime() / 1000L};
        analyzer.setBootComplete(from > 0L);
        try (InputStream in = Files.newInputStream(file); GZIPInputStream gz = new GZIPInputStream(in)) {
            boolean dropFirst = false;
            if (from > 0L) {
                gz.skipNBytes(from - 1L);
                dropFirst = gz.read() != '\n';
            }
            try (LogReader reader = LogReader.open(gz)) {
                String line;
                try {
                    while ((line = reader.readLine(MAX_LINE_CHARS, limit)) != null) {
                        if (dropFirst) {
                            dropFirst = false;
                            continue;
                        }
                        String stripped = line.stripTrailing();
                        ZonedDateTime ts = CollectSupport.parseLogTs(stripped);
                        if (ts != null) {
                            long epoch = (long) CollectSupport.epochSeconds(ts);
                            if (epoch < cutoff) {
                                continue;
                            }
                            lastEpoch[0] = epoch;
                        }
                        analyzer.processLine(stripped, analyzer.isBootWindowActive(), lastEpoch[0]);
                        if (StartupProfileScanner.isDoneBootLine(stripped)) {
                            analyzer.setBootComplete(true);
                        }
                    }
                } finally {
                    spent[0] += reader.charsRead();
                }
            }
        } catch (IOException | RuntimeException unreadable) {
            // A damaged archive is skipped, as the report skips it; the lines before the damage still count.
            LOG.log(Level.FINE, "Rotated log catch-up skipped a damaged archive: " + file.getFileName(), unreadable);
        }
    }

    private static Stamp stampOf(Path file) {
        try {
            return new Stamp(Files.size(file), Files.getLastModifiedTime(file).toMillis());
        } catch (IOException e) {
            return new Stamp(-1L, -1L);
        }
    }

    private static void loadRecord(Tracker tracker, Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        Map<String, Stamp> known = new LinkedHashMap<>();
        boolean present = false;
        if (state.has(STATE_KEY) && state.get(STATE_KEY).isJsonObject()) {
            JsonObject block = state.getAsJsonObject(STATE_KEY);
            if (block.has("files") && block.get("files").isJsonObject()) {
                present = true;
                for (Map.Entry<String, com.google.gson.JsonElement> e : block.getAsJsonObject("files").entrySet()) {
                    if (e.getValue().isJsonObject()) {
                        JsonObject s = e.getValue().getAsJsonObject();
                        known.put(e.getKey(), new Stamp(
                                s.has("size") ? s.get("size").getAsLong() : -1L,
                                s.has("mtime") ? s.get("mtime").getAsLong() : -1L));
                    }
                }
            }
        }
        tracker.known = known;
        tracker.recordPresent = present;
    }

    private static void removeRecord(Path statePath) throws IOException {
        StateManager.batch(statePath, e -> {
            if (e.document().remove(STATE_KEY) == null) {
                e.skipWrite();
            }
        });
    }

    private static void writeRecord(Path statePath, Map<String, Stamp> known) throws IOException {
        StateManager.batch(statePath, edit -> {
            JsonObject files = new JsonObject();
            for (Map.Entry<String, Stamp> e : known.entrySet()) {
                JsonObject s = new JsonObject();
                s.addProperty("size", e.getValue().size());
                s.addProperty("mtime", e.getValue().mtime());
                files.add(e.getKey(), s);
            }
            JsonObject block = new JsonObject();
            block.add("files", files);
            block.addProperty("updated_at", System.currentTimeMillis() / 1000L);
            edit.document().add(STATE_KEY, block);
        });
    }
}
