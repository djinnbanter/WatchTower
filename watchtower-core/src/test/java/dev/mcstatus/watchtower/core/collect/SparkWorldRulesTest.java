package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilder;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilderTestAccess;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R13 T12: the entity, system, context, attribution and datapack findings of a Spark profile are decided by the
 * spark.* rules. The row text, ids and evidence stay in {@link SparkRecommendationBuilder}.
 *
 * <p>This class names the new rules class only through reflection, so it compiles before that class exists.
 */
class SparkWorldRulesTest {

    @AfterEach
    void uninstall() {
        AdviceRules.install(null);
    }

    // ---- one test input per shipped rule id ---------------------------------------------------------------------

    /** A rule id, its family, the verdict word it answers and an input where it is the winner. */
    private record Rule(String id, String family, String verdict, Supplier<JsonObject> fires) {
    }

    private static final String COMPOSITION = "spark.entity-composition";
    private static final String CONCENTRATION = "spark.entity-concentration";
    private static final String HOTSPOTS = "spark.entity-hotspots";
    private static final String DISTANT = "spark.entity-distant-hotspots";
    private static final String UNATTENDED = "spark.entity-unattended-hotspots";
    private static final String DATAPACKS = "spark.context-datapacks";
    private static final String UNRESOLVED = "spark.attribution-unresolved";
    private static final String CPU = "spark.system-cpu-pressure";
    private static final String TICK_VS_CPU = "spark.system-tick-vs-cpu";
    private static final String SWAP = "spark.system-swap-pressure";
    private static final String GC = "spark.system-gc-context";
    private static final String DISTANCE = "spark.context-distance-settings";
    private static final String IDLE = "spark.context-idle-timeout";
    private static final String BROADCAST = "spark.context-entity-broadcast";
    private static final String CHAINED = "spark.context-chained-neighbor-updates";
    private static final String SPECTATORS = "spark.context-spectators-generate-chunks";
    private static final String PLAYERS = "spark.context-players";

    /** Every family this task moves, with the finding id its row carries. */
    private static final Map<String, String> FINDING_OF = new LinkedHashMap<>();

    static {
        FINDING_OF.put(COMPOSITION, "spark.entity.composition");
        FINDING_OF.put(CONCENTRATION, "spark.entity.concentration");
        FINDING_OF.put(HOTSPOTS, "spark.entity.hotspots");
        FINDING_OF.put(DISTANT, "spark.entity.distant-hotspots");
        FINDING_OF.put(UNATTENDED, "spark.entity.unattended-hotspots");
        FINDING_OF.put(DATAPACKS, "spark.context.datapacks");
        FINDING_OF.put(UNRESOLVED, "spark.attribution.unresolved");
        FINDING_OF.put(CPU, "spark.system.cpu-pressure");
        FINDING_OF.put(TICK_VS_CPU, "spark.system.tick-vs-cpu");
        FINDING_OF.put(SWAP, "spark.system.swap-pressure");
        FINDING_OF.put(GC, "spark.system.gc-context");
        FINDING_OF.put(DISTANCE, "spark.context.distance-settings");
        FINDING_OF.put(IDLE, "spark.context.idle-timeout");
        FINDING_OF.put(BROADCAST, "spark.context.entity-broadcast");
        FINDING_OF.put(CHAINED, "spark.context.chained-neighbor-updates");
        FINDING_OF.put(SPECTATORS, "spark.context.spectators-generate-chunks");
        FINDING_OF.put(PLAYERS, "spark.context.players");
    }

    private static List<Rule> rules() {
        List<Rule> r = new ArrayList<>();
        r.add(new Rule("spark.entity.composition-custom", COMPOSITION, "entity_composition",
                () -> composition(c -> custom(c, 9, 90))));
        r.add(new Rule("spark.entity.composition-xp", COMPOSITION, "entity_composition",
                () -> composition(c -> c.addProperty("xp_items_share_pct", 45))));
        r.add(new Rule("spark.entity.composition-marker", COMPOSITION, "entity_composition",
                () -> composition(c -> c.addProperty("marker_share_pct", 25))));
        r.add(new Rule("spark.entity.composition-marker-warning", COMPOSITION, "entity_composition",
                () -> composition(c -> {
                    c.addProperty("marker_share_pct", 25);
                    c.addProperty("glue_share_pct", 16);
                    custom(c, 9, 90);
                })));
        r.add(new Rule("spark.entity.composition-glue", COMPOSITION, "entity_composition",
                () -> composition(c -> c.addProperty("glue_share_pct", 16))));
        r.add(new Rule("spark.entity.composition-glue-warning", COMPOSITION, "entity_composition",
                () -> composition(c -> {
                    c.addProperty("glue_share_pct", 16);
                    custom(c, 9, 90);
                })));
        r.add(new Rule("spark.entity.concentration", CONCENTRATION, "entity_concentration",
                () -> concentration(busy(base()), 45)));
        r.add(new Rule("spark.entity.concentration-quiet", CONCENTRATION, "entity_concentration",
                () -> concentration(quiet(base()), 45)));
        r.add(new Rule("spark.entity.hotspots", HOTSPOTS, "entity_hotspots",
                () -> hotspot(busy(base()), "minecraft:item", 120, 150)));
        r.add(new Rule("spark.entity.hotspots-marker", HOTSPOTS, "entity_hotspots",
                () -> hotspot(busy(base()), "minecraft:marker", 120, 150)));
        r.add(new Rule("spark.entity.hotspots-quiet", HOTSPOTS, "entity_hotspots",
                () -> hotspot(quiet(base()), "minecraft:item", 120, 150)));
        r.add(new Rule("spark.entity.hotspots-quiet-marker", HOTSPOTS, "entity_hotspots",
                () -> hotspot(quiet(base()), "minecraft:marker", 120, 150)));
        r.add(new Rule("spark.entity.distant-hotspots", DISTANT, "distant_hotspots",
                () -> hotspots(busy(base()), spot("minecraft:overworld", 70, 1, 40))));
        r.add(new Rule("spark.entity.unattended-hotspots", UNATTENDED, "unattended_hotspots",
                () -> hotspots(busy(base()), spot("minecraft:the_nether", 70, 0, null))));
        r.add(new Rule("spark.context.datapacks", DATAPACKS, "datapack_context",
                () -> datapacks(8, 5)));
        r.add(new Rule("spark.attribution.unresolved", UNRESOLVED, "unresolved_attribution",
                () -> unresolved(45)));
        r.add(new Rule("spark.system.cpu-pressure", CPU, "cpu_pressure",
                () -> cpu(base(), 85, 85)));
        r.add(new Rule("spark.system.cpu-pressure-host", CPU, "cpu_pressure",
                () -> cpu(base(), 60, 90)));
        r.add(new Rule("spark.system.tick-vs-cpu", TICK_VS_CPU, "tick_vs_cpu",
                () -> tickVsCpu(10.0, 40.0, 40.0)));
        r.add(new Rule("spark.system.swap-pressure", SWAP, "swap_pressure",
                () -> swap(8.0, 100.0)));
        r.add(new Rule("spark.system.swap-pressure-warning", SWAP, "swap_pressure",
                () -> {
                    JsonObject p = swap(8.0, 20.0);
                    ram(p, 90, 100);
                    return p;
                }));
        r.add(new Rule("spark.system.gc-context", GC, "gc_context",
                () -> gc(3)));
        r.add(new Rule("spark.context.distance-settings", DISTANCE, "distance_settings",
                () -> props(Map.of("view-distance", 16))));
        r.add(new Rule("spark.context.idle-timeout", IDLE, "idle_timeout",
                () -> props(Map.of("player-idle-timeout", 0))));
        r.add(new Rule("spark.context.entity-broadcast", BROADCAST, "entity_broadcast",
                () -> props(Map.of("entity-broadcast-range-percentage", 100, "view-distance", 16))));
        r.add(new Rule("spark.context.chained-neighbor-updates", CHAINED, "chained_neighbor_updates",
                () -> props(Map.of("max-chained-neighbor-updates", 2000000))));
        r.add(new Rule("spark.context.spectators-generate-chunks", SPECTATORS, "spectators_generate_chunks",
                () -> spectators("true")));
        r.add(new Rule("spark.context.players", PLAYERS, "player_context",
                () -> players(base(), 3)));
        return r;
    }

