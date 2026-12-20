package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilder;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Pins the sentences of SparkRecommendationBuilder (the capture, tick, timeline, entity, host and config
 * findings) byte for byte. Written against the Java literals first, then kept unchanged when the words moved
 * to rulebook/text/spark.yaml.
 */
class SparkRecommendationBuilderTextTest {

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    private static JsonObject profile(String json) {
        JsonObject p = JsonParser.parseString(json).getAsJsonObject();
        SparkRecommendationBuilder.enrich(p, limits());
        return p;
    }

    private static JsonObject byId(JsonObject profile, String array, String id) {
        for (JsonElement e : profile.getAsJsonArray(array)) {
            JsonObject o = e.getAsJsonObject();
            if (o.has("id") && id.equals(o.get("id").getAsString())) {
                return o;
            }
        }
        return null;
    }

    private static List<String> strings(JsonObject o, String key) {
        List<String> out = new ArrayList<>();
        JsonArray a = o.getAsJsonArray(key);
        for (JsonElement e : a) {
            out.add(e.getAsString());
        }
        return out;
    }

    private static void finding(JsonObject p, String id, String title, String detail, String... limitations) {
        JsonObject f = byId(p, "key_findings", id);
        assertNotNull(f, "missing finding " + id + " in " + p.getAsJsonArray("key_findings"));
        assertEquals(title, f.get("title").getAsString(), id + " title");
        assertEquals(detail, f.get("detail").getAsString(), id + " detail");
        assertEquals(List.of(limitations), strings(f, "limitations"), id + " limitations");
    }

    // ------------------------------------------------------------------ capture mode, tick, players, repeat

    @Test
    void allocationCaptureModeAndRepeat() {
        JsonObject p = profile("{\"mode\":\"allocation\"}");
        finding(p, "spark.capture.mode",
                "Memory allocation profile",
                "Percentages show where memory was allocated during the capture — not how long each tick took.",
                "A profile only covers the time window that was recorded.");
        JsonObject r = byId(p, "recommendations", "spark.capture.repeat");
        assertNotNull(r);
        assertEquals("Also take a normal CPU-time profile", r.get("title").getAsString());
        assertEquals("A normal CPU-time profile shows tick lag that a memory-allocation profile cannot.",
                r.get("detail").getAsString());
        assertEquals("Useful as a follow-up after a concrete change — not the first move when the profile already points somewhere.",
                r.get("why").getAsString());
        assertEquals(List.of("Compare captures only when player activity and server setup are similar."),
                strings(r, "limitations"));
        assertEquals(List.of(
                "/spark profiler start",
                "Wait 2 to 3 minutes while the lag is happening. If you use --only-ticks-over 100 for single spikes, 60 seconds is enough.",
                "/spark profiler stop --save-to-file"), strings(r, "reversible_actions"));
    }

    @Test
    void executionCaptureModeHealthyTickPlayersAndRepeat() {
        JsonObject p = profile("{\"mode\":\"execution\",\"context\":{\"tps_1m\":19.9,\"mspt_p95_1m\":30.0,\"players\":2}}");
        finding(p, "spark.capture.mode",
                "CPU time profile",
                "Percentages show how often Spark saw each piece of code on the main Server thread during the capture — not every millisecond of the whole machine.",
                "A profile only covers the time window that was recorded.");
        JsonObject tick = byId(p, "key_findings", "spark.tick.health");
        assertNotNull(tick);
        assertEquals("info", tick.get("severity").getAsString());
        assertEquals("Tick speed looked healthy during the capture", tick.get("title").getAsString());
        assertEquals(List.of("These numbers describe the capture window. They do not name a single cause."),
                strings(tick, "limitations"));
        finding(p, "spark.context.players",
                "Players online during the capture",
                "2 players were online when these stats were collected.",
                "Player count alone does not say where they were or what they were doing.");
        JsonObject r = byId(p, "recommendations", "spark.capture.repeat");
        assertNotNull(r);
        assertEquals("Profile again under the same kind of play", r.get("title").getAsString());
        assertEquals("After one focused change, run another capture under the same kind of load to see if the same signals remain.",
                r.get("detail").getAsString());
    }

    @Test
    void tickHealthTitles() {
        JsonObject warn = profile("{\"mode\":\"execution\",\"context\":{\"tps_1m\":16.5,\"mspt_p95_1m\":50.0}}");
        assertEquals("Your server was lagging",
                byId(warn, "key_findings", "spark.tick.health").get("title").getAsString());
        JsonObject critical = profile("{\"mode\":\"execution\",\"context\":{\"tps_1m\":10.0,\"mspt_p95_1m\":50.0}}");
        assertEquals("Your server was running slow",
                byId(critical, "key_findings", "spark.tick.health").get("title").getAsString());
    }

    @Test
    void tickHealthTitlesOnAClientCaptureSayGameClient() {
        JsonObject warn = profile("{\"mode\":\"execution\",\"platform\":{\"type\":\"client\"},\"context\":{\"tps_1m\":16.5,\"mspt_p95_1m\":50.0}}");
        assertEquals("This game client was stuttering",
                byId(warn, "key_findings", "spark.tick.health").get("title").getAsString());
        JsonObject critical = profile("{\"mode\":\"execution\",\"platform\":{\"type\":\"client\"},\"context\":{\"tps_1m\":10.0,\"mspt_p95_1m\":50.0}}");
        assertEquals("This game client was running very slowly",
                byId(critical, "key_findings", "spark.tick.health").get("title").getAsString());
        JsonObject server = profile("{\"mode\":\"execution\",\"platform\":{\"type\":\"server\"},\"context\":{\"tps_1m\":16.5,\"mspt_p95_1m\":50.0}}");
        assertEquals("Your server was lagging",
                byId(server, "key_findings", "spark.tick.health").get("title").getAsString());
    }

        // ------------------------------------------------------------------ capture quality

    @Test
    void captureQuality() {
        JsonObject p = profile("""
                {"mode":"execution","fresh":false,
                 "context":{"tps_1m":19.0},
                 "window":{"duration_sec":12.34},
                 "capture":{"profiler_settings":{"tick_length_threshold":100,"included_ticks":3}}}
                """);
        finding(p, "spark.quality.short-capture",
                "This profile was very short",
                "The profiler only ran for 12.3 seconds.",
                "Short captures can miss the real lag pattern or over-focus on one brief spike.");
        finding(p, "spark.quality.stale-capture",
                "This profile is old",
                "Treat it as history. Capture again before trusting a fix.",
                "Mods, settings, players, and hardware may have changed since then.");
        finding(p, "spark.quality.tick-filtered",
                "This capture only includes slow ticks",
                "The percentages are for those slow ticks — not normal smooth play.",
                "Useful for explaining spikes, but not a normal-load baseline.");
    }

