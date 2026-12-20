package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The one sequence behind every report: gather, build, contribute, freeze, supply facts, evaluate. */
class ReportPipelineTest {

    private static final String ISSUE_RULE = """
            id: issue.test.disk-high
            shows_on: issues
            applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
            priority: 50
            when: { fact: system.disk_use_pct, above: 90 }
            result: { severity: warning }
            text: { title: Disk is nearly full, summary: "The disk is {system.disk_use_pct} percent full." }
            """;

    private static final String OLD_MC_ISSUE_RULE = """
            id: issue.test.old-minecraft-only
            shows_on: issues
            applies_to: { minecraft: ["1.20.x"], loader: ["all loaders"] }
            priority: 50
            when: { fact: system.disk_use_pct, above: 90 }
            result: { severity: warning }
            text: { title: Old Minecraft only, summary: Never raised on 1.21. }
            """;

    private static final String ADVICE_RULE = """
            id: advice.test.has-verdict
            shows_on: advice
            applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
            priority: 50
            when: { not: { fact: safe_restart.verdict, equals: no-such-verdict } }
            result: { verdict: ok, severity: info }
            text: { title: Restart advice, summary: The restart advisor ran. }
            """;

    @TempDir
    Path temp;

    private RulebookService service(String... rules) throws IOException {
        Path root = temp.resolve("book");
        Files.createDirectories(root.resolve("rules"));
        for (String yaml : rules) {
            String id = yaml.lines().findFirst().orElseThrow().substring("id: ".length());
            Path p = root.resolve("rules").resolve(id.replace('.', '/') + ".yaml");
            Files.createDirectories(p.getParent());
            Files.writeString(p, yaml, StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        return new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(),
                r.book().factsRead()));
    }

    private JsonObject staging(String minecraftVersion) throws IOException {
        JsonObject staging = FactsAssemblyCases.serverStaging(temp.resolve("server"), false);
        staging.getAsJsonObject("meta").addProperty("minecraft_version", minecraftVersion);
        staging.getAsJsonObject("meta").addProperty("loader", "neoforge");
        return staging;
    }

    private static JsonObject opsCache(int diskPct) {
        return JsonParser.parseString("{\"disk_jump\":{\"disk_use_pct\":" + diskPct + "}}").getAsJsonObject();
    }

    private ReportInputs inputs(JsonObject staging, JsonObject ops) {
        return new ReportInputs(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits(), List.of(), ops);
    }

    @Test
    void runFreezesTheDocumentAndEvaluatesIssueAndAdviceRules() throws Exception {
        ReportPipeline pipeline = new ReportPipeline(
                new Findings(service(ISSUE_RULE, ADVICE_RULE), System::nanoTime));

        ReportPipeline.ReportResult result = pipeline.run(inputs(staging("1.21.1"), opsCache(95)));

        assertTrue(result.facts().isFrozen());
        assertEquals(List.of("issue.test.disk-high"), result.findings().issues().stream().map(Finding::ruleId).toList());
        assertEquals(List.of("advice.test.has-verdict"), result.findings().advice().stream().map(Finding::ruleId).toList());
        assertEquals("The disk is 95 percent full.", result.findings().issues().get(0).text().summary());
    }

    private static String windowRule(String id, String window) {
        return "id: " + id + "\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: system.disk_use_pct, above: 90 }\n"
                + "result: { severity: warning" + (window == null ? "" : ", window: " + window) + " }\n"
                + "text: { title: T, summary: S }\n";
    }

    @Test
    void opsCachePassRunsLiveAndBoth() throws Exception {
        ReportPipeline pipeline = new ReportPipeline(new Findings(service(
                windowRule("issue.test.win-live", null),
                windowRule("issue.test.win-both", "both"),
                windowRule("issue.test.win-report", "report")), System::nanoTime));

        ReportPipeline.ReportResult result = pipeline.run(inputs(staging("1.21.1"), opsCache(95)));

        assertEquals(FindingsState.CHECKED, result.findingsState());
        assertEquals(List.of("issue.test.win-both", "issue.test.win-live"),
                result.findings().issues().stream().map(Finding::ruleId).sorted().toList());
        assertTrue(result.findings().skipped().stream().noneMatch(s -> "issue.test.win-report".equals(s.ruleId())),
                "a report-window rule is not unchecked in the ops-cache pass");
    }

