package dev.mcstatus.watchtower.core.findings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The report seam (R15b spec 5.2, rulings D3 to D5): per asked id a row, "no row", or undecided. A rule that ran
 * and did not fire, or that the admin switched off, is "no row" and the frozen answer is never asked. A pause,
 * a scope skip, a time-out, a stall, an error, a broken book or a book without the id is undecided: the next book
 * answers, then the fallback.
 */
class ReportIssueRulesTest {

    private static final String X = "issue.test.probe";
    private static final String NEW = "issue.test.local-new";
    private static final Set<String> REPORT = Set.of("report", "both");

    @TempDir
    Path temp;

    @AfterEach
    void clear() {
        AdviceRules.install(null);
        RulebookText.install(null);
    }

    // ------------------------------------------------------------------ books and bags

    private static String rule(String id, String when, String severity, String window, String minecraft) {
        return "id: " + id + "\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"" + minecraft + "\"], loader: [\"all loaders\"] }\n"
                + "priority: 100\n"
                + "when: " + when + "\n"
                + "result: { severity: " + severity + (window == null ? "" : ", window: " + window) + " }\n"
                + "text: { title: Title of " + id + ", summary: Summary of " + id + " }\n";
    }

    private static String fires(String id, String severity, String window) {
        return rule(id, "{ fact: safe_restart.verdict, equals: go }", severity, window, "1.21.x");
    }

