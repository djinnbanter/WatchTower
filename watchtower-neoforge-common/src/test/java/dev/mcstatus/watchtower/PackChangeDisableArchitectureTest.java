package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackChangeDisableArchitectureTest {

    @Test
    void disableRouteDelegatesAndConfirmStays() throws Exception {
        String http = Files.readString(httpServer());
        assertFalse(http.contains("private void handleModsDisableEnable"), http);
        int disable = http.indexOf("private void handleModsDisable");
        int enable = http.indexOf("private void handleModsEnable");
        String disableMethod = http.substring(disable, enable);
        assertTrue(disableMethod.contains("requireApiAuth"), disableMethod);
        assertTrue(disableMethod.contains("ModMutateHttp.handleDisable("), disableMethod);
        assertFalse(disableMethod.contains("ModJarDisable.disable"), disableMethod);

        String mutate = Files.readString(mutateHttp());
        assertTrue(mutate.contains("world_risk_confirm_required"), mutate);
        assertTrue(mutate.contains("public static void handleDisable("), mutate);
        assertTrue(mutate.contains("public static void handleEnable("), mutate);
    }

    private static Path httpServer() {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        return path;
    }

    private static Path mutateHttp() {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/ModMutateHttp.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        return path;
    }
}
