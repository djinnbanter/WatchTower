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
import dev.mcstatus.watchtower.core.rulebook.Source;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R13 T11: the capture, tick, quality, timeline and capacity findings of a Spark profile are decided by the
 * spark.* rules, and the header grade (D11) follows the tick finding.
 */
class SparkProfileRulesTest {

    @AfterEach
    void uninstall() {
        AdviceRules.install(null);
    }

    // ---- the shipped rules answer every family --------------------------------------------------------------

    /** One family: an input where it fires and one where it does not. */
    private record Case(String family, String verdict, Supplier<JsonObject> fires, Supplier<JsonObject> quiet) {
    }

    private static List<Case> cases() {
        return List.of(
                new Case(SparkProfileRules.CAPTURE_MODE, "capture_mode", () -> base(), () -> base()),
                new Case(SparkProfileRules.TICK_HEALTH, "tick_health", () -> base(),
                        () -> {
                            JsonObject p = base();
                            p.addProperty("mode", "allocation");
                            return p;
                        }),
                new Case(SparkProfileRules.SHORT_CAPTURE, "short_capture",
                        () -> withDuration(10), () -> withDuration(60)),
                new Case(SparkProfileRules.STALE_CAPTURE, "stale_capture",
                        () -> withFresh(false), () -> withFresh(true)),
                new Case(SparkProfileRules.TICK_FILTERED, "tick_filtered",
                        () -> withThreshold(20), () -> withThreshold(0)),
                new Case(SparkProfileRules.LAG, "sustained_lag",
                        () -> withTimeline(new double[] {25, 90, 80}, new double[] {1000, 1000, 1000},
                                new double[] {500, 500, 500}),
                        () -> withTimeline(new double[] {20, 30, 25}, new double[] {1000, 1000, 1000},
                                new double[] {500, 500, 500})),
                new Case(SparkProfileRules.ENTITIES_ALIGNED, "entities_aligned",
                        () -> withTimeline(new double[] {20, 90, 20, 20, 20}, new double[] {1000, 1500, 1000, 1000, 1000},
                                new double[] {500, 500, 500, 500, 500}),
                        () -> withTimeline(new double[] {20, 90, 20, 20, 20}, new double[] {1000, 1000, 1000, 1000, 1000},
                                new double[] {500, 500, 500, 500, 500})),
                new Case(SparkProfileRules.CHUNKS_ALIGNED, "chunks_aligned",
                        () -> withTimeline(new double[] {20, 90, 20, 20, 20}, new double[] {1000, 1000, 1000, 1000, 1000},
                                new double[] {500, 900, 500, 500, 500}),
                        () -> withTimeline(new double[] {20, 90, 20, 20, 20}, new double[] {1000, 1000, 1000, 1000, 1000},
                                new double[] {500, 500, 500, 500, 500})),
                new Case(SparkProfileRules.IDLE_SHARE, "idle_share",
                        () -> withIdle(55), () -> withIdle(5)));
    }

    @Test
    void theShippedRulesAnswerEveryFamilyOnInputsWhereItFires() {
        for (Case c : cases()) {
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            SparkRecommendationBuilderTestAccess.enrich(c.fires().get(), limits(), sink);
            AdviceDecision d = sink.get(c.family());
            assertNotNull(d, c.family() + " was asked: " + sink.keySet());
            assertFalse(d.fromFallback(), c.family() + " is answered by a rule, not the fallback");
            assertEquals(c.verdict(), d.verdict(), c.family());
        }
    }

    @Test
    void quietInputsPrintNothing() {
        for (Case c : cases()) {
            if (c.family().equals(SparkProfileRules.CAPTURE_MODE)) {
                continue;
            }
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            SparkRecommendationBuilderTestAccess.enrich(c.quiet().get(), limits(), sink);
            assertEquals("", sink.get(c.family()).verdict(), c.family() + " has nothing to say");
        }
    }

