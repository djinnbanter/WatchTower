package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.findings.InsightRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R14 T10: the five correlation cards take "does the card exist, and how severe" from {@code insight.*} rules, in
 * two passes. Pass 1 answers outliers-up, mspt-trend, idle and sticky-sessions; Java then publishes how many cards
 * exist; pass 2 answers busy-mspt. Java keeps titles, details, the order and the cap of six.
 */
class CorrelationRulesTest {

    @TempDir
    Path temp;

    @AfterEach
    void reset() {
        AdviceRules.install(null);
        RulebookText.install(null);
    }

    private static final String UP = "insight.lag.outliers-up";
    private static final String TREND = "insight.lag.mspt-trend";
    private static final String IDLE = "insight.lag.idle";
    private static final String STICKY = "insight.lag.sticky-sessions";
    private static final String BUSY = "insight.hours.busy-mspt";
    private static final List<String> PASS1 = List.of(UP, TREND, IDLE, STICKY);

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    // ------------------------------------------------------------------ inputs

    private static JsonObject busyQuiet(Double topAvgMspt) {
        JsonObject bq = new JsonObject();
        JsonArray b = new JsonArray();
        if (topAvgMspt != null) {
            JsonObject h = new JsonObject();
            h.addProperty("label", "Fri 20:00 UTC");
            h.addProperty("avg_mspt", topAvgMspt);
            b.add(h);
        }
        bq.add("busy_hours", b);
        bq.add("quiet_hours", new JsonArray());
        return bq;
    }

    private static JsonArray sticky(int n) {
        JsonArray a = new JsonArray();
        for (int i = 0; i < n; i++) {
            a.add(new JsonObject());
        }
        return a;
    }

    private static JsonObject delta(double delta, Double prior, Double current) {
        JsonObject d = new JsonObject();
        d.addProperty("delta", delta);
        if (prior != null) {
            d.addProperty("prior", prior);
        }
        if (current != null) {
            d.addProperty("current", current);
        }
        return d;
    }

    /** Period compare with an outlier delta and an MSPT delta; null leaves that delta out. */
    private static JsonObject compare(JsonObject outlier, JsonObject mspt) {
        JsonObject pc = new JsonObject();
        pc.addProperty("window", "7d");
        JsonObject deltas = new JsonObject();
        if (outlier != null) {
            deltas.add("outlier_count", outlier);
        }
        if (mspt != null) {
            deltas.add("mspt_avg", mspt);
        }
        pc.add("deltas", deltas);
        return pc;
    }

    /** One set of correlation inputs; {@code idle} is the full idle slow-minute count. */
    private record In(JsonObject busyQuiet, JsonArray sticky, JsonObject compare, long idle) {
    }

    private static Map<String, AdviceDecision> pass1(In in) {
        return PerformanceInsightEngine.decideCorrelationsFirst(in.busyQuiet, in.sticky, in.compare, in.idle, limits());
    }

    private static AdviceDecision frozen(String id, In in, int count) {
        return PerformanceInsightEngine.frozenCorrelation(id, in.busyQuiet, in.sticky, in.compare, in.idle, count);
    }

    private static int existing(In in) {
        int n = 0;
        for (String id : PASS1) {
            if (PerformanceInsightEngine.cardExists(frozen(id, in, 0))) {
                n++;
            }
        }
        return n;
    }

    private static AdviceDecision pass2(In in, int count) {
        return PerformanceInsightEngine.decideBusyMspt(in.busyQuiet, in.sticky, in.compare, in.idle, count, limits());
    }

    private static void firesAs(String id, String severity, AdviceDecision d) {
        assertFalse(d.fromFallback(), id + " came from the fallback, not its rule");
        assertEquals(id, d.ruleId());
        assertEquals(severity, d.data().get("severity"), id);
        assertTrue(PerformanceInsightEngine.cardExists(d));
    }

    private static void silent(String id, AdviceDecision d) {
        assertFalse(PerformanceInsightEngine.cardExists(d), id + " must not make a card");
    }

    private static final JsonObject NO_COMPARE = compare(null, null);