    // ------------------------------------------------------------------ timeline

    @Test
    void timelineSustainedAndAligned() {
        JsonObject p = profile("""
                {"mode":"execution","context":{"target_tps":20,"target_mspt":50},
                 "timeline":[
                  {"tps":19.8,"mspt_max":42,"entities":1000,"chunks":2000},
                  {"tps":10,"mspt_max":140,"entities":1100,"chunks":2100},
                  {"tps":10,"mspt_max":150,"entities":1500,"chunks":2600},
                  {"tps":19.9,"mspt_max":30,"entities":1000,"chunks":2000},
                  {"tps":19.9,"mspt_max":30,"entities":1000,"chunks":2000}
                 ]}
                """);
        finding(p, "spark.timeline.isolated-lag",
                "Lag only showed up in part of the capture",
                "2 of 5 one-minute slices missed the target tick speed.",
                "One-minute slices can hide shorter spikes inside that minute.");
        finding(p, "spark.timeline.entities-aligned",
                "Loaded entities peaked in the slowest minute",
                "Minute 3 had 1500 entities and a worst tick of 150.0 ms.",
                "Happening at the same time is a clue — not proof this made the server lag.");
        finding(p, "spark.timeline.chunks-aligned",
                "Loaded chunks peaked in the slowest minute",
                "Minute 3 had 2600 chunks and a worst tick of 150.0 ms.",
                "Happening at the same time is a clue — not proof this made the server lag.");
        JsonObject sustained = profile("""
                {"mode":"execution","context":{"target_tps":20,"target_mspt":50},
                 "timeline":[
                  {"tps":10,"mspt_max":140},
                  {"tps":10,"mspt_max":150},
                  {"tps":19.9,"mspt_max":30}
                 ]}
                """);
        finding(sustained, "spark.timeline.sustained-lag",
                "Lag lasted through most of the capture",
                "2 of 3 one-minute slices missed the target tick speed.",
                "One-minute slices can hide shorter spikes inside that minute.");
    }

    @Test
    void timelineIsolated() {
        JsonObject p = profile("""
                {"mode":"execution","context":{"target_tps":20,"target_mspt":50},
                 "timeline":[
                  {"tps":19.8,"mspt_max":42,"entities":1000,"chunks":2000},
                  {"tps":10,"mspt_max":140,"entities":1100,"chunks":2100}
                 ]}
                """);
        finding(p, "spark.timeline.isolated-lag",
                "Lag only showed up in part of the capture",
                "1 of 2 one-minute slices missed the target tick speed.",
                "One-minute slices can hide shorter spikes inside that minute.");
    }

    // ------------------------------------------------------------------ jvm waits, unknown attribution

    @Test
    void idleShareAndUnresolvedAttribution() {
        JsonObject p = profile("""
                {"mode":"execution","context":{"tps_1m":19.0},
                 "source_rollups":[
                  {"mod_id":"jvm","own_pct":55.0,"pct":55.0}
                 ]}
                """);
        finding(p, "spark.capacity.idle-share",
                "The server thread had spare time",
                "About 55.0% of the server thread's time was spent waiting.",
                "That is spare room, not a fault. The server was waiting for the next tick.");
        p = profile("""
                {"mode":"execution","context":{"tps_1m":19.0},
                 "source_rollups":[
                  {"mod_id":"jvm","own_pct":10.0,"pct":10.0},
                  {"mod_id":"unknown","own_pct":38.0,"pct":38.0},
                  {"mod_id":"native","own_pct":4.0,"pct":4.0}
                 ]}
                """);
        finding(p, "spark.attribution.unresolved",
                "A big chunk of time couldn’t be tied to a clear mod",
                "About 42.0% of measured time was labeled unknown or native (JVM/native code or missing mod mapping).",
                "Unknown/native can mean JVM code, physics natives, or missing class→mod mapping.",
                "Don’t invent a mod name from a package prefix.");
    }

    // ------------------------------------------------------------------ entity composition

    private static final String LIMIT_COUNTS = "These are counts of what is loaded — not proof they made the server lag.";
    private static final String LIMIT_SUSPECTS = "Worth checking in-world first — common lag suspects, not a proven tick cost.";

    private static JsonObject composition(String compositionJson) {
        return profile("{\"mode\":\"execution\",\"context\":{\"tps_1m\":18.0,\"mspt_p95_1m\":55.0,\"world_entities\":2000,"
                + "\"entity_composition\":" + compositionJson + "}}");
    }

    @Test
    void compositionCustomDominates() {
        finding(composition("""
                {"total_entities":1500,"dominant_custom_id":"custom:blob","dominant_custom_count":300,
                 "dominant_custom_share_pct":20.0,"marker_share_pct":5.0,"xp_items_share_pct":10.0,"glue_share_pct":3.0,
                 "automation_share_pct":10.0}"""),
                "spark.entity.composition",
                "One custom entity type dominates the loaded crowd",
                "Of 1500 loaded entities, blob is about 20% (300). Markers ~5%, XP+items ~10%, glue ~3%.",
                LIMIT_COUNTS, LIMIT_SUSPECTS);
    }

    @Test
    void compositionMarkers() {
        finding(composition("""
                {"total_entities":1500,"markers":450,"marker_share_pct":30.0,"xp_items_share_pct":10.0,
                 "dominant_custom_id":"custom:blob","dominant_custom_count":10,"dominant_custom_share_pct":2.0}"""),
                "spark.entity.composition",
                "Many marker entities are loaded",
                "Of 1500 loaded entities: about 30% are minecraft:marker (450). Custom crowd leader: blob.",
                LIMIT_COUNTS, LIMIT_SUSPECTS);
        finding(composition("""
                {"total_entities":1500,"markers":450,"marker_share_pct":30.0,"xp_items_share_pct":10.0}"""),
                "spark.entity.composition",
                "Many marker entities are loaded",
                "Of 1500 loaded entities: about 30% are minecraft:marker (450). Custom crowd leader: none.",
                LIMIT_COUNTS, LIMIT_SUSPECTS);
    }

