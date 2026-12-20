package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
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
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/state/StateManager.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        assertTrue(src.contains("return ClientModIgnoreState.getIgnoredClientMods(statePath);"));
        assertTrue(src.contains(
                "ClientModIgnoreState.ignoreClientMod(statePath, modId, when, by, note);"));
    }

    private Path racePath() {
        return temp.resolve("race").resolve(WatchtowerFiles.STATE_FILENAME);
    }

    @Test
    void ignoreClientModKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p -> ClientModIgnoreState.ignoreClientMod(
                p, "sodium", Instant.parse("2026-10-11T12:00:00Z"), "dashboard", null));
        assertTrue(doc.has("other_process"));
        assertTrue(doc.getAsJsonObject("ignored_client_mods").has("sodium"));
    }

    @Test
    void unignoreClientModKeepsAnotherProcessWrite() throws Exception {
        var ignores = new com.google.gson.JsonObject();
        ignores.add("sodium", new com.google.gson.JsonObject());
        var seed = new com.google.gson.JsonObject();
        seed.add("ignored_client_mods", ignores);
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), seed,
                p -> ClientModIgnoreState.unignoreClientMod(p, "sodium"));
        assertTrue(doc.has("other_process"));
        assertTrue(!doc.getAsJsonObject("ignored_client_mods").has("sodium"));
    }

    @Test
    void unignoreOfAModThatIsNotIgnoredWritesNothing() throws Exception {
        Path statePath = temp.resolve("noop").resolve(WatchtowerFiles.STATE_FILENAME);
        ClientModIgnoreState.unignoreClientMod(statePath, "sodium");
        assertTrue(!Files.exists(statePath), "nothing to undo, so no state file is made");
    }
}
