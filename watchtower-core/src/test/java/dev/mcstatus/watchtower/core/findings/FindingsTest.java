package dev.mcstatus.watchtower.core.findings;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RunLimits;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FindingsTest {

    @TempDir
    Path root;

    private static final RunLimits LIMITS = new RunLimits(Duration.ofMillis(100), Duration.ofSeconds(2), 262_144);
    private static final ServerScope SCOPE = new ServerScope("1.21.1", "neoforge");
    private static final String MSPT = "{ fact: mc.tps.overworld.mspt, above: 50 }";

    /** A monotonic clock that moves forward by a fixed step every time it is read. */
    static LongSupplier step(Duration step) {
        AtomicLong nanos = new AtomicLong();
        long by = step.toNanos();
        return () -> nanos.getAndAdd(by);
    }

    private static String rule(String id, String showsOn, String resultBody, String when) {
        return "id: " + id + "\n"
                + "shows_on: " + showsOn + "\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: " + when + "\n"
                + "result: { " + resultBody + " }\n"
                + "text: { title: T, summary: S }\n";
    }

    private Rulebook book(Source source, String... yamls) throws IOException {
        for (String y : yamls) {
            String id = y.substring(4, y.indexOf('\n'));
            Path p = root.resolve("rules").resolve(id.replace('.', '/') + ".yaml");
            Files.createDirectories(p.getParent());
            Files.writeString(p, y, StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(root, source);
        assertEquals(List.of(), r.diagnostics());
        return r.book();
    }

    private static Facts facts(Object... kv) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        for (int i = 0; i < kv.length; i += 2) {
            b.put((String) kv[i], kv[i + 1]);
        }
        return b.scope(SCOPE).build();
    }

    private static Facts msptFacts() {
        return facts("mc.tps.overworld.mspt", 60);
    }

    private static Findings findings(Rulebook book, LongSupplier clock) {
        return new Findings(new RulebookService(book, LIMITS), clock);
    }

    /** The window overload, {@code Findings.evaluate(FactSet, Set<String>)} (R15b task 3). */
    private static FindingSet evaluateIn(Findings f, FactSet facts, Set<String> windows) {
        return f.evaluate(facts, windows);
    }

    @Test
    void liveScanSkipsReportRules() throws Exception {
        Rulebook b = book(Source.OFFICIAL,
                rule("issue.win.report-only", "issues", "severity: warning, window: report", MSPT),
                rule("issue.win.plain", "issues", "severity: warning", MSPT));
        Findings f = findings(b, System::nanoTime);
        FactSet in = FactSet.issues(SCOPE, msptFacts());

        FindingSet live = f.evaluate(in);
        assertEquals(List.of("issue.win.plain"), live.issues().stream().map(Finding::ruleId).toList());
        assertTrue(live.skipped().stream().noneMatch(s -> "issue.win.report-only".equals(s.ruleId())),
                "a rule outside the window is not listed as skipped");

        FindingSet report = evaluateIn(f, in, Set.of("report", "both"));
        assertEquals(List.of("issue.win.report-only"), report.issues().stream().map(Finding::ruleId).toList());
        assertTrue(report.skipped().stream().noneMatch(s -> "issue.win.plain".equals(s.ruleId())));

        FindingSet liveAndBoth = evaluateIn(f, in, Set.of("live", "both"));
        assertEquals(List.of("issue.win.plain"), liveAndBoth.issues().stream().map(Finding::ruleId).toList());
    }

    @Test
    void localCriticalIssueCappedToWarning() throws Exception {
        Rulebook b = book(Source.LOCAL, rule("issue.cap.crit", "issues", "severity: critical", MSPT));
        FindingSet set = findings(b, System::nanoTime).evaluate(FactSet.issues(SCOPE, msptFacts()));
        assertEquals(1, set.issues().size());
        assertEquals("warning", set.issues().get(0).result().get("severity"));
    }

    @Test
    void localWarningInsightNotCapped() throws Exception {
        Rulebook b = book(Source.LOCAL, rule("insight.cap.warn", "insights", "severity: warning", MSPT));
        FindingSet set = findings(b, System::nanoTime).evaluate(FactSet.insights(SCOPE, msptFacts()));
        assertEquals(1, set.insights().size());
        Finding f = set.insights().get(0);
        assertEquals("warning", f.result().get("severity"));
        assertFalse(f.result().containsKey("capped"));
    }

    @Test
    void builtinNotCapped() throws Exception {
        Rulebook b = book(Source.BUILTIN, rule("issue.cap.builtin", "issues", "severity: critical", MSPT));
        FindingSet set = findings(b, System::nanoTime).evaluate(FactSet.issues(SCOPE, msptFacts()));
        assertEquals("critical", set.issues().get(0).result().get("severity"));
        assertFalse(set.issues().get(0).result().containsKey("capped"));
    }

    @Test
    void cappedFlagSet() throws Exception {
        Rulebook b = book(Source.OFFICIAL,
                rule("advice.cap.crit", "advice", "verdict: wait, severity: critical", MSPT));
        FindingSet set = findings(b, System::nanoTime).evaluate(FactSet.advice(SCOPE, msptFacts()));
        Finding f = set.advice().get(0);
        assertEquals("warning", f.result().get("severity"));
        assertEquals(Boolean.TRUE, f.result().get("capped"));
    }

    @Test
    void ceilingTableIsOnePlace() {
        assertNull(SeverityCeiling.forKind(RuleKind.CRASH), "crash results have no severity: nothing to cap");
        assertEquals("warning", SeverityCeiling.forKind(RuleKind.ISSUE));
        assertEquals("warning", SeverityCeiling.forKind(RuleKind.INSIGHT));
        assertEquals("warning", SeverityCeiling.forKind(RuleKind.ADVICE));
    }

    @Test
    void budgetPerCallNotPerCrash() throws Exception {
        Rulebook b = book(Source.OFFICIAL,
                rule("crash.bud.first", "crashes", "type: one", MSPT),
                rule("crash.bud.second", "crashes", "type: two", MSPT));
        List<Facts> crashes = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            crashes.add(msptFacts());
        }
        // 20 ms per clock read against a 2 s wall budget: the budget is gone after about 100 reads.
        Findings f = findings(b, step(Duration.ofMillis(20)));
        FindingSet set = f.evaluate(FactSet.crashes(SCOPE, crashes));
        assertEquals(1, set.stats().budgets(), "one budget for the whole call, not one per crash");
        assertTrue(set.stats().budgetHit());
        assertTrue(set.crash().size() < 400, "the budget must stop the pass before all 400 rule runs");
        assertFalse(set.skipped().isEmpty());
        for (SkippedRule s : set.skipped()) {
            assertEquals("budget", s.reason());
        }
    }

    @Test
    void budgetHitWhenLastRuleOverruns() throws Exception {
        Rulebook b = book(Source.OFFICIAL, rule("issue.last.one", "issues", "severity: warning", MSPT));
        // 1.5 s per read: the check before the only rule passes (1.5 s), the call ends at 3 s, over the 2 s budget.
        FindingSet set = findings(b, step(Duration.ofMillis(1500))).evaluate(FactSet.issues(SCOPE, msptFacts()));
        assertEquals(1, set.issues().size(), "the rule still ran");
        assertTrue(set.stats().timeUsedNanos() > Duration.ofSeconds(2).toNanos());
        assertTrue(set.stats().budgetHit(), "time used is over the budget, so the budget was hit");
    }

    @Test
    void manyFastListItemsUseUpTheRuleRegexBudget() throws Exception {
        Rulebook b = book(Source.OFFICIAL, rule("crash.many.items", "crashes", "type: items",
                "{ fact: crash.caused_by, regex: \"never-matches\" }"));
        // Each item costs 20 ms of clock: 100 ms of regex budget lasts 5 items, then the rule times out.
        List<Object> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            many.add("item " + i);
        }
        Findings f = findings(b, step(Duration.ofMillis(10)));
        FindingSet drained = f.evaluate(FactSet.crashes(SCOPE, List.of(facts("crash.caused_by", many))));
        assertEquals(1, drained.skipped().size());
        assertEquals("timeout", drained.skipped().get(0).reason());
        FindingSet fewer = findings(b, step(Duration.ofMillis(10)))
                .evaluate(FactSet.crashes(SCOPE, List.of(facts("crash.caused_by", many.subList(0, 3)))));
        assertTrue(fewer.skipped().isEmpty(), "three items fit inside the budget");
    }

    @Test
    void issueRulesRunPerBag() throws Exception {
        Rulebook b = book(Source.OFFICIAL, rule("issue.bag.one", "issues", "severity: warning", MSPT));
        Facts calm = facts("mc.tps.overworld.mspt", 10);
        FindingSet set = findings(b, System::nanoTime)
                .evaluate(FactSet.issues(SCOPE, List.of(msptFacts(), calm, msptFacts())));
        assertEquals(2, set.issues().size(), "the rule runs on every bag; only the two slow bags raise it");
        assertEquals(3, set.stats().rulesRun(), "one run per bag");
        FindingSet none = findings(b, System::nanoTime).evaluate(FactSet.issues(SCOPE, List.of()));
        assertEquals(0, none.stats().rulesRun());
    }

    @Test
    void oneBudgetAcrossBags() throws Exception {
        Rulebook b = book(Source.OFFICIAL, rule("issue.bag.two", "issues", "severity: warning", MSPT));
        List<Facts> bags = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            bags.add(msptFacts());
        }
        // 600 ms per clock read against a 2 s budget: one shared budget runs out before the eighth bag.
        FindingSet set = findings(b, step(Duration.ofMillis(600))).evaluate(FactSet.issues(SCOPE, bags));
        assertTrue(set.stats().budgetHit());
        assertTrue(set.issues().size() < 8, "a fresh budget per bag would have run all eight");
        assertFalse(set.issues().isEmpty());
        assertTrue(set.skipped().stream().allMatch(s -> "budget".equals(s.reason())));
        assertFalse(set.skipped().isEmpty());
    }

    private static final String ITEM_SHARE = "{ fact: world.item_share, above: 0.5 }";

    private static Facts entityBag(double itemShare) {
        return facts("mc.tps.overworld.mspt", 60, "world.item_share", itemShare);
    }

    private static List<Facts> entityBags(int n, double itemShare) {
        List<Facts> bags = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            bags.add(entityBag(itemShare));
        }
        return bags;
    }

    @Test
    void serverRuleRunsOnceWithManyEntities() throws Exception {
        Rulebook b = book(Source.OFFICIAL, rule("issue.split.server", "issues", "severity: warning", MSPT));
        FindingSet set = findings(b, System::nanoTime)
                .evaluate(FactSet.issues(SCOPE, msptFacts(), entityBags(50, 0.9)));
        assertEquals(1, set.stats().rulesRun(), "a server rule runs on the server bag only");
        assertEquals(1, set.issues().size());
        assertEquals(1, set.issueBags().get(0).findings().size(), "the one finding is on the server bag");
    }

    @Test
    void entityRuleRunsPerEntity() throws Exception {
        Rulebook b = book(Source.OFFICIAL, rule("issue.split.entity", "issues", "severity: warning", ITEM_SHARE));
        List<Facts> entities = List.of(entityBag(0.9), entityBag(0.1), entityBag(0.8));
        FindingSet set = findings(b, System::nanoTime).evaluate(FactSet.issues(SCOPE, msptFacts(), entities));
        assertEquals(3, set.stats().rulesRun(), "one run per entity bag, none on the server bag");
        assertEquals(2, set.issues().size(), "only the two storm bags raise it");
        assertTrue(set.issueBags().get(0).findings().isEmpty());
    }

    @Test
    void manyEntitiesStayInBudget() throws Exception {
        Rulebook b = book(Source.OFFICIAL,
                rule("issue.many.server", "issues", "severity: warning", MSPT),
                rule("issue.many.entity", "issues", "severity: warning", ITEM_SHARE));
        // 5 ms per clock read against a 2 s budget: 301 runs fit, the old 601 runs (server rule per bag too) do not.
        FindingSet set = findings(b, step(Duration.ofMillis(5)))
                .evaluate(FactSet.issues(SCOPE, msptFacts(), entityBags(300, 0.9)));
        assertFalse(set.stats().budgetHit(), "server rules must not multiply by the entity count");
        assertEquals(301, set.stats().rulesRun());
        assertEquals(301, set.issues().size());
    }

    @Test
    void serverFactCopyDoesNotMakeEntityRun() throws Exception {
        // external_kill.subtype is in the server table and is also an entity fact. Every entity bag is a copy of
        // the server bag, so it is present on all of them; only the kill bag supplied it.
        Rulebook b = book(Source.OFFICIAL,
                rule("issue.kill.once", "issues", "severity: warning", "{ fact: external_kill.subtype, equals: oom }"));
        StringBuilder dims = new StringBuilder();
        for (int i = 0; i < 25; i++) {
            dims.append(i == 0 ? "" : ",")
                    .append("{\"id\":\"mod:dim").append(i).append("\",\"entities\":10,\"items\":1}");
        }
        com.google.gson.JsonObject ops = com.google.gson.JsonParser.parseString(
                "{\"external_kill\":{\"subtype\":\"oom\"},\"world_pressure\":{\"dimensions\":[" + dims + "]}}")
                .getAsJsonObject();
        FactSet set = FactSupply.build(new FactInputs(SCOPE, ops, null, null, List.of(), EntityFacts.forOpsCache(ops)));
        assertEquals(27, set.issueBags().size(), "server bag, 25 worlds, one kill");
        FindingSet found = findings(b, System::nanoTime).evaluate(set);
        assertEquals(1, found.stats().rulesRun(), "the kill rule runs on the kill bag only");
        assertEquals(1, found.issues().size());
    }

    @Test
    void readsEntityFactsOnlyWhenARuleDoes() throws Exception {
        Rulebook server = book(Source.OFFICIAL, rule("issue.reads.server", "issues", "severity: warning", MSPT));
        assertFalse(findings(server, System::nanoTime).readsEntityFacts());
        root = root.resolve("again");
        Files.createDirectories(root);
        Rulebook entity = book(Source.OFFICIAL, rule("issue.reads.entity", "issues", "severity: warning", ITEM_SHARE));
        assertTrue(findings(entity, System::nanoTime).readsEntityFacts());
    }

    @Test
    void rulesSortedOncePerBook() throws Exception {
        Rulebook b = book(Source.OFFICIAL, rule("issue.srt.one", "issues", "severity: warning", MSPT));
        RulebookService service = new RulebookService(b, LIMITS);
        Findings f = new Findings(service, System::nanoTime);
        int before = service.sortCount();
        f.evaluate(FactSet.issues(SCOPE, msptFacts()));
        f.evaluate(FactSet.issues(SCOPE, msptFacts()));
        assertEquals(before, service.sortCount(), "evaluate must not sort");
        assertEquals(1, service.sortCount(), "one sort when the book was loaded");
        service.swap(b);
        assertEquals(2, service.sortCount(), "a new book is sorted once more");
    }

    @Test
    void timeoutsNotShared() throws Exception {
        Rulebook b = book(Source.OFFICIAL,
                rule("issue.par.a", "issues", "severity: warning", MSPT),
                rule("issue.par.b", "issues", "severity: warning", MSPT),
                rule("issue.par.c", "issues", "severity: warning", MSPT));
        RulebookService service = new RulebookService(b, LIMITS);
        // One reader runs out of budget on every call; the other never does.
        Findings tight = new Findings(service, step(Duration.ofSeconds(1)));
        Findings calm = new Findings(service, () -> 0L);
        CountDownLatch go = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Runnable tightLoop = () -> loop(go, failure, () -> {
            FindingSet s = tight.evaluate(FactSet.issues(SCOPE, msptFacts()));
            assertTrue(s.stats().budgetHit());
            assertTrue(s.issues().size() < 3);
        });
        Runnable calmLoop = () -> loop(go, failure, () -> {
            FindingSet s = calm.evaluate(FactSet.issues(SCOPE, msptFacts()));
            assertFalse(s.stats().budgetHit());
            assertEquals(3, s.issues().size());
            assertTrue(s.skipped().isEmpty());
        });
        Thread t1 = new Thread(tightLoop);
        Thread t2 = new Thread(calmLoop);
        t1.start();
        t2.start();
        go.countDown();
        t1.join();
        t2.join();
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    private static void loop(CountDownLatch go, AtomicReference<Throwable> failure, Runnable body) {
        try {
            go.await();
            for (int i = 0; i < 100; i++) {
                body.run();
            }
        } catch (Throwable t) {
            failure.compareAndSet(null, t);
        }
    }

    @Test
    void threeStrikesStillSwitchOff() throws Exception {
        Rulebook b = book(Source.OFFICIAL, rule("crash.slow.regex", "crashes", "type: slow",
                "{ fact: crash.text.combined, regex: \"(a+)+$\" }"));
        RunLimits tight = new RunLimits(Duration.ofMillis(1), Duration.ofSeconds(5), 262_144);
        Findings f = new Findings(new RulebookService(b, tight), step(Duration.ofMillis(1)));
        Facts crash = facts("crash.text.combined", "a".repeat(5000) + "!");
        for (int i = 1; i <= 3; i++) {
            FindingSet s = f.evaluate(FactSet.crashes(SCOPE, List.of(crash)));
            assertEquals(1, s.skipped().size(), "run " + i);
            assertEquals("timeout", s.skipped().get(0).reason());
            assertTrue(s.skipped().get(0).message().contains("TIMEOUT"));
            assertEquals(i == 3, s.skipped().get(0).message().contains(
                    "The rule is paused for 60 minutes."), "run " + i);
        }
        FindingSet fourth = f.evaluate(FactSet.crashes(SCOPE, List.of(crash)));
        assertEquals(0, fourth.stats().rulesRun(), "a switched-off rule is not evaluated");
        assertEquals(1, fourth.skipped().size(), "but it is reported");
        assertEquals("switched_off", fourth.skipped().get(0).reason());
        assertEquals("crash.slow.regex", fourth.skipped().get(0).ruleId());
    }

    @Test
    void switchedOffRuleReportedOncePerCall() throws Exception {
        Rulebook b = book(Source.OFFICIAL, rule("crash.slow.once", "crashes", "type: slow",
                "{ fact: crash.text.combined, regex: \"(a+)+$\" }"));
        RunLimits tight = new RunLimits(Duration.ofMillis(1), Duration.ofSeconds(5), 262_144);
        Findings f = new Findings(new RulebookService(b, tight), step(Duration.ofMillis(1)));
        Facts crash = facts("crash.text.combined", "a".repeat(5000) + "!");
        for (int i = 0; i < 3; i++) {
            f.evaluate(FactSet.crashes(SCOPE, List.of(crash)));
        }
        FindingSet s = f.evaluate(FactSet.crashes(SCOPE, List.of(crash, crash, crash)));
        assertEquals(1, s.skipped().size(), "three crash fact sets, one report");
        assertEquals("switched_off", s.skipped().get(0).reason());
    }

    @Test
    void localRuleOnPlannedFactSkippedWithReason() throws Exception {
        String planned = "mc.tps.overworld.mspt";
        assertTrue(FactCatalogue.builtin().get(planned).orElseThrow().planned(), "this test needs a planned fact");
        Rulebook local = book(Source.LOCAL, rule("issue.plan.local", "issues", "severity: warning", MSPT));
        FindingSet set = findings(local, System::nanoTime).evaluate(FactSet.issues(SCOPE, facts()));
        assertEquals(List.of(), set.issues());
        assertEquals(1, set.skipped().size());
        SkippedRule skip = set.skipped().get(0);
        assertEquals("issue.plan.local", skip.ruleId());
        assertEquals("planned_fact", skip.reason());
        assertEquals(List.of(planned), skip.missingFacts());
        assertEquals(0, set.stats().rulesRun());
    }

    // ---- R11 T14: a switched-off group drops its built-in issue rules

    private static String groupRule(String id, String group) {
        return rule(id, "issues", "severity: warning", MSPT).replaceFirst("\n", "\ngroup: " + group + "\n");
    }

    private static dev.mcstatus.watchtower.core.config.WatchtowerConf conf(String text) {
        return dev.mcstatus.watchtower.core.config.WatchtowerConf.parse(text);
    }

    @Test
    void confOffDropsGroup() throws Exception {
        Rulebook b = book(Source.BUILTIN,
                groupRule("issue.world.probe", "WORLD_PRESSURE_ENABLED"),
                groupRule("issue.join.probe", "JOIN_CLINIC_ENABLED"),
                rule("issue.other.probe", "issues", "severity: warning", MSPT));
        RulebookService service = new RulebookService(b, LIMITS);
        Findings f = new Findings(service, System::nanoTime);
        FactSet in = FactSet.issues(SCOPE, msptFacts());

        assertEquals(3, f.evaluate(in).issues().size(), "no conf given: every group is on");
        service.useConf(conf("WORLD_PRESSURE_ENABLED=true\n"));
        assertEquals(3, f.evaluate(in).issues().size(), "true is on");

        service.useConf(conf("WORLD_PRESSURE_ENABLED=false\n"));
        FindingSet off = f.evaluate(in);
        assertEquals(2, off.issues().size());
        assertEquals(List.of("issue.world.probe"), off.skipped().stream().map(SkippedRule::ruleId).toList());
        assertEquals(SkippedRule.GROUP_OFF, off.skipped().get(0).reason());

        service.useConf(conf("WORLD_PRESSURE_ENABLED=OFF\nJOIN_CLINIC_ENABLED=0\n"));
        assertEquals(1, f.evaluate(in).issues().size(), "off and 0 also switch a group off, any case");

        service.useConf(conf("WORLD_PRESSURE_ENABLED=\n"));
        assertEquals(3, f.evaluate(in).issues().size(), "a blank value is not off");
    }

    @Test
    void aGroupSwitchOnlyTouchesBuiltInRules() throws Exception {
        Rulebook b = book(Source.LOCAL, groupRule("issue.world.mine", "WORLD_PRESSURE_ENABLED"));
        RulebookService service = new RulebookService(b, LIMITS);
        service.useConf(conf("WORLD_PRESSURE_ENABLED=false\n"));
        assertEquals(1, new Findings(service, System::nanoTime).evaluate(FactSet.issues(SCOPE, msptFacts()))
                .issues().size(), "an admin rule keeps running; only the built-in group is switched");
    }

    @Test
    void issueRulesRunBeforeCrashRulesInTheBudget() throws Exception {
        // One clock read costs 1.5 s against a 2 s budget: only the first rule fits. The issue pass goes first.
        Rulebook b = book(Source.BUILTIN,
                rule("issue.first.one", "issues", "severity: warning", MSPT),
                rule("crash.late.one", "crashes", "type: one", MSPT));
        FindingSet set = findings(b, step(Duration.ofMillis(1500)))
                .evaluate(new FactSet(SCOPE, List.of(msptFacts()), List.of(msptFacts()), null, null));
        assertEquals(1, set.issues().size(), "the issue rule ran first");
        assertEquals(0, set.crash().size());
    }

    @Test
    void builtInRulesRunBeforeLocalOnesWhenTheBudgetCutsThePass() throws Exception {
        // The local rule sorts first by id. One clock read costs 1.5 s against 2 s, so only one rule fits.
        Rulebook builtIn = book(Source.BUILTIN, rule("issue.zzz.builtin", "issues", "severity: warning", MSPT));
        Path localRoot = Files.createDirectories(root.resolve("local-side"));
        String y = rule("issue.aaa.local", "issues", "severity: warning", MSPT);
        Path p = localRoot.resolve("rules/issue/aaa/local.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, y, StandardCharsets.UTF_8);
        LoadResult local = RulebookLoader.loadFolder(localRoot, Source.LOCAL);
        assertEquals(List.of(), local.diagnostics());
        List<dev.mcstatus.watchtower.core.rulebook.Rule> all = new ArrayList<>(local.book().rules());
        all.addAll(builtIn.rules());
        Rulebook mixed = new Rulebook("b", "1", all, builtIn.limits(), builtIn.lists(), builtIn.text(),
                builtIn.factsRead());
        FindingSet set = findings(mixed, step(Duration.ofMillis(1500))).evaluate(FactSet.issues(SCOPE, msptFacts()));
        assertEquals(List.of("issue.zzz.builtin"), set.issues().stream().map(Finding::ruleId).toList());
        assertEquals(List.of("issue.aaa.local"), set.skipped().stream().map(SkippedRule::ruleId).toList());
        assertEquals(SkippedRule.BUDGET, set.skipped().get(0).reason());
    }
}