    private Rulebook folder(Source source, String... yamls) throws IOException {
        Path root = Files.createTempDirectory(temp, "book");
        for (String y : yamls) {
            String id = y.substring(4, y.indexOf('\n'));
            Path p = root.resolve("rules").resolve(id.replace('.', '/') + ".yaml");
            Files.createDirectories(p.getParent());
            Files.writeString(p, y, StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(root, source);
        assertEquals(List.of(), r.diagnostics());
        return new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead());
    }

    /** The installed book as the server builds it: the built-in book merged with the local rules and switches. */
    private static RulebookService merged(Rulebook builtin, Rulebook local, Switches switches) {
        return new RulebookService(RulebookSources.merge(builtin, local, switches));
    }

    private static Facts bag(String verdict) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        if (verdict != null) {
            b.put("safe_restart.verdict", verdict);
        }
        return b.put("insights.sufficient_data", false)
                .scope(new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0")).build();
    }

    private static Set<String> ids(String... id) {
        return new LinkedHashSet<>(List.of(id));
    }

    private static AdviceRules.Pass realPass() {
        return AdviceRules.passWith(null, "issues", REPORT);
    }

    /** Today's Java: says "critical row" for every id it is asked, and records each ask. */
    private static final class Frozen implements ReportIssueFallback {
        final List<String> asked = new ArrayList<>();

        @Override
        public AdviceDecision answer(String ruleId, Facts bag) {
            asked.add(ruleId);
            return new AdviceDecision(AdviceDecision.FALLBACK_ID, "", "", Map.of("severity", "critical"));
        }
    }

    private static void assertNoRow(AdviceDecision d, String id) {
        assertFalse(d.fromFallback(), id + " came from the fallback: " + d);
        assertEquals(id, d.ruleId());
        assertEquals("", d.severity(), "no row has no severity: " + d);
        assertEquals(AdviceDecision.noRow(id), d);
    }

    private static void assertRow(AdviceDecision d, String id, String severity) {
        assertFalse(d.fromFallback(), id + " came from the fallback: " + d);
        assertEquals(id, d.ruleId());
        assertEquals(severity, d.severity(), "row severity: " + d);
    }

    /** A pass that answers {@code book} with a fixed record and runs the real pass for every other book. */
    private static AdviceRules.Pass recordedFor(RulebookService book, Set<String> ran,
                                                Map<String, Set<String>> skipped) {
        AdviceRules.Pass real = realPass();
        return AdviceRules.Pass.recorded((svc, facts) -> svc == book
                ? new AdviceRules.PassRecord(List.of(), svc.current(), ran, skipped, true)
                : real.observe(svc, facts));
    }

    // ------------------------------------------------------------------ the named tests (spec 5.2)

    @Test
    void ranAndNoMatchIsNoRow() throws Exception {
        RulebookService builtin = new RulebookService(folder(Source.BUILTIN, fires(X, "warning", "report")));
        Frozen frozen = new Frozen();
        Map<String, AdviceDecision> all = ReportIssueRules.decideAll(null, builtin, ids(X), bag("wait"), frozen,
                realPass());
        assertNoRow(all.get(X), X);
        assertEquals(List.of(), frozen.asked, "the fallback is never asked for an id a rule decided");
        // Every fact the rule reads is absent: the rule cannot match, so it is "no row" too, not the fallback.
        Map<String, AdviceDecision> absent = ReportIssueRules.decideAll(null, builtin, ids(X), bag(null), frozen,
                realPass());
        assertNoRow(absent.get(X), X);
        assertEquals(List.of(), frozen.asked);
    }

    @Test
    void narrowingLocalRuleRemovesRow() throws Exception {
        Rulebook b = folder(Source.BUILTIN, fires(X, "warning", "report"));
        Rulebook l = folder(Source.LOCAL, rule(X, "{ all: [ { fact: safe_restart.verdict, equals: go },"
                + " { fact: insights.sufficient_data, equals: true } ] }", "warning", "report", "1.21.x"));
        Frozen frozen = new Frozen();
        Map<String, AdviceDecision> all = ReportIssueRules.decideAll(merged(b, l, Switches.none()),
                new RulebookService(b), ids(X), bag("go"), frozen, realPass());
        assertNoRow(all.get(X), X);
        assertEquals(List.of(), frozen.asked);
    }

    @Test
    void localRuleNarrowedOutOfTheReportWindowRemovesRow() throws Exception {
        // Ruling D32: a local copy whose window no longer includes "report" is the admin's "no report row".
        Frozen frozen = new Frozen();
        for (String builtinWindow : List.of("report", "both")) {
            Rulebook b = folder(Source.BUILTIN, fires(X, "warning", builtinWindow));
            Rulebook l = folder(Source.LOCAL, fires(X, "warning", "live"));
            Map<String, AdviceDecision> all = ReportIssueRules.decideAll(merged(b, l, Switches.none()),
                    new RulebookService(b), ids(X), bag("go"), frozen, realPass());
            assertNoRow(all.get(X), X);
        }
        assertEquals(List.of(), frozen.asked);
        // A built-in book whose own rule is live only still leaves the id undecided: today's answer.
        Rulebook liveOnly = folder(Source.BUILTIN, fires(X, "warning", null));
        AdviceDecision d = ReportIssueRules.decideAll(merged(liveOnly, folder(Source.LOCAL,
                fires(X, "warning", "live")), Switches.none()), new RulebookService(liveOnly), ids(X), bag("go"),
                frozen, realPass()).get(X);
        assertTrue(d.fromFallback(), d.toString());
    }

    @Test
    void switchedOffRaisesNoRow() throws Exception {
        Rulebook b = folder(Source.BUILTIN, fires(X, "warning", "report"));
        RulebookService builtin = new RulebookService(b);
        Frozen frozen = new Frozen();
        // The admin's switch: the merged book drops the rule, the built-in book still has it.
        RulebookService off = merged(b, null, new Switches(Map.of(X, false)));
        assertNoRow(ReportIssueRules.decideAll(off, builtin, ids(X), bag("go"), frozen, realPass()).get(X), X);
        // A local file that marks the rule disabled, read as its own book.
        RulebookService disabled = new RulebookService(folder(Source.LOCAL, "id: " + X + "\ndisabled: true\n"));
        assertNoRow(ReportIssueRules.decideAll(disabled, builtin, ids(X), bag("go"), frozen, realPass()).get(X),
                X);
        assertEquals(List.of(), frozen.asked);
        // Switched back on, the same rule raises its row.
        RulebookService on = merged(b, null, new Switches(Map.of(X, true)));
        assertRow(ReportIssueRules.decideAll(on, builtin, ids(X), bag("go"), frozen, realPass()).get(X), X,
                "warning");
    }

    @Test
    void scopeSkipFallsToBuiltin() throws Exception {
        Rulebook b = folder(Source.BUILTIN, fires(X, "warning", "report"));
        Rulebook l = folder(Source.LOCAL, rule(X, "{ fact: safe_restart.verdict, equals: go }", "info", "report",
                "1.20.x"));
        Frozen frozen = new Frozen();
        AdviceDecision d = ReportIssueRules.decideAll(merged(b, l, Switches.none()), new RulebookService(b), ids(X),
                bag("go"), frozen, realPass()).get(X);
        assertRow(d, X, "warning");
        assertEquals(List.of(), frozen.asked);
    }

    @Test
    void timeoutFallsToNextBookThenFallback() throws Exception {
        Rulebook b = folder(Source.BUILTIN, fires(X, "warning", "report"));
        RulebookService builtin = new RulebookService(b);
        RulebookService local = merged(b, folder(Source.LOCAL, fires(X, "info", "report")), Switches.none());
        Frozen frozen = new Frozen();
        AdviceRules.Pass localTimesOut = recordedFor(local, Set.of(), Map.of(X, Set.of("timeout")));
        assertRow(ReportIssueRules.decideAll(local, builtin, ids(X), bag("go"), frozen, localTimesOut).get(X), X,
                "warning");
        assertEquals(List.of(), frozen.asked);
        // Both books time out: today's answer.
        AdviceRules.Pass allTimeOut = AdviceRules.Pass.recorded((svc, facts) ->
                new AdviceRules.PassRecord(List.of(), svc.current(), Set.of(), Map.of(X, Set.of("timeout")), true));
        AdviceDecision d = ReportIssueRules.decideAll(local, builtin, ids(X), bag("go"), frozen, allTimeOut).get(X);
        assertTrue(d.fromFallback(), d.toString());
        assertEquals("critical", d.severity());
        assertEquals(List.of(X), frozen.asked);
    }

    @Test
    void brokenBookUsesFallback() throws Exception {
        Rulebook b = folder(Source.BUILTIN, fires(X, "warning", "report"));
        RulebookService builtin = new RulebookService(b);
        RulebookService local = merged(b, folder(Source.LOCAL, fires(X, "info", "report")), Switches.none());
        Frozen frozen = new Frozen();
        AdviceRules.Pass real = realPass();
        AdviceRules.Pass breaksLocal = AdviceRules.Pass.recorded((svc, facts) -> {
            if (svc == local) {
                throw new IllegalStateException("broken local book");
            }
            return real.observe(svc, facts);
        });
        assertRow(ReportIssueRules.decideAll(local, builtin, ids(X), bag("go"), frozen, breaksLocal).get(X), X,
                "warning");
        assertEquals(List.of(), frozen.asked);
        AdviceRules.Pass breaksAll = AdviceRules.Pass.recorded((svc, facts) -> {
            throw new IllegalStateException("broken");
        });
        AdviceDecision d = ReportIssueRules.decideAll(local, builtin, ids(X), bag("go"), frozen, breaksAll).get(X);
        assertTrue(d.fromFallback());
        assertEquals(List.of(X), frozen.asked);
    }

    @Test
    void liveRuleIgnored() throws Exception {
        RulebookService builtin = new RulebookService(folder(Source.BUILTIN, fires(X, "warning", null)));
        AdviceRules.PassRecord seen = realPass().observe(builtin, bag("go"));
        assertFalse(seen.ran().contains(X), "a live rule is not run by the report pass");
        assertEquals(List.of(), seen.findings());
        Frozen frozen = new Frozen();
        AdviceDecision d = ReportIssueRules.decideAll(null, builtin, ids(X), bag("go"), frozen, realPass()).get(X);
        assertTrue(d.fromFallback(), "the live rule does not answer for the report: " + d);
        assertEquals(List.of(X), frozen.asked);
    }

    @Test
    void bothRuleAnswers() throws Exception {
        RulebookService builtin = new RulebookService(folder(Source.BUILTIN, fires(X, "warning", "both")));
        Frozen frozen = new Frozen();
        assertRow(ReportIssueRules.decideAll(null, builtin, ids(X), bag("go"), frozen, realPass()).get(X), X,
                "warning");
        assertNoRow(ReportIssueRules.decideAll(null, builtin, ids(X), bag("wait"), frozen, realPass()).get(X), X);
        assertEquals(List.of(), frozen.asked);
    }

    @Test
    void localNewIdAppends() throws Exception {
        Rulebook b = folder(Source.BUILTIN, fires(X, "warning", "report"));
        Rulebook l = folder(Source.LOCAL, fires(NEW, "info", "report"));
        Frozen frozen = new Frozen();
        Map<String, AdviceDecision> all = ReportIssueRules.decideAll(merged(b, l, Switches.none()),
                new RulebookService(b), ids(X), bag("go"), frozen, realPass());
        assertRow(all.get(X), X, "warning");
        AdviceDecision added = all.get(NEW);
        assertRow(added, NEW, "info");
        assertEquals("Summary of " + NEW, added.data().get("summary"), "a local row uses its own summary");
        assertEquals(List.of(X, NEW), new ArrayList<>(all.keySet()), "asked ids first, then the added rows");
        // A local new id that does not fire adds nothing.
        Map<String, AdviceDecision> quiet = ReportIssueRules.decideAll(merged(b, l, Switches.none()),
                new RulebookService(b), ids(X), bag("wait"), frozen, realPass());
        assertEquals(Set.of(X), quiet.keySet());
        assertEquals(List.of(), frozen.asked);
    }

    @Test
    void oddSeverityUsesFallback() throws Exception {
        Rulebook b = folder(Source.BUILTIN, fires(X, "warning", "report"));
        RulebookService builtin = new RulebookService(b);
        RulebookService local = merged(b, folder(Source.LOCAL, fires(X, "info", "report")), Switches.none());
        // The loader only takes schema words, so the odd word comes from a stand-in pass (as for advice).
        Finding loud = new Finding(X, "issues", 100, Map.of("severity", "loud"), null, Map.of(), Source.LOCAL, "1",
                Map.of());
        AdviceRules.Pass real = realPass();
        AdviceRules.Pass pass = AdviceRules.Pass.recorded((svc, facts) -> svc == local
                ? new AdviceRules.PassRecord(List.of(loud), svc.current(), Set.of(X), Map.of(), true)
                : real.observe(svc, facts));
        Frozen frozen = new Frozen();
        AdviceDecision d = ReportIssueRules.decideAll(local, builtin, ids(X), bag("go"), frozen, pass).get(X);
        assertTrue(d.fromFallback(), "severity 'loud' is not a schema word, so the frozen answer stays: " + d);
        assertEquals(List.of(X), frozen.asked, "and the built-in book does not answer in its place");
    }

    // ------------------------------------------------------------------ rulings D3 to D5

    @Test
    void pausedRuleIsUndecided() throws Exception {
        Rulebook b = folder(Source.BUILTIN, fires(X, "warning", "report"));
        RulebookService local = merged(b, folder(Source.LOCAL, fires(X, "info", "report")), Switches.none());
        Frozen frozen = new Frozen();
        // RuleRunner reports an R57 pause with the reason word "switched_off"; that is not the admin's switch.
        AdviceRules.Pass paused = recordedFor(local, Set.of(), Map.of(X, Set.of("switched_off")));
        assertRow(ReportIssueRules.decideAll(local, new RulebookService(b), ids(X), bag("go"), frozen, paused)
                .get(X), X, "warning");
        // Paused in the only book: today's answer, not "no row".
        AdviceRules.Pass pausedOnly = AdviceRules.Pass.recorded((svc, facts) -> new AdviceRules.PassRecord(
                List.of(), svc.current(), Set.of(), Map.of(X, Set.of("switched_off")), true));
        RulebookService shipped = new RulebookService(b);
        AdviceDecision d = ReportIssueRules.decideAll(shipped, shipped, ids(X), bag("go"), frozen, pausedOnly)
                .get(X);
        assertTrue(d.fromFallback(), d.toString());
        assertEquals(List.of(X), frozen.asked);
    }

    @Test
    void ranThenTimeoutIsUndecided() throws Exception {
        Rulebook b = folder(Source.BUILTIN, fires(X, "warning", "report"));
        RulebookService builtin = new RulebookService(b);
        RulebookService local = merged(b, folder(Source.LOCAL, fires(X, "info", "report")), Switches.none());
        for (String reason : List.of("timeout", "stalled", "error")) {
            Frozen frozen = new Frozen();
            // The runner tells "ran" before the test, then the test times out, stalls or throws.
            AdviceRules.Pass pass = recordedFor(local, Set.of(X), Map.of(X, Set.of(reason)));
            assertRow(ReportIssueRules.decideAll(local, builtin, ids(X), bag("go"), frozen, pass).get(X), X,
                    "warning");
            assertEquals(List.of(), frozen.asked, reason);
        }
    }

    @Test
    void localCriticalCappedLikeLive() throws Exception {
        Rulebook b = folder(Source.BUILTIN, fires(X, "critical", "report"));
        Rulebook l = folder(Source.LOCAL, fires(NEW, "critical", "report"));
        Frozen frozen = new Frozen();
        Map<String, AdviceDecision> all = ReportIssueRules.decideAll(merged(b, l, Switches.none()),
                new RulebookService(b), ids(X, NEW), bag("go"), frozen, realPass());
        assertRow(all.get(X), X, "critical");
        assertNull(all.get(X).data().get("capped"), "a built-in critical is not lowered");
        assertRow(all.get(NEW), NEW, "warning");
        assertEquals(Boolean.TRUE, all.get(NEW).data().get("capped"), "a local critical stops at warning");
        // The same word the live pass gives for that finding.
        List<Finding> live = SeverityCeiling.cap(RuleKind.ISSUE,
                realPass().run(merged(b, l, Switches.none()), bag("go")));
        Map<String, Object> liveSeverity = new LinkedHashMap<>();
        live.forEach(f -> liveSeverity.put(f.ruleId(), f.result().get("severity")));
        assertEquals(liveSeverity.get(NEW), all.get(NEW).severity());
        assertEquals(liveSeverity.get(X), all.get(X).severity());
    }

    @Test
    void givenServiceWinsOverTheHolder() throws Exception {
        Rulebook b = folder(Source.BUILTIN, fires(X, "warning", "report"));
        RulebookService given = merged(b, folder(Source.LOCAL, fires(NEW, "info", "report")), Switches.none());
        RulebookService installed = merged(b, null, Switches.none());
        AdviceRules.install(installed);
        Frozen frozen = new Frozen();
        Map<String, AdviceDecision> fromGiven = ReportIssueRules.decideAll(given, bag("go"), ids(NEW), frozen, null);
        assertRow(fromGiven.get(NEW), NEW, "info");
        // No service given: the holder's book answers, and it has no rule with that id.
        Map<String, AdviceDecision> fromHolder = ReportIssueRules.decideAll(null, bag("go"), ids(NEW), frozen, null);
        assertTrue(fromHolder.get(NEW).fromFallback(), fromHolder.toString());
    }

    @Test
    void twoHeapOomReportsGiveOneRow() {
        // R66 T8: Metaspace got its own rule; a heap kind must still give exactly one row, the heap one.
        RulebookService shipped = RulebookService.builtin();
        Frozen frozen = new Frozen();
        int heapRows = 0;
        for (int report = 0; report < 2; report++) {
            Facts bag = Facts.builder(FactCatalogue.builtin()).put("report.memory.oom_kind", "heap")
                    .put("report.host.memory_steps", "Raise the memory limit.")
                    .scope(new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0")).build();
            Map<String, AdviceDecision> all = ReportIssueRules.decideAll(null, shipped, ids("issue.memory.oom-native", "issue.memory.oom-heap", "issue.memory.oom-metaspace"),
                    bag, frozen, realPass());
            long rows = all.values().stream().filter(d -> !d.severity().isEmpty()).count();
            assertEquals(1, rows, "one row per heap report: " + all);
            assertEquals("critical", all.get("issue.memory.oom-heap").severity());
            heapRows += (int) rows;
        }
        assertEquals(2, heapRows);
        assertEquals(List.of(), frozen.asked);
    }
}
