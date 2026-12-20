package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilder;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilderTestAccess;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.Source;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R13 T10: the Spark source family (own share, involvement, Create presence, log rows, compare card) is decided
 * by the spark.* rules. Q1: every platform-free mod at 8 % or more gets its own row. Create wording is chosen by
 * list.spark.create_mods, not by a mod id.
 */
class SparkSourceRulesTest {

    @AfterEach
    void uninstall() {
        AdviceRules.install(null);
    }

    // ---- Q1 and the row shape ----------------------------------------------------------------------------

    @Test
    void createAndOtherModShareOneRule() {
        JsonObject profile = profile(
                rollup("examplemod", 12.0, "ExampleTicker.tick"),
                rollup("create", 8.2, "ContinuousOBBCollider.collideMany"));
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();

        SparkRecommendationBuilderTestAccess.enrich(profile, limits(), sink);

        JsonObject top = finding(profile, "spark.source.own-share.examplemod");
        JsonObject create = finding(profile, "spark.source.own-share.create");
        assertNotNull(top, ids(profile).toString());
        assertNotNull(create, ids(profile).toString());
        assertEquals("spark.source.own-share", top.get("rule_id").getAsString());
        assertEquals("spark.source.own-share", create.get("rule_id").getAsString());
        assertEquals("spark.source.own-share", sink.get("spark.own-share:examplemod").ruleId());
        assertEquals("spark.source.own-share", sink.get("spark.own-share:create").ruleId());
    }

    @Test
    void ownShareRowIdsDiffer() {
        JsonObject profile = profile(
                rollup("aeronautics_bundled", 9.0, "Aero.tick"),
                rollup("create", 8.0, "ContinuousOBBCollider.collideMany"));

        SparkRecommendationBuilderTestAccess.enrich(profile, limits());

        JsonObject aero = finding(profile, "spark.source.own-share.aeronautics-bundled");
        JsonObject create = finding(profile, "spark.source.own-share.create");
        assertNotNull(aero, ids(profile).toString());
        assertNotNull(create, ids(profile).toString());
        assertEquals("aeronautics_bundled", aero.get("mod_id").getAsString());
        assertEquals("create", create.get("mod_id").getAsString());
        assertEquals("spark.source.own-share", aero.get("rule_id").getAsString());
        assertEquals("spark.source.own-share", create.get("rule_id").getAsString());
    }

    @Test
    void aThirdModAtEightPercentOrMoreGetsARowToo() {
        JsonObject profile = profile(
                rollup("examplemod", 12.0, "ExampleTicker.tick"),
                rollup("thirdmod", 9.5, "Third.run"),
                rollup("create", 8.2, "ContinuousOBBCollider.collideMany"),
                rollup("smallmod", 3.0, "Small.run"));

        SparkRecommendationBuilderTestAccess.enrich(profile, limits());

        List<String> own = new ArrayList<>();
        for (String id : ids(profile)) {
            if (id.startsWith("spark.source.own-share.")) {
                own.add(id);
            }
        }
        assertEquals(List.of("spark.source.own-share.examplemod", "spark.source.own-share.thirdmod",
                "spark.source.own-share.create"), own);
        // the compare card stays with the top mod only
        List<String> compare = new ArrayList<>();
        for (JsonElement el : profile.getAsJsonArray("recommendations")) {
            String id = el.getAsJsonObject().get("id").getAsString();
            if (id.startsWith("spark.compare.mod.")) {
                compare.add(id);
            }
        }
        assertEquals(List.of("spark.compare.mod.examplemod"), compare);
    }

    @Test
    void createBelowEightIsPresence() {
        JsonObject profile = profile(rollup("create", 4.0, "ContinuousOBBCollider.collideMany"));
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();

        SparkRecommendationBuilderTestAccess.enrich(profile, limits(), sink);

        assertNotNull(finding(profile, "spark.create.present"), ids(profile).toString());
        assertNull(finding(profile, "spark.source.own-share.create"), ids(profile).toString());
        assertEquals("spark.create.present", sink.get("spark.create-presence:create").ruleId());
    }

    @Test
    void createAtEightIsOwnShareNotPresence() {
        JsonObject profile = profile(rollup("create", 8.0, "ContinuousOBBCollider.collideMany"));

        SparkRecommendationBuilderTestAccess.enrich(profile, limits());

        assertNotNull(finding(profile, "spark.source.own-share.create"), ids(profile).toString());
        assertNull(finding(profile, "spark.create.present"), ids(profile).toString());
    }

