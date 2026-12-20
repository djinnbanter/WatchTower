package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A pinned incident takes its severity from the lag detector's bands, not from fixed numbers. */
class OpsScanPinSeverityTest {

    @TempDir
    Path server;

    private JsonObject pin(double mspt, double msptWarn) {
        return OpsScanService.buildManualIncident(
                new FakeServerContext(server), null, "manual",
                new LiveMetricsService.EntitySnapshot(-1, -1, null, -1), 0, List.of(), mspt, msptWarn,
                RulebookRuntime.limits());
    }

    @Test
    void pinUsesDetectorBands() {
        // 65 ms is TPS 15.4. The detector says critical (65 > 2 x 30). The old pin said warning.
        assertEquals("critical", pin(65.0, 30.0).get("severity").getAsString());
        assertEquals("warning", pin(55.0, 30.0).get("severity").getAsString());
        assertEquals("warning", pin(65.0, 50.0).get("severity").getAsString());
    }

    @Test
    void pinStillGoesCriticalOnLowTps() {
        // 70 ms is TPS 14.3, under the critical TPS line, with the MSPT band wide open.
        assertEquals("critical", pin(70.0, 500.0).get("severity").getAsString());
    }

    @Test
    void unknownMsptStaysWarning() {
        assertEquals("warning", pin(Double.NaN, 50.0).get("severity").getAsString());
    }
}
