package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.StateWriteRace;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PerformanceBaselineTrackerRaceTest {

    @TempDir
    Path temp;

    private static JsonObject baseline() {
        JsonObject b = new JsonObject();
        b.addProperty("source", "manual");
        return b;
    }

    @Test
    void saveBaselineKeepsAnotherProcessWrite() throws Exception {
        Path race = temp.resolve("race").resolve(WatchtowerFiles.STATE_FILENAME);
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(race,
                p -> PerformanceBaselineTracker.saveBaseline(p, baseline()));
        assertTrue(doc.has("other_process"));
        assertEquals("manual", doc.getAsJsonObject(PerformanceBaselineTracker.STATE_KEY).get("source").getAsString());
    }

    @Test
    void saveBaselineAndAckKeepBothKeys() throws Exception {
        Path state = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        for (int round = 0; round < 50; round++) {
            String crash = "crash-" + round + ".txt";
            Thread ack = new Thread(() -> {
                try {
                    StateManager.acknowledgeCrash(state, crash, Instant.parse("2026-10-11T12:00:00Z"));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            Thread save = new Thread(() -> {
                try {
                    PerformanceBaselineTracker.saveBaseline(state, baseline());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            ack.start();
            save.start();
            ack.join(30_000);
            save.join(30_000);
            JsonObject doc = StateManager.loadStateObject(state);
            assertTrue(doc.has(PerformanceBaselineTracker.STATE_KEY), "baseline survives round " + round);
            assertTrue(StateManager.getAcknowledgedCrashes(state).has(crash), "ack survives round " + round);
        }
    }
}
