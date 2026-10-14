package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashReviewHttpTest {

    @Test
    void baselineGateDoesNotBorrowGroupCount() throws Exception {
        String src = Files.readString(server());
        int start = src.indexOf("int unreviewed = 0;");
        int end = src.indexOf("PerformanceBaselineTracker.maybeAutoCapture");
        String method = src.substring(start, end);
        assertFalse(method.contains("unreviewed_groups"), method);
    }

    @Test
    void viewerIsRefusedBeforeTheAckIsWritten() throws Exception {
        String src = Files.readString(server());
        assertBeforeAck(src, "private void handleCrashAck(", "private void handleCrashesGrouped(", "acknowledgeCrash");
        assertBeforeAck(src, "private void handleCrashAckAll(", "private void handleInboxGet(", "acknowledgeAllCrashes");
    }

    private static void assertBeforeAck(String src, String startMarker, String endHint, String writeMarker) {
        int start = src.indexOf(startMarker);
        int end = src.indexOf(endHint, start + startMarker.length());
        if (end < 0) {
            end = Math.min(src.length(), start + 2500);
        }
        String method = src.substring(start, end);
        int auth = method.indexOf("requireApiAuth");
        int write = method.indexOf(writeMarker);
        assertTrue(auth >= 0 && write > auth, method);
    }

    private static Path server() {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        return path;
    }
}
