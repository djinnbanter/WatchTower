package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.findings.InsightFactsProducer;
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
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R14 T9: the five list cards (sticky lag, busy hours, quiet hour, idle slow minutes, player correlation) take
 * "does the card exist, and how severe" from {@code insight.*} rules. Java keeps the words, the tab, the sort and the cap.
 * {@code frozen} is today's Java answer; every grid compares the raw rule answer with it.
 */
class InsightListRulesTest {

    @TempDir
    Path temp;

    @AfterEach
    void reset() {
        AdviceRules.install(null);
        RulebookText.install(null);
    }

    private static final String STICKY = "insight.lag.sticky";
    private static final String BUSY = "insight.hours.busy";
    private static final String QUIET = "insight.hours.quiet";
    private static final String IDLE = "insight.lag.outlier-idle";
    private static final String CORR = "insight.lag.player-correlation";

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    // ------------------------------------------------------------------ inputs

    private static JsonObject hour(String label, Double avgPlayers) {
        JsonObject h = new JsonObject();
        h.addProperty("label", label);
        if (avgPlayers != null) {
            h.addProperty("avg_players", avgPlayers);
        }
        return h;
    }

    private static JsonObject busyQuiet(int busy, int quiet) {
        JsonObject bq = new JsonObject();
        JsonArray b = new JsonArray();
        for (int i = 0; i < busy; i++) {
            b.add(hour("Fri 20:00 UTC", 5.0 + i));
        }
        JsonArray q = new JsonArray();
        for (int i = 0; i < quiet; i++) {
            q.add(hour("Tue 04:00 UTC", 0.4));
        }
        bq.add("busy_hours", b);
        bq.addProperty("top_vs_median_ratio", 2.0);
        bq.add("quiet_hours", q);
        return bq;
    }

    private static JsonObject bin(String band, Double mspt) {
        JsonObject b = new JsonObject();
        b.addProperty("players_band", band);
        if (mspt != null) {
            b.addProperty("mspt_avg", mspt);
        }
        return b;
    }

    private static JsonArray bins(Double idleMspt, Double busyMspt) {
        JsonArray a = new JsonArray();
        a.add(bin("0", idleMspt));
        a.add(bin("1-3", null));
        a.add(bin("4-6", busyMspt));
        return a;
    }

    private static JsonArray sticky(int episodes) {
        JsonArray a = new JsonArray();
        for (int i = 0; i < episodes; i++) {
            JsonObject e = new JsonObject();
            e.addProperty("narrative", "MSPT stayed above threshold for 20 min after players left (peak 60 ms)");
            a.add(e);
        }
        return a;
    }

    /** One set of engine inputs. */
    private record In(JsonObject busyQuiet, JsonArray bins, long idle, JsonArray sticky) {
    }

    private static Map<String, AdviceDecision> raw(In in) {
        return PerformanceInsightEngine.decideCards(in.busyQuiet, in.bins, in.idle, in.sticky, limits());
    }

    private static AdviceDecision frozen(String id, In in) {
        return PerformanceInsightEngine.frozen(id, in.busyQuiet, in.bins, in.idle, in.sticky);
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
        JsonObject a = PerformanceInsightEngine.analyze(rows, "7d", 50, 19.5, Instant.parse(now), limits());
        long idle = PerformanceInsightEngine.countOutlierMinutes(rows, 50).idle;
        return new In(a.getAsJsonObject("busy_quiet"), a.getAsJsonArray("player_bins"), idle,
                a.getAsJsonArray("sticky_lag"));
    }

    // ------------------------------------------------------------------ one test per id

    private static void firesAs(String id, String severity, In in) {
        AdviceDecision d = raw(in).get(id);
        assertFalse(d.fromFallback(), id + " came from the fallback, not its rule");
        assertEquals(id, d.ruleId());
        assertEquals(severity, d.data().get("severity"), id);
        assertTrue(PerformanceInsightEngine.cardExists(d));
    }

    private static void silent(String id, In in) {
        assertFalse(PerformanceInsightEngine.cardExists(raw(in).get(id)), id + " must not make a card");
    }

    @Test
    void stickyRuleDecidesTheStickyCard() {
        firesAs(STICKY, "warning", new In(busyQuiet(0, 0), new JsonArray(), 0, sticky(2)));
        silent(STICKY, new In(busyQuiet(2, 1), bins(10.0, 12.0), 4, sticky(0)));
    }

    @Test
    void busyRuleDecidesTheBusyCard() {
        firesAs(BUSY, "info", new In(busyQuiet(3, 0), new JsonArray(), 0, sticky(0)));
        silent(BUSY, new In(busyQuiet(0, 2), new JsonArray(), 0, sticky(0)));
    }

