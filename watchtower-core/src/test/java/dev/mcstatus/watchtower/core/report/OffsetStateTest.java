package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OffsetStateTest {

    @TempDir
    Path temp;

    @Test
    void sparkTimestampIsVisibleThroughStateManager() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        OffsetState.setLastSparkAutoCaptureAt(statePath, 1_700_000_000L);
        assertEquals(1_700_000_000L, StateManager.getLastSparkAutoCaptureAt(statePath));
    }

    @Test
    void stateManagerDelegatesTheRead() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/StateManager.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        assertTrue(src.contains("return OffsetState.getLastSparkAutoCaptureAt(statePath);"));
        assertTrue(src.contains("return OffsetState.getOpsLogOffset(statePath);"));
        assertTrue(src.contains("return getOpsLogOffset(statePath);"));
    }
}
