package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R19: the restart card counts unreviewed crashes the same way the grade does. */
class RestartReviewCountTest {

    @Test
    void reviewedFileDoesNotBlockRestart() {
        Set<String> ids = restartReasonIds(facts(true, true));
        assertFalse(ids.contains("recent_crash"), ids.toString());
        assertFalse(ids.contains("unreviewed_crashes"), ids.toString());
    }

    @Test
    void unreviewedFileStillCautions() {
        JsonObject facts = facts(true, false);
        Set<String> ids = restartReasonIds(facts);
        assertTrue(ids.contains("unreviewed_crashes") || ids.contains("recent_crash"), ids.toString());
        assertNotEquals("safe", safeRestart(facts).get("verdict").getAsString());
    }

    @Test
    void gradeAndRestartAgree() {
        JsonObject one = facts(true, false);
        assertEquals("critical", one.getAsJsonObject("health").get("status").getAsString());
        Set<String> oneIds = restartReasonIds(one);
        assertTrue(oneIds.contains("unreviewed_crashes") || oneIds.contains("recent_crash"), oneIds.toString());

        JsonObject both = facts(true, true);
        assertEquals("ok", both.getAsJsonObject("health").get("status").getAsString());
        Set<String> bothIds = restartReasonIds(both);
        assertFalse(bothIds.contains("unreviewed_crashes"), bothIds.toString());
        assertFalse(bothIds.contains("recent_crash"), bothIds.toString());
    }

    @Test
    void missingSummariesAreZero() {
        JsonObject staging = staging(true, true);
        staging.getAsJsonObject("minecraft").remove("new_crash_reports");
        JsonObject facts = FactsBuilder.buildFacts(staging, limits());
        assertTrue(facts.getAsJsonObject("optional").has("safe_restart"));
        Set<String> ids = restartReasonIds(facts);
        assertFalse(ids.contains("unreviewed_crashes"), ids.toString());
        assertFalse(ids.contains("recent_crash"), ids.toString());
    }

    @Test
    void restartWalkNoLongerReadsAcknowledged() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/analyze/FactsStatusStep.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        int start = src.indexOf("static JsonObject safeRestart(");
        assertTrue(start > 0, "safeRestart not found");
        // The method body ends at the first closing brace at method indent (4 spaces).
        java.util.regex.Matcher close = java.util.regex.Pattern.compile("\\R    }\\R").matcher(src);
        int end = close.find(start) ? close.start() : -1;
        assertTrue(end > start, "end of safeRestart not found");
        String method = src.substring(start, end);
        // The per-summary "acknowledged" stamp is the old walk; the shared helpers must be used instead.
        assertFalse(method.contains("\"acknowledged\""), "safeRestart must use the shared count");
        // The count now sits in the status step, which feeds the card through the status block.
        assertTrue(src.contains("countUnreviewedCrashSummaries"), src);
        assertTrue(method.contains("firstUnreviewedCrashTime"), method);
    }

    private static JsonObject facts(boolean ackA, boolean ackB) {
        return FactsBuilder.buildFacts(staging(ackA, ackB), limits());
    }

    private static JsonObject safeRestart(JsonObject facts) {
        return facts.getAsJsonObject("optional").getAsJsonObject("safe_restart");
    }

    private static Set<String> restartReasonIds(JsonObject facts) {
        Set<String> ids = new HashSet<>();
        JsonArray reasons = safeRestart(facts).getAsJsonArray("reasons");
        for (int i = 0; i < reasons.size(); i++) {
            ids.add(reasons.get(i).getAsJsonObject().get("id").getAsString());
        }
        return ids;
    }

    private static JsonObject staging(boolean ackA, boolean ackB) {
        JsonObject staging = new JsonObject();
        JsonObject flags = new JsonObject();
        flags.addProperty("java_running", true);
        staging.add("flags", flags);
        JsonObject mc = new JsonObject();
        mc.addProperty("server_started", "2026-10-11T12:00:00Z");
        JsonArray crashes = new JsonArray();
        crashes.add(crash("crash-a.txt", "2020-01-01T00:00:00Z"));
        crashes.add(crash("crash-b.txt", "2020-01-02T00:00:00Z"));
        mc.add("new_crash_reports", crashes);
        staging.add("minecraft", mc);
        JsonObject optional = new JsonObject();
        JsonObject acks = new JsonObject();
        if (ackA) {
            acks.add("crash-a.txt", new JsonObject());
        }
        if (ackB) {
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

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