    @Test
    void everyShippedRuleWinsOnItsOwnInput() {
        for (Rule rule : rules()) {
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            SparkRecommendationBuilderTestAccess.enrich(rule.fires().get(), limits(), sink);
            AdviceDecision d = sink.get(rule.family());
            assertNotNull(d, rule.id() + ": " + rule.family() + " was asked: " + sink.keySet());
            assertFalse(d.fromFallback(), rule.id() + " is answered by a rule, not the fallback");
            assertEquals(rule.id(), d.ruleId(), rule.id());
            assertEquals(rule.verdict(), d.verdict(), rule.id());
        }
    }

    @Test
    void theShippedBookHoldsEveryRuleIdOnce() throws Exception {
        Set<String> inBook = new LinkedHashSet<>();
        for (var rule : RulebookService.builtinBook().rules()) {
            inBook.add(rule.id());
        }
        Set<String> shipped = new LinkedHashSet<>(Files.readAllLines(repoRoot().resolve("rulebook/shipped-ids.txt")));
        for (Rule rule : rules()) {
            assertTrue(inBook.contains(rule.id()), rule.id() + " is in the built-in book");
            assertTrue(shipped.contains(rule.id()), rule.id() + " is in rulebook/shipped-ids.txt");
        }
        assertEquals(28, rules().size());
        assertEquals(28, new LinkedHashSet<>(rules().stream().map(Rule::id).toList()).size());
    }

    @Test
    void everyFamilyFiresARowOnItsInputAndAMissingInputPrintsNothing() {
        for (Rule rule : rules()) {
            JsonObject p = rule.fires().get();
            SparkRecommendationBuilderTestAccess.enrich(p, limits());
            assertNotNull(finding(p, FINDING_OF.get(rule.family())), rule.id() + " prints its row");
        }
        JsonObject empty = base();
        SparkRecommendationBuilderTestAccess.enrich(empty, limits());
        for (String id : FINDING_OF.values()) {
            if (id.equals("spark.context.players")) {
                continue;
            }
            assertNull(finding(empty, id), id + " has nothing to say on a bare profile");
        }
    }

    @Test
    void theVariantsPickTheirWording() {
        assertEquals(titleOf("text.spark.composition_custom_title"),
                title(rules().get(0).fires().get(), "spark.entity.composition"));
        assertEquals(titleOf("text.spark.composition_xp_title"),
                title(rules().get(1).fires().get(), "spark.entity.composition"));
        assertEquals(titleOf("text.spark.composition_marker_title"),
                title(rules().get(2).fires().get(), "spark.entity.composition"));
        assertEquals(titleOf("text.spark.composition_marker_title"),
                title(rules().get(3).fires().get(), "spark.entity.composition"));
        assertEquals(titleOf("text.spark.composition_glue_title"),
                title(rules().get(4).fires().get(), "spark.entity.composition"));
        assertEquals(titleOf("text.spark.composition_glue_title"),
                title(rules().get(5).fires().get(), "spark.entity.composition"));
        assertEquals("info", severity(rules().get(2).fires().get(), "spark.entity.composition"));
        assertEquals("info", severity(rules().get(3).fires().get(), "spark.entity.composition"));
        assertEquals("info", severity(rules().get(4).fires().get(), "spark.entity.composition"));
        assertEquals("warn", severity(rules().get(5).fires().get(), "spark.entity.composition"));
        assertEquals(titleOf("text.spark.hotspot_title_quiet_marker"),
                title(rules().get(11).fires().get(), "spark.entity.hotspots"));
        assertEquals(titleOf("text.spark.hotspot_title"),
                title(rules().get(10).fires().get(), "spark.entity.hotspots"));
        assertEquals(titleOf("text.spark.cpu_title_host_more"),
                title(rules().get(17).fires().get(), "spark.system.cpu-pressure"));
        assertEquals("contextual", confidence(rules().get(17).fires().get(), "spark.system.cpu-pressure"));
        assertEquals("observed", confidence(rules().get(16).fires().get(), "spark.system.cpu-pressure"));
    }

    @Test
    void theHotspotInspectionStepFollowsTheLoudRowsOnly() {
        JsonObject loud = hotspot(busy(base()), "minecraft:item", 120, 150);
        SparkRecommendationBuilderTestAccess.enrich(loud, limits());
        assertNotNull(recommendation(loud, "spark.inspect.entity-hotspots"));
        JsonObject calm = hotspot(quiet(base()), "minecraft:item", 120, 150);
        SparkRecommendationBuilderTestAccess.enrich(calm, limits());
        assertNull(recommendation(calm, "spark.inspect.entity-hotspots"));
        JsonObject swap = swap(8.0, 100.0);
        SparkRecommendationBuilderTestAccess.enrich(swap, limits());
        assertNotNull(recommendation(swap, "spark.host.check-swap"));
        JsonObject noSwap = swap(0.0, 100.0);
        SparkRecommendationBuilderTestAccess.enrich(noSwap, limits());
        assertNull(recommendation(noSwap, "spark.host.check-swap"));
    }

    // ---- the answers match the frozen (pre-T12) logic over a grid ----------------------------------------------

