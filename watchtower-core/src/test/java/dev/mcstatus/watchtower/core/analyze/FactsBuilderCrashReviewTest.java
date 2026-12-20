package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FactsBuilderCrashReviewTest {

    @Test
    void reviewedFilesStayOnTheRecordAndLeaveTheGrade() {
        JsonObject facts = FactsBuilder.buildFacts(staging(true, "2026-10-11T12:00:00Z"), limits());
        assertFalse(hasCrashReport(facts));
        assertEquals("ok", facts.getAsJsonObject("health").get("status").getAsString());
        JsonArray summaries = facts.getAsJsonObject("optional").getAsJsonArray("crash_summaries");
        assertEquals(2, summaries.size());
    }

    @Test
    void oneOpenFileKeepsCritical() {
        JsonObject facts = FactsBuilder.buildFacts(staging(false, "2026-10-11T12:00:00Z"), limits());
        assertEquals(1, crashReportCount(facts));
        assertEquals("critical", facts.getAsJsonObject("health").get("status").getAsString());
    }

    @Test
    void openFileFromBeforeStartIsHistorical() {
        JsonObject facts = FactsBuilder.buildFacts(staging(false, "2026-10-11T18:00:00Z"), limits());
        JsonArray issues = facts.getAsJsonArray("issues");
        boolean historical = false;
        for (int i = 0; i < issues.size(); i++) {
            JsonObject issue = issues.get(i).getAsJsonObject();
            if ("issue.crash.report-waiting".equals(issue.get("id").getAsString())) {
                historical = issue.get("historical").getAsBoolean();
            }
        }
        assertTrue(historical);
    }

    @Test
    void statusCountUsesTheProjection() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/analyze/FactsBuilder.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        int start = src.indexOf("static int countUnreviewedCrashSummaries");
        int end = src.indexOf("private static final class IssueContext");
        String method = src.substring(start, end);
        assertTrue(method.contains("CrashReviewProjection.unreviewedFiles"), method);
    }

    private static JsonObject staging(boolean ackBoth, String serverStarted) {
        JsonObject staging = new JsonObject();
        JsonObject flags = new JsonObject();
        flags.addProperty("java_running", true);
        staging.add("flags", flags);
        JsonObject mc = new JsonObject();
        mc.addProperty("server_started", serverStarted);
        JsonArray crashes = new JsonArray();
        crashes.add(crash("crash-a.txt", "2020-01-01T00:00:00Z"));
        crashes.add(crash("crash-b.txt", "2020-01-02T00:00:00Z"));
        mc.add("new_crash_reports", crashes);
        staging.add("minecraft", mc);
        JsonObject optional = new JsonObject();
        JsonObject acks = new JsonObject();
        acks.add("crash-a.txt", new JsonObject());
        if (ackBoth) {
            acks.add("crash-b.txt", new JsonObject());
        }
        optional.add("acknowledged_crashes", acks);
        staging.add("optional", optional);
        return staging;
    }

    private static JsonObject crash(String file, String time) {
        JsonObject crash = new JsonObject();
        crash.addProperty("file", file);
        crash.addProperty("time", time);
        crash.addProperty("summary", "test crash");
        crash.addProperty("exception", "java.lang.IllegalStateException: test");
        return crash;
    }

    private static boolean hasCrashReport(JsonObject facts) {
        return crashReportCount(facts) > 0;
    }

    private static int crashReportCount(JsonObject facts) {
        int n = 0;
        JsonArray issues = facts.getAsJsonArray("issues");
        for (int i = 0; i < issues.size(); i++) {
            if ("issue.crash.report-waiting".equals(issues.get(i).getAsJsonObject().get("id").getAsString())) {
                n++;
            }
        }
        return n;
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
