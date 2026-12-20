package dev.mcstatus.watchtower.core.collect.spark;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.LiveLimitsReachEveryPathTest;
import dev.mcstatus.watchtower.core.rulebook.LimitDef;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * R13 T5 (D10): the Spark cuts are limits. Each limit holds today's literal, and moving a limit moves every
 * site that used the literal.
 */
class SparkLimitsTest {

    private static LimitResolver shipped() {
        return LiveLimitsReachEveryPathTest.shipped();
    }

    private static LimitResolver moved(String name, Object value) {
        return LiveLimitsReachEveryPathTest.moved("limit.spark." + name, value);
    }

    @Test
    void sparkLimitsHoldTodaysLiterals() {
        Map<String, Double> want = new TreeMap<>();
        want.put("limit.spark.own_share_pct", 8.0);
        want.put("limit.spark.own_share_warn_pct", 15.0);
        want.put("limit.spark.tick_tps_critical", 15.0);
        want.put("limit.spark.tick_tps_warn", 18.0);
        want.put("limit.spark.tick_mspt_critical", 100.0);
        want.put("limit.spark.tick_mspt_warn", 60.0);
        want.put("limit.spark.tick_hitch_critical_ms", 1000.0);
        want.put("limit.spark.tick_hitch_warn_ms", 250.0);
        want.put("limit.spark.wait_hint_pct", 5.0);
        Map<String, Double> got = new TreeMap<>();
        for (String name : want.keySet()) {
            LimitDef d = RulebookService.builtinBook().limitDefs().get(name);
            got.put(name, d == null ? Double.NaN : d.value());
        }
        assertEquals(want, got);
    }

    // ---- profile helpers ---------------------------------------------------------------------------

    private static JsonObject rollup(String modId, double ownPct, double pct, double involvement) {
        JsonObject r = new JsonObject();
        r.addProperty("mod_id", modId);
        r.addProperty("own_pct", ownPct);
        r.addProperty("pct", pct);
        r.addProperty("involvement_pct", involvement);
        r.addProperty("top_label", "ExampleTicker.tick");
        return r;
    }

    private static JsonObject profile(Double tps, Double mspt, Double max5m, Double process, JsonObject... rollups) {
        JsonObject profile = new JsonObject();
        profile.addProperty("mode", "execution");
        JsonObject context = new JsonObject();
        if (tps != null) {
            context.addProperty("tps_1m", tps);
        }
        if (mspt != null) {
            context.addProperty("mspt_p95_1m", mspt);
        }
        if (max5m != null) {
            context.addProperty("mspt_max_5m", max5m);
        }
        profile.add("context", context);
        JsonObject system = new JsonObject();
        if (process != null) {
            JsonObject cpu = new JsonObject();
            cpu.addProperty("process_1m", process);
            cpu.addProperty("system_1m", process);
            system.add("cpu", cpu);
        }
        profile.add("system", system);
        JsonObject capture = new JsonObject();
        JsonObject selected = new JsonObject();
        selected.addProperty("view-distance", 16);
        capture.add("selected_server_properties", selected);
        profile.add("capture", capture);
        JsonArray array = new JsonArray();
        for (JsonObject r : rollups) {
            array.add(r);
        }
        profile.add("mod_rollups", array);
        profile.add("source_rollups", array.deepCopy());
        return profile;
    }

    private static JsonObject enriched(LimitResolver limits, JsonObject profile) {
        SparkRecommendationBuilder.enrich(profile, limits);
        return profile;
    }

    private static JsonObject byId(JsonObject profile, String array, String idPrefix) {
        JsonArray rows = profile.getAsJsonArray(array);
        if (rows == null) {
            return null;
        }
        for (JsonElement el : rows) {
            JsonObject row = el.getAsJsonObject();
            if (row.has("id") && row.get("id").getAsString().startsWith(idPrefix)) {
                return row;
            }
        }
        return null;
    }

    private static String field(JsonObject row, String key) {
        return row == null ? null : row.get(key).getAsString();
    }

    /** {@code SparkParser.buildVerdict} is private; the same reflection as the sentence pin. */
    /** The capture's own worst tick: one timeline minute (the hitch rules grade on it, not on mspt_max_5m). */
    private static JsonObject withWorstTick(JsonObject profile, double msptMax) {
        JsonArray timeline = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("mspt_max", msptMax);
        timeline.add(row);
        profile.add("timeline", timeline);
        return profile;
    }

