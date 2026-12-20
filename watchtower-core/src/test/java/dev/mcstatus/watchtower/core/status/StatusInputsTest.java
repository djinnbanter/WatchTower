package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatusInputsTest {

    private static final Instant NOW = Instant.parse("2026-11-14T12:00:00Z");
    private static final StatusLimits LIMITS = new StatusLimits(50.0, 5);

    @Test
    void readAndFromAgree() throws Exception {
        List<JsonObject> docs = StatusSamples.opsDocuments();
        assertTrue(docs.size() >= 10, "samples found: " + docs.size());
        JsonObject facts = JsonParser.parseString(
                "{\"health\":{\"status\":\"warning\"}}").getAsJsonObject();
        for (JsonObject doc : docs) {
            StatusInputs fromDoc = StatusInputs.from(doc, facts, LIMITS, NOW);
            StatusInputs fromStore = StatusInputs.read(
                    InMemoryOpsStore.seeded(doc, null), facts, LIMITS, Clock.fixed(NOW, ZoneOffset.UTC));
            assertEquals(fromDoc, fromStore);
        }
    }

    @Test
    void emptyDocumentsGiveEmptyInputs() {
        StatusInputs in = StatusInputs.from(null, null, LIMITS, NOW);
        assertEquals(0, in.openIssues().size());
        assertEquals(0, in.unreviewedCrashes());
        assertTrue(in.rollupEmpty());
    }

    @Test
    void sampleCountInTheStoredBlockDecidesEmptyRollup() {
        JsonObject ops = JsonParser.parseString(
                "{\"scorecard\":{\"low_tps_minutes_24h\":0,\"sample_minutes_24h\":0}}").getAsJsonObject();
        assertTrue(StatusInputs.from(ops, null, LIMITS, NOW).rollupEmpty());
        ops = JsonParser.parseString(
                "{\"scorecard\":{\"low_tps_minutes_24h\":0,\"sample_minutes_24h\":30}}").getAsJsonObject();
        assertEquals(false, StatusInputs.from(ops, null, LIMITS, NOW).rollupEmpty());
    }
}
