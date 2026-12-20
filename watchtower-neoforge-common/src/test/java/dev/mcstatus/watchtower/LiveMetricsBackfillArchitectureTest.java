package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveMetricsBackfillArchitectureTest {

    @Test
    void backfillDoesNotReadLiveHistoryAgain() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/LiveMetricsService.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        String src = Files.readString(path);
        int start = src.indexOf("private void maybeBackfillRollups");
        int end = src.indexOf("private void refreshHostEnvironment");
        String method = src.substring(start, end);
        assertTrue(method.contains("snapshotForFlush()"), method);
        assertTrue(method.contains("LiveHistoryStore.toJson("), method);
        assertFalse(method.contains("Files.readString"), method);
        assertTrue(method.contains("ServerThread.isCurrent()") && method.contains("launch("),
                "on the Server thread the backfill check runs as a job: " + method);
    }
}
