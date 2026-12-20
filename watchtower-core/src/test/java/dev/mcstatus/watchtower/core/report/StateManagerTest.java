package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.analyze.DiskJumpEvaluator;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StateManagerTest {

    @TempDir
    Path temp;

    private static JsonObject facts(double usePct, double freeGb) {
        JsonObject system = new JsonObject();
        system.addProperty("disk_use_pct", usePct);
        system.addProperty("disk_free_gb", freeGb);
        JsonObject facts = new JsonObject();
        facts.add("system", system);
        return facts;
    }

    private double baselinePct(Path statePath) throws Exception {
        return StateManager.loadStateObject(statePath).getAsJsonObject("disk_baseline")
                .get("disk_use_pct").getAsDouble();
    }

    @Test
    void baselineMovesEachReport() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        StateManager.updateAfterReport(statePath, "w", facts(40.0, 100.0), 24);
        assertEquals(40.0, baselinePct(statePath));
        StateManager.updateAfterReport(statePath, "w", facts(60.0, 80.0), 24);
        assertEquals(60.0, baselinePct(statePath));
    }

    @Test
    void jumpThenFlatClears() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        StateManager.updateAfterReport(statePath, "w", facts(40.0, 100.0), 24);
        JsonObject jump = DiskJumpEvaluator.evaluate(facts(70.0, 70.0).getAsJsonObject("system"),
                StateManager.loadStateObject(statePath).getAsJsonObject("disk_baseline"), 5.0, 10.0);
        assertTrue(jump.get("active").getAsBoolean());
        StateManager.updateAfterReport(statePath, "w", facts(70.0, 70.0), 24);
        StateManager.updateAfterReport(statePath, "w", facts(70.0, 70.0), 24);
        JsonObject flat = DiskJumpEvaluator.evaluate(facts(70.0, 70.0).getAsJsonObject("system"),
                StateManager.loadStateObject(statePath).getAsJsonObject("disk_baseline"), 5.0, 10.0);
        assertFalse(flat.get("active").getAsBoolean());
    }

    @Test
    void staleBaselineReplacedWithoutCompare() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        JsonObject old = DiskJumpEvaluator.baselineFromSystem(facts(40.0, 100.0).getAsJsonObject("system"),
                Instant.now().minusSeconds(8L * 86400L));
        JsonObject state = new JsonObject();
        state.add("disk_baseline", old);
        StateManager.writeStateObject(statePath, state);

        JsonObject current = facts(70.0, 70.0).getAsJsonObject("system");
        JsonObject result = DiskJumpEvaluator.evaluate(current,
                StateManager.loadStateObject(statePath).getAsJsonObject("disk_baseline"), 5.0, 10.0);
        assertFalse(result.get("active").getAsBoolean(), "an 8-day-old baseline is not compared");

        StateManager.updateAfterReport(statePath, "w", facts(70.0, 70.0), 24);
        assertEquals(70.0, baselinePct(statePath));
    }

    @Test
    void setModRestartPendingKeepsAnotherProcessWrite() throws Exception {
        Path race = temp.resolve("race").resolve(WatchtowerFiles.STATE_FILENAME);
        JsonObject pending = new JsonObject();
        com.google.gson.JsonArray jars = new com.google.gson.JsonArray();
        jars.add("a.jar");
        pending.add("jars", jars);
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(race, p -> StateManager.setModRestartPending(p, pending));
        assertTrue(doc.has("other_process"));
        assertTrue(doc.has(dev.mcstatus.watchtower.core.analyze.ModRestartNudge.STATE_KEY));
    }

    @Test
    void setBackupTestRestoreKeepsAnotherProcessWrite() throws Exception {
        Path race = temp.resolve("race").resolve(WatchtowerFiles.STATE_FILENAME);
        JsonObject job = new JsonObject();
        job.addProperty("phase", "running");
        JsonObject doc = StateWriteRace.keepsOtherProcessWrite(race, p -> StateManager.setBackupTestRestore(p, job));
        assertTrue(doc.has("other_process"));
        assertTrue(doc.has(dev.mcstatus.watchtower.core.analyze.BackupTestRestore.STATE_KEY));
    }
}
