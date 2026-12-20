package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.live.RollupSource;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Direct pins for three builders the R65 task 18 split moved without a test of their own (close review, group 15-19
 * minor 7). Each expected value is what the code produced when the test was written; a change here is a change in
 * the ops-cache file.
 */
class CacheBlocksGoldenTest {

    @TempDir
    Path dir;

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static OpsLogTailScanner.ScanResult scan(JsonArray modErrors, List<JsonObject> kube, List<JsonObject> jobs) {
        return new OpsLogTailScanner.ScanResult(Instant.parse("2026-11-01T10:00:00Z"), 0, List.of(), modErrors, kube,
                List.of(), List.of(), jobs, new JsonObject(), new JsonObject(), false);
    }

    // ---- buildRightNowBlock ------------------------------------------------------------------

    @Test
    void rightNowBlockListsEverySignalInOrder() {
        ZonedDateTime now = ZonedDateTime.of(2026, 11, 1, 10, 0, 0, 0, ZoneOffset.UTC);
        JsonObject cache = json("""
                {"lag_issues":{"active_count":2},
                 "log_stale":{"active":true,"gap_minutes":12.4}}""");
        JsonObject pregen = json("""
                {"chunky_active":true,"chunky_detail":"overworld 41%","dh_active":true}""");
        JsonObject kube = json("{\"sample_line\":\"[KubeJS] error in server_scripts/a.js\"}");
        JsonArray modErrors = new JsonArray();
        modErrors.add(json("{\"mod_id\":\"create\"}"));
        modErrors.add(json("{\"mod_id\":\"client_noise\"}"));
        modErrors.add(json("{\"mod_id\":\"jei\"}"));
        List<JsonObject> jobs = List.of(
                json("{\"type\":\"backup_job\",\"detail\":\"world to /bk\"}"),
                json("{\"type\":\"restart_scheduled\"}"),
                json("{\"type\":\"chunky_pregen\",\"detail\":\"covered above\"}"),
                json("{\"type\":\"world_save\",\"detail\":\"\"}"));

        JsonObject block = CacheBlocks.buildRightNowBlock(cache, scan(modErrors, List.of(kube), jobs), pregen, null, now);

        JsonObject expected = json("""
                {"updated_at":"2026-11-01T10:00:00Z",
                 "signals":[
                  {"type":"chunky_pregen","label":"Chunky pregen active","severity":"info","detail":"overworld 41%","tab":"overview"},
                  {"type":"dh_pregen","label":"DH pregen active","severity":"info","tab":"overview"},
                  {"type":"kubejs","label":"KubeJS script error","severity":"warning","detail":"[KubeJS] error in server_scripts/a.js","tab":"mods"},
                  {"type":"mod_errors","label":"2 mod log errors","severity":"warning","tab":"mods"},
                  {"type":"lag","label":"2 active lag incidents","severity":"warning","tab":"issues"},
                  {"type":"backup_job","label":"Backup in progress","severity":"warning","detail":"world to /bk","tab":"backups"},
                  {"type":"restart_scheduled","label":"Restart scheduled","severity":"warning","tab":"activity"},
                  {"type":"world_save","label":"world save","severity":"info","tab":"overview"},
                  {"type":"log_stale","label":"Log output stale","severity":"warning","detail":"12 min since last log write","tab":"issues"}]}""");
        assertEquals(expected, block);
    }

    @Test
    void rightNowBlockPrefersTheCachedModCountAndStaysEmptyWhenQuiet() {
        ZonedDateTime now = ZonedDateTime.of(2026, 11, 1, 10, 0, 0, 0, ZoneOffset.UTC);
        JsonArray modErrors = new JsonArray();
        modErrors.add(json("{\"mod_id\":\"create\"}"));
        JsonObject cache = json("{\"mod_issues\":{\"active_count\":1}}");
        JsonObject one = CacheBlocks.buildRightNowBlock(cache, scan(modErrors, List.of(), List.of()), null, null, now);
        assertEquals(json("""
                {"updated_at":"2026-11-01T10:00:00Z",
                 "signals":[{"type":"mod_errors","label":"1 mod log error","severity":"warning","tab":"mods"}]}"""), one);

        JsonObject quiet = CacheBlocks.buildRightNowBlock(new JsonObject(), scan(null, List.of(), List.of()), null, null, now);
        assertEquals(json("{\"updated_at\":\"2026-11-01T10:00:00Z\",\"signals\":[]}"), quiet);
    }

    // ---- buildScorecardBlock -----------------------------------------------------------------

    private record Rollups(boolean ready, JsonObject s24, JsonObject s7d) implements RollupSource {
        @Override
        public List<JsonObject> rollupsForHours(int hours) {
            return List.of();
        }

        @Override
        public JsonObject rollupSummary(int hours) {
            return hours <= 24 ? s24 : s7d;
        }

        @Override
        public boolean rollupsReady(int hours) {
            return ready;
        }
    }

