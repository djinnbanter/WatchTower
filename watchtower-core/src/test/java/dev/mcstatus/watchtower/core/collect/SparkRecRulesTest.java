package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilder;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilderTestAccess;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.Source;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R13 T13: whether the Spark recommendations exist, and the severity word they print, come from the
 * {@code spark.*} rules. Row text, ids, evidence, priorities and the ranking stay in
 * {@link SparkRecommendationBuilder}.
 *
 * <p>This class reaches the new rules class only through reflection, so it compiles before that class exists.
 */
class SparkRecRulesTest {

    static final String REPEAT = "spark.rec-capture-repeat";
    static final String INSPECT = "spark.rec-inspect-hotspots";
    static final String SWAP = "spark.rec-check-swap";
    static final String VIEW = "spark.rec-view-distance";
    static final String SIM = "spark.rec-simulation-distance";
    static final String IDLE = "spark.rec-idle-timeout";
    static final String BROADCAST = "spark.rec-entity-broadcast";
    static final String CHAINED = "spark.rec-chained-neighbor-updates";

    @AfterEach
    void uninstall() {
        AdviceRules.install(null);
    }

    /** A rule id, its family, the verdict word, the severity word it prints and an input where it is the winner. */
    private record Rule(String id, String family, String verdict, String severity, Supplier<JsonObject> fires) {
    }

    private static List<Rule> rules() {
        List<Rule> r = new ArrayList<>();
        r.add(new Rule("spark.capture.repeat", REPEAT, "capture_repeat", "info", SparkWorldRulesTest::base));
        r.add(new Rule("spark.inspect.entity-hotspots", INSPECT, "inspect_hotspots", "warn",
                () -> attendedHotspot(150, 200)));
        r.add(new Rule("spark.host.check-swap", SWAP, "check_swap", "info", () -> swap(9.0)));
        r.add(new Rule("spark.compare.view-distance", VIEW, "view_distance", "warn",
                () -> cfg(w -> { }, 16, null, null, null, null, null, 1, false)));
        r.add(new Rule("spark.compare.simulation-distance", SIM, "simulation_distance", "warn",
                () -> cfg(w -> { }, null, 12, null, null, null, null, 1, false)));
        r.add(new Rule("spark.compare.idle-timeout", IDLE, "idle_timeout", "warn",
                () -> cfg(SparkRecRulesTest::unattendedHotspot, null, null, 0, null, null, null, 1, false)));
        r.add(new Rule("spark.compare.entity-broadcast", BROADCAST, "entity_broadcast", "warn",
                () -> cfg(w -> { }, 14, null, null, 100, null, 2000, 1, false)));
        r.add(new Rule("spark.compare.chained-neighbor-updates", CHAINED, "chained_neighbor_updates", "warn",
                () -> cfg(w -> { }, null, null, null, null, 2_000_000, null, 1, true)));
        return r;
    }

    // ---- inputs --------------------------------------------------------------------------------------------------

    /** lag 0: tps 18 and p95 55 (not lagging); 1: tps 14; 2: p95 70; 3: both. */
    static JsonObject cfg(Consumer<JsonObject> world, Integer view, Integer sim, Integer idle, Integer broadcast,
                          Integer chained, Integer entities, int lag, boolean create) {
        JsonObject p = SparkWorldRulesTest.base();
        world.accept(p);
        JsonObject ctx = p.getAsJsonObject("context");
        if (lag == 1 || lag == 3) {
            ctx.addProperty("tps_1m", 14.0);
        }
        if (lag == 2 || lag == 3) {
            ctx.addProperty("mspt_p95_1m", 70.0);
        }
        JsonObject sel = SparkWorldRulesTest.selected(p);
        if (view != null) {
            sel.addProperty("view-distance", view);
        }
        if (sim != null) {
            sel.addProperty("simulation-distance", sim);
        }
        if (idle != null) {
            sel.addProperty("player-idle-timeout", idle);
        }
        if (broadcast != null) {
            sel.addProperty("entity-broadcast-range-percentage", broadcast);
        }
        if (chained != null) {
            sel.addProperty("max-chained-neighbor-updates", chained);
        }
        if (entities != null) {
            ctx.addProperty("world_entities", entities);
        }
        if (create) {
            addRollup(p, "create", 4.0);
        }
        return p;
    }

    static void addRollup(JsonObject p, String mod, double pct) {
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", mod);
        row.addProperty("own_pct", pct);
        row.addProperty("pct", pct);
        row.addProperty("top_label", "Some.method");
        p.getAsJsonArray("source_rollups").add(row);
        p.getAsJsonArray("mod_rollups").add(row.deepCopy());
    }

    /** Players on, one busy chunk of 100 or more with a player near it. */
    static void attendedHotspot(JsonObject p, int top, int total) {
        SparkWorldRulesTest.busy(p);
        JsonObject s = SparkWorldRulesTest.spot("minecraft:overworld", total, 2, 5);
        s.addProperty("top_count", top);
        SparkWorldRulesTest.hotspots(p, s);
    }

    static JsonObject attendedHotspot(int top, int total) {
        JsonObject p = SparkWorldRulesTest.base();
        attendedHotspot(p, top, total);
        return p;
    }

