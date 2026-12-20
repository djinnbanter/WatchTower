package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The session rolls forward even when the analysis fails, so the heartbeat keeps working for the whole boot. */
class ExternalKillPostmortemRollTest {

    private static final Instant B0 = Instant.parse("2026-11-20T10:00:00Z");
    private static final Instant T0 = Instant.parse("2026-11-20T11:00:00Z");

    @TempDir
    Path dir;

    @AfterEach
    void forgetRolled() {
        ExternalKillSessionWriter.resetForTests();
    }

    @Test
    void aFailingAnalysisStillRollsForwardAndTheHeartbeatWrites() throws Exception {
        Path statePath = WatchtowerPaths.statePath(dir);
        JsonObject old = new JsonObject();
        old.addProperty("boot_at", B0.toString());
        old.addProperty("last_alive_at", T0.toString());
        StateManager.updateExternalKillSession(statePath, old);

        ModMutateRunnerTest.FakeServer server = new ModMutateRunnerTest.FakeServer(dir);
        assertThrows(IllegalStateException.class, () -> ExternalKillPostmortemScheduler.runOnce(server, () -> {
            throw new IllegalStateException("ops store broken");
        }));

        JsonObject rolled = StateManager.getExternalKillSession(statePath);
        assertNotEquals(B0.toString(), rolled.get("boot_at").getAsString(), "this boot's session was started");
        assertEquals(B0.toString(), rolled.get("postmortem_for").getAsString());

        Instant beat = Instant.now().plusSeconds(60);
        ExternalKillSessionWriter.heartbeat(statePath, beat, 3);
        JsonObject s = StateManager.getExternalKillSession(statePath);
        assertEquals(beat.toString(), s.get("last_alive_at").getAsString());
        assertEquals(3, s.get("cgroup_oom_kill").getAsLong());
    }
}
