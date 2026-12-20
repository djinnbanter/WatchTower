package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SuppressionStateTest {

    @TempDir
    Path temp;

    @Test
    void groupWriteIsVisibleThroughStateManager() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        JsonArray suppressed = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("id", "WORLD_PRESSURE");
        suppressed.add(row);
        SuppressionState.setSuppressedIssues(statePath, suppressed);
        assertEquals(1, StateManager.getSuppressedIssues(statePath).size());
    }

    @Test
    void stateManagerDelegatesTheRead() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/state/StateManager.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        assertTrue(src.contains("return SuppressionState.getSuppressedIssues(statePath);"));
    }

    @Test
    void setSuppressedIssuesKeepsAnotherProcessWrite() throws Exception {
        var arr = new JsonArray();
        arr.add("DISK_HIGH");
        Path race = temp.resolve("race").resolve(WatchtowerFiles.STATE_FILENAME);
        var doc = StateWriteRace.keepsOtherProcessWrite(race, p -> SuppressionState.setSuppressedIssues(p, arr));
        assertTrue(doc.has("other_process"));
        assertEquals(1, doc.getAsJsonArray("suppressed_issues").size());
    }
}
