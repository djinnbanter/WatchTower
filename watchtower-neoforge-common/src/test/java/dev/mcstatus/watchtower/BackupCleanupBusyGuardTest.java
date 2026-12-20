package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.http.routes.BackupRoutes;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BackupCleanupBusyGuardTest {
    @Test
    void rejectsWhenRestoreBusyOrJobRunning() {
        assertTrue(BackupRoutes.shouldRejectCleanupBecauseBusy(true, "idle"));
        assertTrue(BackupRoutes.shouldRejectCleanupBecauseBusy(false, "running"));
        assertFalse(BackupRoutes.shouldRejectCleanupBecauseBusy(false, "ok"));
        assertFalse(BackupRoutes.shouldRejectCleanupBecauseBusy(false, null));
    }
}