    @Test
    void quietRuleNeedsBusyHoursToo() {
        firesAs(QUIET, "info", new In(busyQuiet(1, 1), new JsonArray(), 0, sticky(0)));
        silent(QUIET, new In(busyQuiet(0, 2), new JsonArray(), 0, sticky(0)));
        silent(QUIET, new In(busyQuiet(2, 0), new JsonArray(), 0, sticky(0)));
    }

    @Test
    void idleOutlierRuleCountsTheIdleSlowMinutes() {
        firesAs(IDLE, "warning", new In(busyQuiet(0, 0), new JsonArray(), 2, sticky(0)));
        firesAs(IDLE, "warning", new In(busyQuiet(0, 0), new JsonArray(), 150, sticky(0)));
        silent(IDLE, new In(busyQuiet(0, 0), new JsonArray(), 1, sticky(0)));
        silent(IDLE, new In(busyQuiet(0, 0), new JsonArray(), 0, sticky(0)));
    }

    @Test
    void playerCorrelationRuleHasTheTwentyPercentCutInItsFile() {
        firesAs(CORR, "info", new In(busyQuiet(0, 0), bins(10.0, 25.1), 0, sticky(0)));
        silent(CORR, new In(busyQuiet(0, 0), bins(12.5, 25.0), 0, sticky(0)));
        silent(CORR, new In(busyQuiet(0, 0), bins(5.0, 20.0), 0, sticky(0)));
        silent(CORR, new In(busyQuiet(0, 0), bins(10.0, 9.0), 0, sticky(0)));
    }

    // ------------------------------------------------------------------ the grid

    private static void sameAsFrozen(String label, In in) {
        Map<String, AdviceDecision> all = raw(in);
        for (String id : PerformanceInsightEngine.LIST_CARD_IDS) {
            AdviceDecision want = frozen(id, in);
            AdviceDecision got = all.get(id);
            assertEquals(PerformanceInsightEngine.cardExists(want), PerformanceInsightEngine.cardExists(got),
                    label + " " + id + " exists");
            if (PerformanceInsightEngine.cardExists(want)) {
                assertFalse(got.fromFallback(), label + " " + id + " was answered by the fallback");
                assertEquals(id, got.ruleId(), label + " " + id);
                assertEquals(want.data().get("severity"), got.data().get("severity"), label + " " + id + " severity");
            }
        }
    }

    @Test
    void gridOverTheThreeRealPerfFixtures() throws Exception {
        sameAsFrozen("disk-fill", inputsOf(rowsOf("l1-disk-fill-creeping.json"), "2026-07-20T14:00:00Z"));
        sameAsFrozen("sticky", inputsOf(rowsOf("l1-sticky-lag.json"), "2026-07-28T12:30:00Z"));
        sameAsFrozen("week", inputsOf(rowsOf("l1-week-normal.json"), "2026-07-28T12:30:00Z"));
    }

    @Test
    void theStickyFixtureReallyHasStickyLag() throws Exception {
        In in = inputsOf(rowsOf("l1-sticky-lag.json"), "2026-07-28T12:30:00Z");
        assertTrue(in.sticky.size() > 0, "fixture lost its sticky episode");
        assertTrue(PerformanceInsightEngine.cardExists(raw(in).get(STICKY)));
    }

    @Test
    void gridOverSyntheticEdges() {
        List<In> edges = List.of(
                new In(busyQuiet(0, 0), new JsonArray(), 0, sticky(0)),
                new In(busyQuiet(1, 0), new JsonArray(), 0, sticky(0)),
                new In(busyQuiet(0, 1), new JsonArray(), 0, sticky(0)),
                new In(busyQuiet(3, 3), new JsonArray(), 7, sticky(3)),
                new In(busyQuiet(2, 1), bins(10.0, 25.0), 1, sticky(1)),
                new In(busyQuiet(2, 1), bins(10.0, 25.01), 1, sticky(1)),
                new In(busyQuiet(2, 1), bins(40.0, 80.0), 0, sticky(1)),
                new In(busyQuiet(2, 1), bins(null, 80.0), 0, sticky(0)),
                new In(busyQuiet(2, 1), bins(10.0, null), 0, sticky(0)),
                new In(busyQuiet(2, 1), onlyOneBin(), 0, sticky(0)),
                new In(busyQuiet(0, 0), new JsonArray(), 0, new JsonArray()));
        for (int i = 0; i < edges.size(); i++) {
            sameAsFrozen("edge " + i, edges.get(i));
        }
    }

    private static JsonArray onlyOneBin() {
        JsonArray a = new JsonArray();
        a.add(bin("0", 10.0));
        return a;
    }

