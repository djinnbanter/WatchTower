package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientModIgnoreStateTest {

    @TempDir
    Path temp;

    @Test
    void groupWriteIsVisibleThroughStateManager() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        ClientModIgnoreState.ignoreClientMod(
                statePath, "jei", Instant.parse("2026-10-11T12:00:00Z"), "dashboard", "recipe sync");
        assertTrue(StateManager.getIgnoredClientMods(statePath).has("jei"));
    }

    @Test
    void stateManagerDelegatesTheRead() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/StateManager.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        assertTrue(src.contains("return ClientModIgnoreState.getIgnoredClientMods(statePath);"));
        assertTrue(src.contains(
                "ClientModIgnoreState.ignoreClientMod(statePath, modId, when, by, note);"));
    }
}
