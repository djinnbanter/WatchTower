package dev.mcstatus.watchtower.core.report.dr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportDrFrozen;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.ReportIssueFallback;
import dev.mcstatus.watchtower.core.findings.ReportIssueRules;
import dev.mcstatus.watchtower.core.report.DrLogAnchorFinder;
import dev.mcstatus.watchtower.core.report.DrLogFileSelector;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * R15b task 13: the three DR bundle report rows are decided by the built-in rules {@code issue.server.crash-loop},
 * {@code issue.crash.report-missing} and {@code issue.mod.set-changed} (spec 5.3, call 5), the same as the old Java
 * conditions ({@link ReportDrFrozen}) at every grid point, never from the fallback. The rows keep HEAD's fields and
 * sentences byte for byte; only the ids are new.
 */
class ReportDrRulesTest {

    private static final ServerScope SCOPE = new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0");

    /** Records every ask and answers "no row", so a row from it can never pass for the rule's. */
    private static final class Sentinel implements ReportIssueFallback {
        final List<String> asked = new ArrayList<>();

        @Override
        public AdviceDecision answer(String ruleId, Facts bag) {
            asked.add(ruleId);
            return AdviceDecision.none();
        }
    }

    // ------------------------------------------------------------------ the grids

    /** null means the fact is absent. */
    private static final Object[] ATTEMPTS = {null, 0, 0.5, 1, 1.5, 2, 3};
    private static final Object[] MODS = {null, 0, 0.5, 1, 2};
    private static final Object[] FLAGS = {null, true, false};

    private static List<Facts> crashGrid() {
        List<Facts> out = new ArrayList<>();
        for (Object restarts : ATTEMPTS) {
            for (Object failures : ATTEMPTS) {
                for (Object logsOnly : ATTEMPTS) {
                    Facts.Builder b = Facts.builder(FactCatalogue.builtin()).scope(SCOPE);
                    put(b, DrCrashLoopAnalyzer.FACT_RESTART_ATTEMPTS, restarts);
                    put(b, DrCrashLoopAnalyzer.FACT_FAILURE_ATTEMPTS, failures);
                    put(b, DrCrashLoopAnalyzer.FACT_LOGS_ONLY_FAILURES, logsOnly);
                    out.add(b.build());
                }
            }
        }
        return out;
    }

    private static List<Facts> modGrid() {
        List<Facts> out = new ArrayList<>();
        for (Object added : MODS) {
            for (Object removed : MODS) {
                for (Object updated : MODS) {
                    for (Object named : FLAGS) {
                        Facts.Builder b = Facts.builder(FactCatalogue.builtin()).scope(SCOPE);
                        put(b, DrModListDiffAnalyzer.FACT_MODS_ADDED, added);
                        put(b, DrModListDiffAnalyzer.FACT_MODS_REMOVED, removed);
                        put(b, DrModListDiffAnalyzer.FACT_MODS_UPDATED, updated);
                        put(b, DrModListDiffAnalyzer.FACT_CHANGED_MOD_IN_ISSUE, named);
                        out.add(b.build());
                    }
                }
            }
        }
        return out;
    }

    private static void put(Facts.Builder b, String name, Object value) {
        if (value != null) {
            b.put(name, value);
        }
    }

    private static Map<String, AdviceDecision> builtin(Facts bag, Set<String> ids, ReportIssueFallback fallback) {
        return ReportIssueRules.decideAll(RulebookService.builtin(), bag, ids, fallback, null);
    }

    private static String describe(Facts bag, Set<String> names) {
        StringBuilder sb = new StringBuilder("{");
        for (String n : names) {
            sb.append(n.substring("report.dr.".length())).append('=')
                    .append(bag.get(n).map(String::valueOf).orElse("absent")).append(' ');
        }
        return sb.append('}').toString();
    }

