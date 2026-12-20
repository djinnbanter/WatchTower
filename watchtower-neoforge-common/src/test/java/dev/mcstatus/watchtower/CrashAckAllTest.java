package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins the scope and fingerprint rules of the group review route. */
class CrashAckAllTest {

    @Test
    void onlyUnreviewedAtCallTime() throws Exception {
        String src = Files.readString(routes());
        int start = src.indexOf("void handleCrashAckAll(");
        int end = src.indexOf("void handleCrashContext(", start);
        String method = src.substring(start, end);
        assertTrue(method.contains("\"unreviewed\""), "default scope is unreviewed");
        assertTrue(method.contains("!fingerprint.equals(fp)"), "a fingerprint limits the review to its own group");
        assertTrue(method.contains("acknowledged && (fingerprint == null || !\"all\".equalsIgnoreCase(scope))"),
                "members already reviewed are skipped unless scope is all");
    }

    private static Path routes() {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/http/routes/CrashRoutes.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        return path;
    }
}
