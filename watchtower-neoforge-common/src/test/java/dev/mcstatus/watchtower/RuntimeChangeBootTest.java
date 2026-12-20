package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B16 at boot: the values come from the server context and the JVM, and the postmortem job writes them. */
class RuntimeChangeBootTest {

    @TempDir
    Path dir;

    @AfterEach
    void forgetRolled() {
        ExternalKillSessionWriter.resetForTests();
    }

    @Test
    void valuesComeFromTheContextAndTheJvmArguments() {
        ModMutateRunnerTest.FakeServer server = new ModMutateRunnerTest.FakeServer(dir);
        Map<String, String> v = RuntimeChangeBoot.values(server, List.of("-Xmx14G"), 0);
        assertEquals("14", v.get("xmx"));
        assertEquals(server.minecraftVersion(), v.get("minecraft"));
        assertEquals(server.modVersion(), v.get("watchtower"));
        assertTrue(v.containsKey("java"));
    }

    @Test
    void anUnknownHeapLimitIsLeftOut() {
        ModMutateRunnerTest.FakeServer server = new ModMutateRunnerTest.FakeServer(dir);
        assertFalse(RuntimeChangeBoot.values(server, List.of(), 0).containsKey("xmx"));
    }

    @Test
    void thePostmortemJobStillRecordsWhenTheAnalysisFails() throws Exception {
        Path statePath = WatchtowerPaths.statePath(dir);
        ModMutateRunnerTest.FakeServer server = new ModMutateRunnerTest.FakeServer(dir);
        try {
            ExternalKillPostmortemScheduler.runOnce(server, () -> {
                throw new IllegalStateException("ops store broken");
            });
        } catch (IllegalStateException expected) {
            // the analysis failure is rethrown; the record must exist all the same
        }
        JsonObject doc = StateManager.loadStateObject(statePath);
        assertTrue(doc.has("runtime_changes"), "the baseline is written at the same point as the roll forward");
        assertEquals(0, doc.getAsJsonObject("runtime_changes").getAsJsonArray("changes").size());
    }
}