    private static List<String> ids(JsonArray arr) {
        List<String> ids = new ArrayList<>();
        for (JsonElement el : arr) {
            ids.add(el.getAsJsonObject().get("id").getAsString());
        }
        return ids;
    }

    private static List<String> severities(JsonArray arr) {
        List<String> s = new ArrayList<>();
        for (JsonElement el : arr) {
            s.add(el.getAsJsonObject().get("severity").getAsString());
        }
        return s;
    }

    // ------------------------------------------------------------------ one test per id

    @Test
    void outliersUpRuleNeedsAGrowthOverAPositivePrior() {
        firesAs(UP, "warning", pass1(new In(busyQuiet(null), sticky(0), compare(delta(3, 6.0, 9.0), null), 0)).get(UP));
        silent(UP, pass1(new In(busyQuiet(null), sticky(0), compare(delta(0, 6.0, 6.0), null), 0)).get(UP));
        silent(UP, pass1(new In(busyQuiet(null), sticky(0), compare(delta(-2, 6.0, 4.0), null), 0)).get(UP));
        silent(UP, pass1(new In(busyQuiet(null), sticky(0), compare(delta(3, 0.0, 3.0), null), 0)).get(UP));
        silent(UP, pass1(new In(busyQuiet(null), sticky(0), compare(delta(3, null, 3.0), null), 0)).get(UP));
        silent(UP, pass1(new In(busyQuiet(null), sticky(0), NO_COMPARE, 0)).get(UP));
    }

    @Test
    void msptTrendRuleNeedsTwoMillisecondsEitherWay() {
        firesAs(TREND, "warning", pass1(new In(busyQuiet(null), sticky(0), compare(null, delta(2.0, 20.0, 22.0)), 0)).get(TREND));
        firesAs(TREND, "info", pass1(new In(busyQuiet(null), sticky(0), compare(null, delta(-2.0, 22.0, 20.0)), 0)).get(TREND));
        silent(TREND, pass1(new In(busyQuiet(null), sticky(0), compare(null, delta(1.99, 20.0, 21.99)), 0)).get(TREND));
        silent(TREND, pass1(new In(busyQuiet(null), sticky(0), compare(null, delta(-1.99, 22.0, 20.01)), 0)).get(TREND));
        silent(TREND, pass1(new In(busyQuiet(null), sticky(0), NO_COMPARE, 0)).get(TREND));
    }

    @Test
    void msptTrendUpIsWarningDownIsInfo() {
        // One rule id, two severities: the rule takes its severity from the trend fact.
        AdviceDecision up = pass1(new In(busyQuiet(null), sticky(0), compare(null, delta(5.0, 25.0, 30.0)), 0)).get(TREND);
        AdviceDecision down = pass1(new In(busyQuiet(null), sticky(0), compare(null, delta(-4.0, 24.0, 20.0)), 0)).get(TREND);
        assertEquals(TREND, up.ruleId());
        assertEquals(TREND, down.ruleId());
        assertEquals("warning", up.data().get("severity"));
        assertEquals("info", down.data().get("severity"));
        assertFalse(up.fromFallback());
        assertFalse(down.fromFallback());
    }

    @Test
    void idleRuleNeedsThreeSlowMinutesWithNobodyOnline() {
        firesAs(IDLE, "warning", pass1(new In(busyQuiet(null), sticky(0), NO_COMPARE, 3)).get(IDLE));
        firesAs(IDLE, "warning", pass1(new In(busyQuiet(null), sticky(0), NO_COMPARE, 150)).get(IDLE));
        silent(IDLE, pass1(new In(busyQuiet(null), sticky(0), NO_COMPARE, 2)).get(IDLE));
        silent(IDLE, pass1(new In(busyQuiet(null), sticky(0), NO_COMPARE, 0)).get(IDLE));
    }

    @Test
    void stickySessionsRuleNeedsOneEpisode() {
        firesAs(STICKY, "warning", pass1(new In(busyQuiet(null), sticky(1), NO_COMPARE, 0)).get(STICKY));
        firesAs(STICKY, "warning", pass1(new In(busyQuiet(null), sticky(4), NO_COMPARE, 0)).get(STICKY));
        silent(STICKY, pass1(new In(busyQuiet(null), sticky(0), NO_COMPARE, 0)).get(STICKY));
    }

