package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.mcstatus.watchtower.runtime.ServerContext;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModReportConfigPanelTest {

    @TempDir
    Path server;

    @Test
    void modKeepsNeoforgeLoader() throws Exception {
        Files.writeString(server.resolve("fabric-server-launch.jar"), "x");
        ServerContext ctx = new ModMutateRunnerTest.FakeServer(server);
        assertEquals("neoforge", ModReportConfig.forServer(ctx).loader());
    }
}
