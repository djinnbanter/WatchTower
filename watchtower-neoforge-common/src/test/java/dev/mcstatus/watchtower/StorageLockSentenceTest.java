package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.SqliteStartException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The refused-boot sentence for a held database lock comes from the rulebook text (D-70). */
class StorageLockSentenceTest {

    @Test
    void namesThePidWhenKnown(@TempDir Path server) {
        assertEquals("Another WatchTower process (PID 1234) has this world's database open. Stop it, then start"
                        + " the server again.",
                WatchtowerStorage.reasonFor(server, SqliteStartException.Reason.LOCK_HELD, "x", 1234L));
    }

    @Test
    void fallsBackWhenPidUnknown(@TempDir Path server) {
        assertEquals("Another process has this world's database open. Stop it, then start the server again.",
                WatchtowerStorage.reasonFor(server, SqliteStartException.Reason.LOCK_HELD, "x", -1L));
    }

    @Test
    void oldThreeArgFormStillWorks(@TempDir Path server) {
        assertEquals("Another process has this world's database open. Stop it, then start the server again.",
                WatchtowerStorage.reasonFor(server, SqliteStartException.Reason.LOCK_HELD, "x"));
    }

    @Test
    void ownPidReadsAsASecondOpenInThisServer(@TempDir Path server) {
        assertEquals("This server already has the world's database open.",
                WatchtowerStorage.reasonFor(server, SqliteStartException.Reason.LOCK_HELD, "x",
                        ProcessHandle.current().pid()));
    }

    @Test
    void lockFileErrorSaysCheckPermissionsAndSpace(@TempDir Path server) {
        assertEquals("WatchTower could not open its database lock file (Access is denied). Check the folder's"
                        + " permissions and free space, then start the server again.",
                WatchtowerStorage.reasonFor(server, SqliteStartException.Reason.LOCK_FILE_ERROR, "Access is denied"));
    }
}