    @Test
    void compositionXpItemsAndGlue() {
        finding(composition("""
                {"total_entities":1000,"xp_items_share_pct":50.0,"glue_share_pct":10.0,"automation_share_pct":60.0,
                 "dominant_custom_id":"custom:blob","dominant_custom_count":120,"dominant_custom_share_pct":12.0}"""),
                "spark.entity.composition",
                "Lots of XP, dropped items, or glue entities",
                "Of 1000 loaded entities: about 50% XP+items, 10% glue-style entities (e.g. Create glue), 60% XP+items+glue combined; top custom is blob (~12%).",
                LIMIT_COUNTS, LIMIT_SUSPECTS);
        finding(composition("""
                {"total_entities":1000,"xp_items_share_pct":50.0,"glue_share_pct":10.0,"automation_share_pct":60.0}"""),
                "spark.entity.composition",
                "Lots of XP, dropped items, or glue entities",
                "Of 1000 loaded entities: about 50% XP+items, 10% glue-style entities (e.g. Create glue), 60% XP+items+glue combined.",
                LIMIT_COUNTS, LIMIT_SUSPECTS);
    }

    @Test
    void compositionGlueOnly() {
        finding(composition("""
                {"total_entities":1200,"xp_items_share_pct":10.0,"glue_share_pct":20.0,"automation_share_pct":30.0}"""),
                "spark.entity.composition",
                "More Create glue-style entities than usual",
                "Of 1200 loaded entities: about 10% XP+items, 20% glue-style entities (e.g. Create glue), 30% XP+items+glue combined.",
                LIMIT_COUNTS, LIMIT_SUSPECTS);
    }

    // ------------------------------------------------------------------ concentration and hotspots

    private static final String LIMIT_CONC = "This helps you know where to look — it does not prove those chunks made the server lag.";
    private static final String LIMIT_HOT = "A crowded chunk is a clue to check in-world — not proof it made the server lag.";

    @Test
    void concentration() {
        finding(profile("""
                {"mode":"execution","context":{"tps_1m":18.0,"mspt_p95_1m":55.0,"world_entities":2000,
                 "entity_concentration":{"chunks_with_entities":537,"top_n_share_pct":{"20":45.7}}}}"""),
                "spark.entity.concentration",
                "Most entities are packed into a few chunks",
                "The top 20 busy chunks hold 46% of loaded entities (across 537 chunks that have any).",
                LIMIT_CONC);
        finding(profile("""
                {"mode":"execution","verdict":{"grade":"healthy"},
                 "context":{"tps_1m":20.0,"mspt_p95_1m":8.0,"mspt_mean_1m":5.0,"players":0,"world_entities":2000,
                 "entity_concentration":{"chunks_with_entities":537,"top_n_share_pct":{"20":45.7}}}}"""),
                "spark.entity.concentration",
                "Entities are packed into a few chunks (tick speed still looked fine)",
                "The top 20 busy chunks hold 46% of loaded entities (across 537 chunks that have any). Tick speed looked healthy with nobody online — useful map context, not an urgent lag alarm.",
                LIMIT_CONC);
    }

    private static JsonObject hotspot(String hotspotJson) {
        return profile("{\"mode\":\"execution\",\"context\":{\"tps_1m\":18.0,\"mspt_p95_1m\":55.0,\"world_entities\":2000,"
                + "\"entity_hotspots\":[" + hotspotJson + "]}}");
    }

    private static void rec(JsonObject p, String title, String detail, List<String> steps) {
        JsonObject r = byId(p, "recommendations", "spark.inspect.entity-hotspots");
        assertNotNull(r, "missing hotspot rec");
        assertEquals(title, r.get("title").getAsString());
        assertEquals(detail, r.get("detail").getAsString());
        assertEquals("This capture’s busiest chunk is a concrete place to look — clearer than guessing from mod percentages alone.",
                r.get("why").getAsString());
        assertEquals(List.of("Clearing entities without fixing what makes them will not prove a lasting fix."),
                strings(r, "limitations"));
        assertEquals(steps, strings(r, "reversible_actions"));
    }

    @Test
    void hotspotCrowdedChunkAndInspectRecommendation() {
        JsonObject p = hotspot("""
                {"dimension":"overworld","chunk_x":10,"chunk_z":20,"block_x_min":160,"block_z_min":320,
                 "total_entities":150,"top_type":"create:super_glue","top_count":140}""");
        finding(p, "spark.entity.hotspots", "Crowded chunk found",
                "overworld chunk 10,20 has 150 entities (mostly create:super_glue).", LIMIT_HOT);
        rec(p, "Inspect Overworld chunk 10, 20 first",
                "overworld chunk 10,20 has 150 entities (mostly create:super_glue). Visit that spot in-game before changing global limits.",
                List.of("Go near blocks ~160, ~320 in Overworld",
                        "Note what is producing the Create glue (farm, hopper line, machine, leftover pile)",
                        "Fix or pause that one setup, then profile again with a similar player count"));
    }

    @Test
    void hotspotWithoutBlocksOrChunk() {
        JsonObject p = hotspot("""
                {"dimension":"the_nether","chunk_x":3,"chunk_z":-4,"total_entities":150,"top_type":"minecraft:item","top_count":140}""");
        rec(p, "Inspect Nether chunk 3, -4 first",
                "the_nether chunk 3,-4 has 150 entities (mostly minecraft:item). Visit that spot in-game before changing global limits.",
                List.of("Open Nether and stand near chunk 3, -4",
                        "Note what is producing the dropped items (farm, hopper line, machine, leftover pile)",
                        "Fix or pause that one setup, then profile again with a similar player count"));
        JsonObject q = hotspot("{\"total_entities\":150,\"top_count\":140}");
        finding(q, "spark.entity.hotspots", "Crowded chunk found",
                "world chunk 0,0 has 150 entities (mostly unknown).", LIMIT_HOT);
        rec(q, "Go check the busiest chunks",
                "world chunk 0,0 has 150 entities (mostly unknown). Visit that spot in-game before changing global limits.",
                List.of("Note what is producing the entities (farm, hopper line, machine, leftover pile)",
                        "Fix or pause that one setup, then profile again with a similar player count"));
    }

