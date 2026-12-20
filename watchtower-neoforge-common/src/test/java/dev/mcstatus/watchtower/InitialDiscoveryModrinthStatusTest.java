package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The first check's status says what the Modrinth lookup is doing: running, done or off. */
class InitialDiscoveryModrinthStatusTest {

    private static Path statusWith(Path dir, String word) throws Exception {
        Path file = dir.resolve(InitialDiscoveryRunner.STATUS_FILENAME);
        Files.writeString(file, "{\"success\":true,\"modrinth_scan\":\"" + word + "\"}");
        return file;
    }

    @Test
    void runningWhileTheScanRuns(@TempDir Path dir) throws Exception {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        state.tryBeginModrinthScan();
        JsonObject out = InitialDiscoveryRunner.buildLiveStatus(state, statusWith(dir, "running"));
        assertEquals("running", out.get("modrinth_scan").getAsString());
    }

    @Test
    void doneOnceTheScanHasEnded(@TempDir Path dir) throws Exception {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        JsonObject out = InitialDiscoveryRunner.buildLiveStatus(state, statusWith(dir, "running"));
        assertEquals("done", out.get("modrinth_scan").getAsString());
    }

    @Test
    void offStaysOff(@TempDir Path dir) throws Exception {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        JsonObject out = InitialDiscoveryRunner.buildLiveStatus(state, statusWith(dir, "off"));
        assertEquals("off", out.get("modrinth_scan").getAsString());
    }

    @Test
    void noFieldWhileANewCheckRuns(@TempDir Path dir) throws Exception {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        state.tryBeginDiscovery();
        JsonObject out = InitialDiscoveryRunner.buildLiveStatus(state, statusWith(dir, "done"));
        assertFalse(out.has("modrinth_scan"));
    }
}
