package dev.mcstatus.watchtower.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.report.engine.ReportPreset;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HeadlessReportConfigTest {

    @TempDir
    Path temp;

    @Test
    void passesPanelRunning() throws Exception {
        Path server = PanelRunnerFake.craftyServer(temp);
        var config = PanelRunnerFake.withRunningDaemon(() -> {
            try {
                return HeadlessReportConfig.forPreset(server, ReportPreset.values()[0], null, null, null,
                        ServerLiveness.Liveness.STOPPED);
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        });
        assertTrue(config.panelRunning());
    }
}