    @Test
    void fifteenIsWarn() {
        assertEquals("info", ownShareSeverity(7.99, null));
        assertEquals("info", ownShareSeverity(8.0, "info"));
        assertEquals("info", ownShareSeverity(14.9, "info"));
        assertEquals("warn", ownShareSeverity(15.0, "warn"));
        assertEquals("warn", ownShareSeverity(40.0, "warn"));
    }

    private static String ownShareSeverity(double pct, String expectedWhenRow) {
        JsonObject profile = profile(rollup("examplemod", pct, "Example.tick"));
        SparkRecommendationBuilderTestAccess.enrich(profile, limits());
        JsonObject row = finding(profile, "spark.source.own-share.examplemod");
        if (expectedWhenRow == null) {
            assertNull(row, "no row under the cut");
            return "info";
        }
        assertNotNull(row, "row at " + pct);
        return row.get("severity").getAsString();
    }

    // ---- the limits and the list reach the rules --------------------------------------------------------------

    @Test
    void theOwnShareLimitMovesEveryRowInBothDirections() {
        JsonObject a = profile(rollup("examplemod", 9.0, "Example.tick"));
        SparkRecommendationBuilderTestAccess.enrich(a, limits());
        assertNotNull(finding(a, "spark.source.own-share.examplemod"));
        JsonObject b = profile(rollup("examplemod", 9.0, "Example.tick"));
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        SparkRecommendationBuilderTestAccess.enrich(b, moved("limit.spark.own_share_pct", 10.0), sink);
        assertNull(finding(b, "spark.source.own-share.examplemod"), ids(b).toString());
        JsonObject c = profile(rollup("examplemod", 12.0, "Example.tick"));
        SparkRecommendationBuilderTestAccess.enrich(c, moved("limit.spark.own_share_warn_pct", 11.0));
        assertEquals("warn", finding(c, "spark.source.own-share.examplemod").get("severity").getAsString());
    }

    @Test
    void theWarnLimitReachesTheRuleWrapper() {
        JsonObject lowWarn = profile(rollup("examplemod", 9.0, "Example.tick"));
        SparkRecommendationBuilderTestAccess.enrich(lowWarn, moved("limit.spark.own_share_warn_pct", 9.0));
        assertEquals("warn", finding(lowWarn, "spark.source.own-share.examplemod").get("severity").getAsString());
        JsonObject highWarn = profile(rollup("examplemod", 20.0, "Example.tick"));
        SparkRecommendationBuilderTestAccess.enrich(highWarn, moved("limit.spark.own_share_warn_pct", 30.0));
        assertEquals("info", finding(highWarn, "spark.source.own-share.examplemod").get("severity").getAsString());
    }

    @Test
    void createWordingFollowsTheSparkCreateListNotTheModId() {
        String createWord = RulebookText.say("text.spark.create_inspect_title", RulebookText.values());
        // shipped list holds only create: create gets the Create card
        JsonObject onList = profile(rollup("create", 12.0, "Foo.bar"));
        SparkRecommendationBuilderTestAccess.enrich(onList, limits());
        assertEquals(createWord, recommendation(onList, "spark.compare.mod.create").get("title").getAsString());
        // a list without create: the same mod gets the general mod card
        JsonObject offList = profile(rollup("create", 12.0, "Foo.bar"));
        SparkRecommendationBuilderTestAccess.enrich(offList, withList("list.spark.create_mods", List.of("othermod")));
        assertFalse(createWord.equals(recommendation(offList, "spark.compare.mod.create").get("title").getAsString()));
        // a moved list is what decides, so another id on it gets the Create card
        JsonObject other = profile(rollup("othermod", 12.0, "Foo.bar"));
        SparkRecommendationBuilderTestAccess.enrich(other, withList("list.spark.create_mods", List.of("othermod")));
        assertEquals(createWord, recommendation(other, "spark.compare.mod.othermod").get("title").getAsString());
        JsonObject below = profile(rollup("othermod", 4.0, "Foo.bar"));
        SparkRecommendationBuilderTestAccess.enrich(below, withList("list.spark.create_mods", List.of("othermod")));
        assertNotNull(finding(below, "spark.create.present"), ids(below).toString());
    }

