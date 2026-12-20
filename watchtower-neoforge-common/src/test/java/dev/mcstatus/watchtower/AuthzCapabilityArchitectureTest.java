package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthzCapabilityArchitectureTest {

    @Test
    void handlersNameTheirCapability() throws Exception {
        // R65 T1: the right lives on the route row; the policy words the refusal.
        String mods = Files.readString(file("http/routes/ModRoutes.java"));
        String crashes = Files.readString(file("http/routes/CrashRoutes.java"));
        String reports = Files.readString(file("http/routes/ReportRoutes.java"));
        String policy = Files.readString(file("http/RequestPolicy.java"));
        assertTrue(slice(mods, "\"/api/mods/disable\"", "ModRoutes::handleModsDisable").contains("MODS_DISABLE"));
        assertTrue(slice(mods, "\"/api/mods/configs\"", "ModRoutes::handleModsConfigs)").contains("MODS_CONFIG"));
        assertTrue(slice(crashes, "\"/api/crashes/ack\"", "CrashRoutes::handleCrashAck").contains("CRASHES_REVIEW"));
        assertTrue(slice(reports, "\"/api/support/compose\"", "ReportRoutes::handleSupportCompose")
                .contains("SUPPORT_COMPOSE"));
        assertTrue(policy.contains("text.common.refusal_capability_required"));
        assertTrue(policy.contains("text.common.refusal_owner_only"));
        assertTrue(policy.contains("text.common.refusal_forbidden"));
        assertTrue(policy.contains("text.common.refusal_too_large"));
        assertFalse(policy.contains("Owner must grant this permission"), "the sentence lives in the rulebook text");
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