    @Test
    void matchesFrozenOnGrid() {
        int points = 0;
        for (Facts bag : crashGrid()) {
            Map<String, AdviceDecision> got = builtin(bag, DrCrashLoopAnalyzer.REPORT_IDS, new Sentinel());
            for (String id : DrCrashLoopAnalyzer.REPORT_IDS) {
                assertEquals(ReportDrFrozen.INSTANCE.answer(id, bag).severity(), got.get(id).severity(),
                        id + " at " + describe(bag, DrCrashLoopAnalyzer.REPORT_FACT_NAMES));
                points++;
            }
        }
        for (Facts bag : modGrid()) {
            Map<String, AdviceDecision> got = builtin(bag, DrModListDiffAnalyzer.REPORT_IDS, new Sentinel());
            String id = DrModListDiffAnalyzer.SET_CHANGED_ID;
            assertEquals(ReportDrFrozen.INSTANCE.answer(id, bag).severity(), got.get(id).severity(),
                    id + " at " + describe(bag, DrModListDiffAnalyzer.REPORT_FACT_NAMES));
            points++;
        }
        assertEquals(7 * 7 * 7 * 2 + 5 * 5 * 5 * 3, points);
    }

    @Test
    void notFromFallback() {
        for (Facts bag : crashGrid()) {
            Sentinel sentinel = new Sentinel();
            Map<String, AdviceDecision> got = builtin(bag, DrCrashLoopAnalyzer.REPORT_IDS, sentinel);
            for (String id : DrCrashLoopAnalyzer.REPORT_IDS) {
                assertFalse(got.get(id).fromFallback(), id + " came from the fallback at "
                        + describe(bag, DrCrashLoopAnalyzer.REPORT_FACT_NAMES));
            }
            assertEquals(List.of(), sentinel.asked);
        }
        for (Facts bag : modGrid()) {
            Sentinel sentinel = new Sentinel();
            Map<String, AdviceDecision> got = builtin(bag, DrModListDiffAnalyzer.REPORT_IDS, sentinel);
            assertFalse(got.get(DrModListDiffAnalyzer.SET_CHANGED_ID).fromFallback(),
                    "came from the fallback at " + describe(bag, DrModListDiffAnalyzer.REPORT_FACT_NAMES));
            assertEquals(List.of(), sentinel.asked);
        }
    }

    /**
     * Ruling D34: each analyzer's {@code REPORT_FACT_NAMES} is what {@code FactSupplyTest} counts as produced, so it
     * must be exactly the facts the analyzer puts in its bag: every name is put on some input, and nothing else is.
     */
    @Test
    void reportFactNamesAreWhatTheBagHolds() {
        Set<String> crash = new LinkedHashSet<>();
        Set<String> mods = new LinkedHashSet<>();
        for (int n : new int[] {0, 3}) {
            Facts c = DrCrashLoopAnalyzer.reportBag(n, n, n, SCOPE);
            crash.addAll(c.own());
            assertEquals((double) n, ((Number) c.get(DrCrashLoopAnalyzer.FACT_LOGS_ONLY_FAILURES).orElseThrow())
                    .doubleValue());
            assertEquals(SCOPE, c.scope());
            for (boolean flag : new boolean[] {false, true}) {
                Facts m = DrModListDiffAnalyzer.reportBag(n, n, n, flag, SCOPE);
                mods.addAll(m.own());
                assertEquals(flag, m.get(DrModListDiffAnalyzer.FACT_CHANGED_MOD_IN_ISSUE).orElseThrow());
                assertEquals((double) n, ((Number) m.get(DrModListDiffAnalyzer.FACT_MODS_UPDATED).orElseThrow())
                        .doubleValue());
            }
        }
        assertEquals(DrCrashLoopAnalyzer.REPORT_FACT_NAMES, crash);
        assertEquals(DrModListDiffAnalyzer.REPORT_FACT_NAMES, mods);
        for (Set<String> names : List.of(DrCrashLoopAnalyzer.REPORT_FACT_NAMES, DrModListDiffAnalyzer.REPORT_FACT_NAMES)) {
            for (String name : names) {
                assertTrue(name.startsWith("report.dr."), name);
                assertTrue(FactCatalogue.builtin().get(name).isPresent(), "facts.json lacks " + name);
            }
        }
    }

    // ------------------------------------------------------------------ the rows

