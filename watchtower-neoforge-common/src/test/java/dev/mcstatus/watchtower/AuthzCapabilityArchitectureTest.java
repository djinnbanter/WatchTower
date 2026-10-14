package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthzCapabilityArchitectureTest {

    @Test
    void handlersNameTheirCapability() throws Exception {
        String mutate = Files.readString(file("ModMutateHttp.java"));
        String http = Files.readString(file("DashboardHttpServer.java"));
        assertTrue(slice(mutate, "void handleDisableEnable", "public static void handleDisable")
                .contains("MODS_DISABLE"));
        assertTrue(slice(mutate, "public static void handleConfigs(", "public static void handleConfigsUndo")
                .contains("MODS_CONFIG"));
        assertTrue(slice(http, "private void handleCrashAck(", "private void handleCrashAckAll")
                .contains("CRASHES_REVIEW"));
        assertTrue(slice(http, "private void handleSupportCompose", "private void handleSupportBundle")
                .contains("SUPPORT_COMPOSE"));
        assertTrue(mutate.contains("Owner must grant this permission ("));
    }

    private static String slice(String src, String start, String end) {
        int from = src.indexOf(start);
        int to = src.indexOf(end, from + start.length());
        if (to < 0) {
            to = Math.min(src.length(), from + 2500);
        }
        return src.substring(from, to);
    }

    private static Path file(String name) {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower").resolve(name);
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        return path;
    }
}
