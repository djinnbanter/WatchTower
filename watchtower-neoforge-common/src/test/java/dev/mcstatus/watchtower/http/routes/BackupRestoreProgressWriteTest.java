package dev.mcstatus.watchtower.http.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.BackupTestRestore;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R62 final review M5: a progress write must not bring back a test restore that Cancel cleared. */
class BackupRestoreProgressWriteTest {

    @TempDir
    Path temp;

    private Path state() throws Exception {
        Path state = temp.resolve("watchtower").resolve("state.json");
        Files.createDirectories(state.getParent());
        return state;
    }

    @Test
    void progressUpdatesTheRunningJob() throws Exception {
        Path state = state();
        StateManager.setBackupTestRestore(state, BackupTestRestore.newJob("j1", "a.zip", "d"));
        BackupRoutes.writeRestoreProgress(state, 42);
        JsonObject job = StateManager.getBackupTestRestore(state);
        assertEquals(42, job.get("progress_pct").getAsInt());
        assertEquals("j1", job.get("id").getAsString());
    }

    @Test
    void progressAfterCancelDoesNotBringTheJobBack() throws Exception {
        Path state = state();
        StateManager.setBackupTestRestore(state, BackupTestRestore.newJob("j1", "a.zip", "d"));
        StateManager.setBackupTestRestore(state, new JsonObject());
        BackupRoutes.writeRestoreProgress(state, 55);
        assertTrue(StateManager.getBackupTestRestore(state).entrySet().isEmpty(),
                "a cleared job stays cleared");
    }
}
