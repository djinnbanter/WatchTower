package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StateManagerReportPreserveTest {

    @TempDir
    Path temp;

    @Test
    void reportKeepsReviewsAndAppendsOneCpuSample() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        Instant when = Instant.parse("2026-10-11T12:00:00Z");
        StateManager.acknowledgeCrash(statePath, "crash-a.txt", when);
        StateManager.acknowledgeIssue(statePath, "issue:DISK_HIGH", when, "dashboard");
        JsonArray suppressed = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("id", "WORLD_PRESSURE");
        suppressed.add(row);
        StateManager.setSuppressedIssues(statePath, suppressed);
        assertEquals(1, StateManager.incrementOpsCacheSeq(statePath));

        JsonObject system = new JsonObject();
        system.addProperty("host_cpu_pct_now", 12.5);
        JsonObject facts = new JsonObject();
        facts.add("system", system);

        StateManager.updateAfterReport(statePath, "2026-10-11T00:00:00Z", facts, 24);

        assertTrue(StateManager.getAcknowledgedCrashes(statePath).has("crash-a.txt"));
        assertTrue(StateManager.getAcknowledgedIssues(statePath).has("issue:DISK_HIGH"));
        assertEquals(1, StateManager.getSuppressedIssues(statePath).size());
        JsonObject state = StateManager.loadStateObject(statePath);
        assertEquals(1, state.get("ops_cache_seq").getAsInt());
        assertTrue(state.get("cpu_samples").isJsonArray());
        assertEquals(1, state.getAsJsonArray("cpu_samples").size());
        assertEquals(12.5, state.getAsJsonArray("cpu_samples").get(0).getAsJsonObject()
                .get("host_pct").getAsDouble());
    }

    @Test
    void counterBumpLeavesTheCrashAckInPlace() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        StateManager.acknowledgeCrash(statePath, "crash-a.txt", Instant.parse("2026-10-11T12:00:00Z"));
        assertEquals(1, StateManager.incrementOpsCacheSeq(statePath));
        assertTrue(StateManager.getAcknowledgedCrashes(statePath).has("crash-a.txt"));
        assertEquals(1, StateManager.loadStateObject(statePath).get("ops_cache_seq").getAsInt());
    }
}