    private static JsonObject failureLine(int n) {
        JsonObject ev = new JsonObject();
        ev.addProperty("file", "logs/regular/latest-" + n + ".log");
        ev.addProperty("line", 10 + n);
        ev.addProperty("quote", "[main/ERROR] Mod loading has failed " + n);
        return ev;
    }

    private static DrLogCorrelation.AttemptCorrelation attempt(int n, DrLogCorrelation.CorrelationStatus status,
                                                              boolean failure) {
        return new DrLogCorrelation.AttemptCorrelation(n, "2026-11-12T10:0" + n + ":00Z", List.of(), List.of(),
                List.of(), status, "", failure, failure ? failureLine(n) : null);
    }

    private static final DrLogFileSelector.DrLogSelection NO_FILES = new DrLogFileSelector.DrLogSelection(List.of(),
            List.of(), List.of(), java.time.Instant.parse("2026-11-12T09:00:00Z"), 1440,
            DrLogAnchorFinder.POLICY_SINCE_LAST_START, DrLogAnchorFinder.LogAnchor.notFound(),
            DrLogAnchorFinder.AnchorStatus.not_found);

    /** Three attempts, two failing, one of those with no crash report, and a crash naming the mod {@code create}. */
    private static JsonObject crashLoopFacts() {
        JsonObject facts = new JsonObject();
        JsonObject optional = new JsonObject();
        JsonArray crashes = new JsonArray();
        JsonObject c = new JsonObject();
        c.addProperty("suspect_mod_id", "Create");
        crashes.add(c);
        optional.add("crash_summaries", crashes);
        facts.add("optional", optional);
        return facts;
    }

    private static final DrLogCorrelation.CorrelationResult THREE = new DrLogCorrelation.CorrelationResult(List.of(
            attempt(1, DrLogCorrelation.CorrelationStatus.complete, true),
            attempt(2, DrLogCorrelation.CorrelationStatus.logs_only, true),
            attempt(3, DrLogCorrelation.CorrelationStatus.complete, false)));

    private static DrModListDiffAnalyzer.ModChange change(String id, String type) {
        return new DrModListDiffAnalyzer.ModChange(id, type, "added".equals(type) ? null : "1.0",
                "removed".equals(type) ? null : "1.1", "logs/regular/latest.log", 40);
    }

    private static DrModListDiffAnalyzer.ModDiffResult diff(List<DrModListDiffAnalyzer.ModChange> added,
                                                            List<DrModListDiffAnalyzer.ModChange> removed,
                                                            List<DrModListDiffAnalyzer.ModChange> updated) {
        return new DrModListDiffAnalyzer.ModDiffResult(null, null, added, removed, updated,
                !added.isEmpty() || !removed.isEmpty() || !updated.isEmpty());
    }

    /** One issue already in the report names the added mod {@code pride}. */
    private static JsonObject factsNaming(String text) {
        JsonObject facts = new JsonObject();
        JsonArray issues = new JsonArray();
        JsonObject i = new JsonObject();
        i.addProperty("id", "issue.mod.load-failed");
        i.addProperty("message", text);
        issues.add(i);
        facts.add("issues", issues);
        return facts;
    }

    private static List<JsonObject> issues(JsonObject facts) {
        List<JsonObject> out = new ArrayList<>();
        if (facts.has("issues")) {
            facts.getAsJsonArray("issues").forEach(e -> out.add(e.getAsJsonObject()));
        }
        return out;
    }

    private static JsonObject only(JsonObject facts, String id) {
        List<JsonObject> rows = issues(facts).stream().filter(r -> id.equals(r.get("id").getAsString())).toList();
        assertEquals(1, rows.size(), id + " rows: " + rows);
        return rows.get(0);
    }

