package dev.mcstatus.watchtower;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class WireShapeTest {

    private static WireShape shape(String json) {
        return WireShape.of(JsonParser.parseString(json), Set.of());
    }

    private static WireShape shape(String json, Set<String> maps) {
        return WireShape.of(JsonParser.parseString(json), maps);
    }

    private static SortedSet<String> types(String... names) {
        TreeSet<String> out = new TreeSet<>(WireShape.BY_TYPE);
        out.addAll(List.of(names));
        return out;
    }

    private static WireShape.Field field(WireShape s, String path) {
        WireShape.Field f = s.fields().get(path);
        assertTrue(f != null, "no path " + path + " in " + s.fields().keySet());
        return f;
    }

    @Test
    void objectPaths() {
        WireShape s = shape("{\"scorecard\":{\"grade_word\":\"Good\",\"reasons\":[\"a\"]},\"count\":3}");
        assertEquals(Set.of("scorecard", "scorecard.grade_word", "scorecard.reasons", "scorecard.reasons[]", "count"),
                s.fields().keySet());
        assertEquals(types("object"), field(s, "scorecard").types());
        assertEquals(types("string"), field(s, "scorecard.grade_word").types());
        assertEquals(types("array"), field(s, "scorecard.reasons").types());
        assertEquals(types("number"), field(s, "count").types());
        assertFalse(field(s, "count").optional());
    }

    @Test
    void arrayItemsMerged() {
        WireShape s = shape("{\"items\":[{\"id\":\"a\",\"count\":1},{\"id\":\"b\"},{\"id\":null}]}");
        assertEquals(types("string", "null"), field(s, "items[].id").types());
        assertFalse(field(s, "items[].id").optional());
        assertTrue(field(s, "items[].count").optional(), "a field one item lacks is optional");
        assertEquals(types("object"), field(s, "items[]").types());
    }

    @Test
    void nestedArrays() {
        WireShape s = shape("{\"grid\":[[1,2],[3]]}");
        assertEquals(types("number"), field(s, "grid[][]").types());
    }

    @Test
    void topLevelArray() {
        WireShape s = shape("[{\"name\":\"x\"},{\"name\":\"y\",\"n\":2}]");
        assertTrue(s.rootIsArray());
        assertEquals(types("object"), field(s, "[]").types());
        assertEquals(types("string"), field(s, "[].name").types());
        assertTrue(field(s, "[].n").optional());
        JsonObject doc = s.toJson("/api/x");
        assertEquals("array", doc.get("root").getAsString());
        assertTrue(doc.getAsJsonObject("fields").has("[].name"));
        assertFalse(shape("{\"a\":1}").toJson("/api/y").has("root"), "root is written only for arrays");
    }

    @Test
    void nullRecorded() {
        WireShape s = shape("{\"spark\":null}");
        assertEquals(types("null"), field(s, "spark").types());
        WireShape m = WireShape.merge(s, shape("{\"spark\":{\"version\":\"1\"}}"));
        assertEquals(types("object", "null"), field(m, "spark").types());
        assertFalse(field(m, "spark.version").optional(), "a null parent says nothing about its fields");
    }

    @Test
    void numericStringIsString() {
        WireShape s = shape("{\"version\":\"1.2.0\",\"count\":\"12\",\"ratio\":0.5,\"on\":true}");
        assertEquals(types("string"), field(s, "version").types());
        assertEquals(types("string"), field(s, "count").types());
        assertEquals(types("number"), field(s, "ratio").types());
        assertEquals(types("boolean"), field(s, "on").types());
    }

    @Test
    void mapsTxtForcesMap() {
        String json = "{\"optional\":{\"mod_catalog\":{\"create\":{\"v\":\"6\"},\"jei\":{\"v\":\"19\"},"
                + "\"ftb\":{\"v\":\"2\",\"extra\":1}}}}";
        WireShape plain = shape(json);
        assertTrue(plain.fields().containsKey("optional.mod_catalog.create.v"), "without maps.txt the keys show");
        WireShape s = shape(json, Set.of("optional.mod_catalog"));
        assertEquals(Set.of("optional", "optional.mod_catalog", "optional.mod_catalog.{*}",
                "optional.mod_catalog.{*}.v", "optional.mod_catalog.{*}.extra"), s.fields().keySet());
        assertTrue(field(s, "optional.mod_catalog.{*}.extra").optional());
        assertFalse(field(s, "optional.mod_catalog.{*}.v").optional());
        WireShape tail = shape("{\"facts\":" + json + "}", Set.of("optional.mod_catalog"));
        assertTrue(tail.fields().containsKey("facts.optional.mod_catalog.{*}"), "an entry matches a path tail");
    }

    @Test
    void bigObjectIsMap() {
        StringBuilder json = new StringBuilder("{\"per_player\":{");
        for (int i = 0; i < WireShape.MAP_KEY_LIMIT + 1; i++) {
            json.append(i == 0 ? "" : ",").append("\"player").append(i).append("\":").append(i);
        }
        json.append("}}");
        WireShape s = shape(json.toString());
        assertEquals(Set.of("per_player", "per_player.{*}"), s.fields().keySet());
        StringBuilder small = new StringBuilder("{\"o\":{");
        for (int i = 0; i < WireShape.MAP_KEY_LIMIT; i++) {
            small.append(i == 0 ? "" : ",").append("\"k").append(i).append("\":").append(i);
        }
        small.append("}}");
        assertTrue(shape(small.toString()).fields().containsKey("o.k0"), "32 keys is still an object");
    }

    /** D19: a not-maps.txt path stays a typed object past the 32-key rule; other paths keep the rule. */
    @Test
    void notMapsBeatsKeyLimit() {
        StringBuilder big = new StringBuilder("{");
        for (int i = 0; i < WireShape.MAP_KEY_LIMIT + 1; i++) {
            big.append(i == 0 ? "" : ",").append("\"KEY_").append(i).append("\":").append(i);
        }
        big.append("}");
        String json = "{\"settings\":" + big + ",\"other\":" + big + "}";
        WireShape s = WireShape.of(JsonParser.parseString(json), Set.of(), Set.of("settings"));
        assertTrue(s.fields().containsKey("settings.KEY_0"), "a listed path keeps its keys");
        assertFalse(s.fields().containsKey("settings.{*}"));
        assertTrue(s.fields().containsKey("other.{*}"), "an unlisted path is still a map");
        WireShape root = WireShape.of(JsonParser.parseString(big.toString()), Set.of(), Set.of(""));
        assertTrue(root.fields().containsKey("KEY_32"), "the root can be listed");
        WireShape unsafe = WireShape.of(JsonParser.parseString("{\"a.b\":1}"), Set.of(), Set.of(""));
        assertEquals(Set.of("{*}"), unsafe.fields().keySet(), "a key that cannot be a path part still makes a map");
    }

    @Test
    void notMapsFileNeedsRouteAndReason(@org.junit.jupiter.api.io.TempDir Path dir) throws IOException {
        Path ok = dir.resolve("ok.txt");
        Files.writeString(ok, "# comment\n\n/api/settings (root) -- conf keys, a fixed set\n"
                + "/api/x a.b -- fixed keys\n", StandardCharsets.UTF_8);
        java.util.Map<String, Set<String>> read = WireShapeRecorder.loadNotMaps(ok);
        assertEquals(Set.of(""), read.get("/api/settings"));
        assertEquals(Set.of("a.b"), read.get("/api/x"));
        Path bad = dir.resolve("bad.txt");
        Files.writeString(bad, "/api/settings (root)\n", StandardCharsets.UTF_8);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> WireShapeRecorder.loadNotMaps(bad), "a line with no reason fails");
    }

    @Test
    void idKeysMakeMap() {
        WireShape s = shape("{\"worlds\":{\"minecraft:overworld\":{\"e\":1},\"minecraft:the_nether\":{\"e\":2}},"
                + "\"files\":{\"config/a.toml\":1},\"by_top\":{\"5\":1.0,\"10\":2.0}}");
        assertTrue(s.fields().containsKey("worlds.{*}.e"));
        assertTrue(s.fields().containsKey("files.{*}"));
        assertTrue(s.fields().containsKey("by_top.{*}"));
        assertTrue(shape("{\"a\":{\"snake_case\":1,\"camelCase\":2}}").fields().containsKey("a.camelCase"),
                "field names are not ids");
    }

    @Test
    void unsafeKeyMakesMap() {
        WireShape s = shape("{\"jars\":{\"create-6.0.jar\":1,\"name\":2}}");
        assertEquals(Set.of("jars", "jars.{*}"), s.fields().keySet(), "a key holding '.' cannot be a path part");
        assertTrue(WireShape.unsafeKey("a.b"));
        assertTrue(WireShape.unsafeKey("x[]"));
        assertTrue(WireShape.unsafeKey("{*}"));
        assertFalse(WireShape.unsafeKey("scanned_at"));
    }

    @Test
    void mergeMarksOptional() {
        WireShape a = shape("{\"tps\":20,\"note\":\"x\",\"spark\":{\"v\":\"1\"}}");
        WireShape b = shape("{\"tps\":19.5}");
        WireShape m = WireShape.merge(a, b);
        assertFalse(field(m, "tps").optional());
        assertTrue(field(m, "note").optional());
        assertTrue(field(m, "spark").optional());
        assertFalse(field(m, "spark.v").optional(), "a field of an absent parent is optional through the parent");
        assertEquals(m, WireShape.merge(b, a), "merge does not depend on order");
        assertEquals(a, WireShape.merge(a, a));
    }

    @Test
    void mergeEmptyListSaysNothing() {
        WireShape a = shape("{\"rows\":[],\"by\":{}}");
        WireShape b = shape("{\"rows\":[{\"id\":\"1\"}],\"by\":{\"x:y\":{\"n\":1}}}");
        WireShape m = WireShape.merge(a, b);
        assertFalse(field(m, "rows[]").optional());
        assertFalse(field(m, "rows[].id").optional());
        assertFalse(field(m, "by.{*}").optional());
    }

    @Test
    void jsonRoundTrip() {
        WireShape m = WireShape.merge(shape("{\"a\":1,\"b\":[\"x\"],\"c\":{\"d\":null}}"), shape("{\"a\":\"s\"}"));
        JsonObject doc = m.toJson("/api/x");
        assertEquals("/api/x", doc.get("route").getAsString());
        JsonElement a = doc.getAsJsonObject("fields").get("a");
        assertTrue(a.isJsonArray(), "a required field is a type list");
        assertEquals("[\"string\",\"number\"]", a.toString(), "types in the shape file order");
        JsonObject b = doc.getAsJsonObject("fields").getAsJsonObject("b");
        assertTrue(b.get("optional").getAsBoolean());
        assertEquals(m, WireShape.fromJson(doc));
    }

    @Test
    void diffNamesFieldAndTypes() {
        WireShape was = shape("{\"a\":1,\"b\":\"x\"}");
        WireShape now = shape("{\"a\":\"1\",\"c\":true}");
        List<String> lines = WireShape.diff(was, now);
        assertEquals(List.of("a: was [number], now [string]", "b: was [string], now absent",
                "c: was absent, now [boolean]"), lines);
        assertTrue(WireShape.diff(was, was).isEmpty());
    }

    @Test
    void keysLeaveOutMapsAndItems() {
        WireShape s = shape("{\"rows\":[{\"id\":\"1\"}],\"mods\":{\"a:b\":{\"version\":\"1\"}}}");
        assertEquals(Set.of("rows", "id", "mods", "version"), s.keys());
    }

    @Test
    void nameLeakIsFound() {
        WireShape s = shape("{\"players\":{\"SampleBuilder\":{\"online\":false}},\"rows\":[{\"create\":[1]}]}");
        List<String> hits = WireShapeRecorder.leaks("/api/p", s, Set.of("SampleBuilder", "create"));
        assertTrue(hits.contains("/api/p players.SampleBuilder"), hits.toString());
        assertTrue(hits.contains("/api/p rows[].create"), hits.toString());
        assertTrue(hits.contains("/api/p rows[].create[]"), hits.toString());
        WireShape facts = shape("{\"facts\":{\"minecraft\":{\"v\":1}},\"minecraft\":1}");
        assertEquals(List.of("/api/reports/latest minecraft"),
                WireShapeRecorder.leaks("/api/reports/latest", facts, Set.of("minecraft")),
                "a listed field name passes only at its exact path");
    }

    /** D8: no recorded key is a sample server's player name, mod id or file name. */
    @Test
    void noSampleNameInKeys() throws IOException {
        Path dir = WireShapeRecorder.contractDir();
        assertTrue(Files.isDirectory(dir), "no recorded shapes at " + dir + "; run with -Dwire.record=true");
        Set<String> names = WireShapeRecorder.sampleNames();
        assertTrue(names.contains("SampleBuilder"), "sample player names are read");
        assertTrue(names.contains("create"), "sample mod ids are read");
        assertTrue(names.contains("latest.log"), "sample file names are read");
        List<String> hits = new ArrayList<>();
        int files = 0;
        try (Stream<Path> list = Files.list(dir)) {
            for (Path file : list.filter(p -> p.getFileName().toString().endsWith(".shape.json")).sorted().toList()) {
                files++;
                JsonObject doc = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                        .getAsJsonObject();
                hits.addAll(WireShapeRecorder.leaks(doc.get("route").getAsString(), WireShape.fromJson(doc), names));
            }
        }
        assertTrue(files > 0, "no shape files in " + dir);
        if (!hits.isEmpty()) {
            fail("recorded keys that are sample names (add the block to maps.txt)\n" + String.join("\n", hits));
        }
    }

    // ---- T5b: shell-free host disk and time-windowed history ----

    @Test
    void pinnedDiskHasTheDfShape() {
        JsonObject busy = WireShapeRecorder.pinnedDisk("busy");
        assertTrue(busy.get("disk_available").getAsBoolean());
        assertEquals(82, busy.get("disk_use_pct").getAsInt(), "busy facts, brief, rollups and disk_jump say 82 %");
        double free = busy.get("disk_free_gb").getAsDouble();
        double total = busy.get("disk_total_gb").getAsDouble();
        assertTrue(free < 14.6, "busy keeps the disk_low nudge: less free than the 14.6 GB newest backup");
        assertTrue(total - free > 19.24, "the used space holds the 19.24 GB server folder");
        assertEquals(82, (int) Math.ceil((total - free) / total * 100.0), "df rounds the use up");
        assertFalse(WireShapeRecorder.pinnedDisk("no-such-sample").get("disk_available").getAsBoolean());
    }

    @Test
    void historyIsMovedSoTheNewestRowIsTheLastWholeMinute() {
        JsonObject rollups = JsonParser.parseString("{\"retention_days\":90,\"rows\":["
                + "{\"ts\":\"2026-06-20T05:51:00Z\",\"tps_avg\":19.9},"
                + "{\"ts\":\"2026-06-20T05:52:00Z\",\"tps_avg\":12.1}]}").getAsJsonObject();
        JsonObject live = JsonParser.parseString("{\"schema\":2,\"series\":{\"tps\":["
                + "{\"t\":\"2026-06-20T05:51:30Z\",\"v\":19.9}]},\"latest\":{}}").getAsJsonObject();
        java.time.Instant now = java.time.Instant.parse("2026-11-13T02:30:42Z");
        long delta = WireShapeRecorder.historyShift(List.of(rollups, live), now);
        assertEquals(0, delta % 60, "whole minutes, so rollup rows stay on the minute");
        WireShapeRecorder.shiftHistory(rollups, delta);
        WireShapeRecorder.shiftHistory(live, delta);
        assertEquals("2026-11-13T02:29:00Z", rollups.getAsJsonArray("rows").get(1).getAsJsonObject().get("ts").getAsString());
        assertEquals("2026-11-13T02:28:00Z", rollups.getAsJsonArray("rows").get(0).getAsJsonObject().get("ts").getAsString());
        assertEquals("2026-11-13T02:28:30Z",
                live.getAsJsonObject("series").getAsJsonArray("tps").get(0).getAsJsonObject().get("t").getAsString());
        assertEquals(12.1, rollups.getAsJsonArray("rows").get(1).getAsJsonObject().get("tps_avg").getAsDouble(),
                "values are not touched");
        assertEquals(0, WireShapeRecorder.historyShift(List.of(), now), "no history, no shift");
    }

    /** T6 (D27): ops-cache activity events move with the history, so the 24 h activity window holds them. */
    @Test
    void activityEventsMoveWithHistory() {
        JsonObject ops = JsonParser.parseString("{\"activity\":{\"scanned_at\":\"2026-06-20T05:59:00Z\",\"events\":["
                + "{\"time\":\"2026-06-20T05:54:07Z\",\"type\":\"mod_jar_added\"},{\"type\":\"no_time\"}]},"
                + "\"crashes\":{\"scanned_at\":\"2026-06-20T05:59:00Z\"}}").getAsJsonObject();
        WireShapeRecorder.shiftActivity(ops, 3600);
        JsonObject activity = ops.getAsJsonObject("activity");
        assertEquals("2026-06-20T06:54:07Z",
                activity.getAsJsonArray("events").get(0).getAsJsonObject().get("time").getAsString());
        assertFalse(activity.getAsJsonArray("events").get(1).getAsJsonObject().has("time"), "no time, nothing added");
        assertEquals("2026-06-20T05:59:00Z", activity.get("scanned_at").getAsString(), "only event times move");
        assertEquals("2026-06-20T05:59:00Z", ops.getAsJsonObject("crashes").get("scanned_at").getAsString());
        JsonObject empty = new JsonObject();
        WireShapeRecorder.shiftActivity(empty, 3600);
        assertEquals(0, empty.size(), "no activity block, nothing written");
    }

    /** T6 (D3/D-50): fields the live capture wrote (source live) stay through a sample re-record or compare. */
    @Test
    void liveFieldsCarryOverWhenSamplesLackThem() {
        JsonObject recorded = JsonParser.parseString("{\"route\":\"/api/live\",\"fields\":{"
                + "\"latest\":[\"object\"],\"tps\":[\"number\"]}}").getAsJsonObject();
        JsonObject onDisk = JsonParser.parseString("{\"route\":\"/api/live\",\"fields\":{"
                + "\"bandwidth\":{\"types\":[\"object\"],\"optional\":true,\"source\":\"live\"},"
                + "\"latest\":[\"object\"],"
                + "\"latest.tps\":{\"types\":[\"number\"],\"optional\":true,\"source\":\"live\"},"
                + "\"old\":[\"string\"],"
                + "\"tps\":{\"types\":[\"string\"],\"optional\":true,\"source\":\"live\"}}}").getAsJsonObject();
        JsonObject out = WireShapeRecorder.withLiveFields(recorded, onDisk);
        JsonObject fields = out.getAsJsonObject("fields");
        assertEquals(List.of("bandwidth", "latest", "latest.tps", "tps"), new ArrayList<>(fields.keySet()),
                "live paths join in path order; a non-live path the samples dropped is not kept");
        assertEquals("live", fields.getAsJsonObject("latest.tps").get("source").getAsString());
        assertTrue(fields.get("tps").isJsonArray(), "a path the samples record wins over the live entry");
        assertEquals("/api/live", out.get("route").getAsString());
        assertEquals(recorded, WireShapeRecorder.withLiveFields(recorded, null), "no file on disk, nothing to carry");
    }

    @Test
    void shapeFieldsAreSorted() {
        SortedMap<String, WireShape.Field> f = shape("{\"b\":1,\"a\":2}").fields();
        assertEquals("a", f.firstKey());
    }

    /** R65 T12 (WIRE-07): every POST or PUT route is in writes.json, or in skipped.json with a reason. */
    @Test
    void everyWriteRouteHasARow() throws IOException {
        Path dir = WireShapeRecorder.contractDir();
        assertTrue(Files.exists(dir.resolve("writes.json")), "no writes.json; run with -Dwire.record=true");
        Set<String> written = new TreeSet<>();
        for (JsonElement e : read(dir, "writes.json").getAsJsonArray("writes")) {
            JsonObject row = e.getAsJsonObject();
            String key = row.get("method").getAsString() + " " + row.get("path").getAsString();
            assertTrue(written.add(key), "writes.json lists " + key + " twice");
            assertFalse(row.getAsJsonArray("fields").isEmpty(), key + " has no fields; a route that reads no JSON goes to skipped.json");
            if (row.getAsJsonArray("fields").contains(new com.google.gson.JsonPrimitive("*"))) {
                assertTrue(row.has("reason") && !row.get("reason").getAsString().isBlank(), key + " says * without a reason");
            }
        }
        Set<String> skipped = new TreeSet<>();
        for (JsonElement e : read(dir, "skipped.json").getAsJsonArray("skipped")) {
            JsonObject row = e.getAsJsonObject();
            assertTrue(row.has("route") && row.has("method"), "skipped.json row without a route and a method: " + row);
            if ("GET".equals(row.get("method").getAsString())) {
                assertTrue(row.has("sample") && row.has("status"), "GET row without a sample and a status: " + row);
                continue;
            }
            assertTrue(row.has("reason") && !row.get("reason").getAsString().isBlank(),
                    row.get("method").getAsString() + " " + row.get("route").getAsString() + " is skipped without a reason");
            skipped.add(row.get("method").getAsString() + " " + row.get("route").getAsString());
        }
        Set<String> expected = new TreeSet<>();
        for (JsonElement e : read(dir, "routes.json").getAsJsonArray("routes")) {
            JsonObject route = e.getAsJsonObject();
            for (JsonElement m : route.getAsJsonArray("methods")) {
                if ("POST".equals(m.getAsString()) || "PUT".equals(m.getAsString())) {
                    expected.add(m.getAsString() + " " + route.get("path").getAsString());
                }
            }
        }
        List<String> problems = new ArrayList<>();
        for (String key : expected) {
            if (!written.contains(key) && !skipped.contains(key)) {
                problems.add(key + ": in neither writes.json nor skipped.json");
            }
            if (written.contains(key) && skipped.contains(key)) {
                problems.add(key + ": in both writes.json and skipped.json");
            }
        }
        for (String key : written) {
            if (!expected.contains(key)) {
                problems.add(key + ": in writes.json but not a route");
            }
        }
        for (String key : skipped) {
            if (!expected.contains(key)) {
                problems.add(key + ": in skipped.json but not a route");
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    private static JsonObject read(Path dir, String name) throws IOException {
        return JsonParser.parseString(Files.readString(dir.resolve(name), StandardCharsets.UTF_8)).getAsJsonObject();
    }
}
