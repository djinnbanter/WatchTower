package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.ScorecardBuilder;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatusProjectionTest {

    @Test
    void removingTheOnlyCriticalIssueRewindsToHealthy() {
        JsonArray withCritical = new JsonArray();
        withCritical.add(issue("critical", false));
        // R64 12a: an open issue no longer sets the status; it feeds the count and the worst severity only.
        assertEquals("ok", ofRows(withCritical, 0, false).status());
        assertEquals("critical", ofRows(withCritical, 0, false).worstOpenSeverity());

        JsonArray cleared = new JsonArray();
        Status rewound = ofRows(cleared, 0, false);
        assertNull(rewound.worstOpenSeverity());
        assertEquals("ok", rewound.status());
        assertEquals("healthy", rewound.grade());
        assertEquals("Healthy", rewound.gradeWord());
    }

    @Test
    void emptyInputsAreHealthy() {
        Status result = ofRows(new JsonArray(), 0, false);
        assertEquals("ok", result.status());
        assertEquals("Healthy", result.gradeWord());
    }

    @Test
    void emptyRollupIsDegraded() {
        Status result = ofRows(new JsonArray(), 0, true);
        assertEquals("warning", result.status());
        assertEquals("degraded", result.grade());
        assertEquals("Degraded", result.gradeWord());
    }

    @Test
    void needsYouCountMatchesTheIssuesPage() {
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            rows.append("{\"id\":\"i").append(i).append("\",\"severity\":\"info\",\"status\":\"open\"},");
        }
        for (int i = 0; i < 6; i++) {
            rows.append("{\"id\":\"w").append(i).append("\",\"severity\":\"warning\",\"status\":\"open\"},");
        }
        rows.append("{\"id\":\"r\",\"severity\":\"critical\",\"status\":\"resolved\"}");
        String ops = "{\"issues_live\":[" + rows + "],\"crashes\":{\"unreviewed\":3,\"unreviewed_groups\":2}}";
        Status s = statusFor(ops, "ok");
        assertEquals(13, s.openIssueCount());
        assertEquals(3, s.unreviewedCrashes());
        assertEquals(7, s.needsYouCount());
        assertEquals(2, s.unreviewedCrashGroups());
        assertEquals(7, s.toJson().get("needs_you_count").getAsInt());
        assertEquals(2, s.toJson().get("unreviewed_crash_groups").getAsInt());
    }

    @Test
    void needsYouCountSkipsTheCrashPointerWhenNothingIsUnreviewed() {
        Status s = statusFor("{\"issues_live\":[{\"id\":\"a\",\"severity\":\"warning\",\"status\":\"open\"}],"
                + "\"crashes\":{\"unreviewed\":0}}", "ok");
        assertEquals(1, s.needsYouCount());
    }

    private static final String NO_HISTORY = "No performance history yet. The grade settles after the server has run for a while.";

    private static Status statusFor(String opsJson, String health) {
        JsonObject ops = opsJson == null ? null : JsonParser.parseString(opsJson).getAsJsonObject();
        return StatusProjection.of(StatusInputs.from(ops, factsWith(health), new StatusLimits(50.0, 5), NOW));
    }

    @Test
    void emptyRollupAddsTheNoHistoryReason() {
        for (String ops : new String[] {null, "{\"scorecard\":{\"sample_minutes_24h\":0}}"}) {
            Status s = statusFor(ops, "ok");
            assertEquals("degraded", s.grade(), String.valueOf(ops));
            assertEquals("warning", s.status());
            assertEquals(1, s.reasons().size(), String.valueOf(ops));
            Status.Reason r = s.reasons().get(0);
            assertEquals("no_rollup_history", r.code());
            assertEquals("warning", r.severity());
            assertEquals(NO_HISTORY, r.message());
            assertEquals("insights", r.tab());
        }
    }

    @Test
    void noHistoryReasonStaysOffWhenTheRollupHasData() {
        Status s = statusFor("{\"scorecard\":{\"low_tps_minutes_24h\":0,\"sample_minutes_24h\":30}}", "ok");
        assertEquals("healthy", s.grade());
        assertEquals(0, s.reasons().size());
    }

    @Test
    void noHistoryReasonStaysOffWhenAWorseCauseApplies() {
        // Unreviewed crashes win; they do not list the empty rollup.
        assertTrue(statusFor("{\"crashes\":{\"unreviewed\":2}}", "ok").reasons().stream()
                .noneMatch(r -> "no_rollup_history".equals(r.code())));
        // The last report's health word is not an input (21 Nov): whatever it says, an empty rollup is degraded
        // with the no-history reason and nothing else.
        for (String word : new String[] {"ok", "warning", "critical"}) {
            Status s = statusFor(null, word);
            assertEquals("degraded", s.grade(), word);
            assertEquals(List.of("no_rollup_history"), s.reasons().stream().map(Status.Reason::code).toList(), word);
        }
    }

    @Test
    void unreviewedCrashIsCritical() {
        Status result = ofRows(new JsonArray(), 1, false);
        assertEquals("critical", result.status());
        assertEquals("Critical", result.gradeWord());
    }

    @Test
    void criticalBeatsEmptyRollup() {
        JsonArray issues = new JsonArray();
        issues.add(issue("critical", false));
        // R64 12a: the crash count is what outranks the empty rollup now, not an issue's severity.
        assertEquals("critical", ofRows(issues, 1, true).status());
    }

    @Test
    void historicalWarningIsDegraded() {
        JsonArray issues = new JsonArray();
        issues.add(issue("warning", true));
        // R64 12a: a warning issue alone no longer degrades the status; an empty rollup does.
        assertEquals("ok", ofRows(issues, 0, false).status());
        Status result = ofRows(issues, 0, true);
        assertEquals("warning", result.status());
        assertEquals("Degraded", result.gradeWord());
    }

    @Test
    void nullIssuesAreHealthyWhenNothingElseIsWrong() {
        assertEquals("Healthy", ofRows(null, 0, false).gradeWord());
    }

    @Test
    void missingSeverityDoesNotRaiseTheGrade() {
        JsonArray issues = new JsonArray();
        issues.add(new JsonObject());
        assertEquals("ok", ofRows(issues, 0, false).status());
    }

    @Test
    void wordForStatusMatchesTheThreeWords() {
        assertEquals("Critical", StatusProjection.wordForStatus("critical"));
        assertEquals("Degraded", StatusProjection.wordForStatus("warning"));
        assertEquals("Healthy", StatusProjection.wordForStatus("ok"));
        assertEquals("Healthy", StatusProjection.wordForStatus(null));
    }

    private static final Instant NOW = Instant.parse("2026-11-14T12:00:00Z");

    private static JsonObject factsWith(String health) {
        return JsonParser.parseString("{\"health\":{\"status\":\"" + health + "\"}}").getAsJsonObject();
    }

    private static Path rollups(String rows) throws Exception {
        Path p = Files.createTempFile("status-rollups", ".json");
        Files.writeString(p, "{\"retention_days\":90,\"rows\":[" + rows + "]}");
        p.toFile().deleteOnExit();
        return p;
    }

    /** The perf block the ops writer stores, built from the same rollup file Overview reads. */
    private static JsonObject withStoredPerf(JsonObject sample, Path rollups, int unreviewed) {
        JsonObject doc = sample.deepCopy();
        JsonObject s24 = MetricsStores.rollupsAt(rollups).rollupSummary(24);
        JsonObject block = new JsonObject();
        if (s24.has("low_tps_minutes")) {
            block.addProperty("low_tps_minutes_24h", s24.get("low_tps_minutes").getAsInt());
        }
        if (s24.has("mspt_p95")) {
            block.addProperty("mspt_p95_24h", s24.get("mspt_p95").getAsDouble());
        }
        doc.add("scorecard", block);
        if (unreviewed >= 0) {
            JsonObject crashes = doc.has("crashes") ? doc.getAsJsonObject("crashes") : new JsonObject();
            crashes.addProperty("unreviewed", unreviewed);
            doc.add("crashes", crashes);
        }
        return doc;
    }

    @Test
    void sameGradeRuleAsProject() throws Exception {
        Instant recent = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        String t0 = recent.minus(30, ChronoUnit.MINUTES).toString();
        String t1 = recent.minus(29, ChronoUnit.MINUTES).toString();
        Path none = Path.of("no-such-rollups.json");
        Path laggy = rollups("{\"ts\":\"" + t0 + "\",\"low_tps_flag\":true,\"mspt_p95\":55},"
                + "{\"ts\":\"" + t1 + "\",\"low_tps_flag\":true,\"mspt_p95\":48}");
        Path calm = rollups("{\"ts\":\"" + t0 + "\",\"mspt_p95\":20},{\"ts\":\"" + t1 + "\",\"mspt_p95\":22}");

        List<JsonObject> samples = StatusSamples.opsDocuments();
        assertTrue(samples.size() >= 10, "samples found: " + samples.size());
        int checked = 0;
        for (JsonObject sample : samples) {
            for (Path rollup : new Path[] {none, laggy, calm}) {
                for (int threshold : new int[] {1, 5}) {
                    for (int unreviewed : new int[] {-1, 0, 2}) {
                        for (String health : new String[] {"ok", "warning", "critical"}) {
                            JsonObject ops = withStoredPerf(sample, rollup, unreviewed);
                            JsonObject facts = factsWith(health);
                            JsonObject today = FrozenOverviewRule.grade(facts, ops, rollup, 19.5, 50.0, threshold);
                            Status now = StatusProjection.of(
                                    StatusInputs.from(ops, facts, new StatusLimits(50.0, threshold), NOW));
                            String where = rollup.getFileName() + " t=" + threshold + " u=" + unreviewed + " h=" + health;
                            // The shipped Overview scorecard now runs through `of`; it must still match the frozen rule.
                            JsonObject live = ScorecardBuilder.build(ops, rollup, 19.5, 50.0, threshold);
                            assertEquals(today.get("grade"), live.get("grade"), where);
                            assertEquals(today.get("grade_word"), live.get("grade_word"), where);
                            assertEquals(today.get("grade_reasons"), live.get("grade_reasons"), where);
                            assertEquals(today.get("grade").getAsString(), now.grade(), where);
                            assertEquals(today.get("grade_word").getAsString(), now.gradeWord(), where);
                            assertEquals(StatusProjection.wordForStatus(now.status()), now.gradeWord(), where);
                            JsonArray reasons = today.getAsJsonArray("grade_reasons");
                            assertEquals(reasons.size(), now.reasons().size(), where);
                            for (int i = 0; i < reasons.size(); i++) {
                                JsonObject r = reasons.get(i).getAsJsonObject();
                                Status.Reason got = now.reasons().get(i);
                                assertEquals(r.get("code").getAsString(), got.code(), where);
                                assertEquals(r.get("severity").getAsString(), got.severity(), where);
                                assertEquals(r.get("message").getAsString(), got.message(), where);
                                assertEquals(r.get("tab").getAsString(), got.tab(), where);
                            }
                            checked++;
                        }
                    }
                }
            }
        }
        assertTrue(checked >= 10 * 3 * 2 * 3 * 3, "combinations checked: " + checked);
    }

    @Test
    void reviewedNotOpen() {
        JsonObject ops = JsonParser.parseString("""
                {"issues_live":[
                  {"id":"a","severity":"warning","status":"open"},
                  {"id":"b","severity":"critical","status":"reviewed"},
                  {"id":"c","severity":"critical","status":"suppressed"},
                  {"id":"d","severity":"critical","status":"resolved"},
                  {"id":"e","severity":"critical"}
                ]}""").getAsJsonObject();
        Status s = StatusProjection.of(StatusInputs.from(ops, factsWith("ok"), new StatusLimits(50.0, 5), NOW));
        assertEquals(1, s.openIssueCount());
        assertEquals("warning", s.worstOpenSeverity());
    }

    @Test
    void matchesCrashReviewProjection() {
        List<String> files = List.of("crash-a.txt", "crash-b.txt", "crash-c.txt", "crash-d.txt");
        JsonObject acks = JsonParser.parseString(
                "{\"crash-b.txt\":{\"by\":\"x\"},\"crash-reports/crash-d.txt\":{\"by\":\"x\"}}").getAsJsonObject();
        JsonObject facts = factsWith("ok");
        JsonObject optional = new JsonObject();
        JsonArray summaries = new JsonArray();
        for (String f : files) {
            JsonObject row = new JsonObject();
            row.addProperty("file", f);
            summaries.add(row);
        }
        optional.add("crash_summaries", summaries);
        optional.add("acknowledged_crashes", acks);
        facts.add("optional", optional);

        assertEquals(2, CrashReviewProjection.unreviewedFiles(files, acks));
        StatusLimits limits = new StatusLimits(50.0, 5);
        // Old reports are not used (21 Nov): with no stored live count the report's crash list is not counted.
        assertEquals(0, StatusProjection.of(StatusInputs.from(null, facts, limits, NOW)).unreviewedCrashes());
        assertEquals(0, StatusProjection.of(StatusInputs.from(new JsonObject(), facts, limits, NOW)).unreviewedCrashes());

        // The ops cache count already has the acks folded in by the writer; it is the only source.
        JsonObject ops = JsonParser.parseString("{\"crashes\":{\"unreviewed\":3}}").getAsJsonObject();
        Status s = StatusProjection.of(StatusInputs.from(ops, facts, limits, NOW));
        assertEquals(3, s.unreviewedCrashes());
        assertNull(s.unreviewedCrashGroups());
        assertEquals("critical", s.grade());

        ops = JsonParser.parseString("{\"crashes\":{\"unreviewed\":3,\"unreviewed_groups\":1}}").getAsJsonObject();
        assertEquals(1, StatusProjection.of(StatusInputs.from(ops, facts, limits, NOW)).unreviewedCrashGroups());
    }

    @Test
    void reasonsListed() {
        JsonObject ops = JsonParser.parseString(
                "{\"scorecard\":{\"low_tps_minutes_24h\":2,\"mspt_p95_24h\":55.4}}").getAsJsonObject();
        Status s = StatusProjection.of(StatusInputs.from(ops, factsWith("warning"), new StatusLimits(50.0, 1), NOW));
        assertEquals("degraded", s.grade());
        assertEquals("warning", s.status());
        List<String> codes = new ArrayList<>();
        for (Status.Reason r : s.reasons()) {
            codes.add(r.code());
            assertEquals("warning", r.severity());
        }
        assertEquals(List.of("low_tps_24h", "mspt_p95_24h"), codes);
        assertEquals("2 low-TPS minutes in the last 24h", s.reasons().get(0).message());
        assertEquals("insights", s.reasons().get(0).tab());
        assertEquals("MSPT p95 55ms exceeds warn threshold", s.reasons().get(1).message());

        ops = JsonParser.parseString("{\"crashes\":{\"unreviewed\":1}}").getAsJsonObject();
        Status crash = StatusProjection.of(StatusInputs.from(ops, factsWith("ok"), new StatusLimits(50.0, 1), NOW));
        assertEquals(1, crash.reasons().size());
        assertEquals("unreviewed_crashes", crash.reasons().get(0).code());
        assertEquals("critical", crash.reasons().get(0).severity());
        assertEquals("1 unreviewed crash report", crash.reasons().get(0).message());
        assertEquals("crashes", crash.reasons().get(0).tab());
        JsonObject wire = crash.toJson();
        assertEquals("unreviewed_crashes",
                wire.getAsJsonArray("reasons").get(0).getAsJsonObject().get("code").getAsString());
        assertEquals(1, wire.get("unreviewed_crashes").getAsInt());
        assertTrue(wire.has("computed_at"));
    }

    @Test
    void worstOpenSeverity() {
        StatusLimits limits = new StatusLimits(50.0, 5);
        JsonObject none = JsonParser.parseString("{\"issues_live\":[]}").getAsJsonObject();
        assertNull(StatusProjection.of(StatusInputs.from(none, factsWith("ok"), limits, NOW)).worstOpenSeverity());
        JsonObject mixed = JsonParser.parseString("""
                {"issues_live":[
                  {"severity":"info","status":"open"},
                  {"severity":"warning","status":"open"},
                  {"severity":"critical","status":"reviewed"}]}""").getAsJsonObject();
        assertEquals("warning",
                StatusProjection.of(StatusInputs.from(mixed, factsWith("ok"), limits, NOW)).worstOpenSeverity());
        mixed.getAsJsonArray("issues_live").add(JsonParser.parseString(
                "{\"severity\":\"critical\",\"status\":\"open\"}"));
        Status s = StatusProjection.of(StatusInputs.from(mixed, factsWith("ok"), limits, NOW));
        assertEquals("critical", s.worstOpenSeverity());
        assertEquals(3, s.openIssueCount());
    }

    private static Status ofRows(JsonArray issues, int unreviewed, boolean rollupEmpty) {
        List<JsonObject> rows = new ArrayList<>();
        if (issues != null) {
            for (com.google.gson.JsonElement el : issues) {
                rows.add(el.getAsJsonObject());
            }
        }
        return StatusProjection.of(new StatusInputs(rows, unreviewed, null, rollupEmpty, 0, null,
                new StatusLimits(50.0, 5), NOW));
    }

    private static JsonObject issue(String severity, boolean historical) {
        JsonObject issue = new JsonObject();
        issue.addProperty("severity", severity);
        issue.addProperty("historical", historical);
        return issue;
    }
}