    /** The grid of profiles, over every cut of the seventeen families: at, just below and just above. */
    private static List<Supplier<JsonObject>> grid() {
        List<Supplier<JsonObject>> out = new ArrayList<>();
        Double[] xp = {null, 39.9, 40.0};
        Double[] glue = {null, 14.9, 15.0};
        Double[] auto = {null, 49.9, 50.0};
        Double[] marker = {null, 19.9, 20.0};
        double[][] custom = {{-1, -1}, {8, 80}, {7.9, 80}, {8, 79}};
        for (Double x : xp) {
            for (Double g : glue) {
                for (Double a : auto) {
                    for (Double m : marker) {
                        for (double[] cu : custom) {
                            out.add(() -> composition(c -> {
                                put(c, "xp_items_share_pct", x);
                                put(c, "glue_share_pct", g);
                                put(c, "automation_share_pct", a);
                                put(c, "marker_share_pct", m);
                                if (cu[0] >= 0) {
                                    custom(c, cu[0], (int) cu[1]);
                                }
                            }));
                        }
                    }
                }
            }
        }
        String[] grades = {"healthy", "degraded", null};
        Integer[] players = {null, 0, 1};
        Double[] means = {null, 10.0, 10.1};
        Double[] p95s = {null, 20.0, 20.1};
        for (String grade : grades) {
            for (Integer pl : players) {
                for (Double mean : means) {
                    for (Double p95 : p95s) {
                        out.add(() -> {
                            JsonObject p = base();
                            JsonObject ctx = p.getAsJsonObject("context");
                            ctx.remove("mspt_p95_1m");
                            put(ctx, "mspt_mean_1m", mean);
                            put(ctx, "mspt_p95_1m", p95);
                            if (pl != null) {
                                ctx.addProperty("players", pl);
                            }
                            if (grade == null) {
                                p.remove("verdict");
                            } else {
                                p.getAsJsonObject("verdict").addProperty("grade", grade);
                            }
                            concentration(p, 40);
                            hotspot(p, "minecraft:item", 100, 100);
                            hotspots(p, spot("minecraft:overworld", 70, 0, null));
                            return p;
                        });
                    }
                }
            }
        }
        Integer[] counts = {null, 99, 100};
        for (Integer tc : counts) {
            for (Integer tt : counts) {
                for (String type : new String[] {"minecraft:item", "minecraft:marker", null}) {
                    for (boolean quiet : new boolean[] {true, false}) {
                        out.add(() -> {
                            JsonObject p = quiet ? quiet(base()) : busy(base());
                            JsonObject s = new JsonObject();
                            s.addProperty("dimension", "minecraft:overworld");
                            s.addProperty("chunk_x", 3);
                            s.addProperty("chunk_z", -4);
                            if (tc != null) {
                                s.addProperty("top_count", tc);
                            }
                            if (tt != null) {
                                s.addProperty("total_entities", tt);
                            }
                            if (type != null) {
                                s.addProperty("top_type", type);
                            }
                            hotspots(p, s);
                            return p;
                        });
                    }
                }
            }
        }
        Integer[] views = {null, 10, 16, 20};
        Integer[] distances = {null, 23, 24, 31, 32, 33, 40};
        Integer[] sizes = {63, 64};
        Integer[] sameDim = {null, 0, 1};
        for (Integer view : views) {
            for (Integer dist : distances) {
                for (Integer size : sizes) {
                    for (Integer same : sameDim) {
                        for (boolean quiet : new boolean[] {true, false}) {
                            out.add(() -> {
                                JsonObject p = quiet ? quiet(base()) : busy(base());
                                if (view != null) {
                                    selected(p).addProperty("view-distance", view);
                                }
                                hotspots(p, spot("minecraft:overworld", size, same, dist),
                                        spot("minecraft:the_end", 80, 0, null));
                                return p;
                            });
                        }
                    }
                }
            }
        }
        Double[] dcounts = {0.0, 7.0, 8.0};
        out.add(() -> datapacks(7, 7));
        for (int n : new int[] {7, 8, 12}) {
            for (int k : new int[] {4, 5, 6, 12}) {
                if (k <= n) {
                    out.add(() -> datapacks(n, k));
                }
            }
        }
        out.add(() -> datapackRows(List.of("a:one", "_truncated", "a:two", "a:three", "a:four", "a:five", "a:six",
                "a:seven", "a:eight"), List.of("world", "WORLD", "Unknown", "unknown", "world", "world",
                "world", "world", "world")));
        for (double pct : new double[] {19.9, 20.0, 25.0}) {
            out.add(() -> unresolved(pct));
        }
        for (Double proc : new Double[] {null, 50.0, 79.0, 80.0}) {
            for (Double host : new Double[] {null, 60.0, 89.0, 90.0, 105.0}) {
                out.add(() -> cpu(base(), proc, host));
            }
        }
        for (double[] pair : new double[][] {{60, 85}, {55, 80}, {70, 95}, {65, 90}, {80, 105}, {80, 104.9}}) {
            out.add(() -> cpu(base(), pair[0], pair[1]));
        }
        for (Double tps : new Double[] {null, 11.9, 12.0, 20.0}) {
            for (Double mspt : new Double[] {null, 100.0, 100.1, 40.0}) {
                for (Double proc : new Double[] {null, 54.9, 55.0}) {
                    out.add(() -> tickVsCpu(tps, mspt, proc));
                }
            }
        }
        for (Double used : new Double[] {null, 7.9, 8.0, 19.9, 20.0}) {
            for (Double total : new Double[] {null, 0.0, -1.0, 10.0, 32.0, 32.1, 100.0}) {
                out.add(() -> swap(used, total));
            }
        }
        for (double collections : new double[] {0, 1, 3}) {
            out.add(() -> gc(collections));
        }
        Integer[] v = {null, 15, 16};
        Integer[] s = {null, 11, 12};
        Integer[] idle = {null, 0, 1};
        Integer[] bc = {null, 99, 100};
        Integer[] ch = {null, -1, 1000000, 1000001};
        for (Integer a : v) {
            for (Integer b : s) {
                for (Integer c : idle) {
                    for (Integer d : bc) {
                        for (Integer e : ch) {
                            out.add(() -> {
                                Map<String, Integer> m = new LinkedHashMap<>();
                                putI(m, "view-distance", a);
                                putI(m, "simulation-distance", b);
                                putI(m, "player-idle-timeout", c);
                                putI(m, "entity-broadcast-range-percentage", d);
                                putI(m, "max-chained-neighbor-updates", e);
                                return props(m);
                            });
                        }
                    }
                }
            }
        }
        out.add(() -> propertiesFile("view-distance=16\nsimulation-distance=12\nplayer-idle-timeout=0\n"
                + "entity-broadcast-range-percentage=100\nmax-chained-neighbor-updates=2000000\n"));
        out.add(() -> propertiesFile("view-distance=15\nsimulation-distance=11\n"));
        for (String d : new String[] {"true", "false", "TRUE"}) {
            out.add(() -> spectators(d));
        }
        out.add(() -> {
            JsonObject p = spectators("false");
            JsonObject worlds = new JsonObject();
            worlds.addProperty("minecraft:overworld", "false");
            worlds.addProperty("minecraft:the_end", "true");
            p.getAsJsonObject("context").getAsJsonObject("gamerules").getAsJsonObject("spectatorsGenerateChunks")
                    .add("world_values", worlds);
            return p;
        });
        for (Integer pl : new Integer[] {null, -1, 0, 3}) {
            for (boolean tick : new boolean[] {true, false}) {
                out.add(() -> {
                    JsonObject p = base();
                    if (!tick) {
                        p.getAsJsonObject("context").remove("tps_1m");
                        p.getAsJsonObject("context").remove("mspt_p95_1m");
                    }
                    return pl == null ? p : players(p, pl);
                });
            }
        }
        out.add(() -> {
            JsonObject p = busy(base());
            composition(p, c -> custom(c, 9, 90));
            concentration(p, 45);
            hotspot(p, "minecraft:marker", 120, 150);
            cpu(p, 85, 95);
            return p;
        });
        return out;
    }

