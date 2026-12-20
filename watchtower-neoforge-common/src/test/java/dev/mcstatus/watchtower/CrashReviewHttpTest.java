package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashReviewHttpTest {

    @Test
    void baselineGateDoesNotBorrowGroupCount() throws Exception {
        String src = Files.readString(routes("OverviewRoutes.java"));
        int start = src.indexOf("int unreviewed = 0;");
        int end = src.indexOf("PerformanceBaselineTracker.maybeAutoCapture");
        String method = src.substring(start, end);
        assertFalse(method.contains("unreviewed_groups"), method);
    }

    @Test
    void viewerIsRefusedBeforeTheAckIsWritten() throws Exception {
        String src = Files.readString(routes("CrashRoutes.java"));
        assertBeforeAck(src, "void handleCrashAck(", "void handleCrashesGrouped(", "acknowledgeCrash");
        assertBeforeAck(src, "void handleCrashAckAll(", "void handleCrashContext(", "acknowledgeAllCrashes");
        assertWriteChecked(src, "\"/api/crashes/ack\"");
        assertWriteChecked(src, "\"/api/crashes/acknowledge-all\"");
    }

    private static void assertWriteChecked(String src, String pathLiteral) {
        int at = src.indexOf(pathLiteral);
        assertTrue(at >= 0, pathLiteral);
        String row = src.substring(at, src.indexOf(";", at));
        assertTrue(row.contains("true, true, true, false"), row);
        assertTrue(row.contains("Access.CAPABILITY, AccountCapabilities.CRASHES_REVIEW"), row);
    }

    /** R65 T1: the ack row carries the right, so the handler goes straight to the write. */
    private static void assertBeforeAck(String src, String startMarker, String endHint, String writeMarker) {
        int start = src.indexOf(startMarker);
        int end = src.indexOf(endHint, start + startMarker.length());
        if (end < 0) {
            end = Math.min(src.length(), start + 2500);
        }
        String method = src.substring(start, end);
        assertFalse(method.contains("requireCapability"), method);
        assertTrue(method.contains(writeMarker), method);
    }

    private static Path routes(String name) {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/http/routes").resolve(name);
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        return path;
    }
}