    @Test
    void scorecardReadsTheSummariesWhenTheRowsAreReady() {
        Path p = dir.resolve("performance-rollups.json");
        MetricsStores.bind(p, new Rollups(true,
                json("{\"sample_minutes\":1380,\"low_tps_minutes\":4,\"mspt_p95\":38.5,\"mspt_jitter_max_24h\":9.1}"),
                json("{\"low_tps_minutes\":19}")));
        try {
            assertEquals(json("""
                    {"sample_minutes_24h":1380,"low_tps_minutes_24h":4,"low_tps_minutes_7d":19,
                     "mspt_p95_24h":38.5,"mspt_jitter_max_24h":9.1}"""), CacheBlocks.buildScorecardBlock(p, null));
            MetricsStores.bind(p, new Rollups(true, new JsonObject(), new JsonObject()));
            assertEquals(json("{\"sample_minutes_24h\":0}"), CacheBlocks.buildScorecardBlock(p, null),
                    "an empty summary is a zero sample count and nothing else");
        } finally {
            MetricsStores.unbind(p);
        }
    }

    @Test
    void scorecardKeepsThePriorNumbersWhenTheRowsAreNotReadyAndMarksPendingWithNone() {
        Path p = dir.resolve("performance-rollups.json");
        MetricsStores.bind(p, new Rollups(false, new JsonObject(), new JsonObject()));
        try {
            JsonObject prior = json("""
                    {"sample_minutes_24h":900,"low_tps_minutes_24h":2,"mspt_p95_24h":31.0,"other":"dropped"}""");
            assertEquals(json("{\"sample_minutes_24h\":900,\"low_tps_minutes_24h\":2,\"mspt_p95_24h\":31.0}"),
                    CacheBlocks.buildScorecardBlock(p, prior));
            JsonObject pending = CacheBlocks.buildScorecardBlock(p, null);
            assertTrue(pending.get("rollups_pending").getAsBoolean(), pending.toString());
            assertEquals(1, pending.size());
        } finally {
            MetricsStores.unbind(p);
        }
    }

    // ---- mergeSilentFails --------------------------------------------------------------------

    @Test
    void silentFailsMergeByKeyKeepFirstSeenDropOldRowsAndSortNewestFirst() {
        long now = Instant.now().getEpochSecond();
        long old = now - 8L * 86400L;
        long recent = now - 3600L;
        JsonObject cache = new JsonObject();
        JsonObject block = new JsonObject();
        JsonArray entries = new JsonArray();
        entries.add(json("{\"kind\":\"mixin\",\"path\":\"a.json\",\"line\":4,\"first_seen\":\"F1\",\"first_seen_epoch\":"
                + recent + ",\"last_seen_epoch\":" + recent + "}"));
        entries.add(json("{\"kind\":\"datapack\",\"path\":\"gone.json\",\"last_seen_epoch\":" + old + "}"));
        entries.add(json("{\"kind\":\"kept\",\"path\":\"b.json\",\"last_seen_epoch\":" + (recent - 100) + "}"));
        block.add("entries", entries);
        cache.add("silent_fails", block);

        JsonObject same = json("{\"kind\":\"mixin\",\"path\":\"a.json\",\"line\":4}");
        JsonObject fresh = json("{\"kind\":\"recipe\",\"sample_line\":\"bad recipe\"}");
        JsonArray merged = ModWriters.mergeSilentFails(cache, Arrays.asList(same, null, fresh));

        assertEquals(3, merged.size(), "the old row is dropped and null input is skipped: " + merged);
        // the two rows seen now sort ahead of the row last seen 100 s before the recent one
        assertEquals("kept|b.json", merged.get(2).getAsJsonObject().get("key").getAsString());
        JsonObject a = merged.get(0).getAsJsonObject();
        JsonObject b = merged.get(1).getAsJsonObject();
        JsonObject mixin = a.get("key").getAsString().startsWith("mixin") ? a : b;
        JsonObject recipe = mixin == a ? b : a;
        assertEquals("mixin|a.json:4", mixin.get("key").getAsString());
        assertEquals("F1", mixin.get("first_seen").getAsString(), "first_seen survives a repeat");
        assertEquals(recent, mixin.get("first_seen_epoch").getAsLong());
        assertTrue(mixin.get("last_seen_epoch").getAsLong() >= now, "last_seen moves to now");
        assertTrue(recipe.get("key").getAsString().startsWith("recipe|"), recipe.toString());
        assertEquals(recipe.get("first_seen_epoch").getAsLong(), recipe.get("last_seen_epoch").getAsLong(),
                "a new row is first and last seen now");
    }