    @Test
    void busyMsptNeedsAnotherCard() {
        In in = new In(busyQuiet(40.0), sticky(0), NO_COMPARE, 0);
        silent(BUSY, pass2(in, 0));
        firesAs(BUSY, "info", pass2(in, 1));
        firesAs(BUSY, "info", pass2(in, 5));
        // The card count is a fact Java publishes after pass 1; the pieces together:
        JsonArray alone = PerformanceInsightEngine.buildCorrelations(in.busyQuiet, in.sticky,
                in.compare, 0, limits());
        assertEquals(0, alone.size());
        In withSticky = new In(busyQuiet(40.0), sticky(1), NO_COMPARE, 0);
        JsonArray both = PerformanceInsightEngine.buildCorrelations(withSticky.busyQuiet, withSticky.sticky, withSticky.compare, 0, limits());
        assertEquals(List.of(STICKY, BUSY), ids(both));
    }

    @Test
    void busyMsptNeedsAnAverageOverTwentyFiveMilliseconds() {
        silent(BUSY, pass2(new In(busyQuiet(25.0), sticky(0), NO_COMPARE, 0), 3));
        firesAs(BUSY, "info", pass2(new In(busyQuiet(25.01), sticky(0), NO_COMPARE, 0), 3));
        silent(BUSY, pass2(new In(busyQuiet(null), sticky(0), NO_COMPARE, 0), 3));
        JsonObject noAvg = busyQuiet(null);
        JsonObject h = new JsonObject();
        h.addProperty("label", "Fri 20:00 UTC");
        noAvg.getAsJsonArray("busy_hours").add(h);
        silent(BUSY, pass2(new In(noAvg, sticky(0), NO_COMPARE, 0), 3));
    }

    // ------------------------------------------------------------------ the idle count (Q1)

    @Test
    void theIdleCardPrintsTheFullSlowMinuteCount() {
        // The count passed in is the full count of slow idle minutes, not the 20 kept as examples.
        JsonArray list = PerformanceInsightEngine.buildCorrelations(busyQuiet(null), sticky(0),
                NO_COMPARE, 40, limits());
        assertEquals(List.of(IDLE), ids(list));
        assertTrue(list.get(0).getAsJsonObject().get("detail").getAsString().startsWith("40 minutes"),
                list.get(0).toString());
    }