    @Test
    void theLagRuleSplitsSustainedFromIsolated() {
        JsonObject sustained = withTimeline(new double[] {25, 90, 80}, new double[] {1, 1, 1}, new double[] {1, 1, 1});
        SparkRecommendationBuilderTestAccess.enrich(sustained, limits());
        assertEquals("warn", finding(sustained, "spark.timeline.sustained-lag").get("severity").getAsString());
        assertNull(finding(sustained, "spark.timeline.isolated-lag"));

        JsonObject isolated = withTimeline(new double[] {20, 90, 20}, new double[] {1, 1, 1}, new double[] {1, 1, 1});
        SparkRecommendationBuilderTestAccess.enrich(isolated, limits());
        assertEquals("info", finding(isolated, "spark.timeline.isolated-lag").get("severity").getAsString());
        assertNull(finding(isolated, "spark.timeline.sustained-lag"));
    }

    @Test
    void aSingleHitchInMinutesNearTwentyIsNotSustainedLag() {
        JsonObject p = withTimelineTps(new double[] {19.3, 19.5, 19.9, 19.6, 19.4}, new double[] {55, 58, 52, 1600, 57});
        SparkRecommendationBuilderTestAccess.enrich(p, limits());
        assertNull(finding(p, "spark.timeline.sustained-lag"));
    }

    /** LL2 #22, lab capture vKTNS0Ybw3: a spike in every minute while the median tick stays low is not lasting lag. */
    @Test
    void aSpikeInEveryMinuteWithALowMedianIsNotSustainedLag() {
        JsonObject p = withTimelineTps(new double[] {19.3, 19.9}, new double[] {1630, 82});
        JsonArray rows = p.getAsJsonArray("timeline");
        rows.get(0).getAsJsonObject().addProperty("mspt_median", 2.0);
        rows.get(1).getAsJsonObject().addProperty("mspt_median", 4.5);
        SparkRecommendationBuilderTestAccess.enrich(p, limits());
        assertNull(finding(p, "spark.timeline.sustained-lag"));
    }

    @Test
    void aHighMedianInEveryMinuteIsSustainedLag() {
        JsonObject p = withTimelineTps(new double[] {19.0, 19.2}, new double[] {140, 150});
        JsonArray rows = p.getAsJsonArray("timeline");
        rows.get(0).getAsJsonObject().addProperty("mspt_median", 75.0);
        rows.get(1).getAsJsonObject().addProperty("mspt_median", 80.0);
        SparkRecommendationBuilderTestAccess.enrich(p, limits());
        assertNotNull(finding(p, "spark.timeline.sustained-lag"));
    }

    @Test
    void minutesUnderTheWarnLimitAreSustainedLag() {
        JsonObject p = withTimelineTps(new double[] {16.0, 15.5, 16.5, 19.8}, new double[] {40, 45, 40, 30});
        SparkRecommendationBuilderTestAccess.enrich(p, limits());
        assertNotNull(finding(p, "spark.timeline.sustained-lag"));
    }

