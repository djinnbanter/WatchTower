package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IssueAckStateTest {

    @TempDir
    Path temp;

    @Test
    void groupWriteIsVisibleThroughStateManager() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        IssueAckState.acknowledgeIssue(
                statePath, "issue:DISK_HIGH", Instant.parse("2026-10-11T12:00:00Z"), "dashboard");
        assertTrue(StateManager.getAcknowledgedIssues(statePath).has("issue:DISK_HIGH"));
    }

    private Path racePath() {
        return temp.resolve("race").resolve(WatchtowerFiles.STATE_FILENAME);
    }

    private static com.google.gson.JsonObject seedAcks(String... keys) {
        com.google.gson.JsonObject acks = new com.google.gson.JsonObject();
        for (String key : keys) {
            acks.add(key, new com.google.gson.JsonObject());
        }
        com.google.gson.JsonObject doc = new com.google.gson.JsonObject();
        doc.add("acknowledged_issues", acks);
        return doc;
    }

    @Test
    void acknowledgeIssueKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p -> IssueAckState.acknowledgeIssue(
                p, "issue:DISK_HIGH", Instant.parse("2026-10-11T12:00:00Z"), "dashboard"));
        assertTrue(doc.has("other_process"));
        assertTrue(doc.getAsJsonObject("acknowledged_issues").has("issue:DISK_HIGH"));
    }

    @Test
    void unacknowledgeIssueKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), seedAcks("issue:DISK_HIGH"),
                p -> IssueAckState.unacknowledgeIssue(p, "issue:DISK_HIGH"));
        assertTrue(doc.has("other_process"));
        assertFalse(doc.getAsJsonObject("acknowledged_issues").has("issue:DISK_HIGH"));
    }

    @Test
    void unacknowledgeEndedKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), seedAcks("issue:DISK_HIGH"),
                p -> IssueAckState.unacknowledgeEnded(p, java.util.Set.of("DISK_HIGH")));
        assertTrue(doc.has("other_process"));
        assertFalse(doc.getAsJsonObject("acknowledged_issues").has("issue:DISK_HIGH"));
    }

    @Test
    void acknowledgeAllIssuesKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p -> IssueAckState.acknowledgeAllIssues(
                p, java.util.List.of("issue:A", "issue:B"), Instant.parse("2026-10-11T12:00:00Z"), "dashboard"));
        assertTrue(doc.has("other_process"));
        assertTrue(doc.getAsJsonObject("acknowledged_issues").has("issue:B"));
    }

    @Test
    void stateManagerDelegatesTheRead() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/state/StateManager.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        assertTrue(src.contains("return IssueAckState.getAcknowledgedIssues(statePath);"));
        int start = src.indexOf("public static JsonObject getAcknowledgedIssues");
        int end = src.indexOf("public static", start + 40);
        assertFalse(src.substring(start, end).contains("loadState"));
    }
}
