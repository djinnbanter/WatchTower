package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.live.LiveHistoryStore.FlushSnapshot;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The two chart-history files and the rule for reading them together.
 *
 * <p>{@code live-history.json} is the full history, rewritten now and then. The tail file,
 * {@code live-history-tail.jsonl}, holds the points added since that rewrite, one JSON line each.
 * A reader takes the main file's points and then adds every tail point that is newer than the last
 * point already in that series.
 */
public final class LiveHistoryFiles {

    private static final Logger LOG = Logger.getLogger(LiveHistoryFiles.class.getName());

    /** Retention used for a throwaway read when there is no main file to take it from. */
    private static final int DEFAULT_RETENTION_HOURS = 2160;

    private LiveHistoryFiles() {
    }

    /** One chart point as written to the tail file. */
    public record TailPoint(String series, long epochSec, double value) {
    }

    /** The tail file that sits next to the given history file. */
    public static Path tailOf(Path liveHistoryPath) {
        return liveHistoryPath.resolveSibling(WatchtowerFiles.LIVE_HISTORY_TAIL_FILENAME);
    }

    /** Combined byte size of the live history main + tail files for {@code serverDir}, or 0 when absent. */
    public static long totalBytes(Path serverDir) {
        if (serverDir == null) {
            return 0L;
        }
        return sizeOf(WatchtowerFiles.liveHistory(serverDir)) + sizeOf(WatchtowerFiles.liveHistoryTail(serverDir));
    }

    /** One tail line, without the trailing newline. */
    static String tailLine(TailPoint p) {
        JsonObject o = new JsonObject();
        o.addProperty("s", p.series());
        o.addProperty("t", p.epochSec());
        o.addProperty("v", LiveHistoryStore.roundForFile(p.value()));
        return o.toString();
    }

    /** Test seam: runs after each tail line reaches the file, with the number written so far. */
    @FunctionalInterface
    interface LineHook {
        void afterLine(int linesWritten) throws IOException;
    }

    /** Appends one line per point. Does nothing for an empty list. */
    static void appendTail(Path tail, List<TailPoint> points) throws IOException {
        appendTail(tail, points, null);
    }

    /**
     * Appends one line per point. With {@code afterLine} set (tests only) the lines are written one
     * at a time and the hook runs after each.
     *
     * <p>If the write fails part way, the file is cut back to the size it had before, and a file this
     * call created is removed, so the caller can append the same points again without a torn or
     * doubled line. If the cut also fails, the error is attached to the thrown one; the caller has
     * already marked a full rewrite due, which deletes the tail.
     */
    static void appendTail(Path tail, List<TailPoint> points, LineHook afterLine) throws IOException {
        if (points.isEmpty()) {
            return;
        }
        Files.createDirectories(tail.toAbsolutePath().getParent());
        boolean created = !Files.exists(tail);
        try (FileChannel ch = FileChannel.open(tail, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            // Not opened in append mode: on Windows that would refuse the truncate below.
            long before = ch.size();
            ch.position(before);
            try {
                writeLines(ch, points, afterLine);
            } catch (IOException | RuntimeException e) {
                try {
                    ch.truncate(before);
                } catch (IOException | RuntimeException cut) {
                    e.addSuppressed(cut);
                }
                throw e;
            }
        } catch (IOException | RuntimeException e) {
            if (created) {
                try {
                    Files.deleteIfExists(tail);
                } catch (IOException gone) {
                    e.addSuppressed(gone);
                }
            }
            throw e;
        }
    }

    private static void writeLines(FileChannel ch, List<TailPoint> points, LineHook afterLine) throws IOException {
        if (afterLine == null) {
            StringBuilder text = new StringBuilder(points.size() * 48);
            for (TailPoint p : points) {
                text.append(tailLine(p)).append('\n');
            }
            writeFully(ch, text.toString());
            return;
        }
        int written = 0;
        for (TailPoint p : points) {
            writeFully(ch, tailLine(p) + "\n");
            afterLine.afterLine(++written);
        }
    }

    private static void writeFully(FileChannel ch, String text) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
        while (buf.hasRemaining()) {
            ch.write(buf);
        }
    }