    @Test
    void noOpsCacheMeansTheIssueKindIsNotRun() throws Exception {
        ReportPipeline pipeline = new ReportPipeline(new Findings(service(ISSUE_RULE), System::nanoTime));

        ReportPipeline.ReportResult result = pipeline.run(inputs(staging("1.21.1"), null));

        assertEquals(List.of(), result.findings().issues());
    }

    @Test
    void theScopeComesFromTheFactsMeta() throws Exception {
        ReportPipeline pipeline = new ReportPipeline(
                new Findings(service(ISSUE_RULE, OLD_MC_ISSUE_RULE), System::nanoTime));

        ReportPipeline.ReportResult on121 = pipeline.run(inputs(staging("1.21.1"), opsCache(95)));
        ReportPipeline.ReportResult on120 = pipeline.run(inputs(staging("1.20.1"), opsCache(95)));

        assertEquals(List.of("issue.test.disk-high"), on121.findings().issues().stream().map(Finding::ruleId).toList());
        assertEquals(List.of("issue.test.disk-high", "issue.test.old-minecraft-only"),
                on120.findings().issues().stream().map(Finding::ruleId).sorted().toList());
    }

    @Test
    void theFrozenDocumentRefusesALaterWrite() throws Exception {
        ReportPipeline pipeline = new ReportPipeline(new Findings(service(), System::nanoTime));

        ReportPipeline.ReportResult result = pipeline.run(inputs(staging("1.21.1"), null));

        JsonObject copy = result.facts().json();
        copy.addProperty("changed_after_freeze", true);
        assertTrue(!result.facts().json().has("changed_after_freeze"));
        assertThrows(IllegalStateException.class,
                () -> result.facts().writerFor("late", java.util.Set.of("late")).set("late", copy));
    }

    @Test
    void noOpsCacheIsReportedAsIssuesNotChecked() throws Exception {
        ReportPipeline pipeline = new ReportPipeline(new Findings(service(ISSUE_RULE), System::nanoTime));

        assertEquals(FindingsState.ISSUES_NOT_CHECKED,
                pipeline.run(inputs(staging("1.21.1"), null)).findingsState());
        assertEquals(FindingsState.ISSUES_NOT_CHECKED,
                pipeline.run(inputs(staging("1.21.1"), new JsonObject())).findingsState());
        assertEquals(FindingsState.CHECKED,
                pipeline.run(inputs(staging("1.21.1"), opsCache(10))).findingsState());
    }

    @Test
    void aFailureInTheFindingsStepKeepsTheFacts() throws Exception {
        ReportPipeline pipeline = new ReportPipeline(new Findings(service(ISSUE_RULE), System::nanoTime),
                in -> {
                    throw new IllegalStateException("supply broke");
                });

        ReportPipeline.ReportResult result = pipeline.run(inputs(staging("1.21.1"), opsCache(95)));

        assertEquals(FindingsState.FAILED, result.findingsState());
        assertTrue(result.facts().isFrozen());
        assertTrue(result.facts().json().has("meta"));
        assertEquals(List.of(), result.findings().issues());
        assertEquals(List.of(), result.findings().advice());
    }

    @Test
    void aFailedFindingsStepKeepsItsCause() throws Exception {
        ReportPipeline pipeline = new ReportPipeline(new Findings(service(ISSUE_RULE), System::nanoTime),
                in -> {
                    throw new IllegalStateException("supply broke");
                });

        ReportPipeline.ReportResult failed = pipeline.run(inputs(staging("1.21.1"), opsCache(95)));
        ReportPipeline.ReportResult fine = new ReportPipeline(new Findings(service(ISSUE_RULE), System::nanoTime))
                .run(inputs(staging("1.21.1"), opsCache(95)));

        assertEquals(FindingsState.FAILED, failed.findingsState());
        assertEquals("IllegalStateException: supply broke", failed.findingsError());
        assertEquals("", fine.findingsError());
    }

