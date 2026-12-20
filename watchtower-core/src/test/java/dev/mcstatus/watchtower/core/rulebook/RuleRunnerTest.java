package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import dev.mcstatus.watchtower.core.findings.RunBudget;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RuleRunnerTest {

    @TempDir
    Path root;

    private static final RunLimits LIMITS = new RunLimits(Duration.ofMillis(100), Duration.ofSeconds(5), 262_144);
    private static final LongSupplier ZERO = () -> 0L;

    private static String rule(String name, int priority, String minecraft, String when) {
        return "id: issue.run." + name + "\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"" + minecraft + "\"], loader: [\"all loaders\"] }\n"
                + "priority: " + priority + "\n"
                + "when: " + when + "\n"
                + "result: { severity: warning }\n"
                + "text: { title: T, summary: S }\n";
    }

    private Rulebook book(String... yamls) throws IOException {
        for (String y : yamls) {
            String id = y.substring(4, y.indexOf('\n'));
            Path p = root.resolve("rules").resolve(id.replace('.', '/') + ".yaml");
            Files.createDirectories(p.getParent());
            Files.writeString(p, y, StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(root, Source.OFFICIAL, RulebookLoader.TestHook.NONE);
        assertEquals(List.of(), r.diagnostics());
        return new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead());
    }

    private static Facts facts(Object... kv) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        for (int i = 0; i < kv.length; i += 2) {
            b.put((String) kv[i], kv[i + 1]);
        }
        return b.scope(new ServerScope("1.21.1", "neoforge")).build();
    }

    @Test
    void workCapStopsAndNamesRule() throws Exception {
        String when = "{ fact: mc.tps.overworld.mspt, above: 50 }";
        Rulebook b = book(rule("a-first", 90, "all versions", when), rule("b-second", 80, "all versions", when),
                rule("c-third", 70, "all versions", when));
        AtomicInteger reads = new AtomicInteger();
        LongSupplier clock = () -> reads.getAndIncrement() < 2 ? 0L : 10_000_000_000L;
        RunResult r = RuleRunner.run(b, facts("mc.tps.overworld.mspt", 60), LIMITS, clock);
        assertTrue(r.partial());
        assertEquals(1, r.findings().size());
        assertEquals("issue.run.a-first", r.findings().get(0).ruleId());
        assertEquals(1, r.skipped().size());
        assertEquals("issue.run.b-second", r.skipped().get(0).ruleId());
        assertTrue(r.skipped().get(0).message().contains("issue.run.b-second"));
        assertEquals(Diagnostic.Level.WARNING, r.skipped().get(0).level());
    }

    @Test
    void threeTimeoutsDisableRule() throws Exception {
        Rulebook b = book(rule("slow", 50, "all versions", "{ fact: crash.text.combined, regex: \"(a+)+$\" }"));
        Facts f = facts("crash.text.combined", "a".repeat(5000) + "!");
        RunLimits tight = new RunLimits(Duration.ofMillis(1), Duration.ofSeconds(5), 262_144);
        AtomicLong now = new AtomicLong();
        LongSupplier stepping = () -> now.getAndAdd(1_000_000L);
        for (int i = 1; i <= 3; i++) {
            RunResult r = RuleRunner.run(b, f, tight, stepping);
            assertEquals(0, r.findings().size());
            assertEquals(1, r.skipped().size(), "run " + i);
            assertTrue(r.skipped().get(0).message().contains("TIMEOUT"), r.skipped().get(0).message());
            assertEquals(Diagnostic.Level.WARNING, r.skipped().get(0).level());
            if (i == 3) {
                assertTrue(r.skipped().get(0).message().contains("The rule is paused for 60 minutes."),
                        r.skipped().get(0).message());
            }
        }
        AtomicInteger reads = new AtomicInteger();
        RunResult fourth = RuleRunner.run(b, f, tight, () -> {
            reads.incrementAndGet();
            return now.getAndAdd(1_000_000L);
        });
        assertEquals(List.of(), fourth.skipped());
        assertEquals(List.of(), fourth.findings());
        assertEquals(2, reads.get(), "only the start and end reads: the switched-off rule was not evaluated");
    }

    @Test
    void orderIsDeterministic() throws Exception {
        String when = "{ fact: mc.tps.overworld.mspt, above: 50 }";
        Rulebook b = book(rule("beta", 50, "all versions", when), rule("alpha", 50, "all versions", when),
                rule("narrow", 50, "1.21.x", when), rule("high", 60, "all versions", when));
        Facts f = facts("mc.tps.overworld.mspt", 60);
        List<String> want = List.of("issue.run.high", "issue.run.narrow", "issue.run.alpha", "issue.run.beta");
        String first = null;
        for (int i = 0; i < 100; i++) {
            RunResult r = RuleRunner.run(b, f, LIMITS, ZERO);
            assertEquals(want, r.findings().stream().map(Finding::ruleId).toList());
            String json = Finding.canonicalJson(r.findings());
            if (first == null) {
                first = json;
            }
            assertEquals(first, json);
        }
        List<Rule> reversed = new ArrayList<>(b.rules());
        Collections.reverse(reversed);
        Rulebook rb = new Rulebook("b", "1", reversed, Map.of(), Map.of(), Map.of(), b.factsRead());
        assertEquals(first, Finding.canonicalJson(RuleRunner.run(rb, f, LIMITS, ZERO).findings()));
    }

    @Test
    void matchedFactsCappedAt200() throws Exception {
        Rulebook b = book(rule("long", 50, "all versions", "{ fact: crash.text.combined, contains: abc }"));
        RunResult r = RuleRunner.run(b, facts("crash.text.combined", "abc".repeat(1000)), LIMITS, ZERO);
        assertEquals(1, r.findings().size());
        assertEquals(200, r.findings().get(0).matchedFacts().get("crash.text.combined").length());
    }

    @Test
    void canonicalJsonIsStable() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("z", 1);
        a.put("a", 2);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("a", 2);
        b.put("z", 1);
        Map<String, Object> dataA = new LinkedHashMap<>();
        dataA.put("whole", 1.0);
        dataA.put("tenth", 0.1);
        dataA.put("text", "é\u0001\t\n\r\"\\");
        Map<String, Object> dataB = new LinkedHashMap<>();
        dataB.put("text", "é\u0001\t\n\r\"\\");
        dataB.put("tenth", 0.1);
        dataB.put("whole", 1.0);
        Text t = new Text("T", "S", "", List.of("one"));
        Finding fa = new Finding("issue.x", "issues", 5, a, t, dataA, Source.OFFICIAL, "1", Map.of("k", "v"));
        Finding fb = new Finding("issue.x", "issues", 5, b, t, dataB, Source.OFFICIAL, "1", Map.of("k", "v"));
        String json = Finding.canonicalJson(List.of(fa));
        assertEquals(json, Finding.canonicalJson(List.of(fb)));
        assertTrue(json.contains("\"whole\":1}"), json);
        assertFalse(json.contains("1.0"), json);
        assertTrue(json.contains("\"tenth\":0.1"), json);
        assertTrue(json.contains("é"), json);
        assertTrue(json.contains("\\u0001"), json);
        assertTrue(json.contains("\\t\\n\\r\\\"\\\\"), json);
        assertFalse(json.contains(" "), json);
        assertTrue(json.indexOf("\"data\"") < json.indexOf("\"matchedFacts\""));
        assertEquals("[]", Finding.canonicalJson(List.of()));
    }

    @Test
    void caseBundleMatchesYaml() throws Exception {
        List<Path> files = RulebookConformanceTest.caseFiles();
        assertFalse(files.isEmpty());
        List<String> failures = new ArrayList<>();
        for (Path file : files) {
            JsonObject c = RulebookConformanceTest.read(file);
            String name = c.get("name").getAsString();
            JsonObject bundle = c.getAsJsonObject("bundle");
            String path = bundle.getAsJsonArray("rules").get(0).getAsJsonObject().get("file").getAsString();
            // 1: the writer makes exactly the stored bundle from rule_yaml.
            JsonObject book = c.getAsJsonObject("book");
            Map<String, Object> limits = new Gson().fromJson(book.get("limits"),
                    new TypeToken<Map<String, Object>>() {}.getType());
            Map<String, List<String>> lists = new Gson().fromJson(book.get("lists"),
                    new TypeToken<Map<String, List<String>>>() {}.getType());
            JsonObject written = RulebookBundleWriter.json(
                    new RulebookBundleWriter.Header("conformance", "1", limits, lists, Map.of(), "", "",
                            RulebookConformanceTest.defsOf(c, limits)),
                    List.of(new RulebookBundleWriter.RuleFile(path, c.get("rule_yaml").getAsString())));
            if (!written.equals(bundle)) {
                failures.add(name + ": writer output differs from stored bundle: " + written);
                continue;
            }
            // 2: loadBundle(bundle) gives the same rule, and the same findings through the runner.
            LoadResult viaBundle = RulebookLoader.loadBundle(new ByteArrayInputStream(gzip(bundle.toString())),
                    Source.OFFICIAL);
            Path tmp = Files.createTempDirectory("wt-conf");
            LoadResult viaYaml = RulebookConformanceTest.loadYaml(c, tmp);
            if (viaBundle.book().rules().size() != viaYaml.book().rules().size()) {
                failures.add(name + ": bundle loaded " + viaBundle.book().rules().size() + " rules, yaml loaded "
                        + viaYaml.book().rules().size() + " " + viaBundle.diagnostics());
                continue;
            }
            for (int i = 0; i < viaYaml.book().rules().size(); i++) {
                Rule x = viaYaml.book().rules().get(i);
                Rule y = viaBundle.book().rules().get(i);
                if (!x.id().equals(y.id()) || !x.factsRead().equals(y.factsRead()) || x.priority() != y.priority()
                        || !x.resultSpec().equals(y.resultSpec()) || !x.textSpec().equals(y.textSpec())
                        || x.when().leaves() != y.when().leaves()) {
                    failures.add(name + ": bundle rule differs from yaml rule");
                }
            }
            if (!viaYaml.book().rules().isEmpty()) {
                Rulebook bundleBook = RulebookConformanceTest.bookOf(c, viaBundle);
                String viaB = RulebookConformanceTest.compare(name, c, new RulebookConformanceTest.Outcome(
                        Finding.canonicalJson(RulebookConformanceTest.capIfAsked(c, RuleRunner.run(bundleBook,
                                RulebookConformanceTest.factsOf(c), RulebookConformanceTest.limitsOf(c),
                                new LimitResolver(bundleBook, RulebookConformanceTest.confOf(c)),
                                RulebookConformanceTest.clockOf(c)).findings())),
                        c.get("expected_partial").getAsBoolean(), expectedSkipped(c)));
                if (viaB != null) {
                    failures.add("through bundle " + viaB);
                }
            }
        }
        assertEquals(List.of(), failures);
    }

    /** The runner-side skipped messages of a case: the bundle path has no load warnings to add. */
    private static List<String> expectedSkipped(JsonObject c) {
        List<String> out = new ArrayList<>();
        c.getAsJsonArray("expected_skipped").forEach(e -> out.add(e.getAsString()));
        return out;
    }

    @Test
    void ruleWithAllFactsAbsentCostsNoClockReadAndIsNeverNamed() throws Exception {
        String hot = "{ fact: mc.tps.overworld.mspt, above: 50 }";
        Rulebook b = book(rule("a-first", 90, "all versions", hot),
                rule("b-absent", 80, "all versions", "{ fact: crash.primary_mod_id, equals: create }"),
                rule("c-third", 70, "all versions", hot));
        AtomicInteger reads = new AtomicInteger();
        // reads: 0 start, 1 check a-first, 2 check c-third, 3 end. Only the last one is "late".
        LongSupplier clock = () -> reads.getAndIncrement() < 3 ? 0L : 10_000_000_000L;
        RunResult r = RuleRunner.run(b, facts("mc.tps.overworld.mspt", 60), LIMITS, clock);
        assertFalse(r.partial());
        assertEquals(List.of(), r.skipped());
        assertEquals(List.of("issue.run.a-first", "issue.run.c-third"),
                r.findings().stream().map(Finding::ruleId).toList());
        assertEquals(4, reads.get());
    }

    @Test
    void presentTestStillRunsWhenItsFactIsAbsent() throws Exception {
        Rulebook b = book(rule("no-mod", 50, "all versions", "{ fact: crash.primary_mod_id, present: false }"));
        RunResult r = RuleRunner.run(b, facts("mc.tps.overworld.mspt", 60), LIMITS, ZERO);
        assertEquals(1, r.findings().size());
    }

    @Test
    void ruleTestRunsKeepTheirOwnTimeoutCount() throws Exception {
        String yaml = rule("slow", 50, "all versions", "{ fact: crash.text.combined, regex: \"(a+)+$\" }")
                + "tests:\n  - must_match: [one, two, three, four]\n";
        Rulebook b = book(yaml);
        Rule live = b.rules().get(0);
        String sample = "{ \"facts\": { \"crash.text.combined\": \"" + "a".repeat(5000) + "!\" } }";
        AtomicLong now = new AtomicLong();
        RuleTestHook hook = RuleTestHook.reading(name -> sample,
                new RunLimits(Duration.ofMillis(1), Duration.ofSeconds(5), 262_144),
                () -> now.getAndAdd(1_000_000L));
        org.yaml.snakeyaml.nodes.Node root = new org.yaml.snakeyaml.Yaml().compose(new java.io.StringReader(yaml));
        List<String> failures = hook.failures(live, (org.yaml.snakeyaml.nodes.MappingNode) root, b);
        assertEquals(4, failures.size(), failures.toString());
        assertEquals(0, live.timeouts().get(), "the live rule must not be switched off by its own tests");
        live.timeouts().set(1);
        hook.failures(live, (org.yaml.snakeyaml.nodes.MappingNode) root, b);
        assertEquals(1, live.timeouts().get());
    }

    @Test
    void wildcardVersionDoesNotMatchLongerNumber() throws Exception {
        Rulebook b = book(rule("wild", 50, "1.21.x", "{ fact: mc.tps.overworld.mspt, above: 50 }"));
        for (String v : new String[] {"1.21", "1.21.1", "1.21.11"}) {
            assertEquals(1, run(b, v).findings().size(), v);
        }
        for (String v : new String[] {"1.210", "1.2", "1.2100", "1.20.1"}) {
            assertEquals(0, run(b, v).findings().size(), v);
            assertEquals(List.of(), run(b, v).skipped(), v);
        }
    }

    @Test
    void regexBudgetChargesWorkTime() throws Exception {
        Rulebook b = book(rule("list", 50, "all versions", "{ fact: crash.caused_by, regex: \"fifth\" }"));
        Facts f = facts("crash.caused_by", List.of("one", "two", "three", "four", "fifth"));
        // Work clock: 5 ms per read, so one item search (start, search, end) costs 10 ms of the 100 ms budget.
        // Wall clock: 200 ms per read, so a wall-charged budget would run out on the first item.
        AtomicLong work = new AtomicLong();
        RegexClock pair = pair(() -> work.getAndAdd(5_000_000L), stepping(200_000_000L));
        work.set(0);
        RunBudget budget = RunBudget.start(stepping(200_000_000L), pair, Duration.ofSeconds(2),
                Duration.ofMillis(100));
        Recorder seen = new Recorder();
        RunResult r = RuleRunner.run(RuleRunner.sortForRun(b.rules()), b, f, LIMITS, LimitResolver.bookOnly(b),
                budget, "issues", seen);
        assertEquals(List.of(), seen.skipped, "every item is searched and the rule finishes with no skip");
        assertEquals(List.of("issue.run.list"), seen.ran);
        assertEquals(List.of("issue.run.list"), r.findings().stream().map(Finding::ruleId).toList(),
                "the fifth item was searched and matched");
    }

    @Test
    void workTimeBudgetSharedAcrossItems() throws Exception {
        // Only the work clock steps: 10 ms per read, 20 ms per item. 100 ms of regex budget lasts 5 items.
        assertEquals(List.of("timeout"), itemsRun(20).skipped, "the rule times out once the budget is spent");
        assertEquals(List.of(), itemsRun(5).skipped, "five items fit inside the budget");
        assertEquals(List.of("timeout"), itemsRun(6).skipped, "the sixth item finds the budget spent");
    }

    private Recorder itemsRun(int items) throws Exception {
        Rulebook b = book(rule("many-items", 50, "all versions",
                "{ fact: crash.caused_by, regex: \"never-matches\" }"));
        List<Object> many = new ArrayList<>();
        for (int i = 0; i < items; i++) {
            many.add("item " + i);
        }
        AtomicLong work = new AtomicLong();
        RegexClock pair = pair(() -> work.getAndAdd(10_000_000L), ZERO);
        work.set(0);
        RunBudget budget = RunBudget.start(ZERO, pair, Duration.ofSeconds(2), Duration.ofMillis(100));
        Recorder seen = new Recorder();
        RuleRunner.run(RuleRunner.sortForRun(b.rules()), b, facts("crash.caused_by", many), LIMITS,
                LimitResolver.bookOnly(b), budget, "issues", seen);
        assertEquals(List.of("issue.run.many-items"), seen.ran);
        return seen;
    }

    @Test
    void stalledNeverStrikes() throws Exception {
        Rulebook b = book(rule("slow", 50, "all versions", "{ fact: crash.text.combined, regex: \"zzz\" }"));
        Rule rule = b.rules().get(0);
        Facts f = facts("crash.text.combined", "a".repeat(5000));
        for (int i = 1; i <= 10; i++) {
            // Wall clock jumps 2 s per read, work clock stays flat: the search is starved, not slow.
            RegexClock busy = pair(() -> 0L, stepping(2_000_000_000L));
            Recorder seen = new Recorder();
            RunResult r = RuleRunner.run(RuleRunner.sortForRun(b.rules()), b, f, LIMITS, LimitResolver.bookOnly(b),
                    RunBudget.start(ZERO, busy, Duration.ofSeconds(5), Duration.ofMillis(100)), "issues", seen);
            assertEquals(List.of("stalled"), seen.skipped, "run " + i);
            assertEquals(List.of(), r.findings());
            assertEquals(0, rule.timeouts().get(), "run " + i);
            assertFalse(RuleStrikes.switchedOff(rule), "run " + i);
        }
    }

    @Test
    void stalledRegexUnderNotGivesNoAnswer() throws Exception {
        Rulebook b = book(rule("negated", 50, "all versions",
                "{ not: { fact: crash.text.combined, regex: \"zzz\" } }"));
        Facts f = facts("crash.text.combined", "a".repeat(5000));
        RegexClock busy = pair(() -> 0L, stepping(2_000_000_000L));
        RunResult r = RuleRunner.run(b, f, LIMITS, ZERO, busy);
        assertEquals(List.of(), r.findings().stream().map(Finding::ruleId).toList(),
                "a search that did not finish must not count as 'no match'");
        assertEquals(1, r.skipped().size());
        assertTrue(r.skipped().get(0).message().contains("(STALLED)"), r.skipped().get(0).message());
        assertEquals(0, b.rules().get(0).timeouts().get());
    }

    @Test
    void stalledNoteText() throws Exception {
        Rulebook b = book(rule("slow", 50, "all versions", "{ fact: crash.text.combined, regex: \"zzz\" }"));
        RegexClock busy = pair(() -> 0L, stepping(2_000_000_000L));
        RunResult r = RuleRunner.run(b, facts("crash.text.combined", "a".repeat(5000)), LIMITS, ZERO, busy);
        assertEquals("Rule issue.run.slow did not finish its search (STALLED) because the server was busy. "
                + "It runs again on the next scan.", r.skipped().get(0).message());
        assertEquals(Diagnostic.Level.WARNING, r.skipped().get(0).level());
    }

    @Test
    void aStoppedRegexStopsTheRulesOtherRegexes() throws Exception {
        String one = "{ fact: crash.text.combined, regex: \"zzz\" }";
        Rulebook single = book(rule("one", 50, "all versions", one));
        Facts f = facts("crash.text.combined", "a".repeat(5000));
        // stalled: wall jumps, work flat. timed out: work jumps, wall flat.
        for (boolean stall : new boolean[] {true, false}) {
            int[] reads = new int[2];
            for (int i = 0; i < 2; i++) {
                Rulebook b = i == 0 ? single : only(book(rule("two", 50, "all versions",
                        "{ any: [ " + one + ", { fact: crash.text.combined, regex: \"yyy\" } ] }")), "issue.run.two");
                AtomicInteger n = new AtomicInteger();
                LongSupplier work = stall ? () -> 0L : counting(n, 200_000_000L);
                LongSupplier wall = stall ? counting(n, 2_000_000_000L) : () -> 0L;
                RunResult r = RuleRunner.run(b, f, LIMITS, ZERO, pair(work, wall));
                assertEquals(1, r.skipped().size(), "stall=" + stall);
                reads[i] = n.get();
            }
            assertTrue(reads[0] > 0, "stall=" + stall);
            assertEquals(reads[0], reads[1], "the second regex is not run once the first stopped (stall=" + stall + ")");
        }
    }

    @Test
    void wallCeilingStaysFixedWhileTheRegexBudgetShrinks() throws Exception {
        // 5 items. Work clock 10 ms per read: each item costs 20 ms of the 100 ms budget, so the budget left
        // shrinks 100, 80, 60, 40, 20 ms. Wall clock 500 ms per read: a search spans about 500 ms, under the
        // fixed ceiling (10 x 100 ms) but over a ceiling that shrank with the budget left (10 x 40 ms).
        Rulebook b = book(rule("shrink", 50, "all versions", "{ fact: crash.caused_by, regex: \"never\" }"));
        AtomicLong work = new AtomicLong();
        RegexClock pair = pair(() -> work.getAndAdd(5_000_000L), stepping(300_000_000L));
        work.set(0);
        RunBudget budget = RunBudget.start(ZERO, pair, Duration.ofSeconds(5), Duration.ofMillis(100));
        Recorder seen = new Recorder();
        RuleRunner.run(RuleRunner.sortForRun(b.rules()), b,
                facts("crash.caused_by", List.of(longItem(), longItem(), longItem(), longItem(), longItem())), LIMITS,
                LimitResolver.bookOnly(b), budget, "issues", seen);
        assertEquals(List.of(), seen.skipped);
    }

    private static String caseRule(String id, String severityBlock) {
        return "id: " + id + "\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: mc.tps.overworld.mspt, above: 0 }\n"
                + "result:\n"
                + severityBlock
                + "text: { title: T, summary: S }\n";
    }

    private static String severityOf(RunResult r) {
        assertEquals(1, r.findings().size(), r.findings().toString());
        return String.valueOf(r.findings().get(0).result().get("severity"));
    }

    private static RunResult runWith(Rulebook b, Object... kv) {
        Facts f = facts(kv);
        return RuleRunner.run(b, f, LIMITS, ZERO);
    }

    @Test
    void firstMatchingCaseWins() throws Exception {
        Rulebook b = book(caseRule("issue.test.cases", """
                  severity:
                    cases:
                      - when: { fact: mc.tps.overworld.mspt, at_most: 3 }
                        severity: warning
                    else: info
                """));
        assertEquals("warning", severityOf(runWith(b, "mc.tps.overworld.mspt", 2.0)));
        assertEquals("info", severityOf(runWith(b, "mc.tps.overworld.mspt", 5.0)));
    }

    @Test
    void firstOfSeveralMatchingCasesIsUsed() throws Exception {
        Rulebook b = book(caseRule("issue.test.order", """
                  severity:
                    cases:
                      - when: { fact: mc.tps.overworld.mspt, at_most: 10 }
                        severity: critical
                      - when: { fact: mc.tps.overworld.mspt, at_most: 20 }
                        severity: warning
                    else: info
                """));
        assertEquals("critical", severityOf(runWith(b, "mc.tps.overworld.mspt", 5.0)));
        assertEquals("warning", severityOf(runWith(b, "mc.tps.overworld.mspt", 15.0)));
        assertEquals("info", severityOf(runWith(b, "mc.tps.overworld.mspt", 25.0)));
    }

    @Test
    void missingFactSkipsCase() throws Exception {
        Rulebook b = book(caseRule("issue.test.missing", """
                  severity:
                    cases:
                      - when: { fact: system.disk_use_pct, at_least: 90 }
                        severity: critical
                    else: info
                """));
        assertEquals("info", severityOf(runWith(b, "mc.tps.overworld.mspt", 60.0)),
                "a case on an absent fact does not match, so else is used");
        assertEquals("critical", severityOf(runWith(b, "mc.tps.overworld.mspt", 60.0, "system.disk_use_pct", 95)));
    }

    private static String windowRule(String name, String windowWord) {
        return "id: issue.run." + name + "\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: mc.tps.overworld.mspt, above: 50 }\n"
                + "result: { severity: warning" + (windowWord == null ? "" : ", window: " + windowWord) + " }\n"
                + "text: { title: T, summary: S }\n";
    }

    @Test
    void windowFilterKeepsLiveAndBothByDefault() throws Exception {
        Rulebook b = book(windowRule("w-live", null), windowRule("w-report", "report"),
                windowRule("w-both", "both"), windowRule("w-live-word", "live"));
        RunResult r = run(b, "1.21.1");
        assertEquals(List.of("issue.run.w-both", "issue.run.w-live", "issue.run.w-live-word"),
                r.findings().stream().map(Finding::ruleId).sorted().toList());
        assertEquals(List.of(), r.skipped(), "a rule outside the window is not listed as skipped");
    }

    @Test
    void windowFilterAlsoHoldsOnThePassEntry() throws Exception {
        Rulebook b = book(windowRule("p-live", null), windowRule("p-report", "report"));
        Facts f = facts("mc.tps.overworld.mspt", 60);
        RunBudget budget = RunBudget.start(ZERO, Duration.ofSeconds(5), Duration.ofMillis(100));
        Recorder seen = new Recorder();
        RunResult r = RuleRunner.run(RuleRunner.sortForRun(b.rules()), b, f, LIMITS, LimitResolver.bookOnly(b),
                budget, "issues", seen);
        assertEquals(List.of("issue.run.p-live"), seen.ran, "the report rule is never evaluated");
        assertEquals(List.of(), seen.skipped, "and never counted as skipped");
        assertEquals(List.of("issue.run.p-live"), r.findings().stream().map(Finding::ruleId).toList());
    }

    @Test
    void bookEntryWithReportWindowRunsOnlyTheReportRule() throws Exception {
        Rulebook b = book(windowRule("b-live", null), windowRule("b-report", "report"), windowRule("b-both", "both"));
        Facts f = facts("mc.tps.overworld.mspt", 60);
        RunResult r = RuleRunner.run(b, f, LIMITS, LimitResolver.bookOnly(b), ZERO, RegexClock.single(ZERO),
                java.util.Set.of("report"));
        assertEquals(List.of("issue.run.b-report"), r.findings().stream().map(Finding::ruleId).toList());
        assertEquals(List.of(), r.skipped(), "rules outside the window are not listed as skipped");
    }

    @Test
    void titleIsTheTextTitleAsWritten() throws Exception {
        Rulebook b = book("id: issue.test.titled\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: mc.tps.overworld.mspt, above: 50 }\n"
                + "result: { severity: warning }\n"
                + "text: { title: \"Ticks at {mc.tps.overworld.mspt} ms\", summary: S }\n",
                windowRule("untitled", null).replace("text: { title: T, summary: S }", "text: { summary: S }"));
        Map<String, Rule> byId = new LinkedHashMap<>();
        b.rules().forEach(x -> byId.put(x.id(), x));
        assertEquals("Ticks at {mc.tps.overworld.mspt} ms", byId.get("issue.test.titled").title(),
                "placeholders are not filled");
        assertEquals("", byId.get("issue.run.untitled").title(), "no text.title gives an empty title");
    }

    private static String longItem() {
        return "x".repeat(3000);
    }

    /** The book has every rule written under the folder so far; keep one. */
    private static Rulebook only(Rulebook b, String id) {
        return new Rulebook("b", "1", b.rules().stream().filter(r -> r.id().equals(id)).toList(), Map.of(), Map.of(),
                Map.of(), b.factsRead());
    }

    private static LongSupplier counting(AtomicInteger reads, long stepNanos) {
        AtomicLong now = new AtomicLong();
        return () -> {
            reads.incrementAndGet();
            return now.getAndAdd(stepNanos);
        };
    }

    /** A work and wall clock pair. The probe reads the work clock once; callers reset it after. */
    private static RegexClock pair(LongSupplier work, LongSupplier wall) {
        java.lang.management.ThreadMXBean bean = (java.lang.management.ThreadMXBean) java.lang.reflect.Proxy
                .newProxyInstance(java.lang.management.ThreadMXBean.class.getClassLoader(),
                        new Class<?>[] {java.lang.management.ThreadMXBean.class},
                        (p, m, a) -> switch (m.getName()) {
                            case "isCurrentThreadCpuTimeSupported", "isThreadCpuTimeEnabled" -> true;
                            case "getCurrentThreadCpuTime" -> work.getAsLong();
                            default -> throw new UnsupportedOperationException(m.getName());
                        });
        RegexClock c = RegexClock.fromBean(bean, wall, msg -> {});
        assertFalse(c.isSingle());
        return c;
    }

    private static LongSupplier stepping(long stepNanos) {
        AtomicLong now = new AtomicLong();
        return () -> now.getAndAdd(stepNanos);
    }

    private static final class Recorder implements RuleRunner.Observer {
        final List<String> ran = new ArrayList<>();
        final List<String> skipped = new ArrayList<>();

        @Override
        public void ran(String ruleId) {
            ran.add(ruleId);
        }

        @Override
        public void skipped(String ruleId, String reason, String message, List<String> missingFacts) {
            skipped.add(reason);
        }
    }

    private static RunResult run(Rulebook b, String mc) {
        Facts f = Facts.builder(FactCatalogue.builtin()).put("mc.tps.overworld.mspt", 60)
                .scope(new ServerScope(mc, "neoforge")).build();
        return RuleRunner.run(b, f, LIMITS, ZERO);
    }

    private static byte[] gzip(String s) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bo)) {
            gz.write(s.getBytes(StandardCharsets.UTF_8));
        }
        return bo.toByteArray();
    }
}