    // ---- an odd answer never reaches a row ------------------------------------------------------------------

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
        AdviceRules.install(null);
        JsonObject expected = c.fires().get();
        SparkRecommendationBuilderTestAccess.enrich(expected, limits(), new LinkedHashMap<>());
        installOdd(dir, c.family(), verdict, severity);
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        JsonObject actual = c.fires().get();
        SparkRecommendationBuilderTestAccess.enrich(actual, limits(), sink);
        AdviceDecision d = sink.get(c.family());
        assertNotNull(d, c.family() + " was asked: " + sink.keySet());
        if (verdictIsOdd) {
            assertEquals("spark.odd.rule", d.ruleId(), c.family() + " " + verdict + ": the local rule won first");
        } else {
            assertTrue(d.fromFallback(), c.family() + " bad severity " + severity + ": decideAll fell back");
        }
        assertEquals(expected.toString(), actual.toString(), c.family() + " " + verdict + "/" + severity);
    }

    @Test
    void aLocalRuleMayChangeTheSeverityWord(@TempDir Path dir) throws Exception {
        installOdd(dir, SparkProfileRules.IDLE_SHARE, "idle_share", "critical");
        JsonObject p = withIdle(25);
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        SparkRecommendationBuilderTestAccess.enrich(p, limits(), sink);
        assertEquals("spark.odd.rule", sink.get(SparkProfileRules.IDLE_SHARE).ruleId());
        assertEquals("critical", finding(p, "spark.capacity.idle-share").get("severity").getAsString());
    }

    @Test
    void nonFiniteNumbersLetTheFrozenAnswerDecide() {
        SparkProfileRules.Inputs in = new SparkProfileRules.Inputs(false, Double.NaN, 40.0, null, 60.0, true, 0.0,
                null, null);
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        Map<String, AdviceDecision> used = SparkProfileRules.decide(in, limits(), sink);
        assertEquals("tick_health", used.get(SparkProfileRules.TICK_HEALTH).verdict());
        assertTrue(sink.get(SparkProfileRules.TICK_HEALTH).fromFallback());
    }

    @Test
    void factNamesAreTheKeysOfTheBag() {
        Set<String> keys = new LinkedHashSet<>();
        SparkProfileRules.Timeline t = new SparkProfileRules.Timeline(3, 2, 1, 90, 1000, 1500, 1, 500, 900, 1);
        SparkProfileRules.Inputs full = new SparkProfileRules.Inputs(false, 15.0, 70.0, 300.0, 20.0, false, 20.0, t,
                25.0);
        Facts bag = SparkProfileRules.bag(full);
        for (String name : SparkProfileRules.factNames()) {
            if (bag.get(name).isPresent()) {
                keys.add(name);
            }
        }
        for (String name : bag.own()) {
            assertTrue(SparkProfileRules.factNames().contains(name), name);
        }
        assertEquals(SparkProfileRules.factNames(), keys);
    }

    // ---- the tick rules read the six limits -------------------------------------------------------------------

    @Test
    void theShippedTickRulesMatchTheFrozenAnswerOnEveryEdge() {
        SparkCuts cuts = SparkCuts.of(limits());
        Double[] tpsValues = {null, 10.0, 11.99, 12.0, 14.0, 16.99, 17.0, 19.9};
        Double[] msptValues = {null, 30.0, 60.0, 60.5, 100.0, 100.5};
        Double[] maxValues = {null, 100.0, 249.0, 250.0, 999.0, 1000.0, 1500.0};
        for (Double tps : tpsValues) {
            for (Double mspt : msptValues) {
                for (Double max : maxValues) {
                    SparkProfileRules.Inputs in = new SparkProfileRules.Inputs(false, tps, mspt, max, null, null,
                            null, null, null);
                    AdviceDecision used = SparkProfileRules.decide(in, limits(), null).get(SparkProfileRules.TICK_HEALTH);
                    AdviceDecision frozen = SparkProfileRules.frozen(SparkProfileRules.TICK_HEALTH, in, cuts);
                    String at = tps + "/" + mspt + "/" + max;
                    assertEquals(frozen.verdict(), used.verdict(), at);
                    if (!frozen.verdict().isEmpty()) {
                        assertEquals(SparkProfileRules.severity(frozen), SparkProfileRules.severity(used), at);
                    }
                }
            }
        }
    }

    @Test
    void movedTickLimitsReachTheRules() {
        SparkProfileRules.Inputs in = new SparkProfileRules.Inputs(false, 15.0, 40.0, null, null, null, null, null,
                null);
        assertEquals("warn", SparkProfileRules.severity(
                SparkProfileRules.decide(in, limits(), null).get(SparkProfileRules.TICK_HEALTH)));
        assertEquals("critical", SparkProfileRules.severity(SparkProfileRules.decide(in,
                moved("limit.spark.tick_tps_critical", 16.0), null).get(SparkProfileRules.TICK_HEALTH)));
        assertEquals("info", SparkProfileRules.severity(SparkProfileRules.decide(in,
                moved("limit.spark.tick_tps_warn", 14.0), null).get(SparkProfileRules.TICK_HEALTH)));
    }

    @Test
    void aMax5mOnlyProfileGetsAWarningTickFinding() {
        JsonObject p = base();
        p.getAsJsonObject("context").remove("tps_1m");
        p.getAsJsonObject("context").remove("mspt_p95_1m");
        p.getAsJsonObject("context").addProperty("mspt_max_5m", 1500.0);
        SparkRecommendationBuilderTestAccess.enrich(p, limits());
        // B3: the 5 minute max alone no longer grades the tick; it can predate the capture. Without a timeline it is info.
        assertEquals("info", finding(p, "spark.tick.health").get("severity").getAsString());
    }

    // ---- LL2 #22: one hitch alone is not critical ----------------------------------------------------------------

    private static AdviceDecision tick(Double tps, Double p95, Double max) {
        SparkProfileRules.Inputs in = new SparkProfileRules.Inputs(false, tps, p95, max, null, null, null,
                max == null ? null : worstOnly(max), null);
        return SparkProfileRules.decide(in, limits(), null).get(SparkProfileRules.TICK_HEALTH);
    }

    private static SparkProfileRules.Timeline worstOnly(double worst) {
        return new SparkProfileRules.Timeline(6, 0, 0, worst, 1000, 1000, 0, 500, 500, 0);
    }

    @Test
    void longTickGradesOnCaptureWorstTick() {
        // CXrvhrNd1R: the 5 minute max is 5021.68 ms, the capture's own worst tick is 386.28 ms.
        SparkProfileRules.Inputs real = new SparkProfileRules.Inputs(false, 19.26, 61.92, 5021.68, null, null, null,
                worstOnly(386.28), null);
        assertEquals("warn", SparkProfileRules.severity(
                SparkProfileRules.decide(real, limits(), null).get(SparkProfileRules.TICK_HEALTH)));
        // The staging profile: 5 minute max 174.98 ms, capture worst 4.89 ms.
        SparkProfileRules.Inputs staging = new SparkProfileRules.Inputs(false, 20.0, 3.0, 174.98, null, null, null,
                worstOnly(4.89), null);
        assertEquals("info", SparkProfileRules.severity(
                SparkProfileRules.decide(staging, limits(), null).get(SparkProfileRules.TICK_HEALTH)));
        // No timeline: the long-tick branch does not fire.
        SparkProfileRules.Inputs none = new SparkProfileRules.Inputs(false, 20.0, 3.0, 5000.0, null, null, null, null,
                null);
        assertEquals("info", SparkProfileRules.severity(
                SparkProfileRules.decide(none, limits(), null).get(SparkProfileRules.TICK_HEALTH)));
        assertTrue(SparkProfileRules.bag(none).get("spark.timeline.worst_mspt").isEmpty());
        assertEquals(386.28, ((Number) SparkProfileRules.bag(real).get("spark.timeline.worst_mspt").orElseThrow())
                .doubleValue(), 0.001);
    }

    @Test
    void idleShareNeedsHalfTheThread() {
        for (double[] c : new double[][] {{40, 0}, {49.9, 0}, {50, 1}, {80, 1}}) {
            SparkProfileRules.Inputs in = new SparkProfileRules.Inputs(false, null, null, null, null, null, null, null,
                    c[0]);
            SparkCuts cuts = SparkCuts.of(limits());
            AdviceDecision used = SparkProfileRules.decide(in, limits(), null).get(SparkProfileRules.IDLE_SHARE);
            AdviceDecision frozen = SparkProfileRules.frozen(SparkProfileRules.IDLE_SHARE, in, cuts);
            assertEquals(c[1] == 1, SparkProfileRules.fires(used), "rule at " + c[0]);
            assertEquals(c[1] == 1, SparkProfileRules.fires(frozen), "frozen at " + c[0]);
        }
    }

    @Test
    void alignedRulesNeedFiveWindows() {
        // A chunk rise at the worst window; 3 windows is too few, 6 is enough. isolated-lag needs more than one window.
        for (int[] c : new int[][] {{3, 0}, {6, 1}}) {
            SparkProfileRules.Timeline t = new SparkProfileRules.Timeline(c[0], 1, 1, 90, 1000, 1000, 1, 500, 900, 1);
            SparkProfileRules.Inputs in = new SparkProfileRules.Inputs(false, null, null, null, null, null, null, t, null);
            AdviceDecision used = SparkProfileRules.decide(in, limits(), null).get(SparkProfileRules.CHUNKS_ALIGNED);
            AdviceDecision frozen = SparkProfileRules.frozen(SparkProfileRules.CHUNKS_ALIGNED, in,
                    SparkCuts.of(limits()));
            assertEquals(c[1] == 1, SparkProfileRules.fires(used), "rule with " + c[0] + " windows");
            assertEquals(c[1] == 1, SparkProfileRules.fires(frozen), "frozen with " + c[0] + " windows");
        }
        SparkProfileRules.Timeline one = new SparkProfileRules.Timeline(1, 1, 0, 90, 1000, 1000, 0, 500, 500, 0);
        SparkProfileRules.Inputs in = new SparkProfileRules.Inputs(false, null, null, null, null, null, null, one, null);
        assertFalse(SparkProfileRules.fires(SparkProfileRules.decide(in, limits(), null).get(SparkProfileRules.LAG)),
                "isolated-lag with one window");
    }

    @Test
    void singleHitchIsNotCritical() {
        AdviceDecision d = tick(19.9, 2.0, 1600.0);
        assertEquals("tick_health", d.verdict());
        assertEquals("warn", SparkProfileRules.severity(d));
        assertEquals("spark.tick.single-stall", d.ruleId());
        // The rule's own words; the numbers fill in from the facts where the row is shown.
        String summary = null;
        for (var rule : RulebookService.builtinBook().rules()) {
            if (rule.id().equals("spark.tick.single-stall")) {
                summary = String.valueOf(rule.textSpec().get("summary"));
            }
        }
        assertEquals("The longest tick in the last 5 minutes took {spark.tick.mspt_max_5m:int} ms. It may have happened "
                + "before this capture started. 95% of ticks finished within {spark.tick.mspt_p95_1m:int} ms, so this "
                + "was a single stall, not ongoing lag.", summary);
    }

    @Test
    void hitchWithHighP95IsCritical() {
        AdviceDecision d = tick(19.9, 70.0, 1600.0);
        assertEquals("critical", SparkProfileRules.severity(d));
        assertEquals("spark.tick.health-critical", d.ruleId());
    }

    @Test
    void hitchWithLowTpsIsCritical() {
        assertEquals("critical", SparkProfileRules.severity(tick(15.0, 2.0, 1600.0)));
    }

    @Test
    void lowTpsStillCritical() {
        assertEquals("critical", SparkProfileRules.severity(tick(11.0, 2.0, null)));
    }

    // ---- D11: the header grade follows the tick finding ---------------------------------------------------------

    @Test
    void headerGradeMatchesFinding() {
        Object[][] cases = {
                {11.0, 30.0, "critical", "critical"},
                {16.0, 50.0, "warn", "degraded"},
                {19.0, 30.0, "info", "healthy"}};
        for (Object[] c : cases) {
            JsonObject p = base();
            p.getAsJsonObject("context").addProperty("tps_1m", (Double) c[0]);
            p.getAsJsonObject("context").addProperty("mspt_p95_1m", (Double) c[1]);
            p.getAsJsonObject("verdict").addProperty("grade", "unset");
            SparkRecommendationBuilderTestAccess.enrich(p, limits());
            assertEquals(c[2], finding(p, "spark.tick.health").get("severity").getAsString(), "tps " + c[0]);
            assertEquals(c[3], p.getAsJsonObject("verdict").get("grade").getAsString(), "tps " + c[0]);
        }
    }

    @Test
    void theGradeFollowsALocalRuleThatMovesTheFinding(@TempDir Path dir) throws Exception {
        installOdd(dir, SparkProfileRules.TICK_HEALTH, "tick_health", "warning");
        JsonObject p = base();
        p.getAsJsonObject("context").addProperty("tps_1m", 19.5);
        p.getAsJsonObject("context").addProperty("mspt_p95_1m", 20.0);
        p.getAsJsonObject("verdict").addProperty("grade", "healthy");
        SparkRecommendationBuilderTestAccess.enrich(p, limits());
        assertEquals("warn", finding(p, "spark.tick.health").get("severity").getAsString());
        assertEquals("degraded", p.getAsJsonObject("verdict").get("grade").getAsString());
    }

    @Test
    void anAllocationProfileKeepsItsGrade(@TempDir Path dir) throws Exception {
        JsonObject shipped = base();
        shipped.addProperty("mode", "allocation");
        shipped.getAsJsonObject("verdict").addProperty("grade", "degraded");
        SparkRecommendationBuilderTestAccess.enrich(shipped, limits());
        assertNull(finding(shipped, "spark.tick.health"));
        assertEquals("degraded", shipped.getAsJsonObject("verdict").get("grade").getAsString());

        // even a local rule that does print a tick row does not move an allocation grade
        installOdd(dir, SparkProfileRules.TICK_HEALTH, "tick_health", "critical");
        JsonObject local = base();
        local.addProperty("mode", "allocation");
        local.getAsJsonObject("verdict").addProperty("grade", "degraded");
        SparkRecommendationBuilderTestAccess.enrich(local, limits());
        assertEquals("degraded", local.getAsJsonObject("verdict").get("grade").getAsString());
        assertNull(finding(local, "spark.tick.health"), "no tick row on an allocation profile");
    }

    @Test
    void aLocalRuleCannotPrintAlignedRowsWithoutData(@TempDir Path dir) throws Exception {
        for (String family : List.of(SparkProfileRules.ENTITIES_ALIGNED, SparkProfileRules.CHUNKS_ALIGNED)) {
            String verdict = family.equals(SparkProfileRules.ENTITIES_ALIGNED) ? "entities_aligned" : "chunks_aligned";
            installOdd(dir, family, verdict, "info");
            JsonObject p = base();
            JsonArray rows = new JsonArray();
            for (double mspt : new double[] {20, 90, 20}) {
                JsonObject row = new JsonObject();
                row.addProperty("tps", 20.0);
                row.addProperty("mspt_max", mspt);
                rows.add(row);
            }
            p.add("timeline", rows);
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            SparkRecommendationBuilderTestAccess.enrich(p, limits(), sink);
            assertEquals("spark.odd.rule", sink.get(family).ruleId(), family + ": the local rule did answer");
            assertNull(finding(p, "spark.timeline.entities-aligned"), family);
            assertNull(finding(p, "spark.timeline.chunks-aligned"), family);
            assertFalse(p.toString().contains("Infinity"), family);
        }
    }

    @Test
    void noTickFindingKeepsTheGradeFromTheLimits() {
        JsonObject p = base();
        p.getAsJsonObject("context").remove("tps_1m");
        p.getAsJsonObject("context").remove("mspt_p95_1m");
        p.getAsJsonObject("verdict").addProperty("grade", "healthy");
        SparkRecommendationBuilderTestAccess.enrich(p, limits());
        assertNull(finding(p, "spark.tick.health"));
        assertEquals("healthy", p.getAsJsonObject("verdict").get("grade").getAsString());
    }

    // ---- no tick number in Java ------------------------------------------------------------------------------

    private static final String TICK_NUMBER = "(12|17|100|60|1000|250)(\\.0+)?[dDfFlL]?\\b";
    private static final Pattern TICK_LITERAL = Pattern.compile(
            "(tps|mspt|Mspt|Tps|max5m|Max5m|hitch|Hitch)\\w*\\s*(<=|>=|<|>)\\s*\\(?\\s*" + TICK_NUMBER);
    private static final Pattern TICK_LITERAL_BARE = Pattern.compile("(<=|>=|<|>)\\s*" + TICK_NUMBER);

    @Test
    void theTickLiteralGrepCatchesEveryNumberForm() {
        for (String line : List.of("tps < 12", "tps < 12d", "tps<12.0", "mspt > 100f", "msptMax5m >= 1000L",
                "mspt > 60.00", "hitchMs >= 250D")) {
            assertTrue(TICK_LITERAL.matcher(line).find(), line);
        }
        for (String line : List.of("tps < 12d", "x >= 1000L", "y > 100f", "z <= 17.0", "w > 250")) {
            assertTrue(TICK_LITERAL_BARE.matcher(line).find(), line);
        }
        for (String line : List.of("tps < cuts.tpsCritical()", "duration < 30", "mspt > 1200", "mspt > 0")) {
            assertFalse(TICK_LITERAL.matcher(line).find(), line);
            assertFalse(TICK_LITERAL_BARE.matcher(line).find(), line);
        }
    }

    @Test
    void noTickLiteralOutsideTheLimits() throws Exception {
        Pattern literal = TICK_LITERAL;
        Path dir = Path.of("src/main/java/dev/mcstatus/watchtower/core/collect");
        for (String name : List.of("spark/SparkParser.java", "spark/SparkRecommendationBuilder.java",
                "SparkProfileRules.java",
                "SparkProfileBuilder.java")) {
            String source = Files.readString(dir.resolve(name));
            Matcher m = literal.matcher(source);
            List<String> hits = new java.util.ArrayList<>();
            while (m.find()) {
                hits.add(m.group());
            }
            assertTrue(hits.isEmpty(), name + " compares a tick number to a literal: " + hits);
        }
        String parser = Files.readString(dir.resolve("spark/SparkParser.java"));
        int from = parser.indexOf("private static JsonObject buildVerdict(");
        int to = parser.indexOf("private static String engineLabel(");
        assertTrue(from > 0 && to > from, "buildVerdict region found");
        Matcher bare = TICK_LITERAL_BARE.matcher(parser.substring(from, to));
        List<String> hits = new java.util.ArrayList<>();
        while (bare.find()) {
            hits.add(bare.group());
        }
        assertTrue(hits.isEmpty(), "buildVerdict compares to a tick literal: " + hits);
    }

    // ---- equal edges: at, just below, just above, against the frozen answer ------------------------------------

    private static String verdictOf(SparkProfileRules.Inputs in, String family) {
        String used = SparkProfileRules.decide(in, limits(), null).get(family).verdict();
        String frozen = SparkProfileRules.frozen(family, in, SparkCuts.of(limits())).verdict();
        assertEquals(frozen, used, family + " rule and frozen answer agree");
        return used;
    }

    private static SparkProfileRules.Inputs timelineInputs(SparkProfileRules.Timeline t) {
        return new SparkProfileRules.Inputs(false, null, null, null, null, null, null, t, null);
    }

    @Test
    void captureDurationEdge() {
        for (double[] c : new double[][] {{29.9, 1}, {30.0, 0}, {30.1, 0}}) {
            SparkProfileRules.Inputs in = new SparkProfileRules.Inputs(false, null, null, null, c[0], null, null,
                    null, null);
            assertEquals(c[1] == 1 ? "short_capture" : "", verdictOf(in, SparkProfileRules.SHORT_CAPTURE), "" + c[0]);
        }
    }

    @Test
    void idleShareEdge() {
        for (double[] c : new double[][] {{49.9, 0}, {50.0, 1}, {50.1, 1}}) {
            SparkProfileRules.Inputs in = new SparkProfileRules.Inputs(false, null, null, null, null, null, null,
                    null, c[0]);
            assertEquals(c[1] == 1 ? "idle_share" : "", verdictOf(in, SparkProfileRules.IDLE_SHARE), "" + c[0]);
        }
    }

    @Test
    void sustainedLagEdgeAtHalfTheWindows() {
        // size 4: 1 breached is below half, 2 is exactly half (isolated), 3 is above half (sustained)
        Object[][] cases = {{0, ""}, {1, "isolated_lag"}, {2, "isolated_lag"}, {3, "sustained_lag"},
                {4, "sustained_lag"}};
        for (Object[] c : cases) {
            SparkProfileRules.Timeline t = new SparkProfileRules.Timeline(4, (Integer) c[0], 0, 90, 1, 1, 0, 1, 1, 0);
            assertEquals(c[1], verdictOf(timelineInputs(t), SparkProfileRules.LAG), "breached " + c[0]);
        }
        // one window of one: nothing to call isolated (B8)
        SparkProfileRules.Timeline one = new SparkProfileRules.Timeline(1, 1, 0, 90, 1, 1, 0, 1, 1, 0);
        assertEquals("", verdictOf(timelineInputs(one), SparkProfileRules.LAG));
        // two of two breached is a majority with more than one window
        SparkProfileRules.Timeline two = new SparkProfileRules.Timeline(2, 2, 0, 90, 1, 1, 0, 1, 1, 0);
        assertEquals("sustained_lag", verdictOf(timelineInputs(two), SparkProfileRules.LAG));
    }

    @Test
    void alignedRiseEdge() {
        // min 1000: the rise must reach max(100, 10 %) = 100
        Object[][] cases = {{1099.0, ""}, {1100.0, "entities_aligned"}, {1101.0, "entities_aligned"}};
        for (Object[] c : cases) {
            SparkProfileRules.Timeline t = new SparkProfileRules.Timeline(5, 1, 1, 90, 1000, (Double) c[0], 1,
                    1000, 1000, 0);
            assertEquals(c[1], verdictOf(timelineInputs(t), SparkProfileRules.ENTITIES_ALIGNED), "entities " + c[0]);
            SparkProfileRules.Timeline k = new SparkProfileRules.Timeline(5, 1, 1, 90, 1000, 1000, 0, 1000,
                    (Double) c[0], 1);
            assertEquals(((String) c[1]).replace("entities", "chunks"),
                    verdictOf(timelineInputs(k), SparkProfileRules.CHUNKS_ALIGNED), "chunks " + c[0]);
        }
        // a small base: the 100 floor decides (min 500, 10 % is 50)
        SparkProfileRules.Timeline floor = new SparkProfileRules.Timeline(5, 1, 1, 90, 500, 600, 1, 1, 1, 0);
        assertEquals("entities_aligned", verdictOf(timelineInputs(floor), SparkProfileRules.ENTITIES_ALIGNED));
        SparkProfileRules.Timeline under = new SparkProfileRules.Timeline(5, 1, 1, 90, 500, 599, 1, 1, 1, 0);
        assertEquals("", verdictOf(timelineInputs(under), SparkProfileRules.ENTITIES_ALIGNED));
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    private static void installOdd(Path dir, String family, String verdict, String severity) throws Exception {
        boolean bad = !List.of("critical", "warning", "info").contains(severity);
        Path f = dir.resolve("rules/spark/odd/rule.yaml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "id: spark.odd.rule\nshows_on: advice\npriority: 1000\n"
                + "applies_to: { minecraft: [all versions], loader: [all loaders] }\n"
                + "when: { fact: spark.capture.is_allocation, present: true }\n"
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

    private static JsonObject finding(JsonObject profile, String id) {
        for (JsonElement el : profile.getAsJsonArray("key_findings")) {
            if (id.equals(el.getAsJsonObject().get("id").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        return null;
    }

    /** An execution profile with a tick context (18 TPS, 55 ms p95), a 60 second window and no timeline. */
    private static JsonObject base() {
        JsonObject profile = new JsonObject();
        profile.addProperty("mode", "execution");
        profile.addProperty("fresh", true);
        JsonObject context = new JsonObject();
        context.addProperty("tps_1m", 18.0);
        context.addProperty("mspt_p95_1m", 55.0);
        profile.add("context", context);
        profile.add("system", new JsonObject());
        JsonObject capture = new JsonObject();
        capture.add("profiler_settings", new JsonObject());
        profile.add("capture", capture);
        JsonObject window = new JsonObject();
        window.addProperty("duration_sec", 60.0);
        profile.add("window", window);
        profile.add("mod_rollups", new JsonArray());
        profile.add("source_rollups", new JsonArray());
        JsonObject verdict = new JsonObject();
        verdict.addProperty("grade", "healthy");
        profile.add("verdict", verdict);
        return profile;
    }

    private static JsonObject withDuration(double seconds) {
        JsonObject p = base();
        p.getAsJsonObject("window").addProperty("duration_sec", seconds);
        return p;
    }

    private static JsonObject withFresh(boolean fresh) {
        JsonObject p = base();
        p.addProperty("fresh", fresh);
        return p;
    }

    private static JsonObject withThreshold(double ms) {
        JsonObject p = base();
        p.getAsJsonObject("capture").getAsJsonObject("profiler_settings").addProperty("tick_length_threshold", ms);
        return p;
    }

    private static JsonObject withIdle(double ownPct) {
        JsonObject p = base();
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "jvm");
        row.addProperty("own_pct", ownPct);
        row.addProperty("pct", ownPct);
        p.getAsJsonArray("source_rollups").add(row);
        return p;
    }

    /** A timeline with one row per value: the worst tick, the entity count and the chunk count of each minute. */
    private static JsonObject withTimelineTps(double[] tps, double[] msptMax) {
        JsonObject p = withTimeline(msptMax, new double[msptMax.length], new double[msptMax.length]);
        JsonArray rows = p.getAsJsonArray("timeline");
        for (int i = 0; i < tps.length; i++) {
            rows.get(i).getAsJsonObject().addProperty("tps", tps[i]);
        }
        return p;
    }

    private static JsonObject withTimeline(double[] msptMax, double[] entities, double[] chunks) {
        JsonObject p = base();
        JsonArray rows = new JsonArray();
        for (int i = 0; i < msptMax.length; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("tps", 20.0);
            row.addProperty("mspt_max", msptMax[i]);
            row.addProperty("entities", entities[i]);
            row.addProperty("chunks", chunks[i]);
            rows.add(row);
        }
        p.add("timeline", rows);
        return p;
    }
}