    private static String outputOf(Supplier<JsonObject> input) {
        JsonObject p = input.get();
        SparkRecommendationBuilderTestAccess.enrich(p, limits());
        return p.toString();
    }

    /** The raw rule answer, per family, equals the frozen HEAD answer; a firing frozen answer is a rule's, not the fallback's. */
    private static void assertRulesAnswerLikeFrozen(JsonObject profile, String at) {
        SparkWorldRules.Inputs in = SparkRecommendationBuilderTestAccess.worldInputs(profile, limits());
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        SparkWorldRules.decide(in, limits(), sink);
        SparkCuts cuts = SparkCuts.of(limits());
        for (String family : SparkWorldRules.FAMILIES) {
            AdviceDecision frozen = SparkWorldRules.frozen(family, in, cuts);
            AdviceDecision raw = sink.get(family);
            assertNotNull(raw, at + " " + family);
            assertEquals(frozen.verdict(), raw.verdict(), at + " " + family + " verdict");
            if (SparkWorldRules.fires(frozen)) {
                assertFalse(raw.fromFallback(), at + " " + family + " was left to the fallback");
                assertEquals(SparkWorldRules.severity(frozen), SparkWorldRules.severity(raw), at + " " + family + " severity");
                assertEquals(SparkWorldRules.variant(frozen), SparkWorldRules.variant(raw), at + " " + family + " variant");
            }
        }
    }

    @Test
    void theShippedRulesMatchTheFrozenAnswerOnTheGrid() {
        AdviceRules.install(null);
        List<Supplier<JsonObject>> grid = grid();
        assertTrue(grid.size() > 1000, "the grid has " + grid.size());
        for (int i = 0; i < grid.size(); i++) {
            assertRulesAnswerLikeFrozen(grid.get(i).get(), "grid case " + i);
        }
    }

    /** Digest of the grid output as the tree before T12 (T11 closed) printed it; re-pinned for the new tick TPS lines 15/18 (finding D6). */
    private static final String HEAD_DIGEST = "63c867d15a064115cf4886cf538ecd2b5e8c519cb90fe682f4e8029f0fe51a0a";