    /** Players on, a busy chunk in a dimension with nobody in it. */
    static void unattendedHotspot(JsonObject p) {
        SparkWorldRulesTest.busy(p);
        SparkWorldRulesTest.hotspot(p, "minecraft:item", 150, 200);
    }

    static void quietUnattendedHotspot(JsonObject p) {
        SparkWorldRulesTest.quiet(p);
        SparkWorldRulesTest.hotspot(p, "minecraft:item", 150, 200);
    }

    static JsonObject swap(Double used) {
        return SparkWorldRulesTest.swap(used, 32.0);
    }

    static List<Consumer<JsonObject>> worlds() {
        List<Consumer<JsonObject>> w = new ArrayList<>();
        w.add(p -> { });
        w.add(p -> attendedHotspot(p, 150, 200));
        w.add(SparkRecRulesTest::unattendedHotspot);
        w.add(SparkRecRulesTest::quietUnattendedHotspot);
        w.add(p -> addRollup(p, "sable", 12.0));
        w.add(p -> addRollup(p, "create", 12.0));
        return w;
    }

    /** The cases the rules and the frozen answers are compared on, and the output digest is taken over. */
    static List<Supplier<JsonObject>> grid() {
        List<Supplier<JsonObject>> out = new ArrayList<>();
        Integer[] views = {null, 13, 14, 16, 20};
        Integer[] sims = {null, 11, 12};
        Integer[] idles = {null, 0};
        Integer[] bcs = {null, 100};
        Integer[] chs = {null, 1_000_000, 2_000_000};
        Integer[] ents = {null, 2500};
        for (Integer v : views) {
            for (Integer s : sims) {
                for (Integer i : idles) {
                    for (Integer b : bcs) {
                        for (Integer c : chs) {
                            for (Integer e : ents) {
                                for (int lag = 0; lag < 3; lag++) {
                                    for (boolean create : new boolean[] {false, true}) {
                                        int l = lag;
                                        out.add(() -> cfg(w -> { }, v, s, i, b, c, e, l, create));
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        for (Consumer<JsonObject> world : worlds()) {
            for (Integer v : new Integer[] {null, 16}) {
                for (Integer i : idles) {
                    for (int lag = 0; lag < 4; lag++) {
                        for (boolean create : new boolean[] {false, true}) {
                            int l = lag;
                            out.add(() -> cfg(world, v, 12, i, 100, 2_000_000, 2500, l, create));
                        }
                    }
                }
            }
        }
        // boundaries
        for (int[] c : new int[][] {{99, 14, 2000}, {100, 13, 2000}, {100, 14, 1999}, {100, 14, 2000}}) {
            out.add(() -> cfg(w -> { }, c[1], null, null, c[0], null, c[2], 1, false));
        }
        out.add(() -> cfg(w -> { }, null, null, null, null, 1_000_000, null, 1, true));
        out.add(() -> cfg(w -> { }, null, null, null, null, -1, null, 1, false));
        // hotspots, swap, capture mode
        for (int[] h : new int[][] {{99, 99}, {100, 50}, {50, 100}, {100, 100}, {150, 200}}) {
            out.add(() -> attendedHotspot(h[0], h[1]));
            out.add(() -> {
                JsonObject p = SparkWorldRulesTest.quiet(SparkWorldRulesTest.base());
                SparkWorldRulesTest.hotspot(p, "minecraft:item", h[0], h[1]);
                return p;
            });
            out.add(() -> {
                JsonObject p = SparkWorldRulesTest.busy(SparkWorldRulesTest.base());
                SparkWorldRulesTest.hotspot(p, "minecraft:marker", h[0], h[1]);
                return p;
            });
            out.add(() -> {
                JsonObject p = SparkWorldRulesTest.quiet(SparkWorldRulesTest.base());
                SparkWorldRulesTest.hotspot(p, "minecraft:marker", h[0], h[1]);
                return p;
            });
        }
        for (Double used : new Double[] {null, 0.0, 7.9, 8.0, 12.0, 24.0}) {
            out.add(() -> SparkWorldRulesTest.swap(used, 32.0));
            out.add(() -> SparkWorldRulesTest.swap(used, null));
        }
        out.add(() -> {
            JsonObject p = SparkWorldRulesTest.base();
            p.addProperty("mode", "allocation");
            return p;
        });
        return out;
    }

    // ---- one test per shipped rule id ---------------------------------------------------------------------------

    private static void assertRuleFires(Rule rule) {
        AdviceRules.install(null);
        JsonObject p = rule.fires().get();
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        SparkRecommendationBuilderTestAccess.enrich(p, SparkWorldRulesTest.limits(), sink);
        AdviceDecision d = sink.get(rule.family());
        assertNotNull(d, rule.family() + " was asked: " + sink.keySet());
        assertEquals(rule.id(), d.ruleId(), rule.family() + " was answered by a rule, not the fallback");
        assertEquals(rule.verdict(), d.verdict());
        assertEquals(rule.severity(), String.valueOf(d.data().get("severity")));
        JsonObject row = SparkWorldRulesTest.recommendation(p, rule.id());
        assertNotNull(row, rule.id() + " is printed");
        assertEquals(rule.severity(), row.get("severity").getAsString());
    }

    @Test
    void captureRepeatRule() {
        assertRuleFires(rules().get(0));
    }

    @Test
    void inspectEntityHotspotsRule() {
        assertRuleFires(rules().get(1));
    }

    @Test
    void checkSwapRule() {
        assertRuleFires(rules().get(2));
    }

    @Test
    void checkSwapUsesNewFloor() {
        for (Object[] c : new Object[][] {{0.5, true}, {7.9, true}, {0.0, false}}) {
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            SparkRecommendationBuilderTestAccess.enrich(swap((Double) c[0]), SparkWorldRulesTest.limits(), sink);
            assertEquals(c[1], SparkRecRulesTestAccess.fires(sink.get(SWAP)), "swap " + c[0]);
        }
    }

    @Test
    void viewDistanceRule() {
        assertRuleFires(rules().get(3));
    }

    @Test
    void simulationDistanceRule() {
        assertRuleFires(rules().get(4));
    }

    @Test
    void idleTimeoutRule() {
        assertRuleFires(rules().get(5));
    }

    @Test
    void entityBroadcastRule() {
        assertRuleFires(rules().get(6));
    }

    @Test
    void chainedNeighborUpdatesRule() {
        assertRuleFires(rules().get(7));
    }

    @Test
    void everyRuleIdIsShipped() throws Exception {
        Set<String> shipped = new LinkedHashSet<>(Files.readAllLines(
                SparkWorldRulesTest.repoRoot().resolve("rulebook/shipped-ids.txt")));
        for (Rule r : rules()) {
            assertTrue(shipped.contains(r.id()), r.id() + " is on shipped-ids.txt");
            assertTrue(Files.exists(SparkWorldRulesTest.repoRoot().resolve("rulebook/rules/"
                    + r.id().replace('.', '/').replaceFirst("/([^/]+)$", "/$1") .replaceFirst("^spark/capture/repeat$", "spark/capture/repeat")
                    + ".yaml")), r.id() + " has a rule file");
        }
    }

    @Test
    void theCutsAtTheEdge() {
        // each at-the-cut input fires, each just-under input does not
        for (Object[] c : new Object[][] {
                {VIEW, cfg(w -> { }, 16, null, null, null, null, null, 1, false), true},
                {VIEW, cfg(w -> { }, 15, null, null, null, null, null, 1, false), false},
                {SIM, cfg(w -> { }, null, 12, null, null, null, null, 1, false), true},
                {SIM, cfg(w -> { }, null, 11, null, null, null, null, 1, false), false},
                {BROADCAST, cfg(w -> { }, 14, null, null, 100, null, 2000, 1, false), true},
                {BROADCAST, cfg(w -> { }, 14, null, null, 99, null, 2000, 1, false), false},
                {BROADCAST, cfg(w -> { }, 13, null, null, 100, null, 2000, 1, false), false},
                {BROADCAST, cfg(w -> { }, 14, null, null, 100, null, 1999, 1, false), false},
                {CHAINED, cfg(w -> { }, null, null, null, null, 500_000, null, 1, true), false},
                {CHAINED, cfg(w -> { }, null, null, null, null, 1_000_001, null, 1, true), true},
                {CHAINED, cfg(w -> { }, null, null, null, null, 1_000_001, null, 1, false), true},
                {CHAINED, cfg(w -> { }, null, null, null, null, -1, null, 1, true), true},
                {CHAINED, cfg(w -> { }, null, null, null, null, -1, null, 1, false), true},
                {CHAINED, cfg(w -> { }, null, null, null, null, 500_000, null, 1, false), false},
                {IDLE, cfg(SparkRecRulesTest::unattendedHotspot, null, null, 0, null, null, null, 1, false), true},
                {IDLE, cfg(SparkRecRulesTest::unattendedHotspot, null, null, 1, null, null, null, 1, false), false},
                {IDLE, cfg(w -> { }, null, null, 0, null, null, null, 1, false), false},
                {IDLE, cfg(SparkRecRulesTest::quietUnattendedHotspot, null, null, 0, null, null, null, 1, false), false},
                {VIEW, cfg(w -> { }, 20, null, null, null, null, null, 0, false), false},
                {SWAP, swap(8.0), true},
                {SWAP, swap(0.0), false},
                {INSPECT, attendedHotspot(100, 50), true},
                {INSPECT, attendedHotspot(99, 99), false},
        }) {
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            SparkRecommendationBuilderTestAccess.enrich((JsonObject) c[1], SparkWorldRulesTest.limits(), sink);
            assertEquals(c[2], SparkRecRulesTestAccess.fires(sink.get((String) c[0])), c[0] + " " + c[1]);
        }
    }

    /** Fires, read without naming the new class. */
    static final class SparkRecRulesTestAccess {
        static boolean fires(AdviceDecision d) {
            return d != null && !d.verdict().isEmpty();
        }
    }

    // ---- the rules answer like the frozen HEAD logic ---------------------------------------------------------------

    private static Class<?> recClass() throws Exception {
        return Class.forName("dev.mcstatus.watchtower.core.collect.SparkRecRules");
    }

    @SuppressWarnings("unchecked")
    private static List<String> families() throws Exception {
        var f = recClass().getDeclaredField("FAMILIES");
        f.setAccessible(true);
        return (List<String>) f.get(null);
    }

    private static Object recInputs(JsonObject p) throws Exception {
        Method m = null;
        for (Method c : SparkRecommendationBuilder.class.getDeclaredMethods()) {
            if (c.getName().equals("recInputs")) {
                m = c;
            }
        }
        assertNotNull(m, "SparkRecommendationBuilder.recInputs");
        m.setAccessible(true);
        LimitResolver limits = SparkWorldRulesTest.limits();
        Object wi = SparkRecommendationBuilderTestAccess.worldInputs(p, limits);
        return m.invoke(null, p, wi, SparkProfileFacts.isAllocation(p), limits);
    }

    private static AdviceDecision frozenOf(String family, JsonObject p) throws Exception {
        Object in = recInputs(p);
        Method m = recClass().getDeclaredMethod("frozen", String.class, in.getClass(), SparkCuts.class);
        m.setAccessible(true);
        return (AdviceDecision) m.invoke(null, family, in, SparkCuts.of(SparkWorldRulesTest.limits()));
    }

    /** The raw rule answer, per family, equals the frozen HEAD answer; a firing frozen answer is a rule's, not the fallback's. */
    private static void assertRulesAnswerLikeFrozen(JsonObject p, String at) throws Exception {
        JsonObject before = p.deepCopy();
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        SparkRecommendationBuilderTestAccess.enrich(p, SparkWorldRulesTest.limits(), sink);
        for (String family : families()) {
            AdviceDecision frozen = frozenOf(family, before);
            AdviceDecision raw = sink.get(family);
            assertNotNull(raw, at + " " + family);
            assertEquals(frozen.verdict(), raw.verdict(), at + " " + family + " verdict");
            if (SparkRecRulesTestAccess.fires(frozen)) {
                assertFalse(raw.fromFallback(), at + " " + family + " was left to the fallback");
                assertEquals(String.valueOf(frozen.data().get("severity")), String.valueOf(raw.data().get("severity")),
                        at + " " + family + " severity");
            }
        }
    }

    @Test
    void theShippedRulesMatchTheFrozenAnswerOnTheGrid() throws Exception {
        AdviceRules.install(null);
        List<Supplier<JsonObject>> grid = grid();
        assertTrue(grid.size() > 1500, "the grid has " + grid.size());
        for (int i = 0; i < grid.size(); i++) {
            JsonObject gp = grid.get(i).get();
            assertRulesAnswerLikeFrozen(gp, "grid case " + i + " " + gp);
        }
    }

    @Test
    void theNineRealProfilesAnswerLikeTheFrozenLogic() throws Exception {
        AdviceRules.install(null);
        List<JsonObject> real = realProfiles();
        assertEquals(9, real.size());
        for (int i = 0; i < real.size(); i++) {
            assertRulesAnswerLikeFrozen(real.get(i), "real profile " + i);
        }
    }

    static List<JsonObject> realProfiles() throws Exception {
        Path spark = SparkWorldRulesTest.repoRoot().resolve("samples/fixtures/spark");
        List<Path> files = new ArrayList<>();
        try (var s = Files.list(spark)) {
            s.filter(f -> f.getFileName().toString().startsWith("expected-")
                    && f.getFileName().toString().endsWith(".json")
                    && !f.getFileName().toString().contains(".tree.")).sorted().forEach(files::add);
        }
        List<JsonObject> out = new ArrayList<>();
        for (Path f : files) {
            out.add(JsonParser.parseString(Files.readString(f)).getAsJsonObject());
        }
        return out;
    }

    // ---- the ranking is what HEAD printed -----------------------------------------------------------------------

    /**
     * Digest of the grid and the nine real profiles as the tree before T13 (T12 closed) printed them, plus the
     * one key the R13 final-review fix added (I1: the Create presence row now carries {@code mod_id}).
     * Old digest da697a72a354...; the golden diff shows only that key added.
     * LL2 #22: a timeline minute now counts as lag by its median tick, not its max. Old digest 992e9c64c3f7...;
     * the output diff shows only two spark.timeline.sustained-lag rows gone, on profiles whose minutes held one spike.
     * RFC close-out: the nine real profiles above are read from samples/fixtures/spark/expected-*.json, which the
     * close-out re-recorded (B3 timeline grading, B5 park credit, B9, C6 pehkui off the infrastructure list).
     * Old digest 1fda8beeecb3...; no Spark rule or ranking code changed after the Task 4 pin.
     */
    private static final String HEAD_DIGEST = "0c9060e794ab82111dcca7b8600cb460b44b41a978ea895fecd8e26d25fb2e1a";

    @Test
    void theRankingOverTheGridAndTheRealProfilesIsWhatHeadPrinted() throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        List<JsonObject> inputs = new ArrayList<>();
        for (Supplier<JsonObject> in : grid()) {
            inputs.add(in.get());
        }
        inputs.addAll(realProfiles());
        for (JsonObject p : inputs) {
            SparkRecommendationBuilderTestAccess.enrich(p, SparkWorldRulesTest.limits());
            sha.update(p.get("recommendations").toString().getBytes(StandardCharsets.UTF_8));
            sha.update(p.get("key_findings").toString().getBytes(StandardCharsets.UTF_8));
            sha.update((byte) '\n');
        }
        String got = HexFormat.of().formatHex(sha.digest());
        assertEquals(HEAD_DIGEST, got);
    }

    @Test
    void tiesKeepTheirOrder() {
        // a world with a strong entities row and a lagging config row: config is capped at 45
        JsonObject p = cfg(w -> attendedHotspot(w, 150, 200), 20, 14, null, null, null, null, 1, false);
        SparkRecommendationBuilderTestAccess.enrich(p, SparkWorldRulesTest.limits());
        List<String> ids = new ArrayList<>();
        for (JsonElement e : p.getAsJsonArray("recommendations")) {
            ids.add(e.getAsJsonObject().get("id").getAsString());
        }
        assertEquals(List.of("spark.inspect.entity-hotspots", "spark.compare.view-distance"), ids);
        assertEquals(45, SparkWorldRulesTest.recommendation(p, "spark.compare.view-distance")
                .get("priority").getAsInt());
        // the same two config rows, no strong row: the bigger score wins, priority score + 10 capped at 60
        JsonObject q = cfg(w -> { }, 20, 14, null, null, null, null, 1, false);
        SparkRecommendationBuilderTestAccess.enrich(q, SparkWorldRulesTest.limits());
        assertEquals(60, SparkWorldRulesTest.recommendation(q, "spark.compare.view-distance")
                .get("priority").getAsInt());
        assertNull(SparkWorldRulesTest.recommendation(q, "spark.compare.simulation-distance"));
    }

    // ---- an odd answer never reaches a row -----------------------------------------------------------------------

    private static Map<String, Supplier<JsonObject>> firingInputs() {
        Map<String, Supplier<JsonObject>> m = new LinkedHashMap<>();
        for (Rule r : rules()) {
            m.put(r.family(), r.fires());
        }
        return m;
    }

    private static final Map<String, String> VERDICT = new LinkedHashMap<>();

    static {
        for (Rule r : rules()) {
            VERDICT.put(r.family(), r.verdict());
        }
    }

    @Test
    void anOddVerdictFallsBackInEveryFamily(@TempDir Path dir) throws Exception {
        for (String verdict : new String[] {"mystery", "player_context"}) {
            for (var e : firingInputs().entrySet()) {
                oddCase(dir, e.getKey(), e.getValue(), verdict, "critical", true);
            }
        }
    }

    @Test
    void aBlankVerdictFallsBackInEveryFamily(@TempDir Path dir) throws Exception {
        for (String blank : new String[] {"\"\"", "\"   \""}) {
            for (var e : firingInputs().entrySet()) {
                oddCase(dir, e.getKey(), e.getValue(), blank, "critical", true);
            }
        }
    }

    @Test
    void aBadSeverityFallsBackInEveryFamily(@TempDir Path dir) throws Exception {
        for (String sev : new String[] {"blocker", "loud", "warn"}) {
            for (var e : firingInputs().entrySet()) {
                oddCase(dir, e.getKey(), e.getValue(), VERDICT.get(e.getKey()), sev, false);
            }
        }
    }

    private static void oddCase(Path dir, String family, Supplier<JsonObject> input, String verdict, String severity,
                                boolean ruleWins) throws Exception {
        AdviceRules.install(null);
        JsonObject expected = input.get();
        SparkWorldRulesTest.installEmptyBook(dir);
        SparkRecommendationBuilderTestAccess.enrich(expected, SparkWorldRulesTest.limits(), new LinkedHashMap<>());
        SparkWorldRulesTest.installOdd(dir, family, verdict, severity, null);
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        JsonObject actual = input.get();
        SparkRecommendationBuilderTestAccess.enrich(actual, SparkWorldRulesTest.limits(), sink);
        AdviceDecision d = sink.get(family);
        assertNotNull(d, family + " was asked: " + sink.keySet());
        if (ruleWins) {
            assertEquals("spark.odd.rule", d.ruleId(), family + " " + verdict + ": the local rule won first");
        } else {
            assertTrue(d.fromFallback(), family + " bad severity " + severity + ": decideAll fell back");
        }
        assertEquals(expected.toString(), actual.toString(), family + " " + verdict + "/" + severity);
    }

    // ---- the rule answer is what is printed ------------------------------------------------------------------------

    @Test
    void aLocalRuleMayChangeTheSeverityWord(@TempDir Path dir) throws Exception {
        SparkWorldRulesTest.installOdd(dir, VIEW, "view_distance", "critical", null);
        JsonObject p = cfg(w -> { }, 16, null, null, null, null, null, 1, false);
        SparkRecommendationBuilderTestAccess.enrich(p, SparkWorldRulesTest.limits(), new LinkedHashMap<>());
        assertEquals("critical", SparkWorldRulesTest.recommendation(p, "spark.compare.view-distance")
                .get("severity").getAsString());

        SparkWorldRulesTest.installOdd(dir, SWAP, "check_swap", "warning", null);
        JsonObject q = swap(9.0);
        SparkRecommendationBuilderTestAccess.enrich(q, SparkWorldRulesTest.limits(), new LinkedHashMap<>());
        assertEquals("warn", SparkWorldRulesTest.recommendation(q, "spark.host.check-swap")
                .get("severity").getAsString());

        SparkWorldRulesTest.installOdd(dir, REPEAT, "capture_repeat", "warning", null);
        JsonObject r = SparkWorldRulesTest.base();
        SparkRecommendationBuilderTestAccess.enrich(r, SparkWorldRulesTest.limits(), new LinkedHashMap<>());
        assertEquals("warn", SparkWorldRulesTest.recommendation(r, "spark.capture.repeat")
                .get("severity").getAsString());

        SparkWorldRulesTest.installOdd(dir, INSPECT, "inspect_hotspots", "info", null);
        JsonObject s = attendedHotspot(150, 200);
        SparkRecommendationBuilderTestAccess.enrich(s, SparkWorldRulesTest.limits(), new LinkedHashMap<>());
        assertEquals("info", SparkWorldRulesTest.recommendation(s, "spark.inspect.entity-hotspots")
                .get("severity").getAsString());
    }

    // ---- local-rule safety: no row whose data is absent -------------------------------------------------------------

    @Test
    void aLocalRuleThatFiresWithoutDataPrintsNoRow(@TempDir Path dir) throws Exception {
        String[][] cases = {
                {INSPECT, "spark.inspect.entity-hotspots"},
                {SWAP, "spark.host.check-swap"},
                {VIEW, "spark.compare.view-distance"},
                {SIM, "spark.compare.simulation-distance"},
                {IDLE, "spark.compare.idle-timeout"},
                {BROADCAST, "spark.compare.entity-broadcast"},
                {CHAINED, "spark.compare.chained-neighbor-updates"}};
        for (String[] c : cases) {
            SparkWorldRulesTest.installOdd(dir, c[0], VERDICT.get(c[0]), "warning", null);
            JsonObject bare = SparkWorldRulesTest.base();
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            SparkRecommendationBuilderTestAccess.enrich(bare, SparkWorldRulesTest.limits(), sink);
            assertEquals("spark.odd.rule", sink.get(c[0]).ruleId(), c[0] + ": the local rule fired");
            assertNull(SparkWorldRulesTest.recommendation(bare, c[1]), c[1] + " has no data, so no row");
            String text = bare.toString();
            for (String bad : new String[] {"Infinity", "NaN", "\"detail\":\"null", "-1"}) {
                assertFalse(text.contains(bad), c[0] + " " + bad);
            }
        }
        // a lagging profile where only one of the numbers is present: the others print nothing
        SparkWorldRulesTest.installOdd(dir, BROADCAST, "entity_broadcast", "warning", null);
        JsonObject noEntities = cfg(w -> { }, 14, null, null, 100, null, null, 1, false);
        SparkRecommendationBuilderTestAccess.enrich(noEntities, SparkWorldRulesTest.limits());
        assertNull(SparkWorldRulesTest.recommendation(noEntities, "spark.compare.entity-broadcast"));
        JsonObject noView = cfg(w -> { }, null, null, null, 100, null, 2500, 1, false);
        SparkRecommendationBuilderTestAccess.enrich(noView, SparkWorldRulesTest.limits());
        assertNull(SparkWorldRulesTest.recommendation(noView, "spark.compare.entity-broadcast"));
        SparkWorldRulesTest.installOdd(dir, IDLE, "idle_timeout", "warning", null);
        JsonObject noUnattended = cfg(w -> { }, null, null, 0, null, null, null, 1, false);
        SparkRecommendationBuilderTestAccess.enrich(noUnattended, SparkWorldRulesTest.limits());
        assertNull(SparkWorldRulesTest.recommendation(noUnattended, "spark.compare.idle-timeout"),
                "the finding the row points to does not exist");
    }

    @Test
    void anAbsentNumberIsAbsentNotAZero(@TempDir Path dir) throws Exception {
        // a local rule that fires when the number is below 1 must not fire when the number is not there
        for (String[] c : new String[][] {
                {VIEW, "spark.context.view_distance"}, {SIM, "spark.context.simulation_distance"},
                {BROADCAST, "spark.context.world_entities"}, {CHAINED, "spark.context.chained_updates"},
                {SWAP, "spark.system.swap_used_gb"}, {INSPECT, "spark.entity.hotspot_total"}}) {
            Path f = dir.resolve("below-book/rules/spark/odd/below.yaml");
            Files.createDirectories(f.getParent());
            Files.writeString(f, "id: spark.odd.below\nshows_on: advice\npriority: 1000\n"
                    + "applies_to: { minecraft: [all versions], loader: [all loaders] }\n"
                    + "when: { fact: " + c[1] + ", below: 1 }\n"
                    + "result: { verdict: " + VERDICT.get(c[0]) + ", severity: warning, data: { family: " + c[0] + " } }\n"
                    + "text: { title: Odd, summary: Odd. }\n", StandardCharsets.UTF_8);
            var r = RulebookLoader.loadFolder(dir.resolve("below-book"), Source.LOCAL);
            assertEquals(List.of(), r.diagnostics(), c[1]);
            AdviceRules.install(new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(),
                    Map.of(), r.book().factsRead())));
            JsonObject p = SparkWorldRulesTest.base();
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            SparkRecommendationBuilderTestAccess.enrich(p, SparkWorldRulesTest.limits(), sink);
            assertFalse(sink.get(c[0]).ruleId().equals("spark.odd.below"), c[1] + " read as zero");
            // and the same rule fires when the number is there and is zero
            JsonObject q = SparkWorldRulesTest.base();
            switch (c[1]) {
                case "spark.context.view_distance" -> SparkWorldRulesTest.selected(q).addProperty("view-distance", 0);
                case "spark.context.simulation_distance" ->
                        SparkWorldRulesTest.selected(q).addProperty("simulation-distance", 0);
                case "spark.context.world_entities" -> q.getAsJsonObject("context").addProperty("world_entities", 0);
                case "spark.context.chained_updates" ->
                        SparkWorldRulesTest.selected(q).addProperty("max-chained-neighbor-updates", 0);
                case "spark.system.swap_used_gb" -> SparkWorldRulesTest.swapInto(q, 0.0, 8.0);
                default -> attendedHotspot(q, 0, 0);
            }
            if (c[1].equals("spark.context.world_entities")) {
                continue; // the fact is the world's own number; it has no row of its own to compare
            }
            Map<String, AdviceDecision> sinkQ = new LinkedHashMap<>();
            SparkRecommendationBuilderTestAccess.enrich(q, SparkWorldRulesTest.limits(), sinkQ);
            assertEquals("spark.odd.below", sinkQ.get(c[0]).ruleId(), c[1] + " read as present");
        }
    }

    // ---- live limits reach the rules -------------------------------------------------------------------------------

    @Test
    void theTickLimitsAreTheLaggingGate() {
        JsonObject quiet = cfg(w -> { }, 20, null, null, null, null, null, 0, false);
        SparkRecommendationBuilderTestAccess.enrich(quiet, SparkWorldRulesTest.limits());
        assertNull(SparkWorldRulesTest.recommendation(quiet, "spark.compare.view-distance"));

        JsonObject tps = cfg(w -> { }, 20, null, null, null, null, null, 0, false);
        Map<String, AdviceDecision> sinkT = new LinkedHashMap<>();
        SparkRecommendationBuilderTestAccess.enrich(tps, SparkWorldRulesTest.moved("limit.spark.tick_tps_warn", 19.0), sinkT);
        assertNotNull(SparkWorldRulesTest.recommendation(tps, "spark.compare.view-distance"));
        assertEquals("spark.compare.view-distance", sinkT.get(VIEW).ruleId());
        assertFalse(sinkT.get(VIEW).fromFallback());

        JsonObject mspt = cfg(w -> { }, 20, null, null, null, null, null, 0, false);
        Map<String, AdviceDecision> sinkM = new LinkedHashMap<>();
        SparkRecommendationBuilderTestAccess.enrich(mspt, SparkWorldRulesTest.moved("limit.spark.tick_mspt_warn", 50.0), sinkM);
        assertNotNull(SparkWorldRulesTest.recommendation(mspt, "spark.compare.view-distance"));
        assertFalse(sinkM.get(VIEW).fromFallback());

        // and the other way: a lagging profile stops lagging when the limits move away from it
        JsonObject calm = cfg(w -> { }, 20, null, null, null, null, null, 1, false);
        SparkRecommendationBuilderTestAccess.enrich(calm, SparkWorldRulesTest.moved("limit.spark.tick_tps_warn", 10.0));
        assertNull(SparkWorldRulesTest.recommendation(calm, "spark.compare.view-distance"));
    }

    // ---- Create and Sable come from lists ---------------------------------------------------------------------------

    private static LimitResolver withList(String name, List<String> items) {
        Rulebook b = RulebookService.builtinBook();
        Map<String, List<String>> lists = new LinkedHashMap<>(b.lists());
        lists.put(name, items);
        return LimitResolver.bookOnly(new Rulebook(b.id(), b.version(), b.rules(), b.limits(), lists, b.text(),
                b.factsRead(), b.minWatchtower(), b.maxWatchtower()));
    }

    @Test
    void theSableListIsShippedAndHoldsOnlySable() {
        assertEquals(List.of("sable"), SparkWorldRulesTest.limits().list("list.spark.sable_mods"));
    }

    @Test
    void sableWordingFollowsTheSparkSableList() {
        String sableTitle = RulebookText.say("text.spark.sable_title", RulebookText.values());
        JsonObject onList = SparkWorldRulesTest.base();
        addRollup(onList, "sable", 12.0);
        SparkRecommendationBuilderTestAccess.enrich(onList, SparkWorldRulesTest.limits());
        assertEquals(sableTitle, SparkWorldRulesTest.recommendation(onList, "spark.compare.mod.sable")
                .get("title").getAsString());
        assertEquals(80, SparkWorldRulesTest.recommendation(onList, "spark.compare.mod.sable")
                .get("priority").getAsInt());

        JsonObject offList = SparkWorldRulesTest.base();
        addRollup(offList, "sable", 12.0);
        SparkRecommendationBuilderTestAccess.enrich(offList, withList("list.spark.sable_mods", List.of("othermod")));
        assertFalse(sableTitle.equals(SparkWorldRulesTest.recommendation(offList, "spark.compare.mod.sable")
                .get("title").getAsString()));

        JsonObject other = SparkWorldRulesTest.base();
        addRollup(other, "othermod", 12.0);
        SparkRecommendationBuilderTestAccess.enrich(other, withList("list.spark.sable_mods", List.of("othermod")));
        assertEquals(sableTitle, SparkWorldRulesTest.recommendation(other, "spark.compare.mod.othermod")
                .get("title").getAsString());
    }

    @Test
    void aCaptureWithNoPlayersDoesNotSayPlayersWereOnline() {
        AdviceRules.install(null);
        JsonObject none = SparkWorldRulesTest.players(SparkWorldRulesTest.base(), 0);
        SparkRecommendationBuilderTestAccess.enrich(none, SparkWorldRulesTest.limits());
        assertNull(SparkWorldRulesTest.finding(none, "spark.context.players"));
        JsonObject two = SparkWorldRulesTest.players(SparkWorldRulesTest.base(), 2);
        SparkRecommendationBuilderTestAccess.enrich(two, SparkWorldRulesTest.limits());
        assertNotNull(SparkWorldRulesTest.finding(two, "spark.context.players"));
    }

    @Test
    void theChainedRowDoesNotNeedCreate() {
        JsonObject onList = cfg(w -> { }, null, null, null, null, 1_000_001, null, 1, true);
        SparkRecommendationBuilderTestAccess.enrich(onList, SparkWorldRulesTest.limits());
        assertNotNull(SparkWorldRulesTest.recommendation(onList, "spark.compare.chained-neighbor-updates"));

        JsonObject offList = cfg(w -> { }, null, null, null, null, 1_000_001, null, 1, true);
        SparkRecommendationBuilderTestAccess.enrich(offList, withList("list.spark.create_mods", List.of("othermod")));
        assertNotNull(SparkWorldRulesTest.recommendation(offList, "spark.compare.chained-neighbor-updates"));

        JsonObject other = cfg(w -> { }, null, null, null, null, 1_000_001, null, 1, false);
        addRollup(other, "othermod", 4.0);
        SparkRecommendationBuilderTestAccess.enrich(other, withList("list.spark.create_mods", List.of("othermod")));
        assertNotNull(SparkWorldRulesTest.recommendation(other, "spark.compare.chained-neighbor-updates"));
    }

    // ---- the facts these rules read ----------------------------------------------------------------------------------

    @Test
    void factNamesAreTheKeysOfTheBagAndInTheCatalogue() throws Exception {
        Class<?> k = recClass();
        @SuppressWarnings("unchecked")
        Set<String> names = (Set<String>) k.getMethod("factNames").invoke(null);
        assertEquals(Set.of("spark.context.world_entities", "spark.source.create_present"), names);
        Set<String> cat = FactCatalogue.builtin().names();
        for (String n : names) {
            assertTrue(cat.contains(n), n + " is in facts.json");
        }
        JsonObject p = cfg(w -> { }, 16, 12, 0, 100, 2_000_000, 2500, 1, true);
        Object in = recInputs(p);
        Method bag = k.getDeclaredMethod("bag", in.getClass());
        bag.setAccessible(true);
        Object facts = bag.invoke(null, in);
        @SuppressWarnings("unchecked")
        Set<String> keys = new LinkedHashSet<>((java.util.Collection<String>) facts.getClass().getMethod("own")
                .invoke(facts));
        assertTrue(keys.containsAll(names), keys.toString());
        // a profile with neither number: neither key is there (an absent number is not a zero)
        Object bare = recInputs(SparkWorldRulesTest.base());
        Object bareFacts = bag.invoke(null, bare);
        @SuppressWarnings("unchecked")
        Set<String> bareKeys = new LinkedHashSet<>((java.util.Collection<String>) bareFacts.getClass()
                .getMethod("own").invoke(bareFacts));
        assertFalse(bareKeys.contains("spark.context.world_entities"), bareKeys.toString());
        assertTrue(bareKeys.contains("spark.source.create_present"));
    }

    // ---- no cut left in Java for these recommendations ----------------------------------------------------------------

    @Test
    void noCutOfTheseRecommendationsIsLeftInTheBuilder() throws Exception {
        String src = Files.readString(SparkWorldRulesTest.repoRoot().resolve(
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/collect/spark/SparkRecommendationBuilder.java"));
        for (String gone : new String[] {"\"sable\".equals", "findRollup(", "view >= 16", "simulation >= 12",
                "idle == 0", "broadcast >= 100", "view >= 14", "entities >= 2000", "chained >= 500_000", "chained > 1_000_000",
                "boolean lagging"}) {
            assertFalse(src.contains(gone), "the builder still holds: " + gone);
        }
    }
}