    /**
     * Adds tail points to the given series. A point goes in only if its time is later than the last
     * point its series held when this call began, and no earlier line of this tail gave that series
     * the same time. Lines that cannot be read, and names that are not a known series, are skipped.
     * A missing file counts as empty.
     *
     * @return how many lines were skipped
     */
    static int applyTail(Path tail, Map<String, List<LiveSeriesRetention.Point>> series, int retentionHours)
            throws IOException {
        Map<String, Long> lastAtStart = lastEpochs(series);
        int skipped = 0;
        // InputStreamReader replaces bad bytes, so a torn multi-byte character cannot throw.
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(Files.newInputStream(tail), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                if (!applyLine(line, series, lastAtStart, retentionHours)) {
                    skipped++;
                }
            }
        } catch (NoSuchFileException e) {
            return skipped;
        }
        return skipped;
    }

    /** The same rule as {@link #applyTail}, for tail lines already read into memory. */
    static int applyTailLines(List<String> lines, Map<String, List<LiveSeriesRetention.Point>> series,
                              int retentionHours) {
        Map<String, Long> lastAtStart = lastEpochs(series);
        int skipped = 0;
        for (String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            if (!applyLine(line, series, lastAtStart, retentionHours)) {
                skipped++;
            }
        }
        return skipped;
    }

    /** Every line of the tail file. A missing file gives an empty list. */
    static List<String> readTailLines(Path tail) throws IOException {
        List<String> lines = new ArrayList<>();
        // InputStreamReader replaces bad bytes, so a torn multi-byte character cannot throw.
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(Files.newInputStream(tail), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        } catch (NoSuchFileException e) {
            return List.of();
        }
        return lines;
    }

    private static Map<String, Long> lastEpochs(Map<String, List<LiveSeriesRetention.Point>> series) {
        Map<String, Long> lastAtStart = new java.util.HashMap<>();
        for (Map.Entry<String, List<LiveSeriesRetention.Point>> e : series.entrySet()) {
            List<LiveSeriesRetention.Point> list = e.getValue();
            lastAtStart.put(e.getKey(), list.isEmpty() ? Long.MIN_VALUE : list.get(list.size() - 1).epochSec());
        }
        return lastAtStart;
    }

    private static boolean applyLine(String line, Map<String, List<LiveSeriesRetention.Point>> series,
                                     Map<String, Long> lastAtStart, int retentionHours) {
        String name;
        long t;
        double v;
        try {
            JsonObject o = JsonParser.parseString(line).getAsJsonObject();
            JsonElement s = o.get("s");
            JsonElement te = o.get("t");
            JsonElement ve = o.get("v");
            if (s == null || te == null || ve == null) {
                return false;
            }
            name = s.getAsString();
            t = te.getAsLong();
            v = ve.getAsDouble();
        } catch (RuntimeException e) {
            return false;
        }
        List<LiveSeriesRetention.Point> list = series.get(name);
        if (list == null) {
            return false;
        }
        // Points at or before the series' last point at start are already in it. A later point whose
        // time is already held was added by an earlier line of this tail: the first line wins.
        if (t > lastAtStart.get(name) && !holdsEpoch(list, t)) {
            LiveSeriesRetention.appendPoint(list, t, v, retentionHours, LiveHistoryStore.MAX_SERIES_POINTS, false);
        }
        return true;
    }

    /** True when the sorted series has a point at {@code t}. The usual in-order line checks only the last point. */
    private static boolean holdsEpoch(List<LiveSeriesRetention.Point> sorted, long t) {
        int hi = sorted.size() - 1;
        if (hi < 0 || sorted.get(hi).epochSec() < t) {
            return false;
        }
        int lo = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            long e = sorted.get(mid).epochSec();
            if (e < t) {
                lo = mid + 1;
            } else if (e > t) {
                hi = mid - 1;
            } else {
                return true;
            }
        }
        return false;
    }

    /**
     * The history as one {@code live-history.json}-shaped object: the main file plus the tail.
     * Returns null when neither file exists. Used by readers that must not touch the live store.
     * Builds a JSON tree of every point, so a large history should use {@link #readMergedSnapshot}.
     */
    public static JsonObject readMerged(Path liveHistoryPath) throws IOException {
        return readMerged(liveHistoryPath, null);
    }

    /** Test seam: {@code afterExistsCheck} runs once the files are known to exist, before they are read. */
    static JsonObject readMerged(Path liveHistoryPath, Runnable afterExistsCheck) throws IOException {
        FlushSnapshot snap = readMergedSnapshot(liveHistoryPath, afterExistsCheck, null);
        return snap == null ? null : LiveHistoryStore.toJson(snap);
    }

    /**
     * The main file plus the tail, as plain point lists. Returns null when neither file exists.
     * Used by readers that must not touch the live store, such as the support pack.
     */
    public static FlushSnapshot readMergedSnapshot(Path liveHistoryPath) throws IOException {
        return readMergedSnapshot(liveHistoryPath, null, null);
    }

    /**
     * Test seams: {@code afterExistsCheck} runs once the files are known to exist, and
     * {@code betweenReads} runs between the read of the tail and the read of the main file.
     */
    static FlushSnapshot readMergedSnapshot(Path liveHistoryPath, Runnable afterExistsCheck, Runnable betweenReads)
            throws IOException {
        if (!exists(liveHistoryPath)) {
            return null;
        }
        if (afterExistsCheck != null) {
            afterExistsCheck.run();
        }
        // The tail is read first. A full rewrite between the two reads deletes the tail only after its
        // new main file is in place, so every point of the tail read here is in the main file read next,
        // or in this list. Reading the main file first could miss up to one rewrite interval of points.
        List<String> tailLines = readTailLines(tailOf(liveHistoryPath));
        if (betweenReads != null) {
            betweenReads.run();
        }
        LiveHistoryStore store = new LiveHistoryStore();
        // loadFromDisk takes retention_hours and the interval from the main file when there is one.
        store.configure(1, DEFAULT_RETENTION_HOURS, 30, liveHistoryPath);
        store.loadFromDisk(tailLines);
        return store.snapshotForFlush();
    }

    /**
     * The tail file's points alone, shaped like {@link #readMergedSnapshot}'s result for a history with
     * no main file. For a reader whose main file is corrupt or cannot be read. Returns null when the
     * tail is missing or holds no readable point.
     */
    public static FlushSnapshot readTailSnapshot(Path liveHistoryPath) throws IOException {
        Path tail = tailOf(liveHistoryPath);
        List<String> lines = readTailLines(tail);
        Map<String, List<LiveSeriesRetention.Point>> series = new java.util.LinkedHashMap<>();
        for (String name : LiveHistoryStore.SERIES_NAMES) {
            series.put(name, new ArrayList<>());
        }
        logSkipped(tail, applyTailLines(lines, series, DEFAULT_RETENTION_HOURS));
        boolean any = false;
        for (List<LiveSeriesRetention.Point> list : series.values()) {
            any |= !list.isEmpty();
        }
        if (!any) {
            return null;
        }
        // The same values a throwaway store gives a tail-only history in readMergedSnapshot.
        return new FlushSnapshot(LiveHistoryStore.SCHEMA, 1, DEFAULT_RETENTION_HOURS, new JsonObject(), series);
    }

    /** Bytes of the main file and the tail together; a missing file counts as zero. */
    public static long combinedSize(Path liveHistoryPath) {
        return sizeOf(liveHistoryPath) + sizeOf(tailOf(liveHistoryPath));
    }

    /** The later of the two modified times, or 0 when neither file exists. */
    public static long newestModifiedMillis(Path liveHistoryPath) {
        return Math.max(modifiedOf(liveHistoryPath), modifiedOf(tailOf(liveHistoryPath)));
    }

    /** True when either file exists. */
    public static boolean exists(Path liveHistoryPath) {
        return Files.isRegularFile(liveHistoryPath) || Files.isRegularFile(tailOf(liveHistoryPath));
    }

    private static long sizeOf(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return 0;
        }
    }

    private static long modifiedOf(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    /** Logs the skipped-line count once per load. */
    static void logSkipped(Path tail, int skipped) {
        if (skipped > 0) {
            LOG.log(Level.FINE, "Skipped {0} unreadable line(s) in {1}", new Object[] {skipped, tail});
        }
    }
}