    private static JsonObject verdict(String contextJson, String topMod, double pct, LimitResolver limits)
            throws Exception {
        return verdict(contextJson, null, topMod, pct, limits);
    }

    private static JsonObject verdict(String contextJson, Double worstTick, String topMod, double pct, LimitResolver limits)
            throws Exception {
        Class<?> rollup = Class.forName(SparkParser.class.getName() + "$ModRollup");
        Map<String, Object> rollups = new LinkedHashMap<>();
        if (topMod != null) {
            Constructor<?> c = rollup.getDeclaredConstructor(String.class);
            c.setAccessible(true);
            Object r = c.newInstance(topMod);
            Field f = rollup.getDeclaredField("pct");
            f.setAccessible(true);
            f.setDouble(r, pct);
            rollups.put(topMod, r);
        }
        Method m = SparkParser.class.getDeclaredMethod("buildVerdict", JsonObject.class, Map.class,
                LimitResolver.class);
        m.setAccessible(true);
        return (JsonObject) m.invoke(null,
                JsonParser.parseString("{\"mode\":\"execution\",\"context\":" + contextJson
                        + (worstTick == null ? "" : ",\"timeline\":[{\"mspt_max\":" + worstTick + "}]") + "}").getAsJsonObject(),
                rollups, limits);
    }

    // ---- own share (8 %): five sites ---------------------------------------------------------------

    @Test
    void ownShareCutReadsLimit() throws Exception {
        LimitResolver nine = moved("own_share_pct", 9.0);

        // site SRB:1316 (finding): a mod at 8.5 %
        JsonObject a = enriched(shipped(), profile(18.0, 55.0, null, null, rollup("examplemod", 8.5, 8.5, 8.5)));
        JsonObject b = enriched(nine, profile(18.0, 55.0, null, null, rollup("examplemod", 8.5, 8.5, 8.5)));
        assertNotNull(byId(a, "key_findings", "spark.source.own-share.examplemod"), "default has the row");
        assertNull(byId(b, "key_findings", "spark.source.own-share.examplemod"), "limit 9 drops the row (SRB:1316)");

        // site SRB:606 (create presence)
        JsonObject ca = enriched(shipped(), profile(18.0, 55.0, null, null, rollup("create", 8.5, 8.5, 8.5)));
        JsonObject cb = enriched(nine, profile(18.0, 55.0, null, null, rollup("create", 8.5, 8.5, 8.5)));
        assertNull(byId(ca, "key_findings", "spark.create.present"));
        assertNotNull(byId(cb, "key_findings", "spark.create.present"),
                "limit 9 makes create at 8.5 a presence row (SRB:606)");

        // site SRB:1120: merged log recommendations only reach mods at the cut
        assertEquals(1, mergedLogFindings(shipped()), "default merges the log row");
        assertEquals(0, mergedLogFindings(nine), "limit 9 skips the mod (SRB:1120)");

        // site SRB:1833: a mod at 8.5 % with 45 % involvement counts as involvement only below the cut
        JsonObject ia = enriched(shipped(), profile(18.0, 55.0, null, null, rollup("examplemod", 8.5, 8.5, 45.0)));
        JsonObject ib = enriched(nine, profile(18.0, 55.0, null, null, rollup("examplemod", 8.5, 8.5, 45.0)));
        assertNull(byId(ia, "key_findings", "spark.source.involvement.examplemod"));
        assertNotNull(byId(ib, "key_findings", "spark.source.involvement.examplemod"), "SRB:1833");

        // site SP:1510: the header names the top mod only at the cut
        String headA = verdict("{}", "examplemod", 8.5, shipped()).get("headline").getAsString();
        String headB = verdict("{}", "examplemod", 8.5, nine).get("headline").getAsString();
        assertNotEquals(headA, headB, "SP:1510");
    }

