package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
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

    @Test
    void stateManagerDelegatesTheRead() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/StateManager.java");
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
