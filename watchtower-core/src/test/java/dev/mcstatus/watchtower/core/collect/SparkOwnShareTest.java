package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilder;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** R13 T2: reproductions for the Spark own-share rows (Q1 and the dangling related id). */
class SparkOwnShareTest {

    @Test
    void createAtEightBehindAnotherModGetsAFinding() {
        JsonObject profile = profile(
                rollup("examplemod", 12.0, 12.0, "ExampleTicker.tick"),
                rollup("create", 8.2, 8.2, "ContinuousOBBCollider.collideMany"));

        SparkRecommendationBuilder.enrich(profile, limits());

        Set<String> ids = findingIds(profile);
        assertTrue(ids.contains("spark.source.own-share.examplemod"),
                "the top mod keeps its row; ids=" + ids);
        assertTrue(ids.contains("spark.source.own-share.create"),
                "create at 8.2% must get its own row behind another mod; ids=" + ids);
    }

    @Test
    void relatedIdPointsAtARealRow() {
        JsonObject create = rollup("create", 5.0, 5.0, "ContinuousOBBCollider.collideMany");
        create.addProperty("involvement_pct", 30.0);
        JsonObject profile = profile(create);

        SparkRecommendationBuilder.enrich(profile, limits());

        Set<String> findingIds = findingIds(profile);
        boolean sawCreateRecommendation = false;
        for (var el : profile.getAsJsonArray("recommendations")) {
            JsonObject rec = el.getAsJsonObject();
            if (rec.has("mod_id") && "create".equals(rec.get("mod_id").getAsString())) {
                sawCreateRecommendation = true;
            }
            if (rec.has("related_finding_id")) {
                String related = rec.get("related_finding_id").getAsString();
                assertTrue(findingIds.contains(related),
                        rec.get("id").getAsString() + " links to " + related + " but findings are " + findingIds);
            }
        }
        assertTrue(sawCreateRecommendation, "setup: a create recommendation is emitted at 25% involvement");
    }

    private static Set<String> findingIds(JsonObject profile) {
        Set<String> ids = new HashSet<>();
        for (var el : profile.getAsJsonArray("key_findings")) {
            ids.add(el.getAsJsonObject().get("id").getAsString());
        }
        return ids;
    }

    private static JsonObject profile(JsonObject... rollups) {
        JsonObject profile = new JsonObject();
        profile.addProperty("mode", "execution");
        JsonObject context = new JsonObject();
        context.addProperty("tps_1m", 18.0);
        context.addProperty("mspt_p95_1m", 55.0);
        profile.add("context", context);
        profile.add("system", new JsonObject());
        profile.add("capture", new JsonObject());
        JsonArray array = new JsonArray();
        for (JsonObject r : rollups) {
            array.add(r);
        }
        profile.add("mod_rollups", array);
        profile.add("source_rollups", array.deepCopy());
        return profile;
    }

    private static JsonObject rollup(String modId, double ownPct, double pct, String topLabel) {
        JsonObject r = new JsonObject();
        r.addProperty("mod_id", modId);
        r.addProperty("own_pct", ownPct);
        r.addProperty("pct", pct);
        r.addProperty("top_label", topLabel);
        return r;
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }
}
