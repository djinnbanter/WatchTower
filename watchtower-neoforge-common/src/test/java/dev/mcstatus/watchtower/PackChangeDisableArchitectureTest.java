package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackChangeDisableArchitectureTest {

    @Test
    void disableRouteDelegatesAndConfirmStays() throws Exception {
        String http = Files.readString(modRoutes());
        assertFalse(http.contains("handleModsDisableEnable"), http);
        int disable = http.indexOf("private static void handleModsDisable");
        int enable = http.indexOf("private static void handleModsEnable");
        String disableMethod = http.substring(disable, enable);
        assertFalse(disableMethod.contains("requireCapability"), disableMethod);
        int row = http.indexOf("new Route(\"/api/mods/disable\"");
        assertTrue(row >= 0, "disable row");
        String disableRow = http.substring(row, http.indexOf("ModRoutes::handleModsDisable", row));
        assertTrue(disableRow.contains("Access.CAPABILITY, AccountCapabilities.MODS_DISABLE"), disableRow);
        assertTrue(disableMethod.contains("ModMutateHttp.handleDisable("), disableMethod);
        assertFalse(disableMethod.contains("ModJarDisable.disable"), disableMethod);

        String mutate = Files.readString(mutateHttp());
        assertTrue(mutate.contains("world_risk_confirm_required"), mutate);
        assertTrue(mutate.contains("public static void handleDisable("), mutate);
        assertTrue(mutate.contains("public static void handleEnable("), mutate);
    }

    private static Path modRoutes() {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/http/routes/ModRoutes.java");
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
