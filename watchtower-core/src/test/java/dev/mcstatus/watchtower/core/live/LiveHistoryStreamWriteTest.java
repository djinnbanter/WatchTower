package dev.mcstatus.watchtower.core.live;

import dev.mcstatus.watchtower.core.TestFolderFault;
import com.google.gson.GsonBuilder;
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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LiveHistoryStreamWriteTest {

    @TempDir
    Path dir;

    private static LiveHistoryStore.FlushSnapshot snap(JsonObject latest, Map<String, List<LiveSeriesRetention.Point>> series) {
        return new LiveHistoryStore.FlushSnapshot(LiveHistoryStore.SCHEMA, 1, 24, latest, series);
    }

    private static Map<String, List<LiveSeriesRetention.Point>> emptySeries() {
        Map<String, List<LiveSeriesRetention.Point>> series = new LinkedHashMap<>();
        for (String key : new LiveHistoryStore().snapshotForFlush().series().keySet()) {
            series.put(key, new ArrayList<>());
        }
        return series;
    }

    private static byte[] expected(LiveHistoryStore.FlushSnapshot snap) {
        return (new GsonBuilder().create().toJson(LiveHistoryStore.toJson(snap)) + System.lineSeparator())
                .getBytes(StandardCharsets.UTF_8);
    }

    private void assertStreamedEqualsGson(String label, LiveHistoryStore.FlushSnapshot snap) throws IOException {
        Path file = dir.resolve(label + ".json");
        LiveHistoryStore.writeSnapshot(file, snap);
        assertArrayEquals(expected(snap), Files.readAllBytes(file), label);
    }

    @Test
    void streamedBytesEqualCompactGson() throws IOException {
        long now = Instant.now().getEpochSecond();

        assertStreamedEqualsGson("empty", snap(new JsonObject(), emptySeries()));

        Map<String, List<LiveSeriesRetention.Point>> one = emptySeries();
        one.get("mspt").add(new LiveSeriesRetention.Point(now, 12.5));
        assertStreamedEqualsGson("one", snap(new JsonObject(), one));

        Map<String, List<LiveSeriesRetention.Point>> all = emptySeries();
        int i = 0;
        for (List<LiveSeriesRetention.Point> list : all.values()) {
            list.add(new LiveSeriesRetention.Point(now - 60, i));
            list.add(new LiveSeriesRetention.Point(now, i + 0.5));
            i++;
        }
        assertEquals(17, all.size());
        assertStreamedEqualsGson("all17", snap(new JsonObject(), all));

        Map<String, List<LiveSeriesRetention.Point>> odd = emptySeries();
        odd.get("tps").add(new LiveSeriesRetention.Point(now - 3, 1.005));
        odd.get("tps").add(new LiveSeriesRetention.Point(now - 2, 2.0));
        odd.get("tps").add(new LiveSeriesRetention.Point(now - 1, -3.333));
        odd.get("tps").add(new LiveSeriesRetention.Point(now, 1e7));
        assertStreamedEqualsGson("values", snap(new JsonObject(), odd));

        JsonObject latest = new JsonObject();
        JsonObject nested = new JsonObject();
        nested.addProperty("used", 1024);
        nested.addProperty("max", 4096.5);
        latest.add("heap_mb", nested);
        JsonArray arr = new JsonArray();
        arr.add(1);
        arr.add("two");
        latest.add("list", arr);
        latest.addProperty("note", "a < b & \"quoted\" = c");
        latest.add("nothing", com.google.gson.JsonNull.INSTANCE);
        assertStreamedEqualsGson("latest", snap(latest, emptySeries()));

        // A 90-day history in all 17 series, loaded from a past-dated file.
        LiveHistoryStore loaded = loadNinetyDays(dir.resolve("past.json"));
        assertStreamedEqualsGsonSeriesBySeries("ninety", loaded.snapshotForFlush());
    }

    /**
     * Writes a 90-day file with all 17 series, one point every 60 s at now - (k * 60 + 30), like
     * {@code JsonMetricsStoreTest}'s generator, and loads it into a fresh store. The points built here
     * go out of scope before the load, so only one copy is held at a time.
     */
    private static LiveHistoryStore loadNinetyDays(Path past) throws IOException {
        long now = Instant.now().getEpochSecond();
        Map<String, List<LiveSeriesRetention.Point>> long90 = emptySeries();
        for (List<LiveSeriesRetention.Point> points : long90.values()) {
            for (int k = 90 * 1440 - 1; k >= 0; k--) {
                LiveSeriesRetention.appendPoint(points, now - ((long) k * 60 + 30), (k % 97) + 0.25,
                        2160, LiveHistoryStore.MAX_SERIES_POINTS, false);
            }
        }
        assertEquals(17, long90.size());
        LiveHistoryStore.writeSnapshot(past, new LiveHistoryStore.FlushSnapshot(
                LiveHistoryStore.SCHEMA, 1, 2160, new JsonObject(), long90));
        long90 = null;
        LiveHistoryStore loaded = new LiveHistoryStore();
        loaded.configure(1, 24, 30, past);
        loaded.loadFromDisk();
        return loaded;
    }

    /**
     * The same check as {@link #assertStreamedEqualsGson} for a snapshot too large to hold as one Gson
     * tree in the test heap. The streamed file is read in order and compared, piece by piece, with the
     * compact Gson text of: the head (a snapshot with no series), then each series on its own (a
     * snapshot holding only that series, same {@code latest}), then the closing braces and line end.
     */
    private void assertStreamedEqualsGsonSeriesBySeries(String label, LiveHistoryStore.FlushSnapshot snap)
            throws IOException {
        Path file = dir.resolve(label + ".json");
        LiveHistoryStore.writeSnapshot(file, snap);
        com.google.gson.Gson gson = new GsonBuilder().create();
        String seriesKey = "\"series\":{";
        try (java.io.InputStream in = new java.io.BufferedInputStream(Files.newInputStream(file))) {
            String head = gson.toJson(LiveHistoryStore.toJson(new LiveHistoryStore.FlushSnapshot(
                    snap.schema(), snap.sampleIntervalSec(), snap.retentionHours(), snap.latest(), Map.of())));
            String headText = head.substring(0, head.indexOf(seriesKey) + seriesKey.length());
            assertNextBytes(in, headText, label + " head");
            boolean first = true;
            for (Map.Entry<String, List<LiveSeriesRetention.Point>> e : snap.series().entrySet()) {
                Map<String, List<LiveSeriesRetention.Point>> only = new LinkedHashMap<>();
                only.put(e.getKey(), e.getValue());
                String one = gson.toJson(LiveHistoryStore.toJson(new LiveHistoryStore.FlushSnapshot(
                        snap.schema(), snap.sampleIntervalSec(), snap.retentionHours(), snap.latest(), only)));
                String arrayText = one.substring(one.indexOf(seriesKey) + seriesKey.length(), one.length() - 2);
                assertNextBytes(in, (first ? "" : ",") + arrayText, label + " " + e.getKey());
                first = false;
            }
            assertNextBytes(in, "}}" + System.lineSeparator(), label + " end");
            assertEquals(-1, in.read(), label + " has bytes after the end");
        }
    }

    private static void assertNextBytes(java.io.InputStream in, String expected, String what) throws IOException {
        byte[] want = expected.getBytes(StandardCharsets.UTF_8);
        byte[] got = in.readNBytes(want.length);
        assertArrayEquals(want, got, what);
    }

    @Test
    void nanAndInfinityAreWrittenAsTodaysRounding() throws IOException {
        long now = Instant.now().getEpochSecond();
        Map<String, List<LiveSeriesRetention.Point>> series = emptySeries();
        series.get("mspt").add(new LiveSeriesRetention.Point(now - 2, Double.NaN));
        series.get("mspt").add(new LiveSeriesRetention.Point(now - 1, Double.POSITIVE_INFINITY));
        series.get("mspt").add(new LiveSeriesRetention.Point(now, Double.NEGATIVE_INFINITY));
        assertStreamedEqualsGson("nonfinite", snap(new JsonObject(), series));
    }

    @Test
    void prettyAndCompactFilesLoadTheSame() throws IOException {
        long now = Instant.now().getEpochSecond();
        Map<String, List<LiveSeriesRetention.Point>> series = emptySeries();
        series.get("mspt").add(new LiveSeriesRetention.Point(now - 60, 11.25));
        series.get("players").add(new LiveSeriesRetention.Point(now, 3));
        JsonObject latest = new JsonObject();
        latest.addProperty("mspt", 11.25);
        LiveHistoryStore.FlushSnapshot snap = snap(latest, series);

        Path pretty = dir.resolve("pretty.json");
        Files.writeString(pretty, new GsonBuilder().setPrettyPrinting().create()
                .toJson(LiveHistoryStore.toJson(snap)) + System.lineSeparator(), StandardCharsets.UTF_8);
        Path compact = dir.resolve("compact.json");
        LiveHistoryStore.writeSnapshot(compact, snap);

        LiveHistoryStore a = new LiveHistoryStore();
        a.configure(1, 24, 30, pretty);
        a.loadFromDisk();
        LiveHistoryStore b = new LiveHistoryStore();
        b.configure(1, 24, 30, compact);
        b.loadFromDisk();

        assertEquals(a.snapshotForFlush().series(), b.snapshotForFlush().series());
        assertEquals(a.snapshotForFlush().latest(), b.snapshotForFlush().latest());
        assertEquals(1, b.snapshotForFlush().series().get("mspt").size());
        assertEquals(latest, b.snapshotForFlush().latest());
    }

    @Test
    void unknownKeysAndSeriesAreSkippedOnLoad() throws IOException {
        long now = Instant.now().getEpochSecond();
        Map<String, List<LiveSeriesRetention.Point>> series = emptySeries();
        series.get("tps").add(new LiveSeriesRetention.Point(now, 19.5));
        Path clean = dir.resolve("clean.json");
        LiveHistoryStore.writeSnapshot(clean, snap(new JsonObject(), series));

        JsonObject doc = JsonParser.parseString(Files.readString(clean, StandardCharsets.UTF_8)).getAsJsonObject();
        doc.addProperty("future_key", "ignored");
        JsonObject nestedUnknown = new JsonObject();
        nestedUnknown.addProperty("a", 1);
        doc.add("future_object", nestedUnknown);
        JsonArray extraPoints = new JsonArray();
        JsonObject point = new JsonObject();
        point.addProperty("t", Instant.ofEpochSecond(now).toString());
        point.addProperty("v", 1);
        point.addProperty("extra", "x");
        extraPoints.add(point);
        doc.getAsJsonObject("series").add("brand_new_series", extraPoints);
        Path dirty = dir.resolve("dirty.json");
        Files.writeString(dirty, new GsonBuilder().create().toJson(doc), StandardCharsets.UTF_8);

        LiveHistoryStore a = new LiveHistoryStore();
        a.configure(1, 24, 30, clean);
        a.loadFromDisk();
        LiveHistoryStore b = new LiveHistoryStore();
        b.configure(1, 24, 30, dirty);
        b.loadFromDisk();

        assertEquals(17, b.snapshotForFlush().series().size());
        assertEquals(a.snapshotForFlush().series(), b.snapshotForFlush().series());
    }

    @Test
    void stopWriteLeavesThePreviousFileWhenItFails() throws IOException {
        Path file = dir.resolve("live-history.json");
        long now = Instant.now().getEpochSecond();
        Map<String, List<LiveSeriesRetention.Point>> series = emptySeries();
        series.get("mspt").add(new LiveSeriesRetention.Point(now, 7.0));
        LiveHistoryStore.writeSnapshot(file, snap(new JsonObject(), series));
        byte[] before = Files.readAllBytes(file);

        LiveHistoryStore store = new LiveHistoryStore();
        store.configure(1, 24, 30, file);
        try (TestFolderFault fault = TestFolderFault.denyNewFiles(dir)) {
            assertThrows(IOException.class, store::flushToDisk);
        }
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test
    void writeToGivesTheMainFileBytes() throws IOException {
        long now = Instant.now().getEpochSecond();
        Map<String, List<LiveSeriesRetention.Point>> series = emptySeries();
        series.get("mspt").add(new LiveSeriesRetention.Point(now - 1, 12.345));
        series.get("tps").add(new LiveSeriesRetention.Point(now, Double.NaN));
        JsonObject latest = new JsonObject();
        latest.addProperty("note", "a<b & c");
        LiveHistoryStore.FlushSnapshot s = snap(latest, series);

        Path file = dir.resolve("write-to.json");
        LiveHistoryStore.writeSnapshot(file, s);
        java.io.StringWriter text = new java.io.StringWriter();
        LiveHistoryStore.writeTo(text, s);
        assertArrayEquals(Files.readAllBytes(file), text.toString().getBytes(StandardCharsets.UTF_8));
    }
}