    @Test
    void addonAtNinePercentGetsNoCreateWording() {
        String createWord = RulebookText.say("text.spark.create_inspect_title", RulebookText.values());
        JsonObject profile = profile(
                rollup("ponder", 9.0, "Ponder.tick"),
                rollup("create", 4.0, "ContinuousOBBCollider.collideMany"));

        SparkRecommendationBuilderTestAccess.enrich(profile, limits());

        // create keeps its HEAD presence row
        JsonObject presence = finding(profile, "spark.create.present");
        assertNotNull(presence, ids(profile).toString());
        assertEquals(4.0, presence.getAsJsonArray("evidence").get(0).getAsJsonObject().get("value").getAsDouble(), 0.001);
        // the addon gets a plain own-share row and no Create card
        assertNotNull(finding(profile, "spark.source.own-share.ponder"), ids(profile).toString());
        assertFalse(createWord.equals(recommendation(profile, "spark.compare.mod.ponder").get("title").getAsString()));
        assertNull(finding(profile, "spark.source.own-share.create"), ids(profile).toString());
    }

    @Test
    void createShareIsCreatesOwn() {
        // an addon is on the old ecosystem list; with create missing from the sample, no presence row appears
        JsonObject profile = profile(rollup("flywheel", 5.0, "Fly.tick"));
        SparkRecommendationBuilderTestAccess.enrich(profile, limits());
        assertNull(finding(profile, "spark.create.present"), ids(profile).toString());
        // and with both there, the presence number is create's, not the larger addon's
        JsonObject both = profile(rollup("flywheel", 6.0, "Fly.tick"), rollup("create", 2.0, "C.t"));
        SparkRecommendationBuilderTestAccess.enrich(both, limits());
        JsonObject presence = finding(both, "spark.create.present");
        assertNotNull(presence, ids(both).toString());
        assertEquals(2.0, presence.getAsJsonArray("evidence").get(0).getAsJsonObject().get("value").getAsDouble(), 0.001);
    }

    @Test
    void nonTopModAtFifteenIsWarn() {
        JsonObject profile = profile(
                rollup("examplemod", 30.0, "Example.tick"),
                rollup("thirdmod", 16.0, "Third.run"),
                rollup("fourthmod", 9.0, "Fourth.run"));
        SparkRecommendationBuilderTestAccess.enrich(profile, limits());
        assertEquals("warn", finding(profile, "spark.source.own-share.thirdmod").get("severity").getAsString());
        assertEquals("info", finding(profile, "spark.source.own-share.fourthmod").get("severity").getAsString());
    }

    // ---- odd answers: the rule won, the advisor refused it -----------------------------------------------------

    /** One family: how to build the input and run it, and an input where the family fires and one where not. */
    private record Case(String family, String key, java.util.function.Supplier<JsonObject> fires,
                        java.util.function.Supplier<JsonObject> quiet, boolean logs) {
    }

    private static List<Case> cases() {
        return List.of(
                new Case("spark.own-share", "examplemod",
                        () -> profile(rollup("examplemod", 12.0, "E.t")), () -> profile(rollup("examplemod", 3.0, "E.t")), false),
                new Case("spark.involvement", "examplemod",
                        () -> profile(rollup("examplemod", 3.0, "E.t", 50.0)),
                        () -> profile(rollup("examplemod", 3.0, "E.t", 10.0)), false),
                new Case("spark.create-presence", "create",
                        () -> profile(rollup("create", 4.0, "E.t")), () -> profile(rollup("create", 12.0, "E.t")), false),
                new Case("spark.compare", "examplemod",
                        () -> profile(rollup("examplemod", 12.0, "E.t")), () -> profile(rollup("examplemod", 3.0, "E.t")), false),
                new Case("spark.logs-observed", "othermod",
                        () -> logProfile("warning", 3), () -> logProfile("warning", 0), true),
                new Case("spark.logs-review", "othermod",
                        () -> logProfile("warning", 3), () -> logProfile("info", 3), true));
    }