    @Test
    void anIdleReadingOfZeroKeepsTheFrozenCard() {
        // busy 30 ms over idle 0 ms is "busy > idle * 2.0 and busy >= 25" today. A ratio of 5/0 cannot be a fact, so the fact is
        // left out and the frozen answer keeps the card.
        In in = new In(busyQuiet(0, 0), bins(0.0, 30.0), 0, sticky(0));
        AdviceDecision want = frozen(CORR, in);
        AdviceDecision got = raw(in).get(CORR);
        assertTrue(PerformanceInsightEngine.cardExists(want));
        assertTrue(PerformanceInsightEngine.cardExists(got));
        assertEquals(want.data().get("severity"), got.data().get("severity"));
    }

    // ------------------------------------------------------------------ the facts

    @Test
    void factNamesAreTheKeysOfTheBag() {
        Facts bag = PerformanceInsightEngine.cardBag(busyQuiet(2, 1), bins(10.0, 12.0), 3, sticky(1));
        assertEquals(PerformanceInsightEngine.factNames(), bag.own());
        for (String name : PerformanceInsightEngine.factNames()) {
            assertTrue(FactCatalogue.builtin().get(name).isPresent(), name + " has no catalogue row");
            assertFalse(FactCatalogue.builtin().get(name).orElseThrow().planned(), name + " is still planned");
        }
        assertTrue(new InsightFactsProducer().produces().containsAll(PerformanceInsightEngine.factNames()));
    }

    @Test
    void aMissingNumberLeavesTheFactOut() {
        Facts bag = PerformanceInsightEngine.cardBag(busyQuiet(0, 0), bins(null, 12.0), 0, sticky(0));
        assertTrue(bag.get("insights.players.busy_idle_ratio").isEmpty());
        Facts zeroIdle = PerformanceInsightEngine.cardBag(busyQuiet(0, 0), bins(0.0, 12.0), 0, sticky(0));
        assertTrue(zeroIdle.get("insights.players.busy_idle_ratio").isEmpty(), "no division by zero, no sentinel");
        Facts ok = PerformanceInsightEngine.cardBag(busyQuiet(0, 0), bins(10.0, 15.0), 0, sticky(0));
        assertEquals(1.5, ((Number) ok.get("insights.players.busy_idle_ratio").orElseThrow()).doubleValue(), 1e-9);
    }

    // ------------------------------------------------------------------ odd severity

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

    /** Firing inputs and the firing condition of each id. */
    private static Map<String, Object[]> firing() {
        return Map.of(
                STICKY, new Object[] {"{ fact: insights.sticky.episode_count, above: 0 }",
                        new In(busyQuiet(0, 0), new JsonArray(), 0, sticky(2))},
                BUSY, new Object[] {"{ fact: insights.busy.hour_count, above: 0 }",
                        new In(busyQuiet(2, 0), new JsonArray(), 0, sticky(0))},
                QUIET, new Object[] {"{ fact: insights.quiet.hour_count, above: 0 }",
                        new In(busyQuiet(1, 1), new JsonArray(), 0, sticky(0))},
                IDLE, new Object[] {"{ fact: insights.outlier_idle.count, above: 0 }",
                        new In(busyQuiet(0, 0), new JsonArray(), 4, sticky(0))},
                CORR, new Object[] {"{ fact: insights.players.busy_idle_ratio, above: 1.2 }",
                        new In(busyQuiet(0, 0), bins(10.0, 15.0), 0, sticky(0))});
    }

    @Test
    void aLocalRuleChangesTheSeverityOfItsCard() throws Exception {
        for (Map.Entry<String, Object[]> e : firing().entrySet()) {
            In in = (In) e.getValue()[1];
            AdviceRules.install(localBook(e.getKey(), (String) e.getValue()[0], "critical"));
            AdviceDecision d = raw(in).get(e.getKey());
            assertFalse(d.fromFallback(), e.getKey());
            assertEquals("critical", d.data().get("severity"), e.getKey());
            assertEquals(Source.LOCAL.name().toLowerCase(), "local");
        }
    }

    /** The analysis a finished run would hold for these inputs, as the fact supply reads it. */
    private static JsonObject analysisOf(In in) {
        JsonObject a = new JsonObject();
        a.add("busy_quiet", in.busyQuiet);
        a.add("player_bins", in.bins);
        a.add("sticky_lag", in.sticky);
        JsonArray examples = new JsonArray();
        for (long i = 0; i < in.idle; i++) {
            JsonObject o = new JsonObject();
            o.addProperty("reason", "high_mspt_idle");
            examples.add(o);
        }
        a.add("outlier_minutes", examples);
        return a;
    }

