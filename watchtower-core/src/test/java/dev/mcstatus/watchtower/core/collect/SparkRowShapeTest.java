package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilder;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R13 T9 (D9): Spark rule ids are 3 segments, the mod is a row-key suffix, mod rows carry mod_id and rule_id. */
class SparkRowShapeTest {

    private static final Pattern RULE_ID = Pattern.compile("[a-z0-9-]+\\.[a-z0-9-]+\\.[a-z0-9-]+");

    @Test
    void everyModRowCarriesModId() {
        JsonObject profile = JsonParser.parseString("{\"mode\":\"execution\",\"context\":{\"tps_1m\":18.0,\"mspt_p95_1m\":55.0},"
                + "\"system\":{},\"capture\":{},\"recommendations\":[],\"key_findings\":[],"
                + "\"mod_rollups\":[{\"mod_id\":\"aeronautics_bundled\",\"own_pct\":12.0,\"pct\":12.0,\"top_label\":\"A.tick\"},"
                + "{\"mod_id\":\"quiet_mod\",\"own_pct\":2.0,\"pct\":2.0,\"involvement_pct\":55.0}],"
                + "\"mod_hints\":[{\"mod_id\":\"quiet_mod\"}]}").getAsJsonObject();
        profile.add("source_rollups", profile.getAsJsonArray("mod_rollups").deepCopy());
        SparkRecommendationBuilder.enrich(profile, limits());
        JsonArray modRecs = JsonParser.parseString(
                "[{\"mod_id\":\"quiet_mod\",\"severity\":\"critical\",\"count\":4,\"fix\":\"Update quiet_mod\"},"
                        + "{\"mod_id\":\"aeronautics_bundled\",\"severity\":\"warning\",\"count\":2}]").getAsJsonArray();
        SparkRecommendationBuilder.mergeModRecommendations(profile, modRecs, limits());

        List<JsonObject> rows = new ArrayList<>();
        profile.getAsJsonArray("key_findings").forEach(e -> rows.add(e.getAsJsonObject()));
        profile.getAsJsonArray("recommendations").forEach(e -> rows.add(e.getAsJsonObject()));

        Set<String> ruleIds = new HashSet<>();
        for (JsonObject row : rows) {
            String id = row.get("id").getAsString();
            boolean modRow = id.startsWith("spark.source.") || id.startsWith("spark.logs.") || id.startsWith("spark.compare.mod");
            if (!modRow) {
                continue;
            }
            assertTrue(row.has("mod_id"), id + " must carry mod_id");
            assertTrue(row.has("rule_id"), id + " must carry rule_id");
            String ruleId = row.get("rule_id").getAsString();
            assertTrue(RULE_ID.matcher(ruleId).matches(), "rule_id is three segments: " + ruleId);
            String mod = row.get("mod_id").getAsString();
            assertEquals(ruleId + "." + IssueIdMoves.segment(mod), id, "row key is rule id + sanitized mod");
            ruleIds.add(ruleId);
        }
        assertTrue(ruleIds.containsAll(Set.of("spark.source.own-share", "spark.source.involvement",
                "spark.logs.observed", "spark.logs.review", "spark.compare.mod")),
                "setup: every mod-bearing rule fired; got " + ruleIds);
        assertTrue(ids(profile, "key_findings").contains("spark.source.own-share.aeronautics-bundled"));
    }