    /** Runs the profile, with the log pass when the case is a log case. Returns the profile for comparison. */
    private static JsonObject run(Case c, JsonObject profile, Map<String, AdviceDecision> sink) {
        if (!c.logs()) {
            SparkRecommendationBuilderTestAccess.enrich(profile, limits(), sink);
            return profile;
        }
        SparkRecommendationBuilderTestAccess.enrich(profile, limits(), sink);
        JsonObject rec = profile.getAsJsonObject("__modrec");
        JsonArray recs = new JsonArray();
        recs.add(rec);
        profile.remove("__modrec");
        SparkRecommendationBuilderTestAccess.mergeModRecommendations(profile, recs, limits(), sink);
        return profile;
    }

    private static JsonObject logProfile(String severity, int count) {
        JsonObject p = profile(rollup("examplemod", 3.0, "E.t"));
        JsonArray hints = new JsonArray();
        JsonObject hint = new JsonObject();
        hint.addProperty("mod_id", "othermod");
        hints.add(hint);
        p.add("mod_hints", hints);
        JsonObject rec = new JsonObject();
        rec.addProperty("mod_id", "othermod");
        rec.addProperty("severity", severity);
        rec.addProperty("count", count);
        rec.addProperty("fix", "Update othermod");
        rec.addProperty("why", "The log names it");
        p.add("__modrec", rec);
        return p;
    }

    @Test
    void theShippedRulesAnswerEveryFamilyOnInputsWhereItFires() {
        for (Case c : cases()) {
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            run(c, c.fires().get(), sink);
            AdviceDecision d = sink.get(c.family() + ":" + c.key());
            assertNotNull(d, c.family() + " was asked: " + sink.keySet());
            assertFalse(d.fromFallback(), c.family() + " is answered by a rule, not the fallback");
        }
    }

    @Test
    void anOddVerdictFallsBack(@TempDir Path dir) throws Exception {
        for (Case c : cases()) {
            for (String verdict : new String[] {"mystery", "players_online"}) {
                oddCase(dir, c, verdict, "critical", true);
            }
        }
    }

    @Test
    void aBlankVerdictFallsBack(@TempDir Path dir) throws Exception {
        for (Case c : cases()) {
            for (String blank : new String[] {"\"\"", "\"   \""}) {
                oddCase(dir, c, blank, "critical", true);
            }
        }
    }

    @Test
    void aBadSeverityFallsBack(@TempDir Path dir) throws Exception {
        for (Case c : cases()) {
            for (String sev : new String[] {"blocker", "loud", "warn"}) {
                oddCase(dir, c, "mystery", sev, false);
            }
        }
    }

    private static void oddCase(Path dir, Case c, String verdict, String severity, boolean verdictIsOdd)
            throws Exception {
        for (boolean fires : new boolean[] {true, false}) {
            AdviceRules.install(null);
            JsonObject expected = run(c, (fires ? c.fires() : c.quiet()).get(), new LinkedHashMap<>());
            installOdd(dir, c.family(), verdict, severity);
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            JsonObject actual = run(c, (fires ? c.fires() : c.quiet()).get(), sink);
            AdviceDecision d = sink.get(c.family() + ":" + c.key());
            assertNotNull(d, c.family() + " was asked: " + sink.keySet());
            if (verdictIsOdd) {
                assertEquals("spark.odd.rule", d.ruleId(), c.family() + " " + verdict + ": the local rule won first");
            } else {
                assertTrue(d.fromFallback(), c.family() + " bad severity " + severity + ": decideAll fell back");
            }
            assertEquals(expected.toString(), actual.toString(),
                    c.family() + " " + verdict + "/" + severity + " fires=" + fires);
        }
    }

    @Test
    void aLocalRuleMayChangeTheSeverityWord(@TempDir Path dir) throws Exception {
        installOdd(dir, "spark.involvement", "involvement", "critical");
        JsonObject p = profile(rollup("examplemod", 3.0, "E.t", 50.0));
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        SparkRecommendationBuilderTestAccess.enrich(p, limits(), sink);
        assertEquals("spark.odd.rule", sink.get("spark.involvement:examplemod").ruleId());
        assertEquals("critical", finding(p, "spark.source.involvement.examplemod").get("severity").getAsString());
    }

    @Test
    void nonFiniteNumbersLetTheFrozenAnswerDecide() {
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        Map<String, AdviceDecision> used = SparkSourceRules.decide(
                SparkSourceRules.Mod.of("examplemod", Double.POSITIVE_INFINITY, null),
                Set.of(SparkSourceRules.OWN_SHARE), limits(), sink);
        assertEquals("own_share", used.get(SparkSourceRules.OWN_SHARE).verdict());
        assertTrue(sink.get("spark.own-share:examplemod").fromFallback());
    }

