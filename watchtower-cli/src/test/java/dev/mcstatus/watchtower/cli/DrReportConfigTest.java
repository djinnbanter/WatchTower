package dev.mcstatus.watchtower.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DrReportConfigTest {

    @TempDir
    Path temp;

    @Test
    void passesPanelRunning() throws Exception {
        Path server = PanelRunnerFake.craftyServer(temp);
        var config = PanelRunnerFake.withRunningDaemon(() -> {
            try {
                return DrReportConfig.forServer(server, 60, null, ServerLiveness.Liveness.STOPPED);
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        });
        assertTrue(config.panelRunning());
    }

    @Test
    void detectsFabricNotNeoforge() throws Exception {
        Path server = temp.resolve("plain");
        java.nio.file.Files.createDirectories(server);
        java.nio.file.Files.writeString(server.resolve("fabric-server-launch.jar"), "x");
        var config = DrReportConfig.forServer(server, 60, null, ServerLiveness.Liveness.STOPPED);
        assertEquals("fabric", config.loader());
    }
}
