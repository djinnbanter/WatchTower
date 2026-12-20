package dev.mcstatus.watchtower.core.collect.snapshot;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.LiveLimitsReachEveryPathTest;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** R12 final fix: the report's disk projection reads the live limits. */
class StagingDiskLimitsTest {

    @Test
    void theReportsDiskProjectionReadsTheLiveLimits() {
        List<JsonObject> rows = LiveLimitsReachEveryPathTest.hourlyDiskRows(Instant.now());
        JsonObject a = StagingBuilder.diskProjection(rows, 27.0, 50.0, null, 24, 6, 5.0,
                LiveLimitsReachEveryPathTest.shipped());
        JsonObject b = StagingBuilder.diskProjection(rows, 27.0, 50.0, null, 24, 6, 5.0,
                LiveLimitsReachEveryPathTest.moved("limit.disk.projection_ok_hours", 100.0));
        assertEquals("ok", a.get("confidence").getAsString(), a.toString());
        assertEquals("low", b.get("confidence").getAsString(), b.toString());
    }
}