    @Test
    void theDashboardIdleCardPrintsTheFullCount() {
        // Today's dashboard counts the idle examples (20 at most): 40 slow idle minutes print as 20.
        Instant t0 = Instant.parse("2026-11-09T10:00:00Z");
        Instant now = Instant.parse("2026-11-10T12:00:00Z");
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            JsonObject r = new JsonObject();
            r.addProperty("ts", t0.plus(i, ChronoUnit.MINUTES).toString());
            r.addProperty("players_max", 0);
            r.addProperty("mspt_avg", 65.0);
            rows.add(r);
        }
        JsonObject out = PerformanceDashboardBuilder.build(rows, "7d", 50, 19.5, null, now, limits());
        JsonObject idle = null;
        for (JsonElement el : out.getAsJsonArray("correlations")) {
            if (IDLE.equals(el.getAsJsonObject().get("id").getAsString())) {
                idle = el.getAsJsonObject();
            }
        }
        assertTrue(idle != null, out.getAsJsonArray("correlations").toString());
        assertTrue(idle.get("detail").getAsString().startsWith("40 minutes"), idle.toString());
    }

    @Test
    void theIdleCardCountsMinutesTheExampleListMissed() {
        // Two idle examples, but 5 idle minutes in all: the card exists (5 is at least 3).
        JsonArray list = PerformanceInsightEngine.buildCorrelations(busyQuiet(null), sticky(0),
                NO_COMPARE, 5, limits());
        assertEquals(List.of(IDLE), ids(list));
    }

    // ------------------------------------------------------------------ order and cap

    @Test
    void javaKeepsTheInsertionOrderAndAllFiveCards() {
        In in = new In(busyQuiet(40.0), sticky(2), compare(delta(3, 6.0, 9.0), delta(5.0, 25.0, 30.0)), 4);
        JsonArray list = PerformanceInsightEngine.buildCorrelations(in.busyQuiet, in.sticky, in.compare,
                in.idle, limits());
        assertEquals(List.of(UP, TREND, IDLE, STICKY, BUSY), ids(list));
        assertEquals(List.of("warning", "warning", "warning", "warning", "info"), severities(list));
    }

    // ------------------------------------------------------------------ the grid

    private static void sameAsFrozen(String label, In in) {
        Map<String, AdviceDecision> all = pass1(in);
        for (String id : PASS1) {
            AdviceDecision want = frozen(id, in, 0);
            AdviceDecision got = all.get(id);
            assertEquals(PerformanceInsightEngine.cardExists(want), PerformanceInsightEngine.cardExists(got),
                    label + " " + id + " exists");
            if (PerformanceInsightEngine.cardExists(want)) {
                assertFalse(got.fromFallback(), label + " " + id + " was answered by the fallback");
                assertEquals(id, got.ruleId(), label + " " + id);
                assertEquals(want.data().get("severity"), got.data().get("severity"), label + " " + id + " severity");
            }
        }
        int count = existing(in);
        AdviceDecision want = frozen(BUSY, in, count);
        AdviceDecision got = pass2(in, count);
        assertEquals(PerformanceInsightEngine.cardExists(want), PerformanceInsightEngine.cardExists(got),
                label + " busy-mspt exists");
        if (PerformanceInsightEngine.cardExists(want)) {
            assertFalse(got.fromFallback(), label + " busy-mspt was answered by the fallback");
            assertEquals(BUSY, got.ruleId());
            assertEquals(want.data().get("severity"), got.data().get("severity"), label + " busy-mspt severity");
        }
    }

    private static List<JsonObject> rowsOf(String file) throws IOException {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path root : new Path[] {cwd, cwd.resolve(".."), cwd.resolve("../..")}) {
            Path p = root.resolve("samples/fixtures/performance-insights").resolve(file);
            if (Files.exists(p)) {
                JsonObject doc = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
                List<JsonObject> rows = new ArrayList<>();
                for (JsonElement el : doc.getAsJsonArray("rows")) {
                    rows.add(el.getAsJsonObject());
                }
                return rows;
            }
        }
        throw new IllegalStateException("fixture not found: " + file);
    }

    private static In inputsOf(List<JsonObject> rows, String now) {
        JsonObject out = PerformanceDashboardBuilder.build(rows, "7d", 50, 19.5, null, Instant.parse(now), limits());
        long idle = PerformanceInsightEngine.countOutlierMinutes(rows, 50).idle;
        return new In(out.getAsJsonObject("busy_quiet"), out.getAsJsonArray("sticky_lag"),
                out.getAsJsonObject("period_compare"), idle);
    }

    @Test
    void gridOverTheThreeRealPerfFixtures() throws Exception {
        sameAsFrozen("disk-fill", inputsOf(rowsOf("l1-disk-fill-creeping.json"), "2026-07-20T14:00:00Z"));
        sameAsFrozen("sticky", inputsOf(rowsOf("l1-sticky-lag.json"), "2026-07-28T12:30:00Z"));
        sameAsFrozen("week", inputsOf(rowsOf("l1-week-normal.json"), "2026-07-28T12:30:00Z"));
    }

    @Test
    void theRealFixturesReallyMakeCorrelationCards() throws Exception {
        In sticky = inputsOf(rowsOf("l1-sticky-lag.json"), "2026-07-28T12:30:00Z");
        assertTrue(existing(sticky) > 0, "sticky fixture lost its correlation cards");
        assertTrue(PerformanceInsightEngine.cardExists(pass1(sticky).get(STICKY)));
    }

    @Test
    void gridOverSyntheticEdges() {
        List<In> edges = List.of(
                new In(busyQuiet(null), sticky(0), NO_COMPARE, 0),
                new In(busyQuiet(30.0), sticky(0), NO_COMPARE, 0),
                new In(busyQuiet(30.0), sticky(1), NO_COMPARE, 0),
                new In(busyQuiet(25.0), sticky(1), NO_COMPARE, 2),
                new In(busyQuiet(25.5), sticky(1), NO_COMPARE, 3),
                new In(busyQuiet(40.0), sticky(3), compare(delta(3, 6.0, 9.0), delta(5.0, 25.0, 30.0)), 150),
                new In(busyQuiet(40.0), sticky(0), compare(delta(0.5, 6.0, 6.5), delta(-2.0, 22.0, 20.0)), 2),
                new In(busyQuiet(40.0), sticky(0), compare(delta(1, 0.0, 1.0), delta(1.99, 20.0, 21.99)), 3),
                new In(busyQuiet(null), sticky(0), compare(delta(2, 4.0, 6.0), delta(-2.01, 22.0, 19.99)), 0),
                new In(busyQuiet(100.0), sticky(0), compare(delta(2, null, 6.0), null), 0),
                new In(busyQuiet(30.0), sticky(0), compare(null, delta(2.0, 20.0, 22.0)), 0));
        for (int i = 0; i < edges.size(); i++) {
            sameAsFrozen("edge " + i, edges.get(i));
        }
    }

    // ------------------------------------------------------------------ the facts

    @Test
    void factNamesAreTheKeysOfTheBag() {
        In in = new In(busyQuiet(40.0), sticky(1), compare(delta(3, 6.0, 9.0), delta(5.0, 25.0, 30.0)), 4);
        Facts bag = PerformanceInsightEngine.correlationBag(in.busyQuiet, in.sticky, in.compare, in.idle, 2);
        assertEquals(PerformanceInsightEngine.correlationFactNames(), bag.own());
        for (String name : PerformanceInsightEngine.correlationFactNames()) {
            assertTrue(FactCatalogue.builtin().get(name).isPresent(), name + " has no catalogue row");
            assertFalse(FactCatalogue.builtin().get(name).orElseThrow().planned(), name + " is still planned");
        }
    }

    @Test
    void aMissingNumberLeavesTheFactOut() {
        Facts bare = PerformanceInsightEngine.correlationBag(busyQuiet(null), sticky(0), NO_COMPARE, 0, null);
        for (String name : List.of("insights.outliers.delta", "insights.outliers.prior", "insights.mspt.delta_abs",
                "insights.mspt_trend.severity", "insights.busy.top_avg_mspt", "insights.correlations.count")) {
            assertTrue(bare.get(name).isEmpty(), name + " must be absent, not a sentinel");
        }
        assertEquals(0L, ((Number) bare.get("insights.idle_outliers.count").orElseThrow()).longValue());
        assertEquals(0L, ((Number) bare.get("insights.sticky.episode_count").orElseThrow()).longValue());
        Facts down = PerformanceInsightEngine.correlationBag(busyQuiet(null), sticky(0),
                compare(null, delta(-4.0, 24.0, 20.0)), 0, null);
        assertEquals(4.0, ((Number) down.get("insights.mspt.delta_abs").orElseThrow()).doubleValue(), 1e-9);
        assertEquals("info", down.get("insights.mspt_trend.severity").orElseThrow());
        Facts up = PerformanceInsightEngine.correlationBag(busyQuiet(null), sticky(0),
                compare(null, delta(4.0, 20.0, 24.0)), 0, null);
        assertEquals("warning", up.get("insights.mspt_trend.severity").orElseThrow());
    }

    // ------------------------------------------------------------------ local rules and odd severity

    private RulebookService localBook(String id, String when, String severity) throws IOException {
        Path root = Files.createTempDirectory(temp, "lbook");
        Path p = root.resolve("rules").resolve(id.replace('.', '/') + ".yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, "id: " + id + "\n"
                + "shows_on: insights\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 900\n"
                + "when: " + when + "\n"
                + "result: { severity: " + severity + " }\n"
                + "text: { title: T, summary: S }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        return new RulebookService(new Rulebook("l", "1", r.book().rules(), Map.of(), Map.of(), Map.of(),
                r.book().factsRead()));
    }

    /** The id, its firing condition and inputs where it fires. */
    private static Map<String, Object[]> firing() {
        return Map.of(
                UP, new Object[] {"{ fact: insights.outliers.delta, above: 0 }",
                        new In(busyQuiet(null), sticky(0), compare(delta(3, 6.0, 9.0), null), 0)},
                TREND, new Object[] {"{ fact: insights.mspt.delta_abs, at_least: 2 }",
                        new In(busyQuiet(null), sticky(0), compare(null, delta(5.0, 25.0, 30.0)), 0)},
                IDLE, new Object[] {"{ fact: insights.idle_outliers.count, at_least: 3 }",
                        new In(busyQuiet(null), sticky(0), NO_COMPARE, 4)},
                STICKY, new Object[] {"{ fact: insights.sticky.episode_count, above: 0 }",
                        new In(busyQuiet(null), sticky(2), NO_COMPARE, 0)});
    }

    @Test
    void aLocalRuleChangesTheSeverityOfItsCard() throws Exception {
        for (Map.Entry<String, Object[]> e : firing().entrySet()) {
            In in = (In) e.getValue()[1];
            AdviceRules.install(localBook(e.getKey(), (String) e.getValue()[0], "critical"));
            AdviceDecision d = pass1(in).get(e.getKey());
            assertFalse(d.fromFallback(), e.getKey());
            assertEquals("critical", d.data().get("severity"), e.getKey());
        }
    }

    private Map<String, AdviceDecision> withSeverityWord(String id, String when, In in, String word) throws IOException {
        AdviceRules.install(localBook(id, when, "{ from: insights.generated_at, fallback: info }"));
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        PerformanceInsightEngine.putCorrelationFacts(b, in.busyQuiet, in.sticky, in.compare, in.idle, null);
        b.put("insights.generated_at", word);
        return InsightRules.decideAll(b.build(), new LinkedHashSet<>(PASS1),
                (rid, facts) -> frozen(rid, in, 0), limits());
    }

    @Test
    void aSeverityFromAFactReachesTheCard() throws Exception {
        for (Map.Entry<String, Object[]> e : firing().entrySet()) {
            AdviceDecision d = withSeverityWord(e.getKey(), (String) e.getValue()[0], (In) e.getValue()[1], "critical")
                    .get(e.getKey());
            assertFalse(d.fromFallback(), e.getKey());
            assertEquals("critical", d.data().get("severity"), e.getKey());
        }
    }

    @Test
    void aWordThatIsNotASeverityTakesTheRulesOwnFallbackWord() throws Exception {
        for (String word : List.of("warn", "loud", "none", " ", "7")) {
            for (Map.Entry<String, Object[]> e : firing().entrySet()) {
                String id = e.getKey();
                AdviceDecision got = withSeverityWord(id, (String) e.getValue()[0], (In) e.getValue()[1], word).get(id);
                assertFalse(got.fromFallback(), id + " with '" + word + "'");
                assertEquals("info", got.data().get("severity"), id + " with '" + word + "'");
            }
        }
    }

    @Test
    void aSeverityWordInTheWrongCaseKeepsTheFrozenAnswer() throws Exception {
        for (Map.Entry<String, Object[]> e : firing().entrySet()) {
            String id = e.getKey();
            In in = (In) e.getValue()[1];
            AdviceDecision got = withSeverityWord(id, (String) e.getValue()[0], in, "Critical").get(id);
            assertTrue(got.fromFallback(), id);
            assertEquals(frozen(id, in, 0).data().get("severity"), got.data().get("severity"), id);
        }
    }

    @Test
    void aLocalRuleCanRaiseTheTrendCardWhenTheFrozenAnswerIsQuiet() throws Exception {
        // A local trend rule with a lower cut makes the card the frozen answer would not.
        In in = new In(busyQuiet(null), sticky(0), compare(null, delta(1.0, 20.0, 21.0)), 0);
        AdviceRules.install(localBook(TREND, "{ fact: insights.mspt.delta_abs, at_least: 1 }", "warning"));
        AdviceDecision d = pass1(in).get(TREND);
        assertFalse(d.fromFallback());
        assertTrue(PerformanceInsightEngine.cardExists(d));
        JsonArray list = PerformanceInsightEngine.buildCorrelations(in.busyQuiet, in.sticky, in.compare,
                0, limits());
        assertEquals(List.of(TREND), ids(list));
    }
}