    @Test
    void factNamesAreTheKeysOfTheBag() {
        Set<String> keys = new java.util.LinkedHashSet<>();
        List<SparkSourceRules.Mod> mods = List.of(
                new SparkSourceRules.Mod("create", 9.0, 30.0, 3, true),
                SparkSourceRules.Mod.of("examplemod", 1.0, null));
        for (SparkSourceRules.Mod m : mods) {
            Facts bag = SparkSourceRules.bag(m, limits());
            for (String name : SparkSourceRules.factNames()) {
                if (bag.get(name).isPresent()) {
                    keys.add(name);
                }
            }
            for (String name : bag.own()) {
                assertTrue(SparkSourceRules.factNames().contains(name), name);
            }
        }
        assertEquals(SparkSourceRules.factNames(), keys);
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private static void installOdd(Path dir, String family, String verdict, String severity) throws Exception {
        boolean bad = !List.of("critical", "warning", "info").contains(severity);
        Path f = dir.resolve("rules/spark/odd/rule.yaml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "id: spark.odd.rule\nshows_on: advice\npriority: 1000\n"
                + "applies_to: { minecraft: [all versions], loader: [all loaders] }\n"
                + "when: { fact: spark.source.own_pct, present: true }\n"
                + "result: { verdict: " + verdict + ", severity: " + (bad ? "info" : severity)
                + ", data: { family: " + family + " } }\n"
                + "text: { title: Odd, summary: Odd. }\n", StandardCharsets.UTF_8);
        var r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        if (bad) {
            for (var rule : r.book().rules()) {
                if (rule.id().equals("spark.odd.rule")) {
                    Field spec = rule.getClass().getDeclaredField("resultSpec");
                    spec.setAccessible(true);
                    Map<String, Object> changed = new LinkedHashMap<>(rule.resultSpec());
                    changed.put("severity", severity);
                    spec.set(rule, changed);
                }
            }
        }
        AdviceRules.install(new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(),
                Map.of(), r.book().factsRead())));
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    private static LimitResolver moved(String name, Object value) {
        Rulebook b = RulebookService.builtinBook();
        Map<String, Object> nums = new LinkedHashMap<>(b.limits());
        nums.put(name, value);
        return LimitResolver.bookOnly(new Rulebook(b.id(), b.version(), b.rules(), nums, b.lists(), b.text(),
                b.factsRead(), b.minWatchtower(), b.maxWatchtower()));
    }

    private static LimitResolver withList(String name, List<String> items) {
        Rulebook b = RulebookService.builtinBook();
        Map<String, List<String>> lists = new LinkedHashMap<>(b.lists());
        lists.put(name, items);
        return LimitResolver.bookOnly(new Rulebook(b.id(), b.version(), b.rules(), b.limits(), lists, b.text(),
                b.factsRead(), b.minWatchtower(), b.maxWatchtower()));
    }

    private static JsonObject finding(JsonObject profile, String id) {
        for (JsonElement el : profile.getAsJsonArray("key_findings")) {
            if (id.equals(el.getAsJsonObject().get("id").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        return null;
    }

    private static JsonObject recommendation(JsonObject profile, String id) {
        for (JsonElement el : profile.getAsJsonArray("recommendations")) {
            if (id.equals(el.getAsJsonObject().get("id").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        throw new AssertionError("no recommendation " + id);
    }

    private static List<String> ids(JsonObject profile) {
        List<String> out = new ArrayList<>();
        for (JsonElement el : profile.getAsJsonArray("key_findings")) {
            out.add(el.getAsJsonObject().get("id").getAsString());
        }
        return out;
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

    private static JsonObject rollup(String modId, double ownPct, String topLabel) {
        JsonObject r = new JsonObject();
        r.addProperty("mod_id", modId);
        r.addProperty("own_pct", ownPct);
        r.addProperty("pct", ownPct);
        r.addProperty("top_label", topLabel);
        return r;
    }

    private static JsonObject rollup(String modId, double ownPct, String topLabel, double involvement) {
        JsonObject r = rollup(modId, ownPct, topLabel);
        r.addProperty("involvement_pct", involvement);
        return r;
    }
}