    @Test
    void hotspotMarkers() {
        JsonObject p = hotspot("""
                {"dimension":"overworld","chunk_x":1,"chunk_z":2,"total_entities":150,"top_type":"minecraft:marker","top_count":140}""");
        finding(p, "spark.entity.hotspots", "Crowded chunk of marker entities",
                "overworld chunk 1,2 has 150 entities (mostly minecraft:marker).", LIMIT_HOT);
        JsonObject quiet = profile("""
                {"mode":"execution","verdict":{"grade":"healthy"},
                 "context":{"tps_1m":20.0,"mspt_p95_1m":8.0,"mspt_mean_1m":5.0,"players":0,"world_entities":2000,
                 "entity_hotspots":[{"dimension":"overworld","chunk_x":1,"chunk_z":2,"total_entities":150,
                  "top_type":"minecraft:marker","top_count":140}]}}""");
        finding(quiet, "spark.entity.hotspots", "Marker-heavy chunk (server still looked healthy)",
                "overworld chunk 1,2 has 150 entities (mostly markers). Useful later if lag appears — not a primary next step while TPS looks fine with nobody online.",
                LIMIT_HOT);
    }

    @Test
    void hotspotBlankDimensionAndMarkerLabel() {
        JsonObject p = hotspot("""
                {"dimension":"","chunk_x":1,"chunk_z":2,"total_entities":150,"top_type":"minecraft:marker","top_count":140}""");
        JsonObject r = byId(p, "recommendations", "spark.inspect.entity-hotspots");
        assertNotNull(r, "missing hotspot rec");
        assertEquals("Inspect world chunk 1, 2 first", r.get("title").getAsString());
        assertEquals(List.of("Open world and stand near chunk 1, 2",
                        "Note what is producing the markers (farm, hopper line, machine, leftover pile)",
                        "Fix or pause that one setup, then profile again with a similar player count"),
                strings(r, "reversible_actions"));
    }

    @Test
    void hotspotDistantAndUnattended() {
        JsonObject p = profile("""
                {"mode":"execution","context":{"tps_1m":18.0,"mspt_p95_1m":55.0,
                 "entity_hotspots":[
                  {"dimension":"overworld","chunk_x":1,"chunk_z":2,"total_entities":150,"top_type":"minecraft:item",
                   "top_count":140,"nearest_player_chunk_distance":50,"same_dimension_players":2},
                  {"dimension":"the_nether","chunk_x":5,"chunk_z":6,"total_entities":90,"top_type":"minecraft:item",
                   "top_count":80,"same_dimension_players":0},
                  {"dimension":"the_end","chunk_x":7,"chunk_z":8,"total_entities":90,"top_type":"minecraft:item",
                   "top_count":80,"same_dimension_players":0}
                 ]}}""");
        finding(p, "spark.entity.distant-hotspots", "Busy chunks were far from online players",
                "1 busy chunks were at least 32 chunks away from the nearest player in that world (farthest 50).",
                "This can mean chunk loaders or leftover loaded areas — the profile cannot prove which.",
                "The profile has no chunk-ticket list, so force-loading is not proven.");
        finding(p, "spark.entity.unattended-hotspots", "Busy chunks with nobody in that world",
                "2 busy chunks were in worlds with no located players (the_nether, the_end).",
                "No one online there can mean chunk loaders or leftover loaded farms — not proven from this profile alone.",
                "The profile has no chunk-ticket list, so force-loading is not proven.");
        JsonObject q = profile("""
                {"mode":"execution","context":{"tps_1m":18.0,"mspt_p95_1m":55.0,
                 "entity_hotspots":[
                  {"chunk_x":1,"chunk_z":2,"total_entities":90,"top_type":"minecraft:item","top_count":80,
                   "same_dimension_players":0}
                 ]}}""");
        finding(q, "spark.entity.unattended-hotspots", "Busy chunks with nobody in that world",
                "1 busy chunks were in worlds with no located players.",
                "No one online there can mean chunk loaders or leftover loaded farms — not proven from this profile alone.",
                "The profile has no chunk-ticket list, so force-loading is not proven.");
    }

    // ------------------------------------------------------------------ create, datapacks

    @Test
    void createPresence() {
        finding(profile("""
                {"mode":"execution","context":{"tps_1m":19.0},
                 "source_rollups":[{"mod_id":"create","own_pct":5.0,"pct":5.0}]}"""),
                "spark.create.present",
                "Create showed up in the sample stacks",
                "Create accounted for about 5.0% of measured Server-thread time — visible in stacks, below the share that counts as large.",
                "Presence is not proof Create caused lag; check World composition and call stacks if machines look busy.");
    }