    private static int mergedLogFindings(LimitResolver limits) {
        JsonObject profile = new JsonObject();
        profile.add("recommendations", new JsonArray());
        JsonArray rollups = new JsonArray();
        rollups.add(rollup("examplemod", 8.5, 8.5, 8.5));
        profile.add("mod_rollups", rollups);
        JsonArray modRecs = new JsonArray();
        JsonObject rec = new JsonObject();
        rec.addProperty("mod_id", "examplemod");
        rec.addProperty("count", 3);
        rec.addProperty("severity", "info");
        modRecs.add(rec);
        SparkRecommendationBuilder.mergeModRecommendations(profile, modRecs, limits);
        return profile.has("key_findings") ? profile.getAsJsonArray("key_findings").size() : 0;
    }

    // ---- own share warn (15 %): three sites --------------------------------------------------------

    @Test
    void ownShareWarnCutReadsLimit() {
        LimitResolver twenty = moved("own_share_warn_pct", 20.0);
        JsonObject a = enriched(shipped(), profile(18.0, 55.0, null, null, rollup("examplemod", 16.0, 16.0, 16.0)));
        JsonObject b = enriched(twenty, profile(18.0, 55.0, null, null, rollup("examplemod", 16.0, 16.0, 16.0)));
        assertEquals("warn", field(byId(a, "key_findings", "spark.source.own-share.examplemod"), "severity"));
        assertEquals("info", field(byId(b, "key_findings", "spark.source.own-share.examplemod"), "severity"),
                "finding severity (SRB:1320)");
        JsonObject recA = byId(a, "recommendations", "spark.compare.mod.examplemod");
        JsonObject recB = byId(b, "recommendations", "spark.compare.mod.examplemod");
        assertEquals("warn", field(recA, "severity"));
        assertEquals("info", field(recB, "severity"), "recommendation severity (SRB:1345)");
        assertNotEquals(recA.get("priority").getAsInt(), recB.get("priority").getAsInt(), "priority (SRB:1390)");
    }

    // ---- tick cuts: six limits, all sites ----------------------------------------------------------

    private static final String TICK = "spark.tick.health";

    @Test
    void tickTpsCriticalReadsLimit() throws Exception {
        LimitResolver moved = moved("tick_tps_critical", 10.0);
        JsonObject a = enriched(shipped(), profile(11.0, null, null, 40.0));
        JsonObject b = enriched(moved, profile(11.0, null, null, 40.0));
        assertEquals("critical", field(byId(a, "key_findings", TICK), "severity"));
        assertEquals("warn", field(byId(b, "key_findings", TICK), "severity"), "SRB:61");
        assertNotNull(byId(a, "key_findings", "spark.system.tick-vs-cpu"));
        assertNull(byId(b, "key_findings", "spark.system.tick-vs-cpu"), "SRB:780");
        assertNotEquals(field(byId(a, "key_findings", TICK), "detail"), field(byId(b, "key_findings", TICK), "detail"),
                "SRB:1755");
        assertEquals("critical", verdict("{\"tps_1m\":11}", null, 0, shipped()).get("grade").getAsString());
        assertEquals("degraded", verdict("{\"tps_1m\":11}", null, 0, moved).get("grade").getAsString(), "SP:1498");
    }

    @Test
    void tickTpsWarnReadsLimit() throws Exception {
        LimitResolver moved = moved("tick_tps_warn", 15.0);
        JsonObject a = enriched(shipped(), profile(16.0, null, null, null));
        JsonObject b = enriched(moved, profile(16.0, null, null, null));
        assertEquals("warn", field(byId(a, "key_findings", TICK), "severity"));
        assertEquals("info", field(byId(b, "key_findings", TICK), "severity"), "SRB:64");
        assertNotNull(byId(a, "recommendations", "spark.compare.view-distance"));
        assertNull(byId(b, "recommendations", "spark.compare.view-distance"), "SRB:1418");
        assertNotEquals(field(byId(a, "key_findings", TICK), "detail"), field(byId(b, "key_findings", TICK), "detail"),
                "SRB:1757");
        assertEquals("degraded", verdict("{\"tps_1m\":16}", null, 0, shipped()).get("grade").getAsString());
        assertEquals("healthy", verdict("{\"tps_1m\":16}", null, 0, moved).get("grade").getAsString(), "SP:1500");
    }

