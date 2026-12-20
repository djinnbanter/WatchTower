package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackSnapshotStateTest {

    @TempDir
    Path temp;

    @Test
    void groupWriteIsVisibleThroughStateManager() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        JsonObject snapshot = new JsonObject();
        snapshot.addProperty("mods", 3);
        PackSnapshotState.setPackChangeSnapshot(statePath, snapshot);
        assertEquals(3, StateManager.getPackChangeSnapshot(statePath).get("mods").getAsInt());
    }

    @Test
    void stateManagerDelegatesTheRead() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/state/StateManager.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        assertTrue(src.contains("return PackSnapshotState.getPackChangeSnapshot(statePath);"));
    }

    private Path racePath() {
        return temp.resolve("race").resolve(WatchtowerFiles.STATE_FILENAME);
    }

    @Test
    void saveLastModsOpsSnapshotKeepsAnotherProcessWrite() throws Exception {
        var snap = new com.google.gson.JsonArray();
        snap.add("a.jar");
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p -> PackSnapshotState.saveLastModsOpsSnapshot(p, snap));
        assertTrue(doc.has("other_process"));
        assertEquals(1, doc.getAsJsonArray("last_mods_ops_snapshot").size());
    }

    @Test
    void setPackChangeSnapshotKeepsAnotherProcessWrite() throws Exception {
        var snap = new JsonObject();
        snap.addProperty("n", 3);
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p -> PackSnapshotState.setPackChangeSnapshot(p, snap));
        assertTrue(doc.has("other_process"));
        assertEquals(3, doc.getAsJsonObject("pack_change_snapshot").get("n").getAsInt());
    }
}
