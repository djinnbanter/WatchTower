package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Source contract for the lag detector's per-sample cost. It runs at the live sample rate
 * (1 Hz by default) on the server tick thread, so a calm server must cost zero disk writes.
 */
class LagSpikeDetectorStreakTest {

    private static String source() throws Exception {
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/LagSpikeDetector.java");
        assertTrue(Files.isRegularFile(src), "LagSpikeDetector source present");
        return Files.readString(src, StandardCharsets.UTF_8);
    }

    @Test
    void streaksAreHeldInMemoryAndSeededOnce() throws Exception {
        String text = source();
        assertTrue(text.contains("private static volatile int breachStreak"),
                "breach streak must be an in-memory counter, volatile because the ops scan reads it");
        assertTrue(text.contains("private static int healthyStreak"),
                "healthy streak must be an in-memory counter");
        assertTrue(text.contains("public static void reset()"),
                "detector must expose reset() so bind re-seeds from disk");
    }

    @Test
    void healthyServerStopsWritingOnceResolved() throws Exception {
        String text = source();
        assertTrue(text.contains("healthyStreak > HEALTHY_RESET_SAMPLES"),
                "an already-resolved healthy server must short-circuit before any disk work");
        // After the guard the tick does no disk work at all. The one thing allowed before it is the
        // confirm pass, which only fires while an issue is still waiting to be marked resolved.
        int onLive = text.indexOf("public static void onLiveSample");
        String tick = text.substring(onLive, text.indexOf("private static void maybeCapture"));
        int guard = tick.indexOf("healthyStreak > HEALTHY_RESET_SAMPLES");
        String beforeGuard = tick.substring(tick.indexOf("healthyStreak++"), guard);
        assertEquals(1, beforeGuard.split("WatchtowerDiskWriter.submit|submitLagResolution\\(", -1).length - 1,
                "only the confirm pass may queue work on a calm sample");
        assertTrue(beforeGuard.contains("confirmAt > 0"),
                "and only while a confirm is waiting");
    }

    @Test
    void resolutionIsEdgeTriggeredByAnOpenLagIssue() throws Exception {
        String text = source();
        assertTrue(text.contains("private static boolean lagIssueOpen"),
                "detector must track whether a lag issue is actually open");
        // One place writes the resolution, and only two things reach it: the open -> cleared edge,
        // and the confirm pass a minute later that marks the issue resolved.
        assertEquals(text.indexOf("OpsCacheWriter.updateLagIssueResolution"),
                text.lastIndexOf("OpsCacheWriter.updateLagIssueResolution"),
                "the resolution write must live in one place");
        int helper = text.indexOf("private static void submitLagResolution(");
        assertTrue(helper > 0 && text.indexOf("OpsCacheWriter.updateLagIssueResolution") > helper);

        int clear = text.indexOf("private static void queueLagClear(");
        String clearBody = text.substring(clear, helper);
        int guard = clearBody.indexOf("if (!lagIssueOpen)");
        int call = clearBody.indexOf("submitLagResolution(\"lag-clear\"");
        assertTrue(guard > 0 && call > guard, "the clear must only fire on the open -> resolved edge");

        int onLive = text.indexOf("public static void onLiveSample");
        String tick = text.substring(onLive, text.indexOf("private static void maybeCapture"));
        int confirmGuard = tick.indexOf("confirmAt > 0 && Instant.now().getEpochSecond() >= confirmAt");
        int confirmCall = tick.indexOf("submitLagResolution(\"lag-resolve\"");
        assertTrue(confirmGuard > 0 && confirmCall > confirmGuard,
                "the confirm pass must only fire when one is waiting and its time has come");
        assertEquals(confirmCall, tick.lastIndexOf("submitLagResolution("),
                "the tick must not write a resolution anywhere else");
    }

    @Test
    void configIsCachedRatherThanReReadEverySample() throws Exception {
        String text = source();
        assertTrue(text.contains("CONFIG_TTL_MS"), "config must be cached with a TTL");
        assertTrue(text.contains("static ReportConfig config(ServerContext server)"),
                "config accessor must exist");
        int onLive = text.indexOf("public static void onLiveSample");
        int nextMethod = text.indexOf("private static void maybeCapture");
        String body = text.substring(onLive, nextMethod);
        assertFalse(body.contains("ModReportConfig.forServer(server)"),
                "onLiveSample must go through the cached accessor, not re-read the conf file");
    }

    @Test
    void lagIssueOpenIsSeededFromIncidentAndHealthyStreak() throws Exception {
        String text = source();
        int seed = text.indexOf("lagIssueOpen = breachStreak >= SUSTAINED_SAMPLES");
        assertTrue(seed >= 0, "lag issue seed must exist");
        String block = text.substring(seed, Math.min(text.length(), seed + 200));
        assertTrue(block.contains("lastIncidentAtEpoch"),
                "seed must consider the persisted incident timestamp");
        assertTrue(block.contains("HEALTHY_RESET_SAMPLES"),
                "seed must consider the healthy reset threshold");
    }

    @Test
    void captureCooldownUsesTheInMemoryTimestamp() throws Exception {
        String text = source();
        int capture = text.indexOf("private static void maybeCapture");
        String body = text.substring(capture, Math.min(text.length(), capture + 900));
        assertFalse(body.contains("StateManager.getLastLagIncidentAt"),
                "the cooldown check runs every sample during a breach and must not read state.json");
        assertTrue(body.contains("lastIncidentAtEpoch"),
                "cooldown must use the in-memory incident timestamp");
    }

    @Test
    void onLiveSampleOnlyUpdatesMemory() throws Exception {
        String body = method(source(), "public static void onLiveSample");
        assertFalse(body.contains("StateManager.set"),
                "a streak change must not call StateManager.set on the tick");
        assertFalse(body.contains("IncidentWriter.write"),
                "incident writes must not run on the tick");
        assertFalse(body.contains("ActivityLedgerScanner.scanTail"),
                "the log tail must not run on the tick");
        assertFalse(body.contains("OpsCacheWriter."),
                "ops-cache writes must not run on the tick");
        assertFalse(body.contains("collectSampleLight"),
                "a lag sample must not walk entities");
        assertTrue(body.contains("!seeded"),
                "onLiveSample returns until the bind seed finishes");
        assertTrue(body.contains("WatchtowerDiskWriter.submit"),
                "a streak change submits a disk-writer task");
    }

    @Test
    void calmPathSubmitsNothing() throws Exception {
        String body = method(source(), "public static void onLiveSample");
        int guard = body.indexOf("healthyStreak > HEALTHY_RESET_SAMPLES");
        assertTrue(guard >= 0, "calm guard missing");
        int ret = body.indexOf("return;", guard);
        assertTrue(ret > guard, "calm guard must return");
        String inside = body.substring(guard, ret);
        assertFalse(inside.contains("WatchtowerDiskWriter.submit"),
                "after 10 healthy samples the calm path submits nothing");
        assertFalse(inside.contains("StateManager.set"),
                "the calm path must not write state inline");
    }

    private static String method(String text, String signature) {
        int start = text.indexOf(signature);
        assertTrue(start >= 0, "missing " + signature);
        int brace = text.indexOf('{', start);
        int depth = 0;
        for (int i = brace; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return text.substring(start, i + 1);
                }
            }
        }
        fail("unclosed " + signature);
        return "";
    }
}
