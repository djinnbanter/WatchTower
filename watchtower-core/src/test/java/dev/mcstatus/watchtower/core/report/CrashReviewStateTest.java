package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashReviewStateTest {

    @TempDir
    Path temp;

    @Test
    void groupWriteIsVisibleThroughStateManager() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        CrashReviewState.acknowledgeCrash(
                statePath, "crash-a.txt", Instant.parse("2026-10-11T12:00:00Z"),
                "dashboard", null, null);
        assertTrue(StateManager.getAcknowledgedCrashes(statePath).has("crash-a.txt"));
    }

    @Test
    void stateManagerDelegatesTheRead() throws Exception {
        String src = Files.readString(source());
        assertTrue(src.contains("return CrashReviewState.getAcknowledgedCrashes(statePath);"));
        assertTrue(src.contains(
                "CrashReviewState.acknowledgeCrash(statePath, crashFile, when, by, category, plainEnglish);"));
        assertFalse(method(src, "public static JsonObject getAcknowledgedCrashes").contains("loadState"));
    }

    private static Path source() {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/StateManager.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        return path;
    }

    private static String method(String src, String signature) {
        int start = src.indexOf(signature);
        int end = src.indexOf("public static", start + signature.length());
        return src.substring(start, end);
    }
}