    @Test
    void silentFailsMergeCapsAtOneHundredRows() {
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < 130; i++) {
            rows.add(json("{\"kind\":\"k\",\"path\":\"p" + i + "\"}"));
        }
        assertEquals(100, ModWriters.mergeSilentFails(new JsonObject(), rows).size());
        assertEquals(0, ModWriters.mergeSilentFails(new JsonObject(), null).size());
    }

    // MN1 B1 item 2: a grouped row keeps the biggest count seen and merges its example ids (3 at most).
    private static JsonObject cacheWith(JsonObject... rows) {
        JsonObject cache = new JsonObject();
        JsonObject block = new JsonObject();
        JsonArray entries = new JsonArray();
        for (JsonObject r : rows) {
            entries.add(r);
        }
        block.add("entries", entries);
        cache.add("silent_fails", block);
        return cache;
    }

    private static List<String> examples(JsonObject row) {
        List<String> out = new ArrayList<>();
        row.getAsJsonArray("examples").forEach(e -> out.add(e.getAsString()));
        return out;
    }

    @Test
    void groupedRowKeepsMaxCountAndMergesExamples() {
        long now = Instant.now().getEpochSecond();
        JsonObject first = json("{\"kind\":\"grp\",\"key\":\"grp\",\"count\":5,\"examples\":[\"a\",\"b\"],"
                + "\"last_seen_epoch\":" + now + "}");
        JsonObject smaller = json("{\"kind\":\"grp\",\"key\":\"grp\",\"count\":2,\"examples\":[\"b\",\"c\",\"d\"]}");
        JsonObject row = ModWriters.mergeSilentFails(cacheWith(first), List.of(smaller)).get(0).getAsJsonObject();
        assertEquals(5, row.get("count").getAsInt(), "the smaller later pass does not shrink the count");
        assertEquals(List.of("a", "b", "c"), examples(row), "ids merge, no repeats, 3 at most");
        JsonObject bigger = json("{\"kind\":\"grp\",\"key\":\"grp\",\"count\":9,\"examples\":[\"z\"]}");
        JsonObject row2 = ModWriters.mergeSilentFails(cacheWith(first), List.of(bigger)).get(0).getAsJsonObject();
        assertEquals(9, row2.get("count").getAsInt());
        assertEquals(List.of("a", "b", "z"), examples(row2));
    }

    // MN1 B1 fix round 1: a cached row with no examples still gets the 3-id cap from a longer incoming list.
    @Test
    void groupedRowWithoutCachedExamplesIsStillCapped() {
        long now = Instant.now().getEpochSecond();
        JsonObject first = json("{\"kind\":\"grp\",\"key\":\"grp\",\"count\":1,\"last_seen_epoch\":" + now + "}");
        JsonObject wide = json("{\"kind\":\"grp\",\"key\":\"grp\",\"count\":1,\"examples\":[\"a\",\"b\",\"c\",\"d\",\"e\"]}");
        JsonObject row = ModWriters.mergeSilentFails(cacheWith(first), List.of(wide)).get(0).getAsJsonObject();
        assertEquals(List.of("a", "b", "c"), examples(row));
    }

    // MN1 B1 item 3: a full scan reads a log that is already written. It must not renew a row it saw before.
    @Test
    void fullScanDoesNotRestampAKnownRow() {
        long old = Instant.now().getEpochSecond() - 3600;
        JsonObject known = json("{\"kind\":\"mixin\",\"path\":\"a.json\",\"first_seen_epoch\":" + old
                + ",\"last_seen_epoch\":" + old + ",\"last_seen\":\"L0\"}");
        JsonObject again = json("{\"kind\":\"mixin\",\"path\":\"a.json\"}");
        JsonObject row = ModWriters.mergeSilentFails(cacheWith(known), List.of(again), true).get(0).getAsJsonObject();
        assertEquals(old, row.get("last_seen_epoch").getAsLong());
        assertEquals("L0", row.get("last_seen").getAsString());
        JsonObject tail = ModWriters.mergeSilentFails(cacheWith(known), List.of(again)).get(0).getAsJsonObject();
        assertTrue(tail.get("last_seen_epoch").getAsLong() > old, "the live tail still renews a row");
    }

    @Test
    void fullScanRowsDoNotEvictOlderRowsOverTheCap() {
        long now = Instant.now().getEpochSecond();
        JsonObject[] held = new JsonObject[100];
        for (int i = 0; i < 100; i++) {
            held[i] = json("{\"kind\":\"k\",\"path\":\"old" + i + "\",\"last_seen_epoch\":" + (now - 1000 - i) + "}");
        }
        List<JsonObject> scan = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            scan.add(json("{\"kind\":\"k\",\"path\":\"scan" + i + "\"}"));
        }
        JsonArray merged = ModWriters.mergeSilentFails(cacheWith(held), scan, true);
        assertEquals(100, merged.size());
        for (var e : merged) {
            assertTrue(e.getAsJsonObject().get("key").getAsString().startsWith("k|old"), e.toString());
        }
        JsonArray roomy = ModWriters.mergeSilentFails(cacheWith(held[0], held[1]), scan, true);
        assertEquals(7, roomy.size(), "with room left the scan rows come in");
    }
}
