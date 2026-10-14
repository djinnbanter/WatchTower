package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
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
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/StateManager.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        assertTrue(src.contains("return PackSnapshotState.getPackChangeSnapshot(statePath);"));
    }
}
