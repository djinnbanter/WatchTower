package dev.mcstatus.watchtower.http.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.BackupTestRestore;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B24: the running test restore shows its step, the space it needs and who started it. */
class BackupRestoreStepWriteTest {

    @TempDir
    Path temp;

    private Path state() throws Exception {
        Path state = temp.resolve("watchtower").resolve("state.json");
        Files.createDirectories(state.getParent());
        return state;
    }

    @Test
    void newJobStartsAtCheckingSpaceWithWhoAndASandboxRelativeToWatchtower() throws Exception {
        JsonObject job = BackupTestRestore.newJob("j1", "a.zip", "D:/server/watchtower/restore-verify/j1", "ella",
                "restore-verify/j1");
        assertEquals("checking_space", job.get("step").getAsString());
        assertEquals("ella", job.get("by").getAsString());
        assertEquals("restore-verify/j1", job.get("sandbox").getAsString());
        assertFalse(job.has("needed_bytes"));
        assertEquals("running", job.get("status").getAsString());
        assertFalse(BackupTestRestore.newJob("j2", "a.zip", "d", null, "restore-verify/j2").has("by"));
    }

    @Test
    void stepAndSpaceAreWrittenToTheRunningJob() throws Exception {
        Path state = state();
        StateManager.setBackupTestRestore(state, BackupTestRestore.newJob("j1", "a.zip", "d"));
        BackupRoutes.writeRestoreSpace(state, 6_000L, 9_000_000_000L);
        BackupRoutes.writeRestoreStep(state, "unpacking");
        JsonObject job = StateManager.getBackupTestRestore(state);
        assertEquals("unpacking", job.get("step").getAsString());
        assertEquals(6_000L, job.get("needed_bytes").getAsLong());
        assertEquals(9_000_000_000L, job.get("free_bytes").getAsLong());
        assertEquals("j1", job.get("id").getAsString());
    }

    @Test
    void aStepAfterCancelDoesNotBringTheJobBack() throws Exception {
        Path state = state();
        StateManager.setBackupTestRestore(state, BackupTestRestore.newJob("j1", "a.zip", "d"));
        StateManager.setBackupTestRestore(state, new JsonObject());
        BackupRoutes.writeRestoreStep(state, "reading_world");
        BackupRoutes.writeRestoreSpace(state, 1L, 2L);
        assertTrue(StateManager.getBackupTestRestore(state).entrySet().isEmpty());
    }
}
