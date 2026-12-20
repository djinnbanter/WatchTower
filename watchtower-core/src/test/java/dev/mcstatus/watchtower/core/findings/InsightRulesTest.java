package dev.mcstatus.watchtower.core.findings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InsightRulesTest {

    @TempDir
    Path temp;

    @AfterEach
    void clear() {
        AdviceRules.install(null);
        RulebookText.install(null);
    }

    /** The "frozen" answer of the test: what Java answered before a rule took over. */
    private static final InsightFallback FROZEN = (id, facts) ->
            new AdviceDecision(AdviceDecision.FALLBACK_ID, "java_" + id, "", Map.of("severity", "info"));

    private static String rule(String id, int priority, String severity) {
        return "id: " + id + "\n"
                + "shows_on: insights\n"
                + "applies_to: { minecraft: [\"1.21.x\"], loader: [\"all loaders\"] }\n"
                + "priority: " + priority + "\n"
                + "when: { fact: insights.sufficient_data, equals: true }\n"
                + "result: { severity: " + severity + " }\n"
                + "text: { title: T, summary: S }\n";
    }

    private RulebookService book(Source source, String... idPrioritySeverity) throws IOException {
        Path root = Files.createTempDirectory(temp, "ibook");
        for (int i = 0; i < idPrioritySeverity.length; i += 3) {
            String id = idPrioritySeverity[i];
            Path p = root.resolve("rules").resolve(id.replace('.', '/') + ".yaml");
            Files.createDirectories(p.getParent());
            Files.writeString(p, rule(id, Integer.parseInt(idPrioritySeverity[i + 1]), idPrioritySeverity[i + 2]),
                    StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(root, source);
        assertEquals(List.of(), r.diagnostics());
        return new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(),
                r.book().factsRead()));
    }

    private static Facts bag() {
        return Facts.builder(FactCatalogue.builtin()).put("insights.sufficient_data", true)
                .scope(new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0")).build();
    }

    private static Set<String> ids(String... id) {
        return new LinkedHashSet<>(List.of(id));
    }

    /** The severity of a rule's own answer: fails if the id was answered by the frozen fallback instead. */
    private static Object rawSeverity(Map<String, AdviceDecision> all, String id) {
        AdviceDecision d = all.get(id);
        assertFalse(d.fromFallback(), id + " was answered by the fallback, not a rule");
        assertEquals(id, d.ruleId());
        return d.data().get("severity");
    }

    private static Finding finding(String id, int priority, String severity) {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        if (severity != null) {
            result.put("severity", severity);
        }
        return new Finding(id, "insights", priority, result, null, Map.of(), Source.BUILTIN, "1", Map.of());
    }

    @Test
    void oneRulePassPerAnalysis() throws Exception {
        RulebookService local = book(Source.LOCAL,
                "insight.lag.a", "50", "warning",
                "insight.lag.b", "50", "info",
                "insight.hours.c", "50", "info");
        RulebookService builtin = book(Source.BUILTIN, "insight.hours.d", "10", "info");
        AtomicInteger passes = new AtomicInteger();
        AdviceRules.Pass counting = (svc, facts) -> {
            passes.incrementAndGet();
            return AdviceRules.passWith(null, "insights").run(svc, facts);
        };
        Map<String, AdviceDecision> all = InsightRules.decideAll(local, builtin,
                ids("insight.lag.a", "insight.lag.b", "insight.hours.c"), bag(), FROZEN, counting);
        assertEquals(1, passes.get(), "three ids asked, local answered all: one rule pass");
        for (String id : all.keySet()) {
            assertEquals(id, all.get(id).ruleId());
            assertFalse(all.get(id).fromFallback(), id);
        }
        passes.set(0);
        InsightRules.decideAll(null, builtin, ids("insight.hours.d", "insight.hours.e"), bag(), FROZEN, counting);
        assertEquals(1, passes.get(), "no local book: one pass over the built-in book");
        passes.set(0);
        InsightRules.decideAll(local, builtin, ids("insight.lag.a", "insight.hours.d", "insight.x.y"), bag(),
                FROZEN, counting);
        assertEquals(2, passes.get(), "local misses an id: one more pass, never one per id");
    }

    @Test
    void insightSeverityStaysWarning() throws Exception {
        RulebookService local = book(Source.LOCAL, "insight.lag.a", "50", "warning",
                "insight.lag.b", "50", "critical", "insight.lag.c", "50", "info");
        Map<String, AdviceDecision> all = InsightRules.decideAll(local, null,
                ids("insight.lag.a", "insight.lag.b", "insight.lag.c"), bag(), FROZEN,
                AdviceRules.passWith(null, "insights"));
        assertEquals("warning", all.get("insight.lag.a").data().get("severity"), "warning is not mapped to warn");
        assertEquals("critical", all.get("insight.lag.b").data().get("severity"));
        assertEquals("info", all.get("insight.lag.c").data().get("severity"));
        // A word that is not a schema word is not trusted, and "warn" is not one.
        AdviceRules.Pass fake = (svc, facts) -> List.of(finding("insight.lag.a", 50, "warn"),
                finding("insight.lag.b", 50, "blocker"), finding("insight.lag.c", 50, ""),
                finding("insight.lag.d", 50, null));
        Map<String, AdviceDecision> odd = InsightRules.decideAll(local, local,
                ids("insight.lag.a", "insight.lag.b", "insight.lag.c", "insight.lag.d"), bag(), FROZEN, fake);
        for (String id : List.of("insight.lag.a", "insight.lag.b", "insight.lag.c")) {
            assertTrue(odd.get(id).fromFallback(), id + ": odd, blank or bad severity keeps the frozen answer");
            assertEquals("java_" + id, odd.get(id).verdict(), id);
        }
        assertFalse(odd.get("insight.lag.d").fromFallback(), "no severity at all is a valid answer");
        assertEquals(null, odd.get("insight.lag.d").data().get("severity"));
    }

    @Test
    void rawAnswerIsNotTheFrozenOne() throws Exception {
        RulebookService local = book(Source.LOCAL, "insight.lag.a", "50", "warning");
        Map<String, AdviceDecision> all = InsightRules.decideAll(local, null, ids("insight.lag.a", "insight.lag.z"),
                bag(), FROZEN, AdviceRules.passWith(null, "insights"));
        AdviceDecision raw = all.get("insight.lag.a");
        assertFalse(raw.fromFallback(), "a rule answered");
        assertEquals("insight.lag.a", raw.ruleId());
        assertEquals("warning", raw.data().get("severity"));
        assertTrue(all.get("insight.lag.z").fromFallback(), "no rule for z: its frozen answer");
        assertEquals("java_insight.lag.z", all.get("insight.lag.z").verdict());
    }

    @Test
    void highestPriorityWinsPerIdAndAdviceRulesAreIgnored() {
        AdviceRules.Pass fake = (svc, facts) -> List.of(finding("insight.lag.a", 10, "info"),
                finding("insight.lag.a", 90, "critical"),
                new Finding("insight.lag.a", "advice", 99, Map.of("severity", "info"), null, Map.of(), Source.BUILTIN,
                        "1", Map.of()));
        RulebookService any = new RulebookService(RulebookService.builtinBook());
        Map<String, AdviceDecision> all = InsightRules.decideAll(any, any, ids("insight.lag.a"), bag(), FROZEN, fake);
        assertEquals("critical", all.get("insight.lag.a").data().get("severity"));
    }

    @Test
    void brokenLocalBookFallsBackForEveryId() throws Exception {
        RulebookService local = book(Source.LOCAL, "insight.lag.l1", "90", "warning",
                "insight.hours.l2", "90", "warning");
        RulebookService builtin = book(Source.BUILTIN, "insight.lag.l1", "10", "info",
                "insight.hours.l2", "10", "info", "insight.lag.b3", "10", "info");
        AdviceRules.Pass breaksOnLocal = (svc, facts) -> {
            if (svc == local) {
                throw new IllegalStateException("broken local book");
            }
            return AdviceRules.passWith(null, "insights").run(svc, facts);
        };
        Set<String> asked = ids("insight.lag.l1", "insight.hours.l2", "insight.lag.b3", "insight.lag.none");
        Map<String, AdviceDecision> all = InsightRules.decideAll(local, builtin, asked, bag(), FROZEN, breaksOnLocal);
        assertEquals("info", rawSeverity(all, "insight.lag.l1"), "built-in answers l1, not the frozen answer");
        assertFalse(all.get("insight.hours.l2").fromFallback());
        assertFalse(all.get("insight.lag.b3").fromFallback());
        assertTrue(all.get("insight.lag.none").fromFallback());
        AdviceRules.Pass breaksOnAll = (svc, facts) -> {
            throw new IllegalStateException("broken");
        };
        Map<String, AdviceDecision> frozen = InsightRules.decideAll(local, builtin, asked, bag(), FROZEN, breaksOnAll);
        for (String id : asked) {
            assertTrue(frozen.get(id).fromFallback(), id);
            assertEquals("java_" + id, frozen.get(id).verdict(), id);
        }
        // Null bag, null set, throwing fallback: never throws, never null.
        assertTrue(InsightRules.decideAll(null, ids("a"), FROZEN, null).get("a").fromFallback());
        assertTrue(InsightRules.decideAll(bag(), null, FROZEN, null).isEmpty());
        InsightFallback boom = (id, facts) -> {
            throw new IllegalStateException("boom");
        };
        AdviceDecision none = InsightRules.decideAll(null, builtin, ids("insight.x.y"), bag(), boom,
                AdviceRules.passWith(null, "insights")).get("insight.x.y");
        assertNotNull(none);
        assertTrue(none.fromFallback());
    }

    @Test
    void installedBookIsTheStaticEntrysFirstBook() throws Exception {
        AdviceRules.install(book(Source.LOCAL, "insight.lag.a", "50", "critical"));
        Map<String, AdviceDecision> all = InsightRules.decideAll(bag(), ids("insight.lag.a"), FROZEN, null);
        assertEquals("critical", all.get("insight.lag.a").data().get("severity"));
    }

    private static final String FROM_RULE = "id: insight.lag.trend\n"
            + "shows_on: insights\n"
            + "applies_to: { minecraft: [\"1.21.x\"], loader: [\"all loaders\"] }\n"
            + "priority: 50\n"
            + "when: { fact: insights.sufficient_data, equals: true }\n"
            + "result:\n"
            + "  severity:\n"
            + "    from: disk_projection.severity\n"
            + "    fallback: info\n"
            + "text: { title: T, summary: S }\n";

    @Test
    void insightRuleSeverityMayComeFromAFact() throws Exception {
        Path p = temp.resolve("rules/insight/lag/trend.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, FROM_RULE, StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(temp, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics(), "an insight rule with severity {from, fallback} loads");
        RulebookService svc = new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(),
                Map.of(), r.book().factsRead()));
        Facts withFact = Facts.builder(FactCatalogue.builtin()).put("insights.sufficient_data", true)
                .put("disk_projection.severity", "warning")
                .scope(new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0")).build();
        AdviceRules.Pass pass = AdviceRules.passWith(null, "insights");
        assertEquals("warning", rawSeverity(InsightRules.decideAll(svc, svc, ids("insight.lag.trend"), withFact, FROZEN, pass),
                "insight.lag.trend"), "the fact's word");
        assertEquals("info", rawSeverity(InsightRules.decideAll(svc, svc, ids("insight.lag.trend"), bag(), FROZEN, pass),
                "insight.lag.trend"), "fact absent: the fallback word");
        Facts oddFact = Facts.builder(FactCatalogue.builtin()).put("insights.sufficient_data", true)
                .put("disk_projection.severity", "warn")
                .scope(new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0")).build();
        assertEquals("info", rawSeverity(InsightRules.decideAll(svc, svc, ids("insight.lag.trend"), oddFact, FROZEN, pass),
                "insight.lag.trend"), "fact holds a non-severity word: the fallback word");
    }

    @Test
    void installedBookBeatsBuiltinForTheSameId() throws Exception {
        RulebookService local = book(Source.LOCAL, "insight.lag.a", "10", "critical");
        RulebookService builtin = book(Source.BUILTIN, "insight.lag.a", "90", "info");
        AdviceRules.Pass pass = AdviceRules.passWith(null, "insights");
        Map<String, AdviceDecision> all = InsightRules.decideAll(local, builtin, ids("insight.lag.a"), bag(), FROZEN,
                pass);
        assertEquals("critical", rawSeverity(all, "insight.lag.a"),
                "the installed book answers even against a higher-priority built-in rule");
        Map<String, AdviceDecision> builtinOnly = InsightRules.decideAll(null, builtin, ids("insight.lag.a"), bag(),
                FROZEN, pass);
        assertEquals("info", rawSeverity(builtinOnly, "insight.lag.a"));
    }

    /**
     * Guard for the report seam (R15b spec 5.2): an insight rule that ran and did not fire still gives its id the
     * frozen card answer. Only the report kind reads "ran" as an answer.
     */
    @Test
    void unfiredIdStillFallsBack() throws Exception {
        RulebookService local = book(Source.LOCAL, "insight.lag.a", "50", "warning");
        RulebookService builtin = book(Source.BUILTIN, "insight.lag.a", "50", "critical");
        Facts thin = Facts.builder(FactCatalogue.builtin()).put("insights.sufficient_data", false)
                .scope(new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0")).build();
        AdviceRules.Pass pass = AdviceRules.passWith(null, "insights");
        assertTrue(pass.observe(local, thin).ran().contains("insight.lag.a"), "the local rule ran");
        Map<String, AdviceDecision> all = InsightRules.decideAll(local, builtin, ids("insight.lag.a"), thin,
                FROZEN, pass);
        AdviceDecision d = all.get("insight.lag.a");
        assertTrue(d.fromFallback(), "a rule that ran and did not fire is no answer for insights: " + d);
        assertEquals("java_insight.lag.a", d.verdict());
    }

    /**
     * R15b spec 5.9 hide path: an installed or official insight rule that wins with {@code severity: none} answers
     * "no card" ({@link AdviceDecision#none()}) instead of the frozen card. It also beats a built-in rule that fires.
     */
    @Test
    void localNoneHidesCard() throws Exception {
        RulebookService builtin = book(Source.BUILTIN, "insight.lag.a", "50", "warning",
                "insight.lag.b", "50", "warning");
        for (Source source : List.of(Source.LOCAL, Source.OFFICIAL)) {
            RulebookService local = book(source, "insight.lag.a", "50", "none");
            Map<String, AdviceDecision> all = InsightRules.decideAll(local, builtin, ids("insight.lag.a", "insight.lag.b"),
                    bag(), FROZEN, AdviceRules.passWith(null, "insights"));
            AdviceDecision hidden = all.get("insight.lag.a");
            assertEquals(AdviceDecision.none(), hidden, source + ": severity none hides the card: " + hidden);
            assertFalse(dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine.cardExists(hidden), source.name());
            assertEquals("warning", rawSeverity(all, "insight.lag.b"), "an id the local book does not hide is unchanged");
        }
        // The same through the installed book and the static entry.
        AdviceRules.install(book(Source.LOCAL, "insight.lag.a", "50", "none"));
        assertEquals(AdviceDecision.none(), InsightRules.decideAll(bag(), ids("insight.lag.a"), FROZEN, null)
                .get("insight.lag.a"));
    }

    /** A built-in rule with {@code severity: none} never hides a card: the frozen answer stays, as before R15b. */
    @Test
    void builtinNeverHides() throws Exception {
        RulebookService builtin = book(Source.BUILTIN, "insight.lag.a", "50", "none");
        AdviceRules.Pass pass = AdviceRules.passWith(null, "insights");
        for (RulebookService local : java.util.Arrays.asList(null, builtin)) {
            AdviceDecision d = InsightRules.decideAll(local, builtin, ids("insight.lag.a"), bag(), FROZEN, pass)
                    .get("insight.lag.a");
            assertTrue(d.fromFallback(), "a built-in none keeps the frozen card: " + d);
            assertEquals("java_insight.lag.a", d.verdict());
        }
    }

    private static String narrowRule(String id, String minecraft, String loader, String severity) {
        return "id: " + id + "\n"
                + "shows_on: insights\n"
                + "applies_to: { minecraft: [\"" + minecraft + "\"], loader: [\"" + loader + "\"] }\n"
                + "priority: 100\n"
                + "when: { fact: insights.disk_io.co_occur_minutes, at_least: 5 }\n"
                + "result: { severity: " + severity + " }\n"
                + "text: { title: T, summary: S }\n";
    }

    private RulebookService narrowBook(String minecraft, String loader) throws IOException {
        Path root = Files.createTempDirectory(temp, "narrow");
        Path p = root.resolve("rules/insight/lag/disk-io.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, narrowRule(dev.mcstatus.watchtower.core.analyze.DiskIoLagAlign.INSIGHT_ID, minecraft,
                loader, "critical"), StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        return new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(),
                r.book().factsRead()));
    }

    private static com.google.gson.JsonObject meta(String minecraft, String loader) {
        com.google.gson.JsonObject m = new com.google.gson.JsonObject();
        m.addProperty("minecraft_version", minecraft);
        m.addProperty("loader", loader);
        m.addProperty("loader_version", "21.1.233");
        m.addProperty("watchtower_version", "1.2.0-beta.2");
        return m;
    }

    /**
     * R15b spec 5.9 server scope (D19: the scope rides on the bag, callers pass the meta in). An installed rule
     * narrowed to one Minecraft version and loader answers on that server.
     */
    @Test
    void narrowAppliesToFiresOnMatchingServer() throws Exception {
        AdviceRules.install(narrowBook("1.20.1", "neoforge"));
        com.google.gson.JsonObject meta = meta("1.20.1", "neoforge");
        ServerScope want = ServerScope.fromMeta(meta);
        assertEquals(want, dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine.cardBag(
                new com.google.gson.JsonObject(), new com.google.gson.JsonArray(), 0, new com.google.gson.JsonArray(),
                meta).scope(), "the list-card bag carries the server");
        assertEquals(want, dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine.correlationBag(
                new com.google.gson.JsonObject(), new com.google.gson.JsonArray(), new com.google.gson.JsonObject(), 0,
                null, meta).scope(), "the correlation bag carries the server");
        AdviceDecision d = dev.mcstatus.watchtower.core.analyze.DiskIoLagAlign.decide(
                new dev.mcstatus.watchtower.core.analyze.DiskIoLagAlign.Counts(7, 9, true), null, meta);
        assertFalse(d.fromFallback(), "a rule answered: " + d);
        assertEquals("critical", d.data().get("severity"), "the narrow installed rule fires on its own server: " + d);
    }

    /** The same narrow rule is skipped on another server; the built-in rule answers there. */
    @Test
    void narrowAppliesToSkipsOtherServer() throws Exception {
        AdviceRules.install(narrowBook("1.20.1", "neoforge"));
        dev.mcstatus.watchtower.core.analyze.DiskIoLagAlign.Counts counts =
                new dev.mcstatus.watchtower.core.analyze.DiskIoLagAlign.Counts(7, 9, true);
        for (com.google.gson.JsonObject other : List.of(meta("1.21.1", "neoforge"), meta("1.20.1", "fabric"))) {
            AdviceDecision d = dev.mcstatus.watchtower.core.analyze.DiskIoLagAlign.decide(counts, null, other);
            assertFalse(d.fromFallback(), "the built-in rule answered: " + d);
            assertEquals("warning", d.data().get("severity"), "the narrow rule does not fire on " + other + ": " + d);
        }
        // The old overload passes no server, so a narrowed rule never fires there.
        assertEquals("warning", dev.mcstatus.watchtower.core.analyze.DiskIoLagAlign.decide(counts, null)
                .data().get("severity"));
    }

    @Test
    void insightRuleWithSeverityNoneStillLoads() throws Exception {
        Path p = temp.resolve("rules/insight/lag/none.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, rule("insight.lag.none", 50, "none"), StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(temp, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics(), "severity: none loads for an insight rule, as before R14");
        // And an insight rule may still not use a severity list.
        Path q = Files.createTempDirectory(temp, "bad").resolve("rules/insight/lag/list.yaml");
        Files.createDirectories(q.getParent());
        Files.writeString(q, rule("insight.lag.list", 50, "[info, warning]"), StandardCharsets.UTF_8);
        assertFalse(RulebookLoader.loadFolder(q.getParent().getParent().getParent().getParent(), Source.LOCAL)
                .diagnostics().isEmpty());
    }
}
