package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IssueReviewArchitectureTest {

    @Test
    void dashboardDoesNotRebuildTheIssueLedger() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        String src = Files.readString(path);
        int start = src.indexOf("private void syncIssuesLiveAck");
        int end = src.indexOf("private void handleIssueAckAll");
        String method = src.substring(start, end);
        assertTrue(method.contains("OpsCacheWriter.applyIssueReview("), method);
        assertFalse(method.contains("IssuesLiveStore.writeAll"), method);
        assertFalse(method.contains("incrementOpsCacheSeq"), method);
    }
}
