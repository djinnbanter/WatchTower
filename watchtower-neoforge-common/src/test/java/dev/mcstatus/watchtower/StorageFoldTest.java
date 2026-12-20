package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageFacts;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R51 T5e-3 part 2: health and the per-world facts are held by the world's handle. {@code WatchtowerStorage} keeps
 * no copy, so a degrade made through it shows on the handle, and a new open starts with clean facts.
 */
class StorageFoldTest {

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        WatchtowerStorage.close();
        WatchtowerStorage.forgetBindingsForTest();
        WatchtowerStorage.resetHealthForTest();
    }

    private void open(String conf) throws Exception {
        ImportBootKit.conf(server, conf);
        WatchtowerStorage.open(server, ImportBootKit.nativeDir(), name -> null,
                new WatchtowerStorageTest.RecordingLogger());
    }

    @Test
    void enterDegradedReachesTheHandleHealth() throws Exception {
        open("STORAGE_ENGINE=json\n");
        StorageHandle handle = WatchtowerStorage.handle(server);
        assertTrue(handle.health().current().isEmpty());

        WatchtowerStorage.enterDegraded(StorageHealth.Cause.STOPPED_SAVING, "the disk went away");

        StorageHealth.Snapshot snap = handle.health().current().orElseThrow();
        assertEquals(StorageHealth.Cause.STOPPED_SAVING, snap.cause());
        assertEquals("the disk went away", snap.detail());
        assertTrue(WatchtowerStorage.degraded());
        assertEquals(snap, WatchtowerStorage.health().orElseThrow());
    }

    @Test
    void theHealthRecordIsTheHandlesOwnObject() throws Exception {
        open("STORAGE_ENGINE=json\n");
        StorageHandle handle = WatchtowerStorage.handle(server);
        handle.health().enter(StorageHealth.Cause.DAMAGED, "x", Instant.now());
        assertTrue(WatchtowerStorage.degraded(), "a degrade made on the handle is the one WatchtowerStorage reports");
    }

    @Test
    void aNewOpenStartsWithCleanHealthAndNoLastExport() throws Exception {
        open("STORAGE_ENGINE=json\n");
        StorageHandle handle = WatchtowerStorage.handle(server);
        handle.facts().lastExport(new StorageFacts.LastMove("export", Instant.now(), true, "old"));
        WatchtowerStorage.enterDegraded(StorageHealth.Cause.DAMAGED, "old trouble");

        WatchtowerStorage.close();
        open("STORAGE_ENGINE=json\n");

        StorageHandle again = WatchtowerStorage.handle(server);
        assertFalse(WatchtowerStorage.degraded());
        assertTrue(again.health().current().isEmpty());
        assertNull(again.facts().lastExport());
    }

    @Test
    void aJsonOpenGivesTheFactsAProbeThatSaysWhyTheDatabaseCannotRun() throws Exception {
        open("STORAGE_ENGINE=json\n");
        StorageFacts.Availability a = WatchtowerStorage.handle(server).facts().availability(null);
        assertSame(a, WatchtowerStorage.handle(server).facts().availability(null), "the answer is kept");
        assertEquals(a.available(), a.reason() == null);
    }
}