    /**
     * The rows as HEAD (d2f0df3) wrote them, field for field and in field order, with the old ids swapped for the
     * new ones (call 5). The JSON is built from HEAD's literals by hand.
     */
    @Test
    void rowsEqualHead() {
        JsonObject facts = crashLoopFacts();
        DrCrashLoopAnalyzer.applyToFacts(facts, THREE, NO_FILES);
        assertEquals("{\"id\":\"issue.server.crash-loop\",\"severity\":\"critical\",\"active\":true,"
                        + "\"message\":\"3 restart attempts since last successful start — server appears stuck in a crash"
                        + " loop. Repeated mod signal: create.\",\"fix\":\"Fix the root cause (often a mod or config from"
                        + " the latest crash/log), then restart once.\",\"fix_steps\":[\"Fix the root cause (often a mod or"
                        + " config from the latest crash/log), then restart once.\"]}",
                only(facts, DrCrashLoopAnalyzer.CRASH_LOOP_ID).toString());
        assertEquals("{\"id\":\"issue.crash.report-missing\",\"severity\":\"warning\",\"active\":true,"
                        + "\"message\":\"1 restart attempt(s) show failure in logs but no crash report was written.\","
                        + "\"fix\":\"Check panel/OOM killer logs; crash-reports/ may be empty for hard kills — use bundled"
                        + " regular/debug logs.\",\"fix_steps\":[\"Check panel/OOM killer logs; crash-reports/ may be empty"
                        + " for hard kills — use bundled regular/debug logs.\"],\"evidence\":["
                        + failureLine(2) + "]}",
                only(facts, DrCrashLoopAnalyzer.REPORT_MISSING_ID).toString());
        assertEquals(2, issues(facts).size());

        // One attempt, failing, with a crash report: no row of either id.
        JsonObject one = new JsonObject();
        DrCrashLoopAnalyzer.applyToFacts(one, new DrLogCorrelation.CorrelationResult(List.of(
                attempt(1, DrLogCorrelation.CorrelationStatus.complete, true))), NO_FILES);
        assertEquals(List.of(), issues(one));

        // Two attempts, no mod named: the message has no mod part.
        JsonObject two = new JsonObject();
        DrCrashLoopAnalyzer.applyToFacts(two, new DrLogCorrelation.CorrelationResult(List.of(
                attempt(1, DrLogCorrelation.CorrelationStatus.crash_only, false),
                attempt(2, DrLogCorrelation.CorrelationStatus.crash_only, false))), NO_FILES);
        assertEquals("2 restart attempts since last successful start — server appears stuck in a crash loop.",
                only(two, DrCrashLoopAnalyzer.CRASH_LOOP_ID).get("message").getAsString());
        assertEquals(1, issues(two).size());

        // Mod set: an added mod named in an issue makes it critical; field order and the evidence cap of 5.
        JsonObject named = factsNaming("Mod pride failed to load");
        List<DrModListDiffAnalyzer.ModChange> added = List.of(change("pride", "added"), change("jei", "added"),
                change("a1", "added"), change("a2", "added"));
        DrModListDiffAnalyzer.applyToFacts(named, diff(added, List.of(change("old", "removed")),
                List.of(change("create", "updated"))), DrLogAnchorFinder.LogAnchor.notFound());
        StringBuilder ev = new StringBuilder();
        for (String q : List.of("pride added", "jei added", "a1 added", "a2 added", "old removed")) {
            ev.append(ev.length() == 0 ? "" : ",").append("{\"file\":\"logs/regular/latest.log\",\"line\":40,\"quote\":\"")
                    .append(q).append("\"}");
        }
        assertEquals("{\"id\":\"issue.mod.set-changed\",\"severity\":\"critical\",\"active\":true,"
                        + "\"message\":\"Mod set changed since last successful start: +4 added -1 removed ~1 updated\","
                        + "\"fix\":\"Review added/removed/updated mods since the last successful boot. Revert recent mod"
                        + " changes and restart the server.\",\"fix_steps\":[\"Review added/removed/updated mods since the"
                        + " last successful boot.\",\"Revert recent mod changes and restart the server.\"],"
                        + "\"evidence\":[" + ev + "]}",
                only(named, DrModListDiffAnalyzer.SET_CHANGED_ID).toString());

        // A removed mod named in an issue does not count (HEAD read added and updated only).
        JsonObject removedOnly = factsNaming("Mod old was missing");
        DrModListDiffAnalyzer.applyToFacts(removedOnly, diff(List.of(), List.of(change("old", "removed")), List.of()),
                DrLogAnchorFinder.LogAnchor.notFound());
        JsonObject r = only(removedOnly, DrModListDiffAnalyzer.SET_CHANGED_ID);
        assertEquals("warning", r.get("severity").getAsString());
        assertEquals("Mod set changed since last successful start: -1 removed", r.get("message").getAsString());

        JsonObject updatedOnly = new JsonObject();
        DrModListDiffAnalyzer.applyToFacts(updatedOnly, diff(List.of(), List.of(), List.of(change("create", "updated"))),
                DrLogAnchorFinder.LogAnchor.notFound());
        assertEquals("Mod set changed since last successful start: ~1 updated",
                only(updatedOnly, DrModListDiffAnalyzer.SET_CHANGED_ID).get("message").getAsString());

        JsonObject addedOnly = new JsonObject();
        DrModListDiffAnalyzer.applyToFacts(addedOnly, diff(List.of(change("jei", "added")), List.of(), List.of()),
                DrLogAnchorFinder.LogAnchor.notFound());
        assertEquals("Mod set changed since last successful start: +1 added",
                only(addedOnly, DrModListDiffAnalyzer.SET_CHANGED_ID).get("message").getAsString());

        // No change: no row, and the diff block is still written.
        JsonObject none = new JsonObject();
        DrModListDiffAnalyzer.applyToFacts(none, diff(List.of(), List.of(), List.of()),
                DrLogAnchorFinder.LogAnchor.notFound());
        assertEquals(List.of(), issues(none));
        assertTrue(none.getAsJsonObject("optional").has("dr_mod_diff"));
    }

