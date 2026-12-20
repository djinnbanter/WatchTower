package dev.mcstatus.watchtower.core.findings;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RunLimits;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FactSupplyTest {

    @TempDir
    Path root;

    private static final RunLimits LIMITS = new RunLimits(Duration.ofMillis(100), Duration.ofSeconds(2), 262_144);
    private static final FactCatalogue CAT = FactCatalogue.builtin();
    private static final ServerScope SCOPE_121 = new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0");
    private static final ServerScope SCOPE_120 = new ServerScope("1.20.1", "neoforge", "47.1.0", "2.0.0");

    private static String rule(String id, String appliesTo, String when) {
        return "id: " + id + "\n"
                + "shows_on: issues\n"
                + "applies_to: " + appliesTo + "\n"
                + "priority: 50\n"
                + "when: " + when + "\n"
                + "result: { severity: warning }\n"
                + "text: { title: T, summary: S }\n";
    }

    private static final String ALL = "{ minecraft: [\"all versions\"], loader: [\"all loaders\"] }";

    private Rulebook book(String... yamls) throws IOException {
        for (String y : yamls) {
            String id = y.substring(4, y.indexOf('\n'));
            Path p = root.resolve("rules").resolve(id.replace('.', '/') + ".yaml");
            Files.createDirectories(p.getParent());
            Files.writeString(p, y, StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(root, Source.OFFICIAL);
        assertEquals(List.of(), r.diagnostics());
        return r.book();
    }

    private static Findings findings(Rulebook book) {
        return new Findings(new RulebookService(book, LIMITS), System::nanoTime);
    }

    private static FactSet supply(ServerScope scope) {
        return FactSupply.build(new FactInputs(scope, new JsonObject(), new JsonObject(), new JsonObject(), List.of()));
    }

    // ------------------------------------------------------------------ scope

    @Test
    void scopeAlwaysSet() {
        FactSet set = FactSupply.build(new FactInputs(SCOPE_121, null, null, null, List.of()));
        assertEquals(SCOPE_121, set.scope());

        FactSet noScope = FactSupply.build(new FactInputs(null, null, null, null, List.of()));
        assertNotNull(noScope.scope());
        assertEquals("", noScope.scope().minecraftVersion());
        assertEquals("", noScope.scope().loaderVersion());
        assertEquals("", noScope.scope().watchtowerVersion());

        FactSet full = supply(SCOPE_121);
        for (Facts f : List.of(full.issues(), full.insights(), full.advice())) {
            assertEquals(SCOPE_121, f.scope(), "every kind carries the scope");
        }
    }

    @Test
    void entityProducersMakeOneBagEach() {
        FactProducer overworld = entity("minecraft:overworld");
        FactProducer nether = entity("minecraft:the_nether");
        FactSet set = FactSupply.build(new FactInputs(SCOPE_121, new JsonObject(), null, null, List.of(),
                List.of(overworld, nether)));
        assertEquals(3, set.issueBags().size(), "the server bag, then one bag per entity");
        assertSame(set.issueBags().get(0), set.issues());
        assertEquals("neoforge", set.issueBags().get(1).get("server.loader").orElseThrow());
        assertEquals("the_nether", set.issueBags().get(2).get("external_kill.subtype").orElseThrow());
        assertTrue(set.issueBags().get(0).get("external_kill.subtype").isEmpty());
        // No ops cache means no issue kind, so no bags at all.
        FactSet none = FactSupply.build(new FactInputs(SCOPE_121, null, null, null, List.of(), List.of(overworld)));
        assertEquals(List.of(), none.issueBags());
        assertNull(none.issues());
    }

    @Test
    void entityFactsWinOnAClash() {
        JsonObject ops = JsonParser.parseString(
                "{\"external_kill\":{\"subtype\":\"oom\"},\"disk_jump\":{\"active\":true}}").getAsJsonObject();
        FactSet set = FactSupply.build(new FactInputs(SCOPE_121, ops, null, null, List.of(),
                List.of(entity("minecraft:the_nether"))));
        assertEquals("oom", set.issues().get("external_kill.subtype").orElseThrow(), "the server bag keeps its own");
        assertEquals("the_nether", set.issueBags().get(1).get("external_kill.subtype").orElseThrow(),
                "the entity's fact wins on a clash");
        assertEquals(true, set.issueBags().get(1).get("disk.jump_active").orElseThrow(),
                "the entity bag still carries the server facts");
        assertTrue(set.entitySplit(), "entity bags are marked so rules can be split between server and entity");
    }

    private static FactProducer entity(String dimension) {
        return new FactProducer() {
            @Override
            public java.util.Set<String> produces() {
                return java.util.Set.of("external_kill.subtype");
            }

            @Override
            public void produce(FactInputs in, Facts.Builder out) {
                out.put("external_kill.subtype", dimension.substring(dimension.indexOf(':') + 1));
            }
        };
    }

    @Test
    void serverFactsReadable() throws Exception {
        Rulebook b = book(
                rule("issue.sf.loader", ALL, "{ fact: server.loader, equals: neoforge }"),
                rule("issue.sf.mc", ALL, "{ fact: server.minecraft_version, equals: \"1.21.1\" }"),
                rule("issue.sf.loaderver", ALL, "{ fact: server.loader_version, equals: \"21.1.233\" }"),
                rule("issue.sf.wt", ALL, "{ fact: server.watchtower_version, equals: \"2.0.0\" }"));
        FindingSet out = findings(b).evaluate(supply(SCOPE_121));
        List<String> ids = out.issues().stream().map(f -> f.ruleId()).sorted().toList();
        assertEquals(List.of("issue.sf.loader", "issue.sf.loaderver", "issue.sf.mc", "issue.sf.wt"), ids);
        assertEquals(List.of(), out.skipped());
    }

    @Test
    void scopeExcludesOlderMc() throws Exception {
        Rulebook b = book(rule("issue.sc.new",
                "{ minecraft: [\"1.21.x\"], loader: [\"all loaders\"] }", "{ fact: server.loader, equals: neoforge }"));
        assertEquals(1, findings(b).evaluate(supply(SCOPE_121)).issues().size());
        FindingSet old = findings(b).evaluate(supply(SCOPE_120));
        assertEquals(List.of(), old.issues(), "a 1.21.x rule must not run on 1.20.1");
    }

    @Test
    void appliesToWatchtowerChecked() throws Exception {
        Rulebook b = book(
                rule("issue.wt.three", "{ minecraft: [\"all versions\"], loader: [\"all loaders\"], watchtower: \"3.x\" }",
                        "{ fact: server.loader, equals: neoforge }"),
                rule("issue.wt.two", "{ minecraft: [\"all versions\"], loader: [\"all loaders\"], watchtower: \"2.x\" }",
                        "{ fact: server.loader, equals: neoforge }"),
                rule("issue.wt.exact", "{ minecraft: [\"all versions\"], loader: [\"all loaders\"], watchtower: \"2.0.0\" }",
                        "{ fact: server.loader, equals: neoforge }"));
        FindingSet out = findings(b).evaluate(supply(SCOPE_121));
        assertEquals(List.of("issue.wt.exact", "issue.wt.two"),
                out.issues().stream().map(f -> f.ruleId()).sorted().toList());
        List<SkippedRule> scoped = out.skipped().stream().filter(s -> SkippedRule.SCOPE.equals(s.reason())).toList();
        assertEquals(1, scoped.size());
        assertEquals("issue.wt.three", scoped.get(0).ruleId());
        assertEquals("scope", scoped.get(0).reason());
    }

    // ------------------------------------------------------------------ producer equivalence

    private static JsonObject resource(String name) throws IOException {
        try (InputStream in = FactSupplyTest.class.getResourceAsStream("/rulebook-findings/" + name)) {
            assertNotNull(in, name);
            try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(r).getAsJsonObject();
            }
        }
    }

    private static Path samples() {
        Path p = Paths.get("..", "samples", "fixtures");
        return Files.isDirectory(p) ? p : Paths.get("samples", "fixtures");
    }

    private static List<JsonObject> opsCaches() throws IOException {
        List<JsonObject> all = new ArrayList<>();
        all.add(resource("ops-cache.json"));
        for (String dir : List.of("ops-cache", "performance-insights", "issues-live", "external-kill", "world-pressure")) {
            Path d = samples().resolve(dir);
            if (!Files.isDirectory(d)) {
                continue;
            }
            try (Stream<Path> s = Files.list(d)) {
                for (Path f : s.filter(x -> x.toString().endsWith(".json")).sorted().toList()) {
                    var el = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8));
                    if (el.isJsonObject()) {
                        all.add(el.getAsJsonObject());
                    }
                }
            }
        }
        assertTrue(all.size() >= 8, "expected the sample ops caches, found " + all.size());
        return all;
    }

    private static List<String> catalogueNames() {
        try (InputStream in = FactCatalogue.class.getResourceAsStream("/rulebook/facts.json");
             Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            List<String> names = new ArrayList<>();
            JsonParser.parseReader(r).getAsJsonObject().getAsJsonArray("facts")
                    .forEach(e -> names.add(e.getAsJsonObject().get("name").getAsString()));
            assertEquals(CAT.size(), names.size());
            return names;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void assertSameFacts(Facts want, Facts got, String label) {
        assertSameFacts(want, got, label, catalogueNames());
    }

    private static void assertSameFacts(Facts want, Facts got, String label, List<String> names) {
        for (String name : names) {
            assertEquals(want.get(name), got.get(name), label + " " + name);
        }
    }

    /** The five facts the frozen old issue table knew. R11 T5 added more; the old five must not change. */
    private static final List<String> FROZEN_ISSUE_FACTS = List.of("system.disk_use_pct",
            "scorecard.performance.low_tps_minutes_24h", "scorecard.performance.mspt_p95_24h",
            "external_kill.subtype", "issues.open_count");

    /** The two facts the frozen old insight table knew. R14 T9 added the list-card facts; the old two must not change. */
    private static final List<String> FROZEN_INSIGHT_FACTS = List.of("insights.sufficient_data",
            "insights.generated_at");

    private static Facts viaProducer(FactProducer p, FactInputs in) {
        Facts.Builder b = Facts.builder(CAT);
        p.produce(in, b);
        return b.build();
    }

    private static FactInputs inputs(JsonObject ops, JsonObject analysis, JsonObject meta) {
        return new FactInputs(SCOPE_121, ops, analysis, meta, List.of());
    }

    /** Inputs for the four table facts that no sample file carries, plus wrong-typed values. */
    private static List<JsonObject> handBuiltOps() {
        List<JsonObject> out = new ArrayList<>();
        out.add(JsonParser.parseString("{\"disk_jump\":{\"disk_use_pct\":91.5},\"external_kill\":{\"subtype\":\"oom\"},"
                + "\"scorecard\":{\"low_tps_minutes_24h\":12,\"mspt_p95_24h\":48.2},"
                + "\"issues_live\":[{\"status\":\"open\"},{\"status\":\"resolved\"},{\"status\":\"open\"},7]}").getAsJsonObject());
        out.add(JsonParser.parseString("{\"disk_jump\":{\"disk_use_pct\":\"full\"},\"external_kill\":{\"subtype\":4},"
                + "\"issues_live\":\"none\"}").getAsJsonObject());
        out.add(new JsonObject());
        return out;
    }

    @Test
    void issueProducerMatchesTheOldTableForIssues() throws IOException {
        List<JsonObject> all = new ArrayList<>(opsCaches());
        all.addAll(handBuiltOps());
        for (JsonObject ops : all) {
            Facts want = FrozenRuleFacts.forIssues(ops, CAT);
            Facts got = viaProducer(new IssueFactsProducer(), inputs(ops, null, null));
            assertSameFacts(want, got, "issues", FROZEN_ISSUE_FACTS);
        }
        Facts hand = viaProducer(new IssueFactsProducer(), inputs(handBuiltOps().get(0), null, null));
        assertEquals(91.5, ((Number) hand.get("system.disk_use_pct").orElseThrow()).doubleValue());
        assertEquals("oom", hand.get("external_kill.subtype").orElseThrow());
        assertEquals(2L, ((Number) hand.get("issues.open_count").orElseThrow()).longValue());
        assertTrue(viaProducer(new IssueFactsProducer(), inputs(handBuiltOps().get(1), null, null))
                .get("system.disk_use_pct").isEmpty(), "a wrong-typed value puts nothing");
        assertTrue(viaProducer(new IssueFactsProducer(), inputs(null, null, null))
                .get("issues.open_count").isEmpty(), "no ops cache puts nothing");
    }

    @Test
    void insightProducerMatchesTheOldTableForInsights() throws IOException {
        List<JsonObject> all = new ArrayList<>(opsCaches());
        all.add(resource("performance-insights.json"));
        all.add(JsonParser.parseString("{\"sufficient_data\":true,\"generated_at\":\"2026-11-07T10:00:00Z\"}")
                .getAsJsonObject());
        all.add(JsonParser.parseString("{\"sufficient_data\":\"yes\",\"generated_at\":5}").getAsJsonObject());
        all.add(new JsonObject());
        for (JsonObject a : all) {
            assertSameFacts(FrozenRuleFacts.forInsights(a, CAT),
                    viaProducer(new InsightFactsProducer(), inputs(null, a, null)), "insights", FROZEN_INSIGHT_FACTS);
        }
        Facts hand = viaProducer(new InsightFactsProducer(), inputs(null, all.get(all.size() - 3), null));
        assertEquals(Boolean.TRUE, hand.get("insights.sufficient_data").orElseThrow());
        assertEquals("2026-11-07T10:00:00Z", hand.get("insights.generated_at").orElseThrow());
    }

    @Test
    void insightProducerPutsTheListCardFacts() {
        JsonObject analysis = JsonParser.parseString("{\"sufficient_data\":true,"
                + "\"busy_quiet\":{\"busy_hours\":[{\"label\":\"a\"},{\"label\":\"b\"}],\"quiet_hours\":[{\"label\":\"c\"}]},"
                + "\"player_bins\":[{\"players_band\":\"0\",\"mspt_avg\":10.0},{\"players_band\":\"4-6\",\"mspt_avg\":15.0}],"
                + "\"sticky_lag\":[{\"narrative\":\"x\"}],"
                + "\"outlier_minutes\":[{\"reason\":\"high_mspt_idle\"},{\"reason\":\"high_mspt_idle\"},{\"reason\":\"other\"}]}")
                .getAsJsonObject();
        Facts f = viaProducer(new InsightFactsProducer(), inputs(null, analysis, null));
        assertEquals(1L, ((Number) f.get("insights.sticky.episode_count").orElseThrow()).longValue());
        assertEquals(2L, ((Number) f.get("insights.busy.hour_count").orElseThrow()).longValue());
        assertEquals(1L, ((Number) f.get("insights.quiet.hour_count").orElseThrow()).longValue());
        assertEquals(2L, ((Number) f.get("insights.outlier_idle.count").orElseThrow()).longValue());
        assertEquals(1.5, ((Number) f.get("insights.players.busy_idle_ratio").orElseThrow()).doubleValue(), 1e-9);
        // No analysis puts nothing, and a bin list with no idle reading leaves the ratio out.
        assertTrue(viaProducer(new InsightFactsProducer(), inputs(null, null, null))
                .get("insights.busy.hour_count").isEmpty());
        JsonObject noIdle = JsonParser.parseString("{\"player_bins\":[{\"players_band\":\"4-6\",\"mspt_avg\":15.0},"
                + "{\"players_band\":\"7+\",\"mspt_avg\":20.0}]}").getAsJsonObject();
        assertTrue(viaProducer(new InsightFactsProducer(), inputs(null, noIdle, null))
                .get("insights.players.busy_idle_ratio").isEmpty());
    }

    @Test
    void adviceProducerMatchesTheOldTableForAdvice() throws IOException {
        List<JsonObject> all = new ArrayList<>();
        all.add(resource("overview-meta.json"));
        all.addAll(opsCaches());
        all.add(JsonParser.parseString("{\"safe_restart\":{\"verdict\":\"wait\"}}").getAsJsonObject());
        all.add(JsonParser.parseString("{\"safe_restart\":{\"verdict\":3}}").getAsJsonObject());
        all.add(new JsonObject());
        for (JsonObject m : all) {
            assertSameFacts(FrozenRuleFacts.forAdvice(m, CAT),
                    viaProducer(new AdviceFactsProducer(), inputs(null, null, m)), "advice");
        }
        Facts hand = viaProducer(new AdviceFactsProducer(), inputs(null, null, all.get(all.size() - 3)));
        assertEquals("wait", hand.get("safe_restart.verdict").orElseThrow());
    }

    @Test
    void producersNameWhatTheyProduce() {
        assertTrue(new IssueFactsProducer().produces().containsAll(
                List.of("system.disk_use_pct", "external_kill.subtype", "issues.open_count")));
        java.util.Set<String> insightFacts = new java.util.TreeSet<>(
                java.util.Set.of("insights.sufficient_data", "insights.generated_at"));
        insightFacts.addAll(dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine.factNames());
        assertEquals(insightFacts, new java.util.TreeSet<>(new InsightFactsProducer().produces()));
        assertEquals(java.util.Set.of("safe_restart.verdict"), new AdviceFactsProducer().produces());
        assertEquals(java.util.Set.of("server.minecraft_version", "server.loader", "server.loader_version",
                "server.watchtower_version"), new ScopeFactsProducer().produces());
    }

    // ------------------------------------------------------------------ planned

    @Test
    void everyUnplannedFactHasProducer() {
        java.util.Set<String> produced = new java.util.TreeSet<>();
        produced.addAll(new ScopeFactsProducer().produces());
        produced.addAll(new IssueFactsProducer().produces());
        produced.addAll(new InsightFactsProducer().produces());
        produced.addAll(new AdviceFactsProducer().produces());
        produced.addAll(EntityFacts.names());
        produced.addAll(dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine.correlationFactNames());
        produced.addAll(dev.mcstatus.watchtower.core.analyze.DiskIoLagAlign.factNames());
        produced.addAll(dev.mcstatus.watchtower.core.analyze.GcAdvisor.factNames());
        produced.addAll(dev.mcstatus.watchtower.core.analyze.SafeRestartAdvisor.factNames());
        produced.addAll(dev.mcstatus.watchtower.core.analyze.RestartHygieneAdvisor.factNames());
        produced.addAll(dev.mcstatus.watchtower.core.collect.SparkSourceRules.factNames());
        produced.addAll(dev.mcstatus.watchtower.core.collect.SparkProfileRules.factNames());
        produced.addAll(dev.mcstatus.watchtower.core.collect.SparkWorldRules.factNames());
        produced.addAll(dev.mcstatus.watchtower.core.collect.SparkRecRules.factNames());
        produced.addAll(dev.mcstatus.watchtower.core.analyze.GcAdvisor.actionFactNames());
        produced.addAll(dev.mcstatus.watchtower.core.analyze.RamSizingAdvisor.factNames());
        produced.addAll(dev.mcstatus.watchtower.core.analyze.DiskProjectionAnalyzer.factNames());
        produced.addAll(dev.mcstatus.watchtower.core.analyze.ConfigLaunchAdvisor.factNames());
        produced.addAll(dev.mcstatus.watchtower.core.analyze.ServerPropertiesAdvisor.factNames());
        produced.addAll(dev.mcstatus.watchtower.core.analyze.ModIssueAdvisor.factNames());
        produced.addAll(dev.mcstatus.watchtower.core.analyze.FactsBuilder.CRASH_FACT_NAMES);
        produced.addAll(dev.mcstatus.watchtower.core.analyze.FactsBuilder.REPORT_FACT_NAMES);
        produced.addAll(dev.mcstatus.watchtower.core.collect.ModForensicsCollector.REPORT_FACT_NAMES);
        produced.addAll(dev.mcstatus.watchtower.core.report.dr.DrCrashLoopAnalyzer.REPORT_FACT_NAMES);
        produced.addAll(dev.mcstatus.watchtower.core.report.dr.DrModListDiffAnalyzer.REPORT_FACT_NAMES);
        List<String> unplannedWithoutProducer = new ArrayList<>();
        List<String> plannedWithProducer = new ArrayList<>();
        for (String name : CAT.names()) {
            boolean planned = CAT.get(name).orElseThrow().planned();
            if (!planned && !produced.contains(name)) {
                unplannedWithoutProducer.add(name);
            }
            if (planned && produced.contains(name)) {
                plannedWithProducer.add(name);
            }
        }
        assertEquals(List.of(), unplannedWithoutProducer, "a fact nobody sets must be marked planned");
        assertEquals(List.of(), plannedWithProducer, "a fact somebody sets must not be marked planned");
        for (String name : produced) {
            assertTrue(CAT.get(name).isPresent(), "producer names a fact the catalogue lacks: " + name);
        }
    }
}
