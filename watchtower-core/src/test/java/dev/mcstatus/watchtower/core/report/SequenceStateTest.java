package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SequenceStateTest {

    @TempDir
    Path temp;

    @Test
    void bumpIsVisibleThroughStateManager() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        assertEquals(1, SequenceState.incrementOpsCacheSeq(statePath));
        assertEquals(1, StateManager.loadStateObject(statePath).get("ops_cache_seq").getAsInt());
        assertEquals(2, StateManager.incrementOpsCacheSeq(statePath));
    }

    @Test
    void stateManagerDelegatesTheBump() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/StateManager.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        assertTrue(src.contains("return SequenceState.incrementOpsCacheSeq(statePath);"));
    }
}