    @Test
    void modRowsFoundByContentCarryModId() {
        // A row is mod-bearing when its evidence reads a source rollup, whatever its id prefix is.
        JsonObject profile = profileOf(rollup("create", 3.0, "X.y"), rollup("examplemod", 16.0, "E.tick"));
        SparkRecommendationBuilder.enrich(profile, limits());
        int seen = 0;
        boolean sawCreate = false;
        for (JsonElement el : profile.getAsJsonArray("key_findings")) {
            JsonObject row = el.getAsJsonObject();
            String id = row.get("id").getAsString();
            if (!row.has("evidence") || !readsSourceRollup(row.getAsJsonArray("evidence"))) {
                continue;
            }
            seen++;
            assertTrue(row.has("mod_id"), id + " reads a mod share, so it must carry mod_id");
            assertTrue(row.has("rule_id"), id + " reads a mod share, so it must carry rule_id");
            String ruleId = row.get("rule_id").getAsString();
            String seg = IssueIdMoves.segment(row.get("mod_id").getAsString());
            assertTrue(id.equals(ruleId) || id.equals(ruleId + "." + seg), id + " vs rule " + ruleId);
            if ("spark.create.present".equals(id)) {
                sawCreate = true;
                assertEquals("create", row.get("mod_id").getAsString());
                assertEquals("spark.create.present", row.get("rule_id").getAsString());
            }
        }
        assertTrue(seen > 0, "setup: a mod row exists");
        assertTrue(sawCreate, "setup: the Create presence row fired; ids=" + ids(profile, "key_findings"));
    }

    private static boolean readsSourceRollup(JsonArray evidence) {
        for (JsonElement e : evidence) {
            JsonObject o = e.getAsJsonObject();
            if (o.has("source") && "source_rollups".equals(o.get("source").getAsString())) {
                return true;
            }
        }
        return false;
    }

