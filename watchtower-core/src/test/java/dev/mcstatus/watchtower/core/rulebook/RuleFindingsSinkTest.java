package dev.mcstatus.watchtower.core.rulebook;

import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleFindingsSinkTest {

    private static Finding finding(String id, String showsOn, Source src, Map<String, Object> result) {
        return new Finding(id, showsOn, 50, result, new Text("t", "s", "d", List.of()),
                Map.of(), src, "1", Map.of());
    }

    private static Facts facts(String name, String value) {
        return Facts.builder(FactCatalogue.builtin()).put(name, value).build();
    }

    @Test
    void builtinCriticalStays() {
        Finding f = finding("issue.example.demo", "issues", Source.BUILTIN, Map.of("severity", "critical"));
        Finding out = RuleFindingsSink.capSeverity(List.of(f)).get(0);
        assertEquals("critical", out.result().get("severity"));
        assertFalse(out.result().containsKey("capped"));
    }

    @Test
    void localCriticalBecomesWarning() {
        Finding f = finding("issue.example.demo", "issues", Source.LOCAL, Map.of("severity", "CRITICAL"));
        List<Finding> in = List.of(f);
        Finding out = RuleFindingsSink.capSeverity(in).get(0);
        assertEquals("warning", out.result().get("severity"));
        assertEquals(Boolean.TRUE, out.result().get("capped"));
        assertEquals("CRITICAL", in.get(0).result().get("severity"));
        assertFalse(in.get(0).result().containsKey("capped"));
    }

    @Test
    void infoStaysInfo() {
        Finding f = finding("issue.example.demo", "issues", Source.OFFICIAL, Map.of("severity", "info"));
        Finding out = RuleFindingsSink.capSeverity(List.of(f)).get(0);
        assertEquals("info", out.result().get("severity"));
        assertFalse(out.result().containsKey("capped"));
    }

    @Test
    void unknownSeverityWordBecomesWarningOnCards() {
        JsonObject a = new JsonObject();
        new RuleFindingsSink().toInsights(List.of(cardFinding("insight.example.demo", "insights", Source.LOCAL,
                Map.of("severity", "oom"), Map.of())), new InsightsOut(a));
        assertEquals("warning", a.getAsJsonArray("insights").get(0).getAsJsonObject().get("severity").getAsString());

        new RuleFindingsSink().toInsights(List.of(cardFinding("insight.example.demo", "insights", Source.LOCAL,
                Map.of("severity", " INFO "), Map.of())), new InsightsOut(a));
        assertEquals("info", a.getAsJsonArray("insights").get(1).getAsJsonObject().get("severity").getAsString());

        JsonObject meta = new JsonObject();
        new RuleFindingsSink().toAdvice(List.of(cardFinding("advice.example.demo", "advice", Source.LOCAL,
                Map.of("verdict", "wait", "severity", "doom"), Map.of())), new AdviceOut(meta));
        assertEquals("warning", meta.getAsJsonArray("rule_advice").get(0).getAsJsonObject()
                .get("severity").getAsString());
        JsonObject none = new JsonObject();
        new RuleFindingsSink().toAdvice(List.of(cardFinding("advice.example.demo", "advice", Source.LOCAL,
                Map.of("verdict", "wait"), Map.of())), new AdviceOut(none));
        assertEquals("info", none.getAsJsonArray("rule_advice").get(0).getAsJsonObject()
                .get("severity").getAsString());
    }

    @Test
    void issueKeyIsRuleId() {
        Finding f = finding("issue.example.demo", "issues", Source.LOCAL, Map.of("severity", "warning"));
        assertEquals("issue.example.demo", RuleFindingsSink.issueKey(f, facts("server.loader", "x")));
    }

    @Test
    void issueKeySanitizesSuffix() {
        Finding f = finding("issue.example.demo", "issues", Source.LOCAL,
                Map.of("severity", "warning", "key_suffix", List.of("external_kill.subtype")));
        assertEquals("issue.example.demo.notch-name",
                RuleFindingsSink.issueKey(f, facts("external_kill.subtype", "Notch.Name")));
        assertEquals("issue.example.demo.a-b",
                RuleFindingsSink.issueKey(f, facts("external_kill.subtype", "A--B")));
        assertEquals("issue.example.demo",
                RuleFindingsSink.issueKey(f, facts("external_kill.subtype", "--- ")));
    }

    @Test
    void raisingSkipsLegacyId() {
        Finding f = finding("mypack/my-rule", "issues", Source.LOCAL, Map.of("severity", "warning"));
        assertTrue(RuleFindingsSink.raising(List.of(f)).isEmpty());
    }

    @Test
    void raisingSkipsWordingOnly() {
        assertTrue(RuleFindingsSink.raising(List.of(
                finding("issue.example.demo", "issues", Source.LOCAL, Map.of()))).isEmpty());
        assertTrue(RuleFindingsSink.raising(List.of(
                finding("advice.example.demo", "advice", Source.LOCAL, Map.of()))).isEmpty());
        assertTrue(RuleFindingsSink.raising(List.of(
                finding("crash.example.demo", "crashes", Source.LOCAL, Map.of()))).isEmpty());
    }

    @Test
    void raisingKeepsRealFinding() {
        Finding f = finding("issue.example.demo", "issues", Source.LOCAL, Map.of("severity", "warning"));
        assertEquals(1, RuleFindingsSink.raising(List.of(f)).size());
        assertEquals(1, RuleFindingsSink.raising(List.of(
                finding("advice.example.demo", "advice", Source.LOCAL, Map.of("verdict", "wait")))).size());
        assertEquals(1, RuleFindingsSink.raising(List.of(
                finding("crash.example.demo", "crashes", Source.LOCAL, Map.of("type", "oom")))).size());
    }

    @Test
    void noticeIdsMatch() {
        assertTrue(RuleFindingsSink.isRulebookNotice("issue.rulebook.held-back"));
        assertTrue(RuleFindingsSink.isRulebookNotice("ISSUE.RULEBOOK.UPDATE-FAILED"));
        assertFalse(RuleFindingsSink.isRulebookNotice("DISK_HIGH"));
        assertFalse(RuleFindingsSink.isRulebookNotice(null));
        assertEquals(20, RuleFindingsSink.OPEN_CAP);
    }

    // ------------------------------------------------------------------ crashes

    private static final String CRASH_ID = "crash.example.demo";

    private static JsonObject crashRow(String matchedId, String kind) {
        JsonObject row = new JsonObject();
        row.addProperty("failure_kind", kind);
        if (matchedId != null) {
            row.addProperty("rule_id", matchedId);
        }
        return row;
    }

    private static Finding crashFinding(Source src, Map<String, Object> result) {
        return finding(CRASH_ID, "crashes", src, result);
    }

    @Test
    void builtinHitGetsNoSourceButItsSentence() {
        JsonObject row = crashRow(CRASH_ID, "mod_runtime");
        new RuleFindingsSink().toCrashes(
                List.of(crashFinding(Source.BUILTIN, Map.of("type", "example_kind"))),
                new CrashRows(row, Set.of()));
        assertEquals(false, row.has("rule_source"));
        assertEquals("s", row.get("rule_summary").getAsString());
    }

    @Test
    void ownerSentenceWinsOverAHigherPriorityOne() {
        JsonObject row = crashRow(CRASH_ID, "mod_runtime");
        Finding other = new Finding("crash.other.demo", "crashes", 99, Map.of("type", "other_kind"),
                new Text("t", "other sentence", "d", List.of()), Map.of(), Source.BUILTIN, "1", Map.of());
        new RuleFindingsSink().toCrashes(
                List.of(other, crashFinding(Source.BUILTIN, Map.of("type", "example_kind"))),
                new CrashRows(row, Set.of()));
        assertEquals("s", row.get("rule_summary").getAsString());
    }

    @Test
    void aCauseNamingRuleSentenceComesBeforeTheOwners() {
        JsonObject row = crashRow(CRASH_ID, "mod_runtime");
        Finding names = new Finding("crash.world.demo", "crashes", 60, Map.of("confidence", "high"),
                new Text("t", "where it crashed", "d", List.of()), Map.of(), Source.BUILTIN, "1", Map.of());
        new RuleFindingsSink().toCrashes(
                List.of(crashFinding(Source.BUILTIN, Map.of("type", "example_kind")), names),
                new CrashRows(row, Set.of()));
        assertEquals("where it crashed", row.get("rule_summary").getAsString());
    }

    @Test
    void anotherCrashRuleSentenceStandsWhenTheOwnerHasNone() {
        JsonObject row = crashRow(CRASH_ID, "mod_runtime");
        Finding owner = new Finding(CRASH_ID, "crashes", 50, Map.of(),
                new Text("t", " ", "d", List.of()), Map.of(), Source.BUILTIN, "1", Map.of());
        Finding low = new Finding("crash.other.low", "crashes", 10, Map.of(),
                new Text("t", "low sentence", "d", List.of()), Map.of(), Source.BUILTIN, "1", Map.of());
        Finding high = new Finding("crash.other.high", "crashes", 80, Map.of(),
                new Text("t", "high sentence", "d", List.of()), Map.of(), Source.BUILTIN, "1", Map.of());
        new RuleFindingsSink().toCrashes(List.of(owner, low, high), new CrashRows(row, Set.of()));
        assertEquals("high sentence", row.get("rule_summary").getAsString());
    }


    @Test
    void aSentenceBuiltFromRawCrashTextIsNotShown() {
        JsonObject row = crashRow(CRASH_ID, "mod_runtime");
        Finding raw = new Finding(CRASH_ID, "crashes", 90, Map.of(),
                new Text("t", "Crash said: secret words", "d", List.of()), Map.of(), Source.BUILTIN, "1", Map.of(), true);
        Finding clean = new Finding("crash.other.low", "crashes", 10, Map.of(),
                new Text("t", "clean sentence", "d", List.of()), Map.of(), Source.BUILTIN, "1", Map.of());
        new RuleFindingsSink().toCrashes(List.of(raw, clean), new CrashRows(row, Set.of()));
        assertEquals("clean sentence", row.get("rule_summary").getAsString());
    }

    @Test
    void onlyRawTextSentencesGiveNoKey() {
        JsonObject row = crashRow(CRASH_ID, "mod_runtime");
        Finding raw = new Finding(CRASH_ID, "crashes", 90, Map.of(),
                new Text("t", "Crash said: secret words", "d", List.of()), Map.of(), Source.BUILTIN, "1", Map.of(), true);
        new RuleFindingsSink().toCrashes(List.of(raw), new CrashRows(row, Set.of()));
        assertEquals(false, row.has("rule_summary"));
    }

    @Test
    void aLongSentenceIsCutAt300OnAWordBoundary() {
        JsonObject row = crashRow(CRASH_ID, "mod_runtime");
        String word = "alpha ";
        String longText = word.repeat(80).strip();
        Finding f = new Finding(CRASH_ID, "crashes", 50, Map.of(),
                new Text("t", longText, "d", List.of()), Map.of(), Source.BUILTIN, "1", Map.of());
        new RuleFindingsSink().toCrashes(List.of(f), new CrashRows(row, Set.of()));
        String out = row.get("rule_summary").getAsString();
        assertTrue(out.length() <= 300, "length " + out.length());
        assertTrue(out.length() > 280);
        assertTrue(out.endsWith("alpha"), out);
    }
    @Test
    void noSentenceNoKey() {
        JsonObject row = crashRow(CRASH_ID, "mod_runtime");
        Finding blank = new Finding(CRASH_ID, "crashes", 50, Map.of(),
                new Text("t", "", "d", List.of()), Map.of(), Source.BUILTIN, "1", Map.of());
        new RuleFindingsSink().toCrashes(List.of(blank), new CrashRows(row, Set.of()));
        assertEquals(false, row.has("rule_summary"));
    }

    @Test
    void localHitGetsSource() {
        JsonObject row = crashRow(CRASH_ID, "mod_runtime");
        new RuleFindingsSink().toCrashes(
                List.of(crashFinding(Source.LOCAL, Map.of("type", "example_kind"))),
                new CrashRows(row, Set.of()));
        assertEquals("local", row.get("rule_source").getAsString());
    }

    @Test
    void officialHitGetsSource() {
        JsonObject row = crashRow(CRASH_ID, "unknown");
        new RuleFindingsSink().toCrashes(
                List.of(crashFinding(Source.OFFICIAL, Map.of("type", "example_kind"))),
                new CrashRows(row, Set.of()));
        assertEquals("official", row.get("rule_source").getAsString());
    }

    @Test
    void legacyHitUntouched() {
        JsonObject row = crashRow(CRASH_ID, "mod_runtime");
        JsonObject before = row.deepCopy();
        new RuleFindingsSink().toCrashes(
                List.of(crashFinding(Source.LOCAL, Map.of("type", "example_kind"))),
                new CrashRows(row, Set.of(CRASH_ID)));
        assertEquals(before, row);
    }

    @Test
    void noMatchedIdUntouched() {
        JsonObject row = crashRow(null, "unknown");
        JsonObject before = row.deepCopy();
        new RuleFindingsSink().toCrashes(
                List.of(crashFinding(Source.LOCAL, Map.of("type", "example_kind"))),
                new CrashRows(row, Set.of()));
        assertEquals(before, row);
    }

    @Test
    void kindNeverWritten() {
        JsonObject row = crashRow(CRASH_ID, "mod_runtime");
        new RuleFindingsSink().toCrashes(
                List.of(crashFinding(Source.LOCAL, Map.of("type", "example_kind", "override", true))),
                new CrashRows(row, Set.of()));
        assertEquals("mod_runtime", row.get("failure_kind").getAsString());
        assertEquals(CRASH_ID, row.get("rule_id").getAsString());
        // Only the two labels are added: rule_source and rule_summary.
        assertEquals(4, row.size());
    }

    @Test
    void otherPageFindingIgnored() {
        JsonObject row = crashRow(CRASH_ID, "mod_runtime");
        JsonObject before = row.deepCopy();
        new RuleFindingsSink().toCrashes(
                List.of(finding(CRASH_ID, "issues", Source.LOCAL, Map.of("severity", "warning"))),
                new CrashRows(row, Set.of()));
        assertEquals(before, row);
    }

    // ---- insights and advice (R4 task 6)

    private static Finding cardFinding(String id, String showsOn, Source src, Map<String, Object> result,
            Map<String, Object> data) {
        return new Finding(id, showsOn, 50, result, new Text("Title", "Summary", "Detail", List.of("Step one")),
                data, src, "1", Map.of());
    }

    private static JsonObject parse(String json) {
        return com.google.gson.JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    void insightAppends() {
        JsonObject a = parse("{\"insights\":[{\"id\":\"sticky_lag\"}]}");
        Finding f = cardFinding("insight.example.demo", "insights", Source.LOCAL, Map.of("severity", "info"), Map.of());
        new RuleFindingsSink().toInsights(List.of(f), new InsightsOut(a));
        var arr = a.getAsJsonArray("insights");
        assertEquals(2, arr.size());
        assertEquals("{\"id\":\"sticky_lag\"}", arr.get(0).toString());
        JsonObject c = arr.get(1).getAsJsonObject();
        assertEquals("insight.example.demo", c.get("id").getAsString());
        assertEquals("insight.example.demo", c.get("rule_id").getAsString());
        assertEquals("local", c.get("rule_source").getAsString());
        assertEquals("performance", c.get("tab").getAsString());
        assertEquals("Title", c.get("title").getAsString());
        assertEquals("Detail", c.get("detail").getAsString());
        assertFalse(c.has("capped"));
        JsonObject b = new JsonObject();
        Finding g = cardFinding("insight.example.demo", "insights", Source.LOCAL,
                Map.of("severity", "info", "card", "storage"), Map.of());
        new RuleFindingsSink().toInsights(List.of(g), new InsightsOut(b));
        assertEquals("storage", b.getAsJsonArray("insights").get(0).getAsJsonObject().get("tab").getAsString());
    }

    @Test
    void insightNoFindingLeavesBytes() {
        String json = "{\"insights\":[{\"id\":\"a\"}],\"x\":1}";
        JsonObject a = parse(json);
        Finding other = cardFinding("advice.example.demo", "advice", Source.LOCAL, Map.of("verdict", "wait"), Map.of());
        new RuleFindingsSink().toInsights(List.of(other), new InsightsOut(a));
        assertEquals(json, a.toString());
        JsonObject empty = new JsonObject();
        new RuleFindingsSink().toInsights(List.of(), new InsightsOut(empty));
        assertEquals("{}", empty.toString());
    }

    @Test
    void adviceCreatesArray() {
        JsonObject meta = parse("{\"safe_restart\":{\"verdict\":\"go\"}}");
        Finding f = cardFinding("advice.example.demo", "advice", Source.OFFICIAL,
                Map.of("verdict", "wait"), Map.of("copy", " -Xmx6G"));
        new RuleFindingsSink().toAdvice(List.of(f), new AdviceOut(meta));
        assertEquals("{\"verdict\":\"go\"}", meta.get("safe_restart").toString());
        JsonObject c = meta.getAsJsonArray("rule_advice").get(0).getAsJsonObject();
        assertEquals("wait", c.get("verdict").getAsString());
        assertEquals(" -Xmx6G", c.get("copy").getAsString());
        assertEquals("official", c.get("rule_source").getAsString());
        assertEquals("Step one", c.getAsJsonArray("fix_steps").get(0).getAsString());
    }

    @Test
    void adviceOmittedWhenEmpty() {
        JsonObject meta = new JsonObject();
        new RuleFindingsSink().toAdvice(List.of(), new AdviceOut(meta));
        assertFalse(meta.has("rule_advice"));
        Finding noCopy = cardFinding("advice.example.demo", "advice", Source.LOCAL, Map.of("verdict", "go"), Map.of());
        new RuleFindingsSink().toAdvice(List.of(noCopy), new AdviceOut(meta));
        assertFalse(meta.getAsJsonArray("rule_advice").get(0).getAsJsonObject().has("copy"));
    }

    @Test
    void cardSurvivesDashboardBuild() {
        java.time.Instant now = java.time.Instant.now();
        List<JsonObject> rows = new java.util.ArrayList<>();
        int minutes = 14 * 24 * 60;
        for (int i = 0; i < minutes; i += 5) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(minutes - 1L - i, java.time.temporal.ChronoUnit.MINUTES).toString());
            row.addProperty("mspt_avg", 20.0 + (i % 7));
            row.addProperty("players_max", 2 + (i % 3));
            row.addProperty("tps_avg", 19.5);
            rows.add(row);
        }
        JsonObject before = dev.mcstatus.watchtower.core.analyze.PerformanceDashboardBuilder
                .build(rows, "7d", 50, 19.5, null, limits());
        JsonObject out = dev.mcstatus.watchtower.core.analyze.PerformanceDashboardBuilder
                .build(rows, "7d", 50, 19.5, null, limits());
        int n = out.getAsJsonArray("insights").size();
        Finding f = cardFinding("insight.example.demo", "insights", Source.LOCAL, Map.of("severity", "info"), Map.of());
        new RuleFindingsSink().toInsights(List.of(f), new InsightsOut(out));
        var arr = out.getAsJsonArray("insights");
        assertEquals(n + 1, arr.size());
        assertEquals("insight.example.demo", arr.get(n).getAsJsonObject().get("rule_id").getAsString());
        for (int i = 0; i < n; i++) {
            assertEquals(before.getAsJsonArray("insights").get(i), arr.get(i));
        }
    }

    @Test
    void cappedInsightSaysSo() {
        Finding f = cardFinding("insight.example.demo", "insights", Source.LOCAL, Map.of("severity", "critical"), Map.of());
        JsonObject a = new JsonObject();
        new RuleFindingsSink().toInsights(RuleFindingsSink.capSeverity(List.of(f)), new InsightsOut(a));
        JsonObject c = a.getAsJsonArray("insights").get(0).getAsJsonObject();
        assertEquals("warning", c.get("severity").getAsString());
        assertTrue(c.get("capped").getAsBoolean());
        assertEquals("Detail " + RuleFindingsSink.CAP_NOTE, c.get("detail").getAsString());
    }

    @Test
    void cappedAdviceSaysSo() {
        Finding f = cardFinding("advice.example.demo", "advice", Source.LOCAL,
                Map.of("verdict", "wait", "severity", "critical"), Map.of());
        JsonObject m = new JsonObject();
        new RuleFindingsSink().toAdvice(RuleFindingsSink.capSeverity(List.of(f)), new AdviceOut(m));
        JsonObject c = m.getAsJsonArray("rule_advice").get(0).getAsJsonObject();
        assertEquals("warning", c.get("severity").getAsString());
        assertTrue(c.get("capped").getAsBoolean());
        assertEquals("Summary " + RuleFindingsSink.CAP_NOTE, c.get("summary").getAsString());
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    // ---- R11 T3: built-in rows (D3 fingerprint, cap exemption, D15 fallback)

    private static final String NOW = "2026-11-09T12:00:00Z";

    private static List<IssuesLiveRecord> run(RuleFindingsSink sink, List<Finding> findings, Facts facts,
            List<IssuesLiveRecord> ledger) {
        return sink.toIssues(findings, facts, new JsonObject(), ledger, NOW);
    }

    private static IssuesLiveRecord rowOf(List<IssuesLiveRecord> rows, String key) {
        for (IssuesLiveRecord r : rows) {
            if (r.key().equalsIgnoreCase(key)) {
                return r;
            }
        }
        return null;
    }

    @Test
    void builtinRowsSkipCap() {
        List<Finding> builtin = new java.util.ArrayList<>();
        List<Finding> local = new java.util.ArrayList<>();
        for (int i = 0; i < 25; i++) {
            builtin.add(finding("issue.example.b" + i, "issues", Source.BUILTIN, Map.of("severity", "warning")));
            local.add(finding("issue.example.l" + i, "issues", Source.LOCAL, Map.of("severity", "warning")));
        }
        List<IssuesLiveRecord> rows = run(new RuleFindingsSink(), builtin, facts("server.loader", "x"), List.of());
        long open = rows.stream().filter(r -> IssuesLiveSchema.STATUS_OPEN.equals(r.status())).count();
        assertEquals(25, open);
        assertEquals(null, rowOf(rows, RuleFindingsSink.HELD_BACK_ID));

        // R4's local cap stays: 20 rows plus the held-back notice.
        List<IssuesLiveRecord> capped = run(new RuleFindingsSink(), local, facts("server.loader", "x"), List.of());
        long localOpen = capped.stream().filter(r -> r.ruleId().startsWith("issue.example.l")).count();
        assertEquals(20, localOpen);
        assertTrue(rowOf(capped, RuleFindingsSink.HELD_BACK_ID) != null);
    }

    @Test
    void builtinRowFingerprintIgnoresVersion() {
        Finding v1 = new Finding("issue.example.demo", "issues", 50, Map.of("severity", "warning"),
                new Text("t", "s", "d", List.of()), Map.of(), Source.BUILTIN, "1", Map.of());
        Finding v2 = new Finding("issue.example.demo", "issues", 50, Map.of("severity", "warning"),
                new Text("t", "s", "d", List.of()), Map.of(), Source.BUILTIN, "2", Map.of());
        Facts none = facts("server.loader", "x");
        IssuesLiveRecord a = rowOf(run(new RuleFindingsSink(), List.of(v1), none, List.of()), "issue.example.demo");
        IssuesLiveRecord b = rowOf(run(new RuleFindingsSink(), List.of(v2), none, List.of()), "issue.example.demo");
        assertEquals(a.evidenceFingerprint(), b.evidenceFingerprint());
        assertFalse(a.evidenceFingerprint().contains("@"));

        // Official and local rows keep ruleId@version.
        Finding local = new Finding("issue.example.demo", "issues", 50, Map.of("severity", "warning"),
                new Text("t", "s", "d", List.of()), Map.of(), Source.LOCAL, "2", Map.of());
        IssuesLiveRecord l = rowOf(run(new RuleFindingsSink(), List.of(local), none, List.of()), "issue.example.demo");
        assertEquals("issue.example.demo@2", l.evidenceFingerprint());
    }

    @Test
    void fingerprintFactsReopenOnChange() {
        Map<String, Object> result = Map.of("severity", "warning", "fingerprint", List.of("external_kill.killed_at"));
        Finding f = finding("issue.example.demo", "issues", Source.BUILTIN, result);
        RuleFindingsSink sink = new RuleFindingsSink();
        Facts t1 = facts("external_kill.killed_at", "2026-11-09T10:00:00Z");
        List<IssuesLiveRecord> rows = run(sink, List.of(f), t1, List.of());
        IssuesLiveRecord first = rowOf(rows, "issue.example.demo");
        assertTrue(first.evidenceFingerprint().contains("2026-11-09T10:00:00Z"), first.evidenceFingerprint());

        List<IssuesLiveRecord> reviewed = List.of(first.toBuilder().status(IssuesLiveSchema.STATUS_REVIEWED).build());
        List<IssuesLiveRecord> same = run(sink, List.of(f), t1, reviewed);
        assertEquals(IssuesLiveSchema.STATUS_REVIEWED, rowOf(same, "issue.example.demo").status());

        Facts t2 = facts("external_kill.killed_at", "2026-11-09T11:30:00Z");
        List<IssuesLiveRecord> again = run(sink, List.of(f), t2, reviewed);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, rowOf(again, "issue.example.demo").status());
    }

    private Rulebook loadedBook(String yaml, java.nio.file.Path root)
            throws java.io.IOException {
        java.nio.file.Path p = root.resolve("rules/issue/example/demo.yaml");
        java.nio.file.Files.createDirectories(p.getParent());
        java.nio.file.Files.writeString(p, yaml, java.nio.charset.StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root, Source.OFFICIAL, RulebookLoader.TestHook.NONE);
        assertEquals(List.of(), r.diagnostics());
        return new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead());
    }

    private static final RunLimits RUN_LIMITS =
            new RunLimits(java.time.Duration.ofMillis(100), java.time.Duration.ofSeconds(5), 262_144);

    private static String demoRule(String result) {
        return "id: issue.example.demo\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: external_kill.subtype, present: true }\n"
                + "result: " + result + "\n"
                + "text: { title: T, summary: S }\n";
    }

    private static Facts killFacts(String subtype) {
        return Facts.builder(FactCatalogue.builtin()).put("external_kill.subtype", subtype)
                .scope(new ServerScope("1.21.1", "neoforge")).build();
    }

    @Test
    void severityFromFactFallsBack(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)
            throws java.io.IOException {
        Rulebook book = loadedBook(demoRule("{ severity: { from: external_kill.subtype, fallback: info } }"), root);
        // The fact holds a word that is not a severity: the rule's own fallback word is used, not warning.
        Finding odd = RuleRunner.run(book, killFacts("oom"), RUN_LIMITS, () -> 0L).findings().get(0);
        IssuesLiveRecord row = rowOf(run(new RuleFindingsSink(), List.of(odd), killFacts("oom"), List.of()),
                "issue.example.demo");
        assertEquals("info", row.severity());
        // A fact that is a severity word still wins over the fallback.
        Finding real = RuleRunner.run(book, killFacts("critical"), RUN_LIMITS, () -> 0L).findings().get(0);
        assertEquals("critical", String.valueOf(real.result().get("severity")));
    }

    private LoadResult loadRaw(String yaml, java.nio.file.Path root) throws java.io.IOException {
        java.nio.file.Path p = root.resolve("rules/issue/example/demo.yaml");
        java.nio.file.Files.createDirectories(p.getParent());
        java.nio.file.Files.writeString(p, yaml, java.nio.charset.StandardCharsets.UTF_8);
        return RulebookLoader.loadFolder(root, Source.OFFICIAL, RulebookLoader.TestHook.NONE);
    }

    // ---- R11 T5 / A8: the fingerprint is a list, and a missing fact keeps its place

    @Test
    void scalarFingerprintIsRefusedAtLoad(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)
            throws java.io.IOException {
        LoadResult r = loadRaw(demoRule("{ severity: warning, fingerprint: external_kill.subtype }"), root);
        assertEquals(0, r.book().rules().size());
        assertTrue(r.diagnostics().stream().anyMatch(d -> d.level() == Diagnostic.Level.ERROR
                && d.message().contains("fingerprint")), r.diagnostics().toString());
    }

    @Test
    void unknownFingerprintFactIsRefusedAtLoad(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)
            throws java.io.IOException {
        LoadResult r = loadRaw(demoRule("{ severity: warning, fingerprint: [external_kill.no_such_fact] }"), root);
        assertEquals(0, r.book().rules().size());
        assertTrue(r.diagnostics().stream().anyMatch(d -> d.message().startsWith(Diagnostic.UNKNOWN_FACT
                + "external_kill.no_such_fact")), r.diagnostics().toString());
    }

    @Test
    void absentFingerprintFactWritesPlaceholder() {
        Map<String, Object> result = Map.of("severity", "warning",
                "fingerprint", List.of("external_kill.subtype", "external_kill.killed_at"));
        Finding f = finding("issue.example.demo", "issues", Source.BUILTIN, result);
        Facts onlyTime = facts("external_kill.killed_at", "2026-11-09T10:00:00Z");
        Facts onlySubtype = facts("external_kill.subtype", "2026-11-09T10:00:00Z");
        String a = RuleFindingsSink.fingerprint(f, onlyTime);
        String b = RuleFindingsSink.fingerprint(f, onlySubtype);
        assertEquals("issue.example.demo|-|2026-11-09T10:00:00Z", a);
        assertEquals("issue.example.demo|2026-11-09T10:00:00Z|-", b);
        assertFalse(a.equals(b));
    }

    // ---- R11 T5 / A9: a conf hold-down reaches built-in rule rows

    @Test
    void confHoldDownReachesBuiltinRuleRows() {
        Rulebook base = RulebookService.builtin().current();
        Map<String, LimitDef> defs = new java.util.LinkedHashMap<>(base.limitDefs());
        defs.put("limit.issue.hold_down_passes", new LimitDef(2, "test.hold_down_passes", false, null, null));
        defs.put("limit.issue.hold_down_minutes", new LimitDef(10, "test.hold_down_minutes", false, null, null));
        Rulebook book = new Rulebook(base.id(), base.version(), base.rules(), base.limits(), base.lists(),
                base.text(), base.factsRead(), base.minWatchtower(), base.maxWatchtower(), defs,
                base.limitSources(), base.listSources(), base.textSources(), base.textArgs(), null);
        LimitResolver live = new LimitResolver(book,
                Map.of("test.hold_down_passes", "1", "test.hold_down_minutes", "0"));

        IssuesLiveRecord row = IssuesLiveRecord.builder().id("issue.disk.jump").key("issue.disk.jump")
                .ruleId("issue.disk.jump").ruleSource("builtin").ruleResolveAfter(1).severity("warning")
                .message("m").status(IssuesLiveSchema.STATUS_OPEN).window("live")
                .firstSeen("2026-11-09T11:00:00Z").lastSeen("2026-11-09T11:55:00Z").build();
        Facts none = facts("server.loader", "x");

        JsonObject doc1 = new JsonObject();
        doc1.add("disk_jump", new JsonObject());
        List<IssuesLiveRecord> held = new RuleFindingsSink().toIssues(List.of(), f -> none, doc1, List.of(row), NOW,
                Set.of(), false, new RuleFindingsSink.PassInputs(
                        dev.mcstatus.watchtower.core.ops.DetectorSettings.allOn(), true, 0));
        assertEquals(IssuesLiveSchema.STATUS_OPEN, rowOf(held, "issue.disk.jump").status());

        JsonObject doc2 = new JsonObject();
        doc2.add("disk_jump", new JsonObject());
        List<IssuesLiveRecord> gone = new RuleFindingsSink().toIssues(List.of(), f -> none, doc2, List.of(row), NOW,
                Set.of(), false, new RuleFindingsSink.PassInputs(
                        dev.mcstatus.watchtower.core.ops.DetectorSettings.allOn(), true, 0, live));
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, rowOf(gone, "issue.disk.jump").status());
    }

    @Test
    void fingerprintListLoadsAndFlowsToFinding(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)
            throws java.io.IOException {
        Rulebook book = loadedBook(
                demoRule("{ severity: warning, fingerprint: [external_kill.subtype] }"), root);
        assertTrue(book.factsRead().contains("external_kill.subtype"));
        Finding f = RuleRunner.run(book, killFacts("oom"), RUN_LIMITS, () -> 0L).findings().get(0);
        assertEquals(List.of("external_kill.subtype"), f.result().get("fingerprint"));
    }
}