    /**
     * The crash-loop row's {@code evidence} as HEAD built it: an attempt's own failure line, or else the first failure
     * line read from its regular log, in attempt order.
     */
    @Test
    void crashLoopEvidenceEqualsHead(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        Path log = dir.resolve("latest.log");
        Files.writeString(log, "[10:00:00] [Server thread/INFO]: Starting\n"
                + "   [10:00:01] [main/ERROR] Mod loading has failed   \n", StandardCharsets.UTF_8);
        String entry = "logs/regular/latest.log";
        DrLogFileSelector.DrLogSelection oneLog = new DrLogFileSelector.DrLogSelection(
                List.of(new DrLogFileSelector.SelectedLogFile(log, entry, "regular", 0L)), List.of(), List.of(),
                java.time.Instant.parse("2026-11-12T09:00:00Z"), 1440, DrLogAnchorFinder.POLICY_SINCE_LAST_START,
                DrLogAnchorFinder.LogAnchor.notFound(), DrLogAnchorFinder.AnchorStatus.not_found);
        DrLogCorrelation.CorrelationResult two = new DrLogCorrelation.CorrelationResult(List.of(
                new DrLogCorrelation.AttemptCorrelation(1, "2026-11-12T10:01:00Z", List.of(entry), List.of(), List.of(),
                        DrLogCorrelation.CorrelationStatus.complete, "", true, failureLine(1)),
                new DrLogCorrelation.AttemptCorrelation(2, "2026-11-12T10:02:00Z", List.of(entry), List.of(), List.of(),
                        DrLogCorrelation.CorrelationStatus.complete, "", true, null)));
        JsonObject facts = new JsonObject();
        DrCrashLoopAnalyzer.applyToFacts(facts, two, oneLog);
        assertEquals("{\"id\":\"issue.server.crash-loop\",\"severity\":\"critical\",\"active\":true,"
                        + "\"message\":\"2 restart attempts since last successful start — server appears stuck in a crash"
                        + " loop.\",\"fix\":\"Fix the root cause (often a mod or config from the latest crash/log), then"
                        + " restart once.\",\"fix_steps\":[\"Fix the root cause (often a mod or config from the latest"
                        + " crash/log), then restart once.\"],\"evidence\":[" + failureLine(1)
                        + ",{\"file\":\"logs/regular/latest.log\",\"line\":2,"
                        + "\"quote\":\"[10:00:01] [main/ERROR] Mod loading has failed\"}]}",
                only(facts, DrCrashLoopAnalyzer.CRASH_LOOP_ID).toString());
        assertEquals(1, issues(facts).size());
    }

