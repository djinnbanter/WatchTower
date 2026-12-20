package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiagnosticsPackagerRemovalTest {

    @Test
    void sizeFormattingDoesNotUseDiagnosticsPackager() throws Exception {
        String runner = Files.readString(resolve(
                "src/main/java/dev/mcstatus/watchtower/SupportComposeRunner.java",
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/SupportComposeRunner.java"));
        String commands = Files.readString(resolve(
                "../mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerCommands.java",
                "mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerCommands.java"));
        assertTrue(runner.contains("ForensicsZipUtil.formatSize"));
        assertFalse(runner.contains("DiagnosticsPackager"));
        // R49 T5: the commands hand the compose to the runner, which formats the size; they format nothing themselves.
        assertTrue(commands.contains("SupportComposeRunner.runAsync"));
        assertFalse(commands.contains("DiagnosticsPackager"));
        assertFalse(Files.isRegularFile(resolve(
                "src/main/java/dev/mcstatus/watchtower/DiagnosticsPackager.java",
                "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/DiagnosticsPackager.java")));
    }

    private static Path resolve(String fromModule, String fromRepo) {
        Path module = Path.of(fromModule);
        if (Files.isRegularFile(module)) {
            return module;
        }
        return Path.of(fromRepo);
    }
}