    @Test
    void ruleMadeRowsAndNoticesDoNotCountInIssuesOpenCount() throws Exception {
        String rule = """
                id: issue.test.many-open
                shows_on: issues
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                priority: 50
                when: { fact: issues.open_count, at_least: 3 }
                result: { severity: warning }
                text: { title: Many open, summary: Three or more open. }
                """;
        JsonObject cache = new JsonObject();
        IssuesLiveStore.writeAll(cache, List.of(
                IssuesLiveRecord.builder().id("disk.low").severity("warning").build(),
                IssuesLiveRecord.builder().id("mods.old").severity("warning").build(),
                IssuesLiveRecord.builder().id("issue.test.other").ruleId("issue.test.other").build(),
                IssuesLiveRecord.builder().id("issue.rulebook.load-error").build()), null);
        ReportPipeline pipeline = new ReportPipeline(new Findings(service(rule), System::nanoTime));

        ReportPipeline.ReportResult result = pipeline.run(inputs(staging("1.21.1"), cache));

        assertEquals(List.of(), result.findings().issues());
    }

    /**
     * R15b spec 5.1: a {@code both} rule can fire twice in one report, its live branch in the ops-cache pass and
     * its report branch in the seam. The report merge keeps one row per key, on the row the live pass raised.
     */
    @Test
    void bothRuleOneRowPerReport() throws Exception {
        java.nio.file.Path fx = dev.mcstatus.watchtower.core.rulebook.RulebookGoldenRecorder.fixturesRoot();
        JsonObject staging = JsonParser.parseString(Files.readString(
                fx.resolve("rulebook-golden/inputs/staging/log-stale.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject ops = JsonParser.parseString(
                "{\"log_stale\":{\"active\":true,\"message\":\"Log quiet for 30 minutes.\"}}").getAsJsonObject();
        RulebookService builtin = RulebookService.builtin();
        ReportPipeline.ReportResult result = new ReportPipeline(new Findings(builtin, System::nanoTime))
                .run(new ReportInputs(staging, java.time.Instant.parse("2026-07-28T15:00:00Z"),
                        FactsAssemblyCases.limits(), List.of(), ops));

        // The live branch fires in the ops-cache pass ...
        assertEquals(List.of("issue.log.stale"), result.findings().issues().stream().map(Finding::ruleId)
                .filter("issue.log.stale"::equals).toList());
        // ... and the report branch in the seam, once.
        java.util.List<String> reportIds = new java.util.ArrayList<>();
        result.facts().json().getAsJsonArray("issues")
                .forEach(i -> reportIds.add(i.getAsJsonObject().get("id").getAsString()));
        assertEquals(1, reportIds.stream().filter("issue.log.stale"::equals).count(), reportIds.toString());

        // The live pass's row, then the report merge: one row for the key.
        String now = "2026-07-28T15:00:00Z";
        List<IssuesLiveRecord> ledger = dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise(ops.deepCopy(),
                List.of(), builtin, now);
        assertEquals(1, ledger.stream().filter(r -> "issue.log.stale".equals(r.id())).count(),
                ledger.toString());
        // The report's own row for the issue (the facts "issues" list; a report never writes the ledger):
        // its id is the key, with its severity and message.
        JsonObject written = null;
        for (com.google.gson.JsonElement i : result.facts().json().getAsJsonArray("issues")) {
            if ("issue.log.stale".equals(i.getAsJsonObject().get("id").getAsString())) {
                written = i.getAsJsonObject();
            }
        }
        IssuesLiveRecord reportRow = IssuesLiveRecord.builder().id(written.get("id").getAsString())
                .key(written.get("id").getAsString()).severity(written.get("severity").getAsString())
                .message(written.get("message").getAsString())
                .source(dev.mcstatus.watchtower.core.ops.IssuesLiveSchema.SOURCE_CATCHUP).build();
        dev.mcstatus.watchtower.core.ops.issues.Pass merge = dev.mcstatus.watchtower.core.ops.issues.Pass
                .builder(dev.mcstatus.watchtower.core.ops.issues.IssueKeys.REPORT,
                        dev.mcstatus.watchtower.core.ops.issues.IssueKeys.REPORT, now)
                .ops(ops.deepCopy()).detected(List.of(reportRow)).enrich(true).prune(false).build();
        List<IssuesLiveRecord> merged = new dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle(
                FactsAssemblyCases.limits()).apply(ledger, merge);
        assertEquals(1, merged.stream().filter(r -> "issue.log.stale".equals(r.id())).count(),
                merged.toString());
    }
}