    @Test
    void theGridOutputIsWhatHeadPrinted() throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        for (Supplier<JsonObject> in : grid()) {
            sha.update(outputOf(in).getBytes(StandardCharsets.UTF_8));
            sha.update((byte) '\n');
        }
        String got = HexFormat.of().formatHex(sha.digest());
        assertEquals(HEAD_DIGEST, got);
    }

    @Test
    void theNineRealProfilesStayAsTheyWere() throws Exception {
        // The expected-*.json goldens are checked by the Spark golden tests; here the rules alone must answer
        // every family like the frozen HEAD answer.
        Path spark = repoRoot().resolve("samples/fixtures/spark");
        List<Path> files = new ArrayList<>();
        try (var s = Files.list(spark)) {
            s.filter(f -> f.getFileName().toString().startsWith("expected-") && f.getFileName().toString().endsWith(".json") && !f.getFileName().toString().contains(".tree.")).sorted().forEach(files::add);
        }
        assertEquals(9, files.size());
        AdviceRules.install(null);
        for (Path f : files) {
            JsonObject p = com.google.gson.JsonParser.parseString(Files.readString(f)).getAsJsonObject();
            assertRulesAnswerLikeFrozen(p, f.getFileName().toString());
        }
    }

    // ---- an odd answer never reaches a row -----------------------------------------------------------------------

    /** One family: a rule input where it fires. The variant a local rule must carry, when the family has some. */
    private static Map<String, Supplier<JsonObject>> firingInputs() {
        Map<String, Supplier<JsonObject>> m = new LinkedHashMap<>();
        for (Rule rule : rules()) {
            m.putIfAbsent(rule.family(), rule.fires());
        }
        return m;
    }

    private static final Map<String, String> VERDICT = new LinkedHashMap<>();

    static {
        for (Rule r : rules()) {
            VERDICT.putIfAbsent(r.family(), r.verdict());
        }
    }

    @Test
    void anOddVerdictFallsBackInEveryFamily(@TempDir Path dir) throws Exception {
        for (String verdict : new String[] {"mystery", "players_online"}) {
            for (var e : firingInputs().entrySet()) {
                oddCase(dir, e.getKey(), e.getValue(), verdict, "critical", null, true);
            }
        }
    }

    @Test
    void aBlankVerdictFallsBackInEveryFamily(@TempDir Path dir) throws Exception {
        for (String blank : new String[] {"\"\"", "\"   \""}) {
            for (var e : firingInputs().entrySet()) {
                oddCase(dir, e.getKey(), e.getValue(), blank, "critical", null, true);
            }
        }
    }

    @Test
    void aBadSeverityFallsBackInEveryFamily(@TempDir Path dir) throws Exception {
        for (String sev : new String[] {"blocker", "loud", "warn"}) {
            for (var e : firingInputs().entrySet()) {
                oddCase(dir, e.getKey(), e.getValue(), VERDICT.get(e.getKey()), sev, variantOf(e.getKey()), false);
            }
        }
    }

    @Test
    void aValidVerdictWithoutAKnownVariantFallsBackInTheFamiliesThatHaveVariants(@TempDir Path dir) throws Exception {
        for (String family : new String[] {COMPOSITION, CONCENTRATION, HOTSPOTS, CPU}) {
            for (String variant : new String[] {null, "nonsense"}) {
                oddCase(dir, family, firingInputs().get(family), VERDICT.get(family), "info", variant, true);
            }
        }
    }

    private static String variantOf(String family) {
        return switch (family) {
            case COMPOSITION -> "glue";
            case CONCENTRATION -> "plain";
            case HOTSPOTS -> "plain";
            case CPU -> "plain";
            default -> null;
        };
    }

    private static void oddCase(Path dir, String family, Supplier<JsonObject> input, String verdict, String severity,
                                String variant, boolean ruleWins) throws Exception {
        AdviceRules.install(null);
        JsonObject expected = input.get();
        installEmptyBook(dir);
        SparkRecommendationBuilderTestAccess.enrich(expected, limits(), new LinkedHashMap<>());
        installOdd(dir, family, verdict, severity, variant);
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        JsonObject actual = input.get();
        SparkRecommendationBuilderTestAccess.enrich(actual, limits(), sink);
        AdviceDecision d = sink.get(family);
        assertNotNull(d, family + " was asked: " + sink.keySet());
        if (ruleWins) {
            assertEquals("spark.odd.rule", d.ruleId(), family + " " + verdict + ": the local rule won first");
        } else {
            assertTrue(d.fromFallback(), family + " bad severity " + severity + ": decideAll fell back");
        }
        assertEquals(expected.toString(), actual.toString(), family + " " + verdict + "/" + severity);
    }

    @Test
    void aLocalRuleMayChangeTheSeverityWordAndPickAVariant(@TempDir Path dir) throws Exception {
        installOdd(dir, COMPOSITION, "entity_composition", "critical", "xp");
        JsonObject p = composition(c -> c.addProperty("glue_share_pct", 16));
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        SparkRecommendationBuilderTestAccess.enrich(p, limits(), sink);
        assertEquals("spark.odd.rule", sink.get(COMPOSITION).ruleId());
        assertEquals("critical", finding(p, "spark.entity.composition").get("severity").getAsString());
        assertEquals(titleOf("text.spark.composition_xp_title"), title(p, "spark.entity.composition"));

        installOdd(dir, UNRESOLVED, "unresolved_attribution", "warning", null);
        JsonObject q = unresolved(20);
        SparkRecommendationBuilderTestAccess.enrich(q, limits(), new LinkedHashMap<>());
        assertEquals("warn", finding(q, "spark.attribution.unresolved").get("severity").getAsString());
    }

    @Test
    void aLocalSpectatorsRuleWithTheGameRuleOffOrMissingPrintsNoRow(@TempDir Path dir) throws Exception {
        installOdd(dir, SPECTATORS, "spectators_generate_chunks", "warning", null);
        for (JsonObject p : new JsonObject[] {spectators("false"), base()}) {
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            SparkRecommendationBuilderTestAccess.enrich(p, limits(), sink);
            assertEquals("spark.odd.rule", sink.get(SPECTATORS).ruleId());
            assertNull(finding(p, "spark.context.spectators-generate-chunks"));
        }
    }

    @Test
    void aLocalRuleThatFiresWithoutDataPrintsNoRow(@TempDir Path dir) throws Exception {
        for (var e : VERDICT.entrySet()) {
            String family = e.getKey();
            JsonObject bare = base();
            if (family.equals(PLAYERS)) {
                bare.getAsJsonObject("context").remove("players");
            }
            if (family.equals(UNRESOLVED)) {
                bare.remove("source_rollups");
            }
            installOdd(dir, family, e.getValue(), "warning", variantOf(family));
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            SparkRecommendationBuilderTestAccess.enrich(bare, limits(), sink);
            assertEquals("spark.odd.rule", sink.get(family).ruleId(), family + ": the local rule fired");
            assertNull(finding(bare, FINDING_OF.get(family)), family + " has no data, so no row");
            String text = bare.toString();
            for (String bad : new String[] {"Infinity", "NaN", "null", "-1"}) {
                assertFalse(text.contains("\"detail\":\"" + bad), bad);
            }
        }
        // a hotspot list with no usable first entry, and a composition with no share, stay silent too
        installOdd(dir, HOTSPOTS, "entity_hotspots", "warning", "plain");
        JsonObject emptyList = hotspots(busy(base()));
        SparkRecommendationBuilderTestAccess.enrich(emptyList, limits());
        assertNull(finding(emptyList, "spark.entity.hotspots"));
        installOdd(dir, COMPOSITION, "entity_composition", "warning", "xp");
        JsonObject noShare = composition(c -> c.addProperty("total_entities", 10));
        SparkRecommendationBuilderTestAccess.enrich(noShare, limits());
        assertNull(finding(noShare, "spark.entity.composition"));
    }

    // ---- live limits reach the rules and the scan --------------------------------------------------------------

    @Test
    void movedTickLimitsReachTheTickVsCpuRule() {
        JsonObject p = tickVsCpu(16.0, 40.0, 40.0);
        SparkRecommendationBuilderTestAccess.enrich(p, limits());
        assertNull(finding(p, "spark.system.tick-vs-cpu"));
        JsonObject q = tickVsCpu(16.0, 40.0, 40.0);
        Map<String, AdviceDecision> sinkQ = new LinkedHashMap<>();
        SparkRecommendationBuilderTestAccess.enrich(q, moved("limit.spark.tick_tps_critical", 17.0), sinkQ);
        assertNotNull(finding(q, "spark.system.tick-vs-cpu"));
        assertEquals("spark.system.tick-vs-cpu", sinkQ.get(TICK_VS_CPU).ruleId());
        assertFalse(sinkQ.get(TICK_VS_CPU).fromFallback());
        JsonObject r = tickVsCpu(20.0, 90.0, 40.0);
        Map<String, AdviceDecision> sinkR = new LinkedHashMap<>();
        SparkRecommendationBuilderTestAccess.enrich(r, moved("limit.spark.tick_mspt_critical", 80.0), sinkR);
        assertNotNull(finding(r, "spark.system.tick-vs-cpu"));
        assertEquals("spark.system.tick-vs-cpu", sinkR.get(TICK_VS_CPU).ruleId());
        assertFalse(sinkR.get(TICK_VS_CPU).fromFallback());
    }

    @Test
    void movedHotspotLimitsReachTheScan() {
        JsonObject base = hotspots(busy(base()), spot("minecraft:overworld", 70, 1, 40));
        SparkRecommendationBuilderTestAccess.enrich(base, limits());
        assertNotNull(finding(base, "spark.entity.distant-hotspots"));

        JsonObject floor = hotspots(busy(base()), spot("minecraft:overworld", 70, 1, 40));
        SparkRecommendationBuilderTestAccess.enrich(floor, moved("limit.spark.hotspot_floor_entities", 71.0));
        assertNull(finding(floor, "spark.entity.distant-hotspots"));

        JsonObject margin = hotspots(busy(base()), spot("minecraft:overworld", 70, 1, 30));
        selected(margin).addProperty("view-distance", 16);
        SparkRecommendationBuilderTestAccess.enrich(margin, limits());
        assertNotNull(finding(margin, "spark.entity.distant-hotspots"), "30 >= 16 + 8");
    }

    @Test
    void theDistanceCutsAreTheLiveLimits() {
        // view 16: the cut is 24 chunks; no view setting: 32; a view of 10 still floors at 24
        for (var c : new Object[][] {{16, 23, false}, {16, 24, true}, {null, 31, false}, {null, 32, true},
                {10, 23, false}, {10, 24, true}}) {
            JsonObject p = hotspots(busy(base()), spot("minecraft:overworld", 70, 1, (Integer) c[1]));
            if (c[0] != null) {
                selected(p).addProperty("view-distance", (Integer) c[0]);
            }
            SparkRecommendationBuilderTestAccess.enrich(p, limits());
            assertEquals(c[2], finding(p, "spark.entity.distant-hotspots") != null, c[0] + "/" + c[1]);
        }
        for (var c : new Object[][] {{"limit.spark.distance_margin_chunks", 12.0, 16, 27, false},
                {"limit.spark.distance_margin_chunks", 12.0, 16, 28, true},
                {"limit.spark.distance_min_chunks", 30.0, 10, 29, false},
                {"limit.spark.distance_min_chunks", 30.0, 10, 30, true},
                {"limit.spark.distance_no_setting_chunks", 40.0, null, 39, false},
                {"limit.spark.distance_no_setting_chunks", 40.0, null, 40, true}}) {
            JsonObject p = hotspots(busy(base()), spot("minecraft:overworld", 70, 1, (Integer) c[3]));
            if (c[2] != null) {
                selected(p).addProperty("view-distance", (Integer) c[2]);
            }
            SparkRecommendationBuilderTestAccess.enrich(p, moved((String) c[0], c[1]));
            assertEquals(c[4], finding(p, "spark.entity.distant-hotspots") != null, c[0] + " " + c[2] + "/" + c[3]);
        }
    }

    // ---- the facts these rules read ----------------------------------------------------------------------------

    @Test
    void factNamesAreTheKeysOfTheBagAndInTheCatalogue() throws Exception {
        Class<?> k = Class.forName("dev.mcstatus.watchtower.core.collect.SparkWorldRules");
        @SuppressWarnings("unchecked")
        Set<String> names = (Set<String>) k.getMethod("factNames").invoke(null);
        assertFalse(names.isEmpty());
        Set<String> cat = FactCatalogue.builtin().names();
        for (String n : names) {
            assertTrue(cat.contains(n), n + " is in facts.json");
        }
        // a profile that carries every number: every name is a key of the bag
        JsonObject p = busy(base());
        composition(p, c -> {
            c.addProperty("xp_items_share_pct", 45);
            c.addProperty("glue_share_pct", 16);
            c.addProperty("automation_share_pct", 51);
            c.addProperty("marker_share_pct", 25);
            custom(c, 9, 90);
        });
        concentration(p, 45);
        hotspots(p, spot("minecraft:overworld", 120, 1, 40), spot("minecraft:the_end", 80, 0, null));
        p.getAsJsonObject("context").add("datapacks", datapackArray(List.of("a", "b"), List.of("world", "x")));
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "unknown");
        row.addProperty("own_pct", 25);
        p.getAsJsonArray("source_rollups").add(row);
        idleRow(p, 10);
        ram(p, 70, 100);
        cpu(p, 85, 95);
        swapInto(p, 9.0, 32.0);
        gcInto(p, 3);
        JsonObject sel = selected(p);
        sel.addProperty("view-distance", 16);
        sel.addProperty("simulation-distance", 12);
        sel.addProperty("player-idle-timeout", 0);
        sel.addProperty("entity-broadcast-range-percentage", 100);
        sel.addProperty("max-chained-neighbor-updates", 2000000);
        spectatorsInto(p, "true");
        Method make = SparkRecommendationBuilder.class.getDeclaredMethod("worldInputs", JsonObject.class,
                LimitResolver.class);
        make.setAccessible(true);
        Object in = make.invoke(null, p, limits());
        Method bag = k.getDeclaredMethod("bag", in.getClass());
        bag.setAccessible(true);
        Object facts = bag.invoke(null, in);
        Method present = facts.getClass().getMethod("own");
        @SuppressWarnings("unchecked")
        Set<String> keys = new LinkedHashSet<>((java.util.Collection<String>) present.invoke(facts));
        assertEquals(names, keys);
    }

    // ---- no cut left in Java for these families ------------------------------------------------------------------

    private static final Pattern CUT = Pattern.compile(
            "(<=|>=|<|>|==)\\s*(40|15|50|20|8|80|100|64|90|25|55|16|12|500_000|24|32)(\\.0+)?[dDfFlL]?\\b");
    private static final Pattern ZERO_IDLE = Pattern.compile("idle\\s*==\\s*0");

    @Test
    void noCutOfTheseFamiliesIsLeftInTheBuilder() throws Exception {
        String src = Files.readString(repoRoot().resolve(
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/collect/spark/SparkRecommendationBuilder.java"));
        for (String method : new String[] {"addEntityEvidence(", "addDatapackContext(", "addUnresolvedAttribution(",
                "addSystemEvidence(", "addConfigContext("}) {
            String body = body(src, method);
            Matcher m = CUT.matcher(body);
            while (m.find()) {
                throw new AssertionError(method + " still holds the cut: " + m.group());
            }
            assertFalse(ZERO_IDLE.matcher(body).find(), method + " still holds idle == 0");
            assertFalse(body.contains("500_000"), method);
            assertFalse(body.contains("Math.max(viewDistance"), method + " still holds the distance cut");
        }
        assertFalse(src.contains("isHealthyQuietEmpty"), "the quiet-world test moved into the rules");
        // the players row too
        int at = src.indexOf("\"spark.context.players\"");
        String around = src.substring(Math.max(0, at - 400), at);
        assertFalse(around.contains("players >= 0"), "the players cut moved into the rules");
    }

    private static String body(String src, String signature) {
        int from = src.indexOf("private static void " + signature);
        assertTrue(from >= 0, signature);
        int open = src.indexOf('{', src.indexOf(')', from));
        int depth = 0;
        for (int i = open; i < src.length(); i++) {
            char ch = src.charAt(i);
            if (ch == '{') {
                depth++;
            } else if (ch == '}' && --depth == 0) {
                return src.substring(open, i);
            }
        }
        throw new AssertionError(signature);
    }

    // ---- mutation hook: the answer a rule gives must be the one printed -----------------------------------------

    @Test
    void theRuleAnswerIsWhatIsPrinted(@TempDir Path dir) throws Exception {
        // a local rule that says "warning" on a quiet unresolved profile prints a warn row; the frozen answer
        // would print nothing. This fails if the Java side prints the frozen answer instead of the rule's.
        installOdd(dir, UNRESOLVED, "unresolved_attribution", "warning", null);
        JsonObject quietInput = unresolved(5);
        SparkRecommendationBuilderTestAccess.enrich(quietInput, limits(), new LinkedHashMap<>());
        assertNotNull(finding(quietInput, "spark.attribution.unresolved"));
        assertEquals("warn", finding(quietInput, "spark.attribution.unresolved").get("severity").getAsString());
    }

    // ---- helpers ----------------------------------------------------------------------------------------------------

    static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.exists(p.resolve("rulebook/shipped-ids.txt"))) {
            p = p.getParent();
        }
        assertNotNull(p, "repo root");
        return p;
    }

    private static String titleOf(String key) {
        return dev.mcstatus.watchtower.core.rulebook.RulebookText.say(key,
                dev.mcstatus.watchtower.core.rulebook.RulebookText.values());
    }

    private static String title(JsonObject p, String id) {
        SparkRecommendationBuilderTestAccess.enrich(p, limits());
        JsonObject f = finding(p, id);
        assertNotNull(f, id);
        return f.get("title").getAsString();
    }

    private static String severity(JsonObject p, String id) {
        SparkRecommendationBuilderTestAccess.enrich(p, limits());
        return finding(p, id).get("severity").getAsString();
    }

    private static String confidence(JsonObject p, String id) {
        SparkRecommendationBuilderTestAccess.enrich(p, limits());
        return finding(p, id).get("confidence").getAsString();
    }

    static void installEmptyBook(Path dir) throws Exception {
        Path empty = dir.resolve("empty-book");
        Files.createDirectories(empty);
        var r = RulebookLoader.loadFolder(empty, Source.LOCAL);
        AdviceRules.install(new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(),
                r.book().factsRead())));
    }

    static void installOdd(Path dir, String family, String verdict, String severity, String variant)
            throws Exception {
        boolean bad = !List.of("critical", "warning", "info").contains(severity);
        Path root = dir.resolve("odd-book");
        Path f = root.resolve("rules/spark/odd/rule.yaml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "id: spark.odd.rule\nshows_on: advice\npriority: 1000\n"
                + "applies_to: { minecraft: [all versions], loader: [all loaders] }\n"
                + "when: { any: [ { fact: spark.context.players, present: true }, { fact: spark.context.players, present: false } ] }\n"
                + "result: { verdict: " + verdict + ", severity: " + (bad ? "info" : severity)
                + ", data: { family: " + family + (variant == null ? "" : ", variant: " + variant) + " } }\n"
                + "text: { title: Odd, summary: Odd. }\n", StandardCharsets.UTF_8);
        var r = RulebookLoader.loadFolder(root, Source.LOCAL);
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

    static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    static LimitResolver moved(String name, Object value) {
        Rulebook b = RulebookService.builtinBook();
        Map<String, Object> nums = new LinkedHashMap<>(b.limits());
        nums.put(name, value);
        return LimitResolver.bookOnly(new Rulebook(b.id(), b.version(), b.rules(), nums, b.lists(), b.text(),
                b.factsRead(), b.minWatchtower(), b.maxWatchtower()));
    }

    static JsonObject finding(JsonObject profile, String id) {
        return find(profile, "key_findings", id);
    }

    static JsonObject recommendation(JsonObject profile, String id) {
        return find(profile, "recommendations", id);
    }

    static JsonObject find(JsonObject profile, String array, String id) {
        if (!profile.has(array)) {
            return null;
        }
        for (JsonElement el : profile.getAsJsonArray(array)) {
            if (id.equals(el.getAsJsonObject().get("id").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        return null;
    }

    /** An execution profile with a tick context (18 TPS, 55 ms p95), a 60 second window and no entity data. */
    static JsonObject base() {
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

    static JsonObject sub(JsonObject parent, String key) {
        if (!parent.has(key) || !parent.get(key).isJsonObject()) {
            parent.add(key, new JsonObject());
        }
        return parent.getAsJsonObject(key);
    }

    static JsonObject selected(JsonObject p) {
        return sub(sub(p, "capture"), "selected_server_properties");
    }

    /** A world nobody is on and nothing is wrong with: the quiet wording. */
    static JsonObject quiet(JsonObject p) {
        JsonObject ctx = sub(p, "context");
        ctx.addProperty("players", 0);
        ctx.addProperty("tps_1m", 20.0);
        ctx.addProperty("mspt_p95_1m", 15.0);
        ctx.addProperty("mspt_mean_1m", 8.0);
        sub(p, "verdict").addProperty("grade", "healthy");
        return p;
    }

    /** A world with players on it. */
    static JsonObject busy(JsonObject p) {
        sub(p, "context").addProperty("players", 3);
        return p;
    }

    static JsonObject players(JsonObject p, int n) {
        sub(p, "context").addProperty("players", n);
        return p;
    }

    static void put(JsonObject o, String key, Double v) {
        if (v != null) {
            o.addProperty(key, v);
        }
    }

    private static void putI(Map<String, Integer> m, String key, Integer v) {
        if (v != null) {
            m.put(key, v);
        }
    }

    private static void custom(JsonObject c, double share, int count) {
        c.addProperty("dominant_custom_share_pct", share);
        c.addProperty("dominant_custom_count", count);
        c.addProperty("dominant_custom_id", "somemod:thing");
    }

    private static JsonObject composition(Consumer<JsonObject> fill) {
        JsonObject p = busy(base());
        return composition(p, fill);
    }

    private static JsonObject composition(JsonObject p, Consumer<JsonObject> fill) {
        crowd(p);
        JsonObject c = sub(sub(p, "context"), "entity_composition");
        c.addProperty("total_entities", 1000);
        fill.accept(c);
        return p;
    }

    private static JsonObject concentration(JsonObject p, double top20) {
        crowd(p);
        JsonObject c = sub(sub(p, "context"), "entity_concentration");
        c.addProperty("chunks_with_entities", 30);
        sub(c, "top_n_share_pct").addProperty("20", top20);
        return p;
    }

    static JsonObject spot(String dimension, int total, Integer sameDimPlayers, Integer distance) {
        JsonObject s = new JsonObject();
        s.addProperty("dimension", dimension);
        s.addProperty("chunk_x", 3);
        s.addProperty("chunk_z", -4);
        s.addProperty("total_entities", total);
        s.addProperty("top_count", Math.min(total, 60));
        s.addProperty("top_type", "minecraft:item");
        if (sameDimPlayers != null) {
            s.addProperty("same_dimension_players", sameDimPlayers);
        }
        if (distance != null) {
            s.addProperty("nearest_player_chunk_distance", distance);
        }
        return s;
    }

    static JsonObject hotspots(JsonObject p, JsonObject... spots) {
        JsonArray a = new JsonArray();
        for (JsonObject s : spots) {
            a.add(s);
        }
        crowd(p);
        sub(p, "context").add("entity_hotspots", a);
        return p;
    }

    /** B9: the entity rows need a crowd; fixtures that build one get 2000 loaded entities unless a test sets its own. */
    private static void crowd(JsonObject p) {
        JsonObject ctx = sub(p, "context");
        if (!ctx.has("world_entities")) {
            ctx.addProperty("world_entities", 2000);
        }
    }

    static JsonObject hotspot(JsonObject p, String type, int count, int total) {
        JsonObject s = new JsonObject();
        s.addProperty("dimension", "minecraft:overworld");
        s.addProperty("chunk_x", 3);
        s.addProperty("chunk_z", -4);
        s.addProperty("top_count", count);
        s.addProperty("total_entities", total);
        s.addProperty("top_type", type);
        return hotspots(p, s);
    }

    private static JsonArray datapackArray(List<String> ids, List<String> sources) {
        JsonArray a = new JsonArray();
        for (int i = 0; i < ids.size(); i++) {
            JsonObject row = new JsonObject();
            row.addProperty("id", ids.get(i));
            row.addProperty("source", sources.get(i));
            a.add(row);
        }
        return a;
    }

    private static JsonObject datapackRows(List<String> ids, List<String> sources) {
        JsonObject p = base();
        sub(p, "context").add("datapacks", datapackArray(ids, sources));
        return p;
    }

    /** {@code total} packs, {@code world} of them from the world folder. */
    private static JsonObject datapacks(int total, int world) {
        List<String> ids = new ArrayList<>();
        List<String> sources = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            ids.add("pack:" + i);
            sources.add(i < world ? "world" : "mod");
        }
        return datapackRows(ids, sources);
    }

    // ---- Batch B: floors, guards and the RAM check ------------------------------------------------------------

    private static AdviceDecision answer(JsonObject profile, String family) {
        SparkWorldRules.Inputs in = SparkRecommendationBuilderTestAccess.worldInputs(profile, limits());
        AdviceDecision rule = SparkWorldRules.decide(in, limits(), null).get(family);
        AdviceDecision frozen = SparkWorldRules.frozen(family, in, SparkCuts.of(limits()));
        assertEquals(frozen.verdict(), rule.verdict(), family + " frozen and rule agree");
        if (SparkWorldRules.fires(frozen)) {
            assertEquals(SparkWorldRules.severity(frozen), SparkWorldRules.severity(rule), family + " severity");
        }
        return rule;
    }

    private static void ram(JsonObject p, double used, double total) {
        JsonObject m = sub(sub(p, "system"), "memory");
        m.addProperty("physical_used_gb", used);
        m.addProperty("physical_total_gb", total);
    }

    private static void idleRow(JsonObject p, double pct) {
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "jvm");
        row.addProperty("own_pct", pct);
        row.addProperty("pct", pct);
        p.getAsJsonArray("source_rollups").add(row);
    }

    @Test
    void unresolvedNeedsFortyAndLowIdle() {
        assertFalse(SparkWorldRules.fires(answer(withIdle(unresolved(30), 10), UNRESOLVED)), "30 is under the cut");
        assertTrue(SparkWorldRules.fires(answer(withIdle(unresolved(45), 20), UNRESOLVED)), "45 with idle 20");
        assertFalse(SparkWorldRules.fires(answer(withIdle(unresolved(45), 60), UNRESOLVED)), "idle 60 is the guard");
        // No idle row in a profile that has source rollups means 0% idle, so the row still fires (decided in B4).
        assertTrue(SparkWorldRules.fires(answer(unresolved(45), UNRESOLVED)), "no idle row counts as 0% idle");
    }

    private static JsonObject withIdle(JsonObject p, double idle) {
        idleRow(p, idle);
        return p;
    }

    @Test
    void swapIsInfoUnlessRamIsHigh() {
        JsonObject cx = swap(14.07, 98.81);
        ram(cx, 70, 100);
        assertEquals("info", SparkWorldRules.severity(answer(cx, SWAP)), "CXrvhrNd1R: swap used, RAM 70%");
        JsonObject h5 = swap(44.66, 99.2);
        ram(h5, 87, 100);
        assertEquals("warn", SparkWorldRules.severity(answer(h5, SWAP)), "H5BVV4ANNZ: swap 45%, RAM 87%");
        JsonObject small = swap(2.0, 8.0);
        assertEquals("info", SparkWorldRules.severity(answer(small, SWAP)), "a 2 GB swap file is still shown as info");
        assertEquals("info", SparkWorldRules.severity(answer(swap(44.66, 99.2), SWAP)), "RAM unknown: no warning");
    }

    @Test
    void onlyTheXpRowNeedsACrowd() {
        // B9: only composition-xp has a sourced entity floor (500). Concentration and hotspots keep their pre-sprint cuts.
        JsonObject few = composition(busy(base()), c -> c.addProperty("xp_items_share_pct", 45));
        few.getAsJsonObject("context").addProperty("world_entities", 300);
        assertFalse(SparkWorldRules.fires(answer(few, COMPOSITION)), "xp row with 300 entities");
        JsonObject many = composition(busy(base()), c -> c.addProperty("xp_items_share_pct", 45));
        many.getAsJsonObject("context").addProperty("world_entities", 800);
        assertTrue(SparkWorldRules.fires(answer(many, COMPOSITION)), "xp row with 800 entities");
        JsonObject small = concentration(busy(base()), 60);
        small.getAsJsonObject("context").addProperty("world_entities", 300);
        assertTrue(SparkWorldRules.fires(answer(small, CONCENTRATION)), "concentration has no floor");
        JsonObject spot = hotspot(busy(base()), "minecraft:item", 120, 150);
        spot.getAsJsonObject("context").addProperty("world_entities", 300);
        assertTrue(SparkWorldRules.fires(answer(spot, HOTSPOTS)), "100 in one chunk counts in a small world");
        JsonObject marker = hotspot(busy(base()), "minecraft:marker", 120, 150);
        marker.getAsJsonObject("context").addProperty("world_entities", 800);
        assertEquals("info", SparkWorldRules.severity(answer(marker, HOTSPOTS)), "marker hotspots are info");
        JsonObject away = hotspots(busy(base()), spot("minecraft:the_nether", 70, 0, null));
        away.getAsJsonObject("context").addProperty("world_entities", 800);
        assertEquals("info", SparkWorldRules.severity(answer(away, UNATTENDED)), "unattended is info");
    }

    private static JsonObject unresolved(double pct) {
        JsonObject p = base();
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "native");
        row.addProperty("own_pct", pct);
        row.addProperty("pct", pct);
        p.getAsJsonArray("source_rollups").add(row);
        return p;
    }

    static JsonObject cpu(JsonObject p, double process, double host) {
        return cpu(p, Double.valueOf(process), Double.valueOf(host));
    }

    static JsonObject cpu(JsonObject p, Double process, Double host) {
        JsonObject c = sub(sub(p, "system"), "cpu");
        put(c, "process_1m", process);
        put(c, "system_1m", host);
        return p;
    }

    static JsonObject tickVsCpu(Double tps, Double mspt, Double process) {
        JsonObject p = base();
        JsonObject ctx = p.getAsJsonObject("context");
        ctx.remove("tps_1m");
        ctx.remove("mspt_p95_1m");
        put(ctx, "tps_1m", tps);
        put(ctx, "mspt_p95_1m", mspt);
        return cpu(p, process, null);
    }

    static void swapInto(JsonObject p, Double used, Double total) {
        JsonObject m = sub(sub(p, "system"), "memory");
        put(m, "swap_used_gb", used);
        put(m, "swap_total_gb", total);
    }

    static JsonObject swap(Double used, Double total) {
        JsonObject p = base();
        swapInto(p, used, total);
        return p;
    }

    private static void gcInto(JsonObject p, double collections) {
        sub(sub(p, "system"), "gc").addProperty("total_collections", collections);
    }

    private static JsonObject gc(double collections) {
        JsonObject p = base();
        gcInto(p, collections);
        return p;
    }

    static JsonObject props(Map<String, Integer> values) {
        JsonObject p = base();
        JsonObject sel = selected(p);
        values.forEach(sel::addProperty);
        return p;
    }

    static JsonObject propertiesFile(String text) {
        JsonObject p = base();
        sub(sub(p, "capture"), "server_configurations").addProperty("server.properties", text);
        return p;
    }

    private static void spectatorsInto(JsonObject p, String dflt) {
        sub(sub(sub(p, "context"), "gamerules"), "spectatorsGenerateChunks").addProperty("default", dflt);
    }

    private static JsonObject spectators(String dflt) {
        JsonObject p = base();
        spectatorsInto(p, dflt);
        return p;
    }
}