    @Test
    void noUnderscoreSparkIdLeft() throws IOException {
        Pattern literal = Pattern.compile("\"(spark\\.[A-Za-z0-9._-]*_[A-Za-z0-9._-]*)\"");
        List<String> hits = new ArrayList<>();
        // fact names (spark.source.own_pct and the like) keep their underscores; only row ids use hyphens.
        // Only the Spark fact names the code publishes are skipped, so a stray underscore id is still caught.
        java.util.Set<String> factNames = new java.util.HashSet<>(SparkSourceRules.factNames());
        factNames.addAll(SparkProfileRules.factNames());
        factNames.addAll(SparkWorldRules.factNames());
        factNames.addAll(SparkRecRules.factNames());
        for (Path root : List.of(Path.of("src/main/java"), Path.of("../watchtower-neoforge-common/src/main/java"))) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                    Matcher m = literal.matcher(Files.readString(file));
                    while (m.find()) {
                        if (!factNames.contains(m.group(1))) {
                            hits.add(file.getFileName() + ": " + m.group(1));
                        }
                    }
                }
            }
        }
        assertTrue(hits.isEmpty(), "Spark ids use hyphens, not underscores: " + hits);
        String source = Files.readString(Path.of(
                "src/main/java/dev/mcstatus/watchtower/core/collect/spark/SparkRecommendationBuilder.java"));
        assertFalse(source.contains("stablePart"), "stablePart no longer builds ids");
        assertFalse(source.contains("\".own_share\""), "old own_share suffix");
    }

    @Test
    void relatedIdsPointAtRealRows() {
        // create at 5% own, 30% involvement: a compare card, but no own-share row to link to.
        JsonObject quiet = rollup("create", 5.0, "ContinuousOBBCollider.collideMany");
        quiet.addProperty("involvement_pct", 30.0);
        // 16% own: the warn-level own-share row exists.
        JsonObject loud = rollup("examplemod", 16.0, "E.tick");
        int linked = 0;
        for (JsonObject profile : List.of(profileOf(quiet), profileOf(loud))) {
            SparkRecommendationBuilder.enrich(profile, limits());
            Set<String> findingIds = ids(profile, "key_findings");
            for (JsonElement el : profile.getAsJsonArray("recommendations")) {
                JsonObject rec = el.getAsJsonObject();
                if (rec.has("related_finding_id")) {
                    linked++;
                    String target = rec.get("related_finding_id").getAsString();
                    assertTrue(findingIds.contains(target),
                            rec.get("id").getAsString() + " links to " + target + " but findings are " + findingIds);
                }
            }
        }
        assertTrue(linked > 0, "setup: at least one compare card carries a related id");
    }

    @Test
    void compareRowLinksOnlyWhenOwnShareRowExists() {
        JsonObject profile = profileOf(rollup("create", 9.0, "X.y"));
        SparkRecommendationBuilder.enrich(profile, limits());
        JsonObject rec = byId(profile.getAsJsonArray("recommendations"), "spark.compare.mod.create");
        assertNotNull(rec, "ids=" + ids(profile, "recommendations"));
        assertEquals("spark.source.own-share.create", rec.get("related_finding_id").getAsString());
        assertEquals("spark.compare.mod", rec.get("rule_id").getAsString());

        JsonObject quiet = rollup("create", 5.0, "X.y");
        quiet.addProperty("involvement_pct", 30.0);
        JsonObject q = profileOf(quiet);
        SparkRecommendationBuilder.enrich(q, limits());
        JsonObject qrec = byId(q.getAsJsonArray("recommendations"), "spark.compare.mod.create");
        assertNotNull(qrec, "ids=" + ids(q, "recommendations"));
        assertNull(qrec.get("related_finding_id"), "no own-share row, so no link");
    }

    @Test
    void everyFindingRowCarriesRuleId() {
        JsonObject profile = profileOf(rollup("create", 9.0, "X.y"));
        SparkRecommendationBuilder.enrich(profile, limits());
        JsonArray findings = profile.getAsJsonArray("key_findings");
        assertTrue(findings.size() > 1, "setup: several findings");
        for (JsonElement el : findings) {
            JsonObject row = el.getAsJsonObject();
            String id = row.get("id").getAsString();
            assertTrue(row.has("rule_id"), id + " must carry rule_id");
            String ruleId = row.get("rule_id").getAsString();
            assertTrue(RULE_ID.matcher(ruleId).matches(), "rule_id is three segments: " + ruleId);
            if (row.has("mod_id")) {
                assertEquals(ruleId + "." + IssueIdMoves.segment(row.get("mod_id").getAsString()), id);
            } else {
                assertEquals(id, ruleId, "non-mod row: rule_id equals id");
            }
        }
    }

    @Test
    void realFixtureIdsHaveNoUnderscore() throws Exception {
        List<Path> fixtures = SparkFixtureAuditor.listFixtures(Path.of("..").toAbsolutePath().normalize());
        org.junit.jupiter.api.Assumptions.assumeFalse(fixtures.isEmpty(), "no spark fixtures");
        ReportConfig config = ReportConfig.builder().sparkFreshHours(24 * 365).build();
        List<String> bad = new ArrayList<>();
        for (Path fixture : fixtures) {
            JsonObject profile = SparkFixtureAuditor.parseFixture(fixture, config);
            for (String key : List.of("key_findings", "recommendations")) {
                if (!profile.has(key)) {
                    continue;
                }
                for (JsonElement el : profile.getAsJsonArray(key)) {
                    JsonObject row = el.getAsJsonObject();
                    for (String field : List.of("id", "rule_id", "related_finding_id")) {
                        if (row.has(field) && row.get(field).getAsString().startsWith("spark.")
                                && row.get(field).getAsString().indexOf('_') >= 0) {
                            bad.add(fixture.getFileName() + " " + field + "=" + row.get(field).getAsString());
                        }
                    }
                }
            }
        }
        assertTrue(bad.isEmpty(), "underscore left in emitted Spark ids: " + bad);
    }

    private static JsonObject byId(JsonArray array, String id) {
        for (JsonElement el : array) {
            if (id.equals(el.getAsJsonObject().get("id").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        return null;
    }

    private static Set<String> ids(JsonObject profile, String key) {
        Set<String> ids = new HashSet<>();
        for (JsonElement el : profile.getAsJsonArray(key)) {
            ids.add(el.getAsJsonObject().get("id").getAsString());
        }
        return ids;
    }

    private static JsonObject rollup(String modId, double ownPct, String topLabel) {
        JsonObject r = new JsonObject();
        r.addProperty("mod_id", modId);
        r.addProperty("own_pct", ownPct);
        r.addProperty("pct", ownPct);
        r.addProperty("top_label", topLabel);
        return r;
    }

    private static JsonObject profileOf(JsonObject... rollups) {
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

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }
}