    /** The decisions when a local rule takes its severity from a text fact holding {@code word}. */
    private Map<String, AdviceDecision> withSeverityWord(String id, String when, In in, String word) throws IOException {
        AdviceRules.install(localBook(id, when, "{ from: insights.generated_at, fallback: info }"));
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        PerformanceInsightEngine.putCardFacts(analysisOf(in), b);
        b.put("insights.generated_at", word);
        return InsightRules.decideAll(b.build(), new LinkedHashSet<>(PerformanceInsightEngine.LIST_CARD_IDS),
                PerformanceInsightEngine.frozenFallback(in.busyQuiet, in.bins, in.idle, in.sticky), limits());
    }

    @Test
    void aSeverityFromAFactReachesTheCard() throws Exception {
        for (Map.Entry<String, Object[]> e : firing().entrySet()) {
            In in = (In) e.getValue()[1];
            AdviceDecision d = withSeverityWord(e.getKey(), (String) e.getValue()[0], in, "critical").get(e.getKey());
            assertFalse(d.fromFallback(), e.getKey());
            assertEquals("critical", d.data().get("severity"), e.getKey());
        }
    }

    @Test
    void aWordThatIsNotASeverityTakesTheRulesOwnFallbackWord() throws Exception {
        // The rule says "this fact's word, or info": a fact holding anything else gives info, a usable answer, so the
        // rule keeps the card. A severity the seam cannot use at all is tested in InsightListSeverityTest, where the
        // rule pass can be faked.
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
        // "Critical" is not a schema word: the seam does not trust it, so the card keeps its frozen severity.
        for (Map.Entry<String, Object[]> e : firing().entrySet()) {
            String id = e.getKey();
            In in = (In) e.getValue()[1];
            AdviceDecision got = withSeverityWord(id, (String) e.getValue()[0], in, "Critical").get(id);
            assertTrue(got.fromFallback(), id);
            assertEquals(frozen(id, in).data().get("severity"), got.data().get("severity"), id);
        }
    }

    @Test
    void anExactTwiceIdleMakesNoCard() {
        // 12.5 and 25.0: busy is exactly twice idle. The rule asks "ratio above 2.0" and the frozen test is
        // "busy > idle * 2.0"; times two is exact in floating point, so there is no artifact left, both stay quiet.
        In in = new In(busyQuiet(0, 0), bins(12.5, 25.0), 0, sticky(0));
        assertFalse(PerformanceInsightEngine.cardExists(frozen(CORR, in)));
        assertFalse(PerformanceInsightEngine.cardExists(raw(in).get(CORR)));
    }

    // ------------------------------------------------------------------ the whole list

    @Test
    void theListKeepsJavaOrderAndTheFiveCardCut() {
        JsonObject bq = busyQuiet(2, 1);
        JsonArray list = PerformanceInsightEngine.buildInsightsFull(
                bq, bins(10.0, 25.0), 5L, sticky(1), "7d", limits());
        List<String> ids = new ArrayList<>();
        for (JsonElement el : list) {
            ids.add(el.getAsJsonObject().get("id").getAsString());
        }
        // warnings first (sticky, idle), then info in insertion order
        assertEquals(List.of(STICKY, IDLE, BUSY, QUIET, CORR), ids);
        for (JsonElement el : list) {
            assertFalse(el.getAsJsonObject().has("rule_id"), "Java cards carry no rule id");
        }
        Set<String> tabs = new LinkedHashSet<>();
        for (JsonElement el : list) {
            tabs.add(el.getAsJsonObject().get("id").getAsString() + ":" + el.getAsJsonObject().get("tab").getAsString());
        }
        assertTrue(tabs.contains(IDLE + ":issues"));
        assertTrue(tabs.contains(STICKY + ":performance"));
    }

    @Test
    void aLocalRuleCanRaiseACardAboveTheRestInTheList() throws Exception {
        AdviceRules.install(localBook(QUIET, "{ fact: insights.quiet.hour_count, above: 0 }", "critical"));
        JsonArray list = PerformanceInsightEngine.buildInsightsFull(
                busyQuiet(2, 1), bins(10.0, 15.0), 5L, sticky(1), "7d", limits());
        assertEquals(QUIET, list.get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("critical", list.get(0).getAsJsonObject().get("severity").getAsString());
    }

    @Test
    void theSinkAnswerForAFactIsTheSameAsTheInsightRulesSeam() {
        In in = new In(busyQuiet(1, 1), bins(10.0, 15.0), 2, sticky(1));
        Facts bag = PerformanceInsightEngine.cardBag(in.busyQuiet, in.bins, in.idle, in.sticky);
        Map<String, AdviceDecision> viaSeam = InsightRules.decideAll(bag,
                new LinkedHashSet<>(PerformanceInsightEngine.LIST_CARD_IDS),
                PerformanceInsightEngine.frozenFallback(in.busyQuiet, in.bins, in.idle, in.sticky), limits());
        assertEquals(viaSeam, raw(in));
    }
}