    @Test
    void tickMsptCriticalReadsLimit() throws Exception {
        LimitResolver moved = moved("tick_mspt_critical", 120.0);
        JsonObject a = enriched(shipped(), profile(null, 110.0, null, 40.0));
        JsonObject b = enriched(moved, profile(null, 110.0, null, 40.0));
        assertEquals("critical", field(byId(a, "key_findings", TICK), "severity"));
        assertEquals("warn", field(byId(b, "key_findings", TICK), "severity"), "SRB:61");
        assertNotNull(byId(a, "key_findings", "spark.system.tick-vs-cpu"));
        assertNull(byId(b, "key_findings", "spark.system.tick-vs-cpu"), "SRB:780");
        assertEquals("critical", verdict("{\"mspt_p95_1m\":110}", null, 0, shipped()).get("grade").getAsString());
        assertEquals("degraded", verdict("{\"mspt_p95_1m\":110}", null, 0, moved).get("grade").getAsString(),
                "SP:1498");
    }

    @Test
    void tickMsptWarnReadsLimit() throws Exception {
        LimitResolver moved = moved("tick_mspt_warn", 80.0);
        JsonObject a = enriched(shipped(), profile(null, 70.0, null, null));
        JsonObject b = enriched(moved, profile(null, 70.0, null, null));
        assertEquals("warn", field(byId(a, "key_findings", TICK), "severity"));
        assertEquals("info", field(byId(b, "key_findings", TICK), "severity"), "SRB:64");
        assertNotNull(byId(a, "recommendations", "spark.compare.view-distance"));
        assertNull(byId(b, "recommendations", "spark.compare.view-distance"), "SRB:1418");
        assertEquals("degraded", verdict("{\"mspt_p95_1m\":70}", null, 0, shipped()).get("grade").getAsString());
        assertEquals("healthy", verdict("{\"mspt_p95_1m\":70}", null, 0, moved).get("grade").getAsString(),
                "SP:1500");
    }

    @Test
    void tickHitchCriticalReadsLimit() throws Exception {
        LimitResolver moved = moved("tick_hitch_critical_ms", 2000.0);
        JsonObject a = enriched(shipped(), withWorstTick(profile(19.0, 70.0, 1500.0, null), 1500.0));
        JsonObject b = enriched(moved, withWorstTick(profile(19.0, 70.0, 1500.0, null), 1500.0));
        assertEquals("critical", field(byId(a, "key_findings", TICK), "severity"));
        assertEquals("warn", field(byId(b, "key_findings", TICK), "severity"), "SRB:62");
        assertNotEquals(field(byId(a, "key_findings", TICK), "detail"), field(byId(b, "key_findings", TICK), "detail"),
                "SRB:1771");
        JsonObject va = verdict("{\"mspt_p95_1m\":70,\"mspt_max_5m\":1500}", 1500.0, null, 0, shipped());
        JsonObject vb = verdict("{\"mspt_p95_1m\":70,\"mspt_max_5m\":1500}", 1500.0, null, 0, moved);
        assertEquals("critical", va.get("grade").getAsString());
        assertEquals("degraded", vb.get("grade").getAsString(), "SP:1498");
        assertNotEquals(va.get("summary").getAsString(), vb.get("summary").getAsString(), "SP:1537");
    }

    @Test
    void tickHitchWarnReadsLimit() throws Exception {
        LimitResolver moved = moved("tick_hitch_warn_ms", 400.0);
        JsonObject a = enriched(shipped(), withWorstTick(profile(19.0, null, 300.0, null), 300.0));
        JsonObject b = enriched(moved, withWorstTick(profile(19.0, null, 300.0, null), 300.0));
        assertEquals("warn", field(byId(a, "key_findings", TICK), "severity"));
        assertEquals("info", field(byId(b, "key_findings", TICK), "severity"), "SRB:65");
        JsonObject va = verdict("{\"mspt_max_5m\":300}", 300.0, null, 0, shipped());
        JsonObject vb = verdict("{\"mspt_max_5m\":300}", 300.0, null, 0, moved);
        assertEquals("degraded", va.get("grade").getAsString());
        assertEquals("healthy", vb.get("grade").getAsString(), "SP:1500");
        assertNotEquals(va.get("summary").getAsString(), vb.get("summary").getAsString(), "SP:1539");
        assertFalse(vb.get("summary").getAsString().contains("recent"), vb.toString());
    }
}
