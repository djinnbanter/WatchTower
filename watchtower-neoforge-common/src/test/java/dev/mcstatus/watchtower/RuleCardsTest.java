package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.runtime.ServerContext;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleCardsTest {

    @BeforeEach
    @AfterEach
    void clear() {
        RulebookRuntime.clearForTest();
    }

    @Test
    void noInstalledServiceLeavesObjectsAlone() {
        String json = "{\"insights\":[{\"id\":\"a\"}],\"x\":1}";
        JsonObject a = JsonParser.parseString(json).getAsJsonObject();
        RuleCards.applyInsights(a, (ServerContext) null);
        assertEquals(json, a.toString());
        JsonObject m = JsonParser.parseString("{\"safe_restart\":{\"verdict\":\"go\"}}").getAsJsonObject();
        String before = m.toString();
        RuleCards.applyAdvice(m, (ServerContext) null);
        assertEquals(before, m.toString());
        RuleCards.applyInsights(null, (ServerContext) null);
        RuleCards.applyAdvice(null, (ServerContext) null);
    }

    @Test
    void throwingServiceLeavesObjectsAlone() {
        RulebookRuntime.install(RulebookService.builtin());
        Findings boom = new Findings(RulebookService.builtin(), () -> {
            throw new IllegalStateException("boom");
        });
        String json = "{\"insights\":[{\"id\":\"a\"}],\"x\":1}";
        JsonObject a = JsonParser.parseString(json).getAsJsonObject();
        RuleCards.applyInsights(a, boom, ServerScope.empty());
        assertEquals(json, a.toString());
        String mjson = "{\"safe_restart\":{\"verdict\":\"go\"}}";
        JsonObject m = JsonParser.parseString(mjson).getAsJsonObject();
        RuleCards.applyAdvice(m, boom, ServerScope.empty());
        assertEquals(mjson, m.toString());
    }

    @TempDir
    Path temp;

    private RulebookService localBook(String file, String yaml) throws IOException {
        Path p = temp.resolve("rules").resolve(file);
        Files.createDirectories(p.getParent());
        Files.writeString(p, yaml, StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(temp, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        return new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(),
                r.book().factsRead()));
    }

    private static final String INSIGHT_121 = "id: insight.example.only121\n"
            + "shows_on: insights\n"
            + "applies_to: { minecraft: [\"1.21.x\"], loader: [\"all loaders\"] }\n"
            + "priority: 50\n"
            + "when: { fact: insights.sufficient_data, equals: true }\n"
            + "result: { severity: warning }\n"
            + "text: { title: Only 1.21, summary: Runs on 1.21 servers. }\n";

    private static final String ADVICE_121 = "id: advice.example.only121\n"
            + "shows_on: advice\n"
            + "applies_to: { minecraft: [\"1.21.x\"], loader: [\"all loaders\"] }\n"
            + "priority: 50\n"
            + "when: { fact: safe_restart.verdict, equals: go }\n"
            + "result: { verdict: ok, severity: info }\n"
            + "text: { title: Only 1.21, summary: Runs on 1.21 servers. }\n";

    @Test
    void insightRuleForOneVersionFollowsTheServerScope() throws Exception {
        Findings f = new Findings(localBook("insight/example/only121.yaml", INSIGHT_121), System::nanoTime);
        JsonObject on121 = JsonParser.parseString("{\"sufficient_data\":true,\"insights\":[]}").getAsJsonObject();
        RuleCards.applyInsights(on121, f, new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0"));
        assertEquals(1, on121.getAsJsonArray("insights").size());
        JsonObject on120 = JsonParser.parseString("{\"sufficient_data\":true,\"insights\":[]}").getAsJsonObject();
        RuleCards.applyInsights(on120, f, new ServerScope("1.20.1", "neoforge", "47.1.0", "2.0.0"));
        assertEquals(0, on120.getAsJsonArray("insights").size());
    }

    @Test
    void adviceRuleForOneVersionFollowsTheServerScope() throws Exception {
        Findings f = new Findings(localBook("advice/example/only121.yaml", ADVICE_121), System::nanoTime);
        JsonObject on121 = JsonParser.parseString("{\"safe_restart\":{\"verdict\":\"go\"}}").getAsJsonObject();
        RuleCards.applyAdvice(on121, f, new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0"));
        assertTrue(on121.has("rule_advice") && on121.getAsJsonArray("rule_advice").size() == 1);
        JsonObject on120 = JsonParser.parseString("{\"safe_restart\":{\"verdict\":\"go\"}}").getAsJsonObject();
        RuleCards.applyAdvice(on120, f, new ServerScope("1.20.1", "neoforge", "47.1.0", "2.0.0"));
        assertTrue(!on120.has("rule_advice") || on120.getAsJsonArray("rule_advice").isEmpty());
    }

    @Test
    void scopeOfLeavesOutUnknownAndBlankValues() {
        ServerContext unknown = new FakeServerContext(temp) {
            @Override
            public String modVersion() {
                return "unknown";
            }

            @Override
            public String loaderVersion() {
                return "  ";
            }
        };
        ServerScope s = RuleCards.scopeOf(unknown);
        assertEquals("1.21.1", s.minecraftVersion());
        assertEquals("neoforge", s.loader());
        assertEquals("", s.loaderVersion());
        assertEquals("", s.watchtowerVersion());
    }

    @Test
    void faultInsideTheRuleRunLeavesObjectsAlone() throws Exception {
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        Findings midRun = new Findings(localBook("insight/example/only121.yaml", INSIGHT_121), () -> {
            if (reads.incrementAndGet() > 1) {
                throw new IllegalStateException("fault inside the run");
            }
            return 0L;
        });
        String json = "{\"sufficient_data\":true,\"insights\":[{\"id\":\"a\"}]}";
        JsonObject a = JsonParser.parseString(json).getAsJsonObject();
        RuleCards.applyInsights(a, midRun, new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0"));
        assertTrue(reads.get() > 1, "the fault must have been thrown from inside the run");
        assertEquals(json, a.toString());
    }

    private RulebookService bookFrom(Source source, String... fileAndYaml) throws IOException {
        Path root = Files.createTempDirectory(temp, "src");
        for (int i = 0; i < fileAndYaml.length; i += 2) {
            Path p = root.resolve("rules").resolve(fileAndYaml[i]);
            Files.createDirectories(p.getParent());
            Files.writeString(p, fileAndYaml[i + 1], StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(root, source);
        assertEquals(List.of(), r.diagnostics());
        return new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(),
                r.book().factsRead()));
    }

    private static String adviceRule(String id) {
        return "id: " + id + "\n"
                + "shows_on: advice\n"
                + "applies_to: { minecraft: [\"1.21.x\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: safe_restart.verdict, equals: go }\n"
                + "result: { verdict: ok, severity: info }\n"
                + "text: { title: Card, summary: Shown. }\n";
    }

    @Test
    void builtinAdviceRulesAddNoOverviewCard() throws Exception {
        String[] ids = {"advice.gc.healthy", "advice.ram.right-sized", "advice.disk.stable",
                "advice.properties.fine", "advice.launch.fine"};
        for (String id : ids) {
            String file = id.replace('.', '/') + ".yaml";
            Findings f = new Findings(bookFrom(Source.BUILTIN, file, adviceRule(id)), System::nanoTime);
            JsonObject meta = JsonParser.parseString("{\"safe_restart\":{\"verdict\":\"go\"}}").getAsJsonObject();
            RuleCards.applyAdvice(meta, f, new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0"));
            assertTrue(!meta.has("rule_advice") || meta.getAsJsonArray("rule_advice").isEmpty(),
                    id + " made an Overview card: " + meta);
        }
        // Local advice with the same id still shows, and a built-in advice rule outside the moved families does too.
        Findings local = new Findings(bookFrom(Source.LOCAL, "advice/gc/healthy.yaml",
                adviceRule("advice.gc.healthy")), System::nanoTime);
        JsonObject m1 = JsonParser.parseString("{\"safe_restart\":{\"verdict\":\"go\"}}").getAsJsonObject();
        RuleCards.applyAdvice(m1, local, new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0"));
        assertEquals(1, m1.getAsJsonArray("rule_advice").size());
        Findings official = new Findings(bookFrom(Source.OFFICIAL, "advice/gc/healthy.yaml",
                adviceRule("advice.gc.healthy")), System::nanoTime);
        JsonObject m0 = JsonParser.parseString("{\"safe_restart\":{\"verdict\":\"go\"}}").getAsJsonObject();
        RuleCards.applyAdvice(m0, official, new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0"));
        assertEquals(1, m0.getAsJsonArray("rule_advice").size());
        Findings other = new Findings(bookFrom(Source.BUILTIN, "advice/example/go.yaml",
                adviceRule("advice.example.go")), System::nanoTime);
        JsonObject m2 = JsonParser.parseString("{\"safe_restart\":{\"verdict\":\"go\"}}").getAsJsonObject();
        RuleCards.applyAdvice(m2, other, new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0"));
        assertEquals(1, m2.getAsJsonArray("rule_advice").size());
    }

    private static String insightRule(String id) {
        return "id: " + id + "\n"
                + "shows_on: insights\n"
                + "applies_to: { minecraft: [\"1.21.x\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: insights.sufficient_data, equals: true }\n"
                + "result: { severity: warning }\n"
                + "text: { title: Card, summary: Shown. }\n";
    }

    private static JsonObject analysisWithData() {
        return JsonParser.parseString("{\"sufficient_data\":true,\"insights\":[]}").getAsJsonObject();
    }

    @Test
    void builtinInsightRuleAddsNoSecondCard() throws Exception {
        ServerScope scope = new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0");
        String[] ids = {"insight.lag.sticky", "insight.hours.busy"};
        for (String id : ids) {
            String file = id.replace('.', '/') + ".yaml";
            Findings f = new Findings(bookFrom(Source.BUILTIN, file, insightRule(id)), System::nanoTime);
            JsonObject analysis = analysisWithData();
            RuleCards.applyInsights(analysis, f, scope);
            assertEquals(0, analysis.getAsJsonArray("insights").size(), id + " made a second Insights card");
        }
    }

    /**
     * An official or local rule with the id of a card Java builds decides that card through the seam. It never adds
     * a second card. A local insight rule with any other id still appends.
     */
    @Test
    void localOverrideAddsNoSecondCard() throws Exception {
        ServerScope scope = new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0");
        String[] javaCards = {"insight.lag.sticky", "insight.hours.busy", "insight.hours.quiet",
                "insight.lag.outlier-idle", "insight.lag.player-correlation",
                "insight.lag.outliers-up", "insight.lag.mspt-trend", "insight.lag.idle",
                "insight.lag.sticky-sessions", "insight.hours.busy-mspt", "insight.lag.disk-io"};
        for (Source source : new Source[] {Source.LOCAL, Source.OFFICIAL}) {
            for (String id : javaCards) {
                String file = id.replace('.', '/') + ".yaml";
                Findings f = new Findings(bookFrom(source, file, insightRule(id)), System::nanoTime);
                JsonObject analysis = analysisWithData();
                RuleCards.applyInsights(analysis, f, scope);
                assertEquals(0, analysis.getAsJsonArray("insights").size(),
                        source + " " + id + " made a second Insights card");
            }
            String own = "insight.lag.my-own-check";
            Findings f = new Findings(bookFrom(source, own.replace('.', '/') + ".yaml", insightRule(own)),
                    System::nanoTime);
            JsonObject analysis = analysisWithData();
            RuleCards.applyInsights(analysis, f, scope);
            assertEquals(1, analysis.getAsJsonArray("insights").size(), source + " " + own + " must still show");
        }
    }

    @Test
    void builtinRestartAndSparkRulesAddNoOverviewCard() throws Exception {
        ServerScope scope = new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0");
        String[] ids = {"advice.restart.backup-stale", "advice.restart.clear", "spark.tick.health",
                "spark.source.own-share"};
        for (String id : ids) {
            String file = id.replace('.', '/') + ".yaml";
            Findings f = new Findings(bookFrom(Source.BUILTIN, file, adviceRule(id)), System::nanoTime);
            JsonObject meta = JsonParser.parseString("{\"safe_restart\":{\"verdict\":\"go\"}}").getAsJsonObject();
            RuleCards.applyAdvice(meta, f, scope);
            assertTrue(!meta.has("rule_advice") || meta.getAsJsonArray("rule_advice").isEmpty(),
                    id + " made an Overview card: " + meta);
        }
        for (Source source : new Source[] {Source.LOCAL, Source.OFFICIAL}) {
            for (String id : ids) {
                String file = id.replace('.', '/') + ".yaml";
                Findings f = new Findings(bookFrom(source, file, adviceRule(id)), System::nanoTime);
                JsonObject meta = JsonParser.parseString("{\"safe_restart\":{\"verdict\":\"go\"}}").getAsJsonObject();
                RuleCards.applyAdvice(meta, f, scope);
                assertEquals(1, meta.getAsJsonArray("rule_advice").size(), source + " " + id + " must still show");
            }
        }
    }
}
