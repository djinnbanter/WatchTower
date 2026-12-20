package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveHistoryFilesTest {

    @TempDir
    Path dir;

    private Path main() {
        return dir.resolve("live-history.json");
    }

    private static Map<String, List<LiveSeriesRetention.Point>> emptySeries() {
        Map<String, List<LiveSeriesRetention.Point>> series = new LinkedHashMap<>();
        for (String key : new LiveHistoryStore().snapshotForFlush().series().keySet()) {
            series.put(key, new ArrayList<>());
        }
        return series;
    }

    private static LiveHistoryFiles.TailPoint tp(String s, long t, double v) {
        return new LiveHistoryFiles.TailPoint(s, t, v);
    }

    /** Writes a main file whose "mspt" series holds one point at each given epoch. */
    private void writeMain(long... epochs) throws IOException {
        Map<String, List<LiveSeriesRetention.Point>> series = emptySeries();
        for (long e : epochs) {
            series.get("mspt").add(new LiveSeriesRetention.Point(e, 10.0));
        }
        LiveHistoryStore.writeSnapshot(main(), new LiveHistoryStore.FlushSnapshot(
                LiveHistoryStore.SCHEMA, 1, 24, new JsonObject(), series));
    }

    private static List<Long> epochs(JsonObject merged, String series) {
        List<Long> out = new ArrayList<>();
        for (var el : merged.getAsJsonObject("series").getAsJsonArray(series)) {
            out.add(Instant.parse(el.getAsJsonObject().get("t").getAsString()).getEpochSecond());
        }
        return out;
    }

    @Test
    void tailLineFormatIsExact() {
        assertEquals("{\"s\":\"mspt\",\"t\":1760443200,\"v\":1.6}",
                LiveHistoryFiles.tailLine(tp("mspt", 1760443200L, 1.6049)));
    }

    @Test
    void tailLineRoundsNanLikeTheMainFile() {
        assertEquals("{\"s\":\"tps\",\"t\":5,\"v\":0.0}", LiveHistoryFiles.tailLine(tp("tps", 5, Double.NaN)));
        // Infinity must not throw either.
        assertNotNull(LiveHistoryFiles.tailLine(tp("tps", 5, Double.POSITIVE_INFINITY)));
    }

    @Test
    void appendTailAddsLinesInOrder() throws IOException {
        Path tail = LiveHistoryFiles.tailOf(main());
        assertEquals("live-history-tail.jsonl", tail.getFileName().toString());
        assertEquals(main().getParent(), tail.getParent());
        LiveHistoryFiles.appendTail(tail, List.of());
        assertFalse(Files.exists(tail));
        LiveHistoryFiles.appendTail(tail, List.of(tp("mspt", 1, 1.0), tp("tps", 2, 2.0)));
        LiveHistoryFiles.appendTail(tail, List.of(tp("mspt", 3, 3.0), tp("players", 4, 4.0)));
        String text = Files.readString(tail, StandardCharsets.UTF_8);
        assertEquals("{\"s\":\"mspt\",\"t\":1,\"v\":1.0}\n"
                + "{\"s\":\"tps\",\"t\":2,\"v\":2.0}\n"
                + "{\"s\":\"mspt\",\"t\":3,\"v\":3.0}\n"
                + "{\"s\":\"players\",\"t\":4,\"v\":4.0}\n", text);
    }

    @Test
    void applyTailAddsOnlyNewerPoints() throws IOException {
        Map<String, List<LiveSeriesRetention.Point>> series = emptySeries();
        series.get("mspt").add(new LiveSeriesRetention.Point(100, 5.0));
        Path tail = dir.resolve("t.jsonl");
        LiveHistoryFiles.appendTail(tail, List.of(
                tp("mspt", 99, 1), tp("mspt", 100, 2), tp("mspt", 101, 3), tp("mspt", 102, 4),
                tp("tps", 7, 20), tp("tps", 8, 19)));
        int skipped = LiveHistoryFiles.applyTail(tail, series, 24);
        assertEquals(0, skipped);
        assertEquals(List.of(100L, 101L, 102L),
                series.get("mspt").stream().map(LiveSeriesRetention.Point::epochSec).toList());
        assertEquals(2, series.get("tps").size());
    }

    @Test
    void applyTailMissingFileGivesZero() throws IOException {
        assertEquals(0, LiveHistoryFiles.applyTail(dir.resolve("nope.jsonl"), emptySeries(), 24));
    }

    @Test
    void tornLastLineIsSkipped() throws IOException {
        Path tail = dir.resolve("t.jsonl");
        Files.writeString(tail, "{\"s\":\"mspt\",\"t\":10,\"v\":1.0}\n{\"s\":\"mspt\",\"t\":11,\"v\":2.0}\n"
                + "{\"s\":\"mspt\",\"t\":12,\"v\":3", StandardCharsets.UTF_8);
        Map<String, List<LiveSeriesRetention.Point>> series = emptySeries();
        assertEquals(1, LiveHistoryFiles.applyTail(tail, series, 24));
        assertEquals(2, series.get("mspt").size());
    }

    @Test
    void unknownSeriesIsSkipped() throws IOException {
        Path tail = dir.resolve("t.jsonl");
        Files.writeString(tail, "{\"s\":\"bogus\",\"t\":10,\"v\":1.0}\n{\"s\":\"mspt\",\"t\":11,\"v\":2.0}\n",
                StandardCharsets.UTF_8);
        Map<String, List<LiveSeriesRetention.Point>> series = emptySeries();
        assertEquals(1, LiveHistoryFiles.applyTail(tail, series, 24));
        assertEquals(1, series.get("mspt").size());
    }

    @Test
    void tailWithoutMainFileStillLoads() throws IOException {
        long now = Instant.now().getEpochSecond();
        LiveHistoryFiles.appendTail(LiveHistoryFiles.tailOf(main()),
                List.of(tp("mspt", now - 2, 3.0), tp("mspt", now - 1, 4.0)));
        assertTrue(LiveHistoryFiles.exists(main()));
        JsonObject merged = LiveHistoryFiles.readMerged(main());
        assertNotNull(merged);
        assertEquals(1, merged.get("schema").getAsInt());
        assertEquals(List.of(now - 2, now - 1), epochs(merged, "mspt"));
    }

    @Test
    void readMergedReturnsNullWhenNeitherFileExists() throws IOException {
        assertFalse(LiveHistoryFiles.exists(main()));
        assertNull(LiveHistoryFiles.readMerged(main()));
    }

    @Test
    void readMergedHasSchemaOneShapeAndTailPoints() throws IOException {
        long now = Instant.now().getEpochSecond();
        writeMain(now - 10);
        LiveHistoryFiles.appendTail(LiveHistoryFiles.tailOf(main()),
                List.of(tp("mspt", now - 5, 2.5), tp("tps", now - 5, 20)));
        JsonObject merged = LiveHistoryFiles.readMerged(main());
        assertEquals(List.of("schema", "sample_interval_sec", "retention_hours", "latest", "series"),
                new ArrayList<>(merged.keySet()));
        assertEquals(17, merged.getAsJsonObject("series").size());
        assertEquals(List.of(now - 10, now - 5), epochs(merged, "mspt"));
        assertEquals(List.of(now - 5), epochs(merged, "tps"));
    }

    @Test
    void readMergedWithoutTailEqualsMainFile() throws IOException {
        long now = Instant.now().getEpochSecond();
        writeMain(now - 20, now - 10);
        JsonObject fromMain = JsonParser.parseString(Files.readString(main())).getAsJsonObject();
        assertEquals(fromMain.getAsJsonObject("series"),
                LiveHistoryFiles.readMerged(main()).getAsJsonObject("series"));
    }

    @Test
    void readMergedTreatsAVanishedTailAsEmpty() throws IOException {
        long now = Instant.now().getEpochSecond();
        writeMain(now - 10);
        Path tail = LiveHistoryFiles.tailOf(main());
        LiveHistoryFiles.appendTail(tail, List.of(tp("mspt", now - 5, 2.5)));
        JsonObject merged = LiveHistoryFiles.readMerged(main(), () -> {
            try {
                Files.delete(tail);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        assertEquals(List.of(now - 10), epochs(merged, "mspt"));
    }

    @Test
    void readMergedSnapshotHoldsTheSamePointsAsReadMerged() throws IOException {
        long now = Instant.now().getEpochSecond();
        writeMain(now - 10);
        LiveHistoryFiles.appendTail(LiveHistoryFiles.tailOf(main()),
                List.of(tp("mspt", now - 5, 2.5), tp("tps", now - 4, 20)));
        LiveHistoryStore.FlushSnapshot snap = LiveHistoryFiles.readMergedSnapshot(main());
        assertEquals(LiveHistoryStore.toJson(snap), LiveHistoryFiles.readMerged(main()));
        assertEquals(2, snap.series().get("mspt").size());
        assertEquals(1, snap.series().get("tps").size());
        assertNull(LiveHistoryFiles.readMergedSnapshot(dir.resolve("absent").resolve("live-history.json")));
    }

    @Test
    void readerMissesNothingWhenARewriteLandsBetweenItsTwoReads() throws IOException {
        long now = Instant.now().getEpochSecond();
        writeMain(now - 10);
        Path tail = LiveHistoryFiles.tailOf(main());
        LiveHistoryFiles.appendTail(tail, List.of(tp("mspt", now - 5, 2.5), tp("mspt", now - 4, 3.5)));

        // Between the reader's two reads, the ten-minute rewrite moves in a main file that holds
        // the tail's points and deletes the tail.
        LiveHistoryStore.FlushSnapshot snap = LiveHistoryFiles.readMergedSnapshot(main(), null, () -> {
            try {
                writeMain(now - 10, now - 5, now - 4);
                Files.delete(tail);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        List<Long> got = new ArrayList<>();
        for (LiveSeriesRetention.Point p : snap.series().get("mspt")) {
            got.add(p.epochSec());
        }
        assertEquals(List.of(now - 10, now - 5, now - 4), got);
    }

    @Test
    void combinedSizeAndNewestTime() throws IOException {
        Path tail = LiveHistoryFiles.tailOf(main());
        assertEquals(0, LiveHistoryFiles.combinedSize(main()));
        assertEquals(0, LiveHistoryFiles.newestModifiedMillis(main()));

        Files.writeString(tail, "abc\n");
        assertEquals(4, LiveHistoryFiles.combinedSize(main()));
        assertEquals(Files.getLastModifiedTime(tail).toMillis(), LiveHistoryFiles.newestModifiedMillis(main()));

        Files.writeString(main(), "0123456789");
        Files.setLastModifiedTime(main(), java.nio.file.attribute.FileTime.fromMillis(5_000_000_000L));
        Files.setLastModifiedTime(tail, java.nio.file.attribute.FileTime.fromMillis(4_000_000_000L));
        assertEquals(14, LiveHistoryFiles.combinedSize(main()));
        assertEquals(5_000_000_000L, LiveHistoryFiles.newestModifiedMillis(main()));

        Files.delete(tail);
        assertEquals(10, LiveHistoryFiles.combinedSize(main()));
        assertEquals(5_000_000_000L, LiveHistoryFiles.newestModifiedMillis(main()));
    }

    @Test
    void badMainFileStillAppliesTailAndThrows() throws IOException {
        long now = Instant.now().getEpochSecond();
        // The points sit far enough apart to land in two buckets: the Live route now averages points into time buckets (B1).
        Files.writeString(main(), "this is not json {{{", StandardCharsets.UTF_8);
        LiveHistoryFiles.appendTail(LiveHistoryFiles.tailOf(main()),
                List.of(tp("mspt", now - 130, 1.0), tp("mspt", now - 2, 2.0)));
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, main());
        assertThrows(IOException.class, store::loadFromDisk);
        JsonArray mspt = store.getSamplesForMinutes(10).getAsJsonArray("mspt");
        assertEquals(2, mspt.size());
    }

    @Test
    void loadFromDiskAppliesTailAfterMainFile() throws IOException {
        long now = Instant.now().getEpochSecond();
        writeMain(now - 10);
        LiveHistoryFiles.appendTail(LiveHistoryFiles.tailOf(main()), List.of(tp("mspt", now - 4, 1.0)));
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, main());
        store.loadFromDisk();
        assertEquals(2, store.getSamplesForMinutes(10).getAsJsonArray("mspt").size());
    }

    @Test
    void applyTailKeepsOutOfOrderLinesSorted() throws IOException {
        Map<String, List<LiveSeriesRetention.Point>> series = emptySeries();
        series.get("mspt").add(new LiveSeriesRetention.Point(100, 5.0));
        Path tail = dir.resolve("t.jsonl");
        LiveHistoryFiles.appendTail(tail, List.of(
                tp("mspt", 102, 2), tp("mspt", 101, 1), tp("tps", 8, 19), tp("tps", 7, 20)));
        assertEquals(0, LiveHistoryFiles.applyTail(tail, series, 24));
        assertEquals(List.of(100L, 101L, 102L),
                series.get("mspt").stream().map(LiveSeriesRetention.Point::epochSec).toList());
        assertEquals(List.of(7L, 8L),
                series.get("tps").stream().map(LiveSeriesRetention.Point::epochSec).toList());
    }

    @Test
    void duplicateTailLinesAreAddedOnce() throws IOException {
        Map<String, List<LiveSeriesRetention.Point>> series = emptySeries();
        series.get("mspt").add(new LiveSeriesRetention.Point(100, 5.0));
        Path tail = dir.resolve("t.jsonl");
        LiveHistoryFiles.appendTail(tail, List.of(
                tp("mspt", 101, 1), tp("mspt", 101, 2), tp("mspt", 102, 3),
                tp("tps", 7, 20), tp("tps", 7, 21), tp("tps", 8, 19), tp("tps", 7, 22)));
        assertEquals(0, LiveHistoryFiles.applyTail(tail, series, 24));
        // The first line for an epoch wins.
        assertEquals(List.of(new LiveSeriesRetention.Point(100, 5.0), new LiveSeriesRetention.Point(101, 1.0),
                new LiveSeriesRetention.Point(102, 3.0)), series.get("mspt"));
        assertEquals(List.of(new LiveSeriesRetention.Point(7, 20.0), new LiveSeriesRetention.Point(8, 19.0)),
                series.get("tps"));

        Map<String, List<LiveSeriesRetention.Point>> fromLines = emptySeries();
        fromLines.get("mspt").add(new LiveSeriesRetention.Point(100, 5.0));
        LiveHistoryFiles.applyTailLines(Files.readAllLines(tail, StandardCharsets.UTF_8), fromLines, 24);
        assertEquals(series, fromLines);
    }

    @Test
    void nonArraySeriesIsSkippedOnLoad() throws IOException {
        long now = Instant.now().getEpochSecond();
        String t = Instant.ofEpochSecond(now).toString();
        Files.writeString(main(), "{\"schema\":1,\"sample_interval_sec\":1,\"retention_hours\":24,\"latest\":{},"
                + "\"series\":{\"mspt\":5,\"tps\":[{\"t\":\"" + t + "\",\"v\":19.5}],\"players\":{\"a\":1},"
                + "\"heap_mb\":[{\"t\":\"" + t + "\",\"v\":1024.0}]}}", StandardCharsets.UTF_8);
        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, main());
        store.loadFromDisk();
        Map<String, List<LiveSeriesRetention.Point>> loaded = store.snapshotForFlush().series();
        assertEquals(17, loaded.size());
        assertTrue(loaded.get("mspt").isEmpty());
        assertTrue(loaded.get("players").isEmpty());
        assertEquals(List.of(new LiveSeriesRetention.Point(now, 19.5)), loaded.get("tps"));
        assertEquals(List.of(new LiveSeriesRetention.Point(now, 1024.0)), loaded.get("heap_mb"));
    }
}