    @Test
    void datapacks() {
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            rows.append(i == 0 ? "" : ",").append("{\"id\":\"pack").append(i).append("\",\"source\":\"world\"}");
        }
        finding(profile("{\"mode\":\"execution\",\"context\":{\"tps_1m\":19.0,\"datapacks\":[" + rows + "]}}"),
                "spark.context.datapacks",
                "Many datapacks were loaded",
                "8 datapacks appear in this capture (8 marked world/unknown source). Worldgen and custom packs can change what loads — not a proven tick cost by themselves.",
                "Datapack names are metadata from Spark — disable or compare packs only with a before/after profile.");
    }

    // ------------------------------------------------------------------ host: cpu, swap, gc

    @Test
    void cpuPressureBothTitles() {
        finding(profile("{\"mode\":\"execution\",\"system\":{\"cpu\":{\"process_1m\":85,\"system_1m\":95}}}"),
                "spark.system.cpu-pressure",
                "CPU use was high during the capture",
                "Minecraft process CPU 85%; whole-machine CPU 95%.",
                "This does not say which other program or core was busy.");
        finding(profile("{\"mode\":\"execution\",\"system\":{\"cpu\":{\"process_1m\":60,\"system_1m\":95}}}"),
                "spark.system.cpu-pressure",
                "The host machine used more CPU than the Minecraft process",
                "Minecraft process CPU 60%; whole-machine CPU 95%.",
                "This does not say which other program or core was busy.");
    }

    @Test
    void tickVersusCpu() {
        finding(profile("""
                {"mode":"execution","context":{"tps_1m":10.0,"mspt_p95_1m":120.0},
                 "system":{"cpu":{"process_1m":25.2,"system_1m":25.2}}}"""),
                "spark.system.tick-vs-cpu",
                "Lag with only moderate CPU use",
                "Process CPU was about 25% while ticks looked bad. Minecraft’s tick mostly runs on one thread, so low total CPU does not mean that thread had spare room.",
                "Moderate total CPU does not mean the tick thread was free.",
                "This pattern does not name which mod or farm is responsible.");
    }

    @Test
    void swapPressureAndRecommendation() {
        JsonObject p = profile("""
                {"mode":"execution","system":{"memory":{"swap_used_gb":44.66,"swap_total_gb":98.81}}}""");
        finding(p, "spark.system.swap-pressure",
                "The host was using some swap",
                "Swap used 44.66 GiB of 98.81 GiB. A small amount is common on an idle host. If the host is actively swapping to disk, the whole machine can hitch for hundreds of ms.",
                "Other programs on the host can own that swap too.",
                "One snapshot cannot prove swap was thrashing during the worst tick.");
        JsonObject r = byId(p, "recommendations", "spark.host.check-swap");
        assertNotNull(r);
        assertEquals("Check free RAM and whether the machine is swapping", r.get("title").getAsString());
        assertEquals("Host swap was about 44.7 GiB during this capture. Confirm free memory and active swap before raising Minecraft’s max heap.",
                r.get("detail").getAsString());
        assertEquals("If the host is actively swapping, the whole machine can hitch even when Spark points at mods or entities.",
                r.get("why").getAsString());
        assertEquals(List.of("Don’t assume Minecraft alone filled the host’s swap."), strings(r, "limitations"));
        assertEquals(List.of(
                "On Linux run vmstat 1 10 and look at the si and so columns. If they stay above 0 the machine is swapping now. On Windows, check Resource Monitor, Memory tab, for hard faults.",
                "Find other memory-heavy programs before raising Xmx",
                "Leave room for the OS and other services"), strings(r, "reversible_actions"));
        finding(profile("{\"mode\":\"execution\",\"system\":{\"memory\":{\"swap_used_gb\":9}}}"),
                "spark.system.swap-pressure",
                "The host was using some swap",
                "Swap used 9.00 GiB. A small amount is common on an idle host. If the host is actively swapping to disk, the whole machine can hitch for hundreds of ms.",
                "Other programs on the host can own that swap too.",
                "One snapshot cannot prove swap was thrashing during the worst tick.");
    }

    @Test
    void gcContext() {
        finding(profile("{\"mode\":\"execution\",\"system\":{\"gc\":{\"total_collections\":12}}}"),
                "spark.system.gc-context",
                "Garbage collection was active",
                "For context: about 12 GC collections were reported in the capture metadata. This is background, not a problem on its own.",
                "Collection count is not pause length — check average pause time if lag feels hitchy.");
    }

    // ------------------------------------------------------------------ config context

    @Test
    void configContext() {
        JsonObject p = profile("""
                {"mode":"execution",
                 "capture":{"selected_server_properties":{"view-distance":20,"simulation-distance":12,
                  "player-idle-timeout":0,"entity-broadcast-range-percentage":100,
                  "max-chained-neighbor-updates":2000000}},
                 "context":{"gamerules":{"spectatorsGenerateChunks":{"default":"true"}}}}""");
        finding(p, "spark.context.distance-settings",
                "View or simulation distance is set high",
                "These settings can add load. Try lowering one of them for a test — not a proven cause by itself.",
                "Distance alone does not prove chunk loading was the lag.");
        finding(p, "spark.context.idle-timeout",
                "AFK players are never kicked for idle",
                "For context: player-idle-timeout=0 lets AFK players keep areas loaded forever. This is background, not a problem on its own.",
                "That’s an ops choice — farm fail-safes matter more than the timeout alone.");
        finding(p, "spark.context.entity-broadcast",
                "Full entity tracking range with high view distance",
                "entity-broadcast-range-percentage=100 with view-distance=20 can make dense entity areas cost more to track for players.",
                "Tracking cost is a secondary clue — not primary proof of tick lag.");
        finding(p, "spark.context.chained-neighbor-updates",
                "Neighbor-update chain limit is very high",
                "max-chained-neighbor-updates=2000000 is outside the usual range (the default is 1000000), so long chains of block updates are allowed.",
                "This is a spike-risk setting — not proof of the worst tick in this capture.");
        finding(p, "spark.context.spectators-generate-chunks",
                "Spectators can generate new chunks",
                "For context: spectatorsGenerateChunks is on, so flying in spectator mode can generate terrain and add load. This is background, not a problem on its own.",
                "This is an occasional spike risk — not enough alone to explain long low TPS.");
    }

    // ------------------------------------------------------------------ 12b: tick summary, source and config advice, log merge

    private static void tickDetail(String contextJson, String expected) {
        JsonObject p = profile("{\"mode\":\"execution\",\"context\":" + contextJson + "}");
        assertEquals(expected, byId(p, "key_findings", "spark.tick.health").get("detail").getAsString());
    }

    @Test
    void tickSummaryParts() {
        tickDetail("{\"tps_1m\":10.0,\"mspt_mean_1m\":30.0,\"mspt_p95_1m\":50.0,\"mspt_max_1m\":80.0,\"mspt_max_5m\":1500.0}",
                "About 10.0 TPS (about half speed); typical tick ~30 ms; slow ticks (p95) ~50 ms; worst tick ~80 ms (1 min); worst recent hitch ~1.5 s (5 min).");
        tickDetail("{\"tps_1m\":15.0,\"mspt_max_5m\":300.0}",
                "About 15.0 TPS (noticeably slow); worst recent tick ~300 ms (5 min).");
        tickDetail("{\"tps_1m\":19.0}", "About 19.0 TPS.");
        tickDetail("{\"mspt_p95_1m\":42.4}", "slow ticks (p95) ~42 ms.");
    }

    @Test
    void tickSummaryEmpty() throws Exception {
        java.lang.reflect.Method m = SparkRecommendationBuilder.class.getDeclaredMethod("plainTickSummary",
                Double.class, Double.class, Double.class, Double.class, Double.class, SparkCuts.class);
        m.setAccessible(true);
        SparkCuts cuts = SparkCuts.of(dev.mcstatus.watchtower.core.analyze.LiveLimitsReachEveryPathTest.shipped());
        assertEquals("Tick speed numbers were present in the capture.",
                m.invoke(null, null, null, null, null, null, cuts));
    }

    private static JsonObject rollupProfile(String rollup, String contextExtra) {
        return profile("{\"mode\":\"execution\",\"context\":{\"tps_1m\":19.0" + contextExtra + "},"
                + "\"source_rollups\":[" + rollup + "]}");
    }

    private static void compare(JsonObject p, String id, String title, String detail, String why, String... steps) {
        JsonObject r = byId(p, "recommendations", id);
        assertNotNull(r, "missing rec " + id + " in " + p.getAsJsonArray("recommendations"));
        assertEquals(title, r.get("title").getAsString(), id + " title");
        assertEquals(detail, r.get("detail").getAsString(), id + " detail");
        assertEquals(why, r.get("why").getAsString(), id + " why");
        assertEquals(List.of("A smaller percentage after a change does not prove what fixed the lag."),
                strings(r, "limitations"), id + " limitations");
        assertEquals(List.of(steps), strings(r, "reversible_actions"), id + " steps");
    }

    private static final String SHARE_LIMIT_1 = "This shows where time showed up in the sample — not proof this mod alone made the server lag.";
    private static final String SHARE_LIMIT_2 = "Sampling can miss short bursts or mis-label some code.";

    @Test
    void otherModSourceShare() {
        JsonObject p = rollupProfile("{\"mod_id\":\"foo\",\"own_pct\":20.0,\"top_label\":\"com.foo.Bar.tickAll\"}", "");
        finding(p, "spark.source.own-share.foo", "foo used a large share of server time",
                "About 20.0% of measured Server-thread time was spent inside foo itself (hot step: com.foo.Bar.tickAll).",
                SHARE_LIMIT_1, SHARE_LIMIT_2);
        compare(p, "spark.compare.mod.foo",
                "Test one foo change aimed at “tickAll”",
                "About 20.0% of measured Server-thread time was inside foo itself. Hottest step: com.foo.Bar.tickAll. Change one setting or feature that feeds that path — not a random update.",
                "foo is the top actionable mod by exclusive time in this sample.",
                "Back up the world and the foo config folder, and note the foo version",
                "Look in the foo config for a setting that matches “tickAll”, or turn off one heavy foo feature for a test.",
                "Restore the backup if the next capture is unclear");
        JsonObject blank = rollupProfile("{\"mod_id\":\"foo\",\"own_pct\":9.0,\"top_label\":\"\"}", "");
        compare(blank, "spark.compare.mod.foo",
                "Test one foo change aimed at “top method”",
                "About 9.0% of measured Server-thread time was inside foo itself. Hottest step: . Change one setting or feature that feeds that path — not a random update.",
                "foo is the top actionable mod by exclusive time in this sample.",
                "Back up the world and the foo config folder, and note the foo version",
                "Look in the foo config for a setting that matches “top method”, or turn off one heavy foo feature for a test.",
                "Restore the backup if the next capture is unclear");
        JsonObject bare = rollupProfile("{\"mod_id\":\"foo\",\"own_pct\":9.0}", "");
        compare(bare, "spark.compare.mod.foo",
                "Test one foo change aimed at “unavailable”",
                "About 9.0% of measured Server-thread time was inside foo itself. Hottest step: unavailable. Change one setting or feature that feeds that path — not a random update.",
                "foo is the top actionable mod by exclusive time in this sample.",
                "Back up the world and the foo config folder, and note the foo version",
                "Look in the foo config for a setting that matches “unavailable”, or turn off one heavy foo feature for a test.",
                "Restore the backup if the next capture is unclear");
    }

    @Test
    void sableSourceShare() {
        JsonObject p = rollupProfile("{\"mod_id\":\"sable\",\"own_pct\":9.0,\"top_label\":\"a.b.Hot.run\"}", "");
        finding(p, "spark.source.own-share.sable", "sable used a large share of server time",
                "About 9.0% of measured Server-thread time was spent inside sable itself (hot step: a.b.Hot.run).",
                SHARE_LIMIT_1, SHARE_LIMIT_2);
        compare(p, "spark.compare.mod.sable",
                "Investigate the sable-heavy path before other mods",
                "sable used about 9.0% of Server-thread time (hot step: a.b.Hot.run). Check sable’s recent changes and the content it was ticking before blaming unrelated packs.",
                "sable is the top actionable mod by exclusive time in this sample.",
                "Back up the world and the sable config folder, and note the sable version and the hot method “run”",
                "Check sable configs / known heavy features tied to that path",
                "Make one sable-related change, then profile again under the same load");
    }

    @Test
    void createSourceAdvice() {
        String crowdedDetailHead = "Create shows up in stacks (~10.0% own";
        String crowdedDetailTail = ") and the world is heavy on XP/items/glue. Start with the busy chunks and the machines feeding them — a Create config tweak won’t clear a flooded farm.";
        String crowdedWhy = "Create time plus a crowded automation/item composition usually means an in-world setup, not a random version bump.";
        JsonObject items = rollupProfile("{\"mod_id\":\"create\",\"own_pct\":10.0,\"involvement_pct\":30.0,\"top_label\":\"x.Y.z\"}",
                ",\"entity_composition\":{\"item_share_pct\":40.0}");
        compare(items, "spark.compare.mod.create",
                "Check Create farms and item piles before tweaking Create configs",
                crowdedDetailHead + ", ~30% involvement" + crowdedDetailTail, crowdedWhy,
                "Open World view and visit the busiest chunk near Create machines",
                "Back up the world first. Then switch off one farm that is dumping items (do not delete the items).",
                "Profile again under the same player load before changing Create’s global settings");
        JsonObject glue = rollupProfile("{\"mod_id\":\"create\",\"own_pct\":10.0,\"top_label\":\"x.Y.z\"}",
                ",\"entity_composition\":{\"glue_share_pct\":15.0}");
        compare(glue, "spark.compare.mod.create",
                "Check Create farms and item piles before tweaking Create configs",
                crowdedDetailHead + crowdedDetailTail, crowdedWhy,
                "Open World view and visit the busiest chunk near Create machines",
                "Back up the world first. Then switch off one farm that is dumping XP, items or glue (do not delete anything).",
                "Profile again under the same player load before changing Create’s global settings");
        finding(items, "spark.source.own-share.create", "create used a large share of server time",
                "About 10.0% of measured Server-thread time was spent inside create itself (hot step: x.Y.z).",
                SHARE_LIMIT_1, SHARE_LIMIT_2);
    }

    @Test
    void createHotPathHints() {
        String why = "The profile names a Create code path — better than “change a Create setting at random.”";
        String[][] cases = {
                {"a.b.OrientedBB.collide", "collide", "Look for overlapping/moving contraptions or dense collision setups near players."},
                {"a.b.SmartBlockEntity.work", "work", "Look for always-on ticking Create machines (fans, depots, sequencers) in loaded chunks."},
                {"a.b.Foo.tick", "tick", "Look for always-on ticking Create machines (fans, depots, sequencers) in loaded chunks."},
                {"a.b.ContraptionEntity.move", "move", "Look for large or constantly moving contraptions and simplify one of them."},
        };
        for (String[] c : cases) {
            JsonObject p = rollupProfile("{\"mod_id\":\"create\",\"own_pct\":10.0,\"top_label\":\"" + c[0] + "\"}", "");
            compare(p, "spark.compare.mod.create",
                    "Focus on Create’s hot path: " + c[1],
                    "About 10.0% of Server-thread time was inside Create. Hottest sampled step: " + c[0] + ". " + c[2],
                    why,
                    "In Mods / call paths, open Create and find “" + c[1] + "”",
                    c[2],
                    "Change only that kind of setup, then capture again");
        }
    }

    @Test
    void createInspectSetup() {
        JsonObject p = rollupProfile("{\"mod_id\":\"create\",\"own_pct\":10.0,\"top_label\":\"a.b.Foo.bar\"}", "");
        compare(p, "spark.compare.mod.create",
                "Inspect one Create setup tied to the hot stack",
                "Create used about 10.0% of measured Server-thread time (hot step: a.b.Foo.bar). Find the in-world machine behind that stack before updating Create or flipping unrelated configs.",
                "Create is measurable here, but the next step is locating the busy setup — not a blind version change.",
                "Jump to Create in the Mods tab and note the top sampled method",
                "Find one contraption or ticking machine that matches that behavior",
                "Disable or simplify that one setup, then profile again");
    }

    @Test
    void involvementFinding() {
        finding(rollupProfile("{\"mod_id\":\"foo\",\"own_pct\":2.0,\"involvement_pct\":50.0}", ""),
                "spark.source.involvement.foo",
                "foo shows up often in the stack, but rarely as the heavy step",
                "Spark saw foo on about 50% of samples, but only about 2.0% as the code doing the work at that moment.",
                "It may be on the path without being the heavy part.",
                "Don’t treat this as proof this mod alone made the server lag.");
    }

    private static final String CONFIG_LIMIT = "If the two captures had different player activity, the comparison can be misleading.";

    private static void config(JsonObject p, String id, String title, String detail, String why, String... steps) {
        JsonObject r = byId(p, "recommendations", id);
        assertNotNull(r, "missing rec " + id + " in " + p.getAsJsonArray("recommendations"));
        assertEquals(title, r.get("title").getAsString(), id + " title");
        assertEquals(detail, r.get("detail").getAsString(), id + " detail");
        assertEquals(why, r.get("why").getAsString(), id + " why");
        assertEquals(List.of(CONFIG_LIMIT), strings(r, "limitations"), id + " limitations");
        assertEquals(List.of(steps), strings(r, "reversible_actions"), id + " steps");
    }

    private static JsonObject laggy(String props, String contextExtra, String more) {
        return profile("{\"mode\":\"execution\",\"capture\":{\"selected_server_properties\":{" + props + "}},"
                + "\"context\":{\"tps_1m\":15.0,\"mspt_p95_1m\":70.0" + contextExtra + "}" + more + "}");
    }

    @Test
    void configViewDistanceAdvice() {
        config(laggy("\"view-distance\":20", "", ""), "spark.compare.view-distance",
                "Lower view-distance from 20 for a short test",
                "This capture used view-distance=20 while ticks looked slow. Try 18 temporarily — that cuts how far chunks stay loaded for players without touching simulation yet.",
                "View distance is high in the captured server.properties, so the advice names that setting instead of a generic tweak.",
                "Back up server.properties",
                "Set view-distance=18 and restart/reload as your host requires",
                "Profile again under the same play, then restore 20 if you need the range back");
    }

    @Test
    void configSimulationDistanceAdvice() {
        config(laggy("\"simulation-distance\":14", "", ""), "spark.compare.simulation-distance",
                "Lower simulation-distance from 14 for a short test",
                "simulation-distance=14 was active while ticks looked slow. Try 12 for one capture to see if distant ticking areas are part of the load.",
                "Simulation distance is high enough to be worth a reversible A/B test.",
                "Back up server.properties",
                "Set simulation-distance=12",
                "Capture again, then restore 14 after you compare");
    }

    @Test
    void configIdleTimeoutAdvice() {
        JsonObject p = laggy("\"player-idle-timeout\":0",
                ",\"entity_hotspots\":[{\"dimension\":\"the_nether\",\"chunk_x\":5,\"chunk_z\":6,\"total_entities\":90,"
                        + "\"top_type\":\"minecraft:item\",\"top_count\":80,\"same_dimension_players\":0}]", "");
        config(p, "spark.compare.idle-timeout",
                "Busy chunks in a dimension with no players",
                "Busy chunks are loaded in a dimension where no player is. A player cannot cause that. Look for chunk loaders, /forceload areas or portals that keep it active.",
                "Chunks that stay busy with nobody near them point at something that keeps them loaded.",
                "Back up server.properties",
                "Check for chunk loaders and /forceload areas in that dimension (back up the world first if you change anything)",
                "Profile again during lag to see if the load moves");
    }

    @Test
    void configEntityBroadcastAdvice() {
        config(laggy("\"view-distance\":14,\"entity-broadcast-range-percentage\":100", ",\"world_entities\":2500", ""),
                "spark.compare.entity-broadcast",
                "Lower entity-broadcast-range-percentage from 100 for a test",
                "Entity tracking is at 100% with view-distance=14 and 2500 loaded entities. Lowering broadcast range can ease tracking cost in dense areas — it won’t clear farms by itself.",
                "Full entity tracking plus a crowded world is a concrete config lever.",
                "Back up server.properties",
                "Try entity-broadcast-range-percentage=75 for one session",
                "Profile again, then restore 100 if player visibility feels wrong");
    }

    @Test
    void configChainedUpdatesAdvice() {
        config(laggy("\"max-chained-neighbor-updates\":2000000", "",
                        ",\"source_rollups\":[{\"mod_id\":\"create\",\"own_pct\":2.0,\"top_label\":\"a.b.C.d\"}]"),
                "spark.compare.chained-neighbor-updates",
                "Test a lower max-chained-neighbor-updates (now 2000000)",
                "max-chained-neighbor-updates is outside the usual range. A very long update chain can make one tick take longer. This is a test, not a known cause.",
                "Big redstone machines may stop working if the value is too low.",
                "Back up server.properties",
                "On a test copy of the server, lower max-chained-neighbor-updates in small steps and check that farms and redstone machines still work.",
                "Profile during a known redstone/Create hitch, then restore if needed");
    }

    @Test
    void hotspotEndXpOrbsAndHoneyGlue() {
        JsonObject xp = hotspot("""
                {"dimension":"the_end","chunk_x":7,"chunk_z":8,"total_entities":150,"top_type":"minecraft:experience_orb","top_count":140}""");
        rec(xp, "Inspect End chunk 7, 8 first",
                "the_end chunk 7,8 has 150 entities (mostly minecraft:experience_orb). Visit that spot in-game before changing global limits.",
                List.of("Open End and stand near chunk 7, 8",
                        "Note what is producing the XP orbs (farm, hopper line, machine, leftover pile)",
                        "Fix or pause that one setup, then profile again with a similar player count"));
        JsonObject honey = hotspot("""
                {"dimension":"end","chunk_x":7,"chunk_z":8,"total_entities":150,"top_type":"simulated:honey_glue","top_count":140}""");
        rec(honey, "Inspect End chunk 7, 8 first",
                "end chunk 7,8 has 150 entities (mostly simulated:honey_glue). Visit that spot in-game before changing global limits.",
                List.of("Open End and stand near chunk 7, 8",
                        "Note what is producing the honey glue (farm, hopper line, machine, leftover pile)",
                        "Fix or pause that one setup, then profile again with a similar player count"));
    }

    // ------------------------------------------------------------------ log-based merge

    private static final String LOG_LIMIT = "Log events and profiler ownership are correlated observations; neither proves causality.";
    private static final String LOG_BACKUP = "Back up the current mod file and configuration before applying changes";
    private static final String LOG_RESTORE = "Restore the backup if the log evidence does not change";

    private static JsonObject merged(String profileJson, String modRecsJson) {
        JsonObject p = JsonParser.parseString(profileJson).getAsJsonObject();
        SparkRecommendationBuilder.mergeModRecommendations(p, JsonParser.parseString(modRecsJson).getAsJsonArray(), limits());
        return p;
    }

    @Test
    void logRecommendationNewCard() {
        JsonObject p = merged("{\"recommendations\":[],\"key_findings\":[],\"mod_rollups\":[{\"mod_id\":\"foo\",\"pct\":10}]}",
                "[{\"mod_id\":\"foo\",\"severity\":\"warning\",\"count\":3,\"category\":\"missing_dependency\",\"why\":\"W\",\"fix_steps\":[\"s1\"]}]");
        JsonObject r = byId(p, "recommendations", "spark.logs.review.foo");
        assertNotNull(r);
        assertEquals("Address foo log errors", r.get("title").getAsString());
        assertEquals("W", r.get("detail").getAsString());
        assertEquals(List.of("s1"), strings(r, "actions"));
        assertEquals(List.of(LOG_LIMIT), strings(r, "limitations"));
        assertEquals(List.of(LOG_BACKUP, LOG_RESTORE), strings(r, "reversible_actions"));
        finding(p, "spark.logs.observed.foo", "Also in logs: foo", "missing dependency (3 hits in report window)",
                "The log events and Spark sample overlap in a report, but this does not establish causality.");
        JsonObject q = merged("{\"recommendations\":[],\"key_findings\":[],\"mod_rollups\":[{\"mod_id\":\"foo\",\"pct\":10}]}",
                "[{\"mod_id\":\"foo\",\"severity\":\"critical\",\"count\":4,\"fix\":\"Update foo\"}]");
        assertEquals("Update foo", byId(q, "recommendations", "spark.logs.review.foo").get("title").getAsString());
        finding(q, "spark.logs.observed.foo", "Also in logs: foo", "4 log hits in report window",
                "The log events and Spark sample overlap in a report, but this does not establish causality.");
    }

    @Test
    void logRecommendationMergedIntoExistingCard() {
        JsonObject p = merged("{\"recommendations\":[{\"category\":\"mod\",\"mod_id\":\"foo\",\"detail\":\"D\"}],"
                        + "\"key_findings\":[],\"mod_rollups\":[{\"mod_id\":\"foo\",\"pct\":10}]}",
                "[{\"mod_id\":\"foo\",\"severity\":\"info\",\"count\":0,\"why\":\"W\"}]");
        JsonObject r = p.getAsJsonArray("recommendations").get(0).getAsJsonObject();
        assertEquals("D W", r.get("detail").getAsString());
        assertEquals(List.of(LOG_BACKUP, LOG_RESTORE), strings(r, "reversible_actions"));
    }
    // ------------------------------------------------------------------ evidence summary

    private static final String CANNOT_PROVE = "A profile shows what was busy during the capture. It doesn’t prove the single cause or how much faster the server will get.";

    private static JsonObject summary(String profileJson, String findingsJson, String recsJson) throws Exception {
        java.lang.reflect.Method m = SparkRecommendationBuilder.class.getDeclaredMethod("evidenceSummary",
                JsonObject.class, List.class, List.class);
        m.setAccessible(true);
        return (JsonObject) m.invoke(null, JsonParser.parseString(profileJson).getAsJsonObject(),
                objects(findingsJson), objects(recsJson));
    }

    private static List<JsonObject> objects(String json) {
        List<JsonObject> out = new ArrayList<>();
        for (JsonElement e : JsonParser.parseString(json).getAsJsonArray()) {
            out.add(e.getAsJsonObject());
        }
        return out;
    }

    @Test
    void evidenceSummaryFallbacks() throws Exception {
        JsonObject empty = summary("{}", "[]", "[]");
        assertEquals("Spark profile captured", empty.get("what_happened").getAsString());
        assertEquals("The profile loaded, but no clear finding matched.", empty.get("why_watchtower_says_this").getAsString());
        assertEquals("Profile again under the kind of play you care about.", empty.get("do_this_next").getAsString());
        assertEquals(CANNOT_PROVE, empty.get("what_this_cannot_prove").getAsString());
        JsonObject bare = summary("{\"verdict\":{\"headline\":\"H\"}}", "[{}]", "[{}]");
        assertEquals("H", bare.get("what_happened").getAsString());
        assertEquals("The profile includes direct measurements.", bare.get("why_watchtower_says_this").getAsString());
        assertEquals("Compare another capture.", bare.get("do_this_next").getAsString());
    }

    @Test
    void evidenceSummaryFromProfile() {
        JsonObject p = profile("{\"mode\":\"execution\",\"context\":{\"tps_1m\":19.0}}");
        JsonObject s = p.getAsJsonObject("evidence_summary");
        assertEquals("Spark profile captured", s.get("what_happened").getAsString());
        assertEquals("About 19.0 TPS.", s.get("why_watchtower_says_this").getAsString());
        assertEquals("Profile again under the same kind of play", s.get("do_this_next").getAsString());
        assertEquals(CANNOT_PROVE, s.get("what_this_cannot_prove").getAsString());
    }
}