    @Test
    void sentencesByteIdentical() {
        Rulebook book = RulebookService.builtinBook();
        assertEquals("{attempts} restart attempts since last successful start — server appears stuck in a crash loop.",
                book.text().get("text.issue.dr_crash_loop_attempts"));
        assertEquals("Multiple failure signals detected since last successful start.",
                book.text().get("text.issue.dr_crash_loop_signals"));
        assertEquals("Repeated mod signal: {mod}.", book.text().get("text.issue.dr_crash_loop_mod"));
        assertEquals("Fix the root cause (often a mod or config from the latest crash/log), then restart once.",
                book.text().get("text.issue.dr_crash_loop_fix"));
        assertEquals("{count} restart attempt(s) show failure in logs but no crash report was written.",
                book.text().get("text.issue.dr_report_missing"));
        assertEquals("Check panel/OOM killer logs; crash-reports/ may be empty for hard kills — use bundled"
                + " regular/debug logs.", book.text().get("text.issue.dr_report_missing_fix"));
        assertEquals("Mod set changed since last successful start: {changes}",
                book.text().get("text.issue.dr_mod_set_changed"));
        assertEquals("+{count} added", book.text().get("text.issue.dr_mods_added"));
        assertEquals("-{count} removed", book.text().get("text.issue.dr_mods_removed"));
        assertEquals("~{count} updated", book.text().get("text.issue.dr_mods_updated"));
        assertEquals("Review added/removed/updated mods since the last successful boot.",
                book.text().get("text.issue.dr_mod_set_fix_review"));
        assertEquals("Revert recent mod changes and restart the server.",
                book.text().get("text.issue.dr_mod_set_fix_revert"));
    }

    /** Call 5: the rows carry the rule ids, and no old DR id literal is left in the two analyzers. */
    @Test
    void newIdsOnly() throws Exception {
        JsonObject facts = crashLoopFacts();
        DrCrashLoopAnalyzer.applyToFacts(facts, THREE, NO_FILES);
        DrModListDiffAnalyzer.applyToFacts(facts, diff(List.of(change("jei", "added")), List.of(), List.of()),
                DrLogAnchorFinder.LogAnchor.notFound());
        assertEquals(List.of("issue.server.crash-loop", "issue.crash.report-missing", "issue.mod.set-changed"),
                issues(facts).stream().map(r -> r.get("id").getAsString()).sorted((a, b) -> order(a) - order(b)).toList());
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/core/report");
        if (!Files.exists(src)) {
            src = Path.of("watchtower-core").resolve(src);
        }
        for (String file : List.of("dr/DrCrashLoopAnalyzer.java", "dr/DrModListDiffAnalyzer.java")) {
            String text = Files.readString(src.resolve(file), StandardCharsets.UTF_8);
            for (String old : List.of("\"CRASH_LOOP\"", "\"MISSING_CRASH_REPORT\"", "\"MOD_SET_CHANGED\"")) {
                assertFalse(text.contains(old), file + " still names " + old);
            }
        }
    }

    private static int order(String id) {
        return List.of("issue.server.crash-loop", "issue.crash.report-missing", "issue.mod.set-changed").indexOf(id);
    }

    @Test
    void switchedOffRuleRemovesItsRow() {
        Rulebook b = RulebookService.builtinBook();
        RulebookService off = new RulebookService(RulebookSources.merge(b, null, new Switches(Map.of(
                DrCrashLoopAnalyzer.CRASH_LOOP_ID, false, DrModListDiffAnalyzer.SET_CHANGED_ID, false))));
        JsonObject facts = crashLoopFacts();
        DrCrashLoopAnalyzer.applyToFacts(facts, THREE, NO_FILES, off, null);
        DrModListDiffAnalyzer.applyToFacts(facts, diff(List.of(change("jei", "added")), List.of(), List.of()),
                DrLogAnchorFinder.LogAnchor.notFound(), off, null);
        assertEquals(List.of(DrCrashLoopAnalyzer.REPORT_MISSING_ID),
                issues(facts).stream().map(r -> r.get("id").getAsString()).toList());
        assertTrue(facts.getAsJsonObject("optional").has("dr_mod_diff"), "the diff block is still written");
    }
}
