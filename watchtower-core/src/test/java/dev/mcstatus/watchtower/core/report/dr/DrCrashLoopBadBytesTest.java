package dev.mcstatus.watchtower.core.report.dr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class DrCrashLoopBadBytesTest {

    @Test
    void firstFailureLineFoundThroughBadBytes() {
        Path log = Path.of("..", "samples", "collect", "bad-bytes", "server", "logs", "latest.log");
        JsonObject ev = DrCrashLoopAnalyzer.findFirstFailureLine(log, "logs/latest.log");
        assertNotNull(ev);
        assertEquals(5, ev.get("line").getAsInt());
    }

    @Test
    void badBytesInTheLogReachTheStagingWarnings() {
        Path log = Path.of("..", "samples", "collect", "bad-bytes", "server", "logs", "latest.log");
        JsonObject staging = new JsonObject();
        DrCrashLoopAnalyzer.findFirstFailureLine(log, "logs/latest.log", staging);
        assertEquals(1, staging.getAsJsonArray("collection_warnings").size());
        assertTrue(staging.getAsJsonArray("collection_warnings").get(0).getAsString().contains("3 unreadable"));
    }

    @Test
    void correlationReportsBadBytesInItsWarnings() {
        Path log = Path.of("..", "samples", "collect", "bad-bytes", "server", "logs", "latest.log");
        var reg = new dev.mcstatus.watchtower.core.report.DrLogFileSelector.SelectedLogFile(
                log, "logs/latest.log", "regular", java.time.Instant.now().getEpochSecond());
        var selection = new dev.mcstatus.watchtower.core.report.DrLogFileSelector.DrLogSelection(
                java.util.List.of(reg), java.util.List.of(), java.util.List.of(), java.time.Instant.now(), 30,
                "test", null, null);
        var result = DrLogCorrelation.correlate(selection);
        assertEquals(1, result.warnings().size());
        assertTrue(result.warnings().get(0).contains("3 unreadable"), result.warnings().get(0));
    }
}
