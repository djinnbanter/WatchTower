package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
import dev.mcstatus.watchtower.core.storage.StorageOpenResult;
import dev.mcstatus.watchtower.core.storage.SqliteStartException;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R51 D20: the storage handle is made in one place in {@link WatchtowerStorage}, with the thread factory built on
 * {@code JobExecutorFactory.real().newThread} (D12). The core default factory names its threads
 * {@code watchtower-storage-N}; the common one names them {@code watchtower-storage-db}, so the name tells which
 * factory the handle holds.
 */
class StorageHandleThreadFactoryTest {

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        ImportBootKit.reset(server);
        StorageHandles.find(server).ifPresent(StorageHandle::close);
    }

    private void open() throws Exception {
        WatchtowerStorage.open(server, ImportBootKit.nativeDir(), ImportBootKit.realSource(),
                new WatchtowerStorageTest.RecordingLogger());
    }

    private static void assertCommonFactory(StorageHandle handle) throws Exception {
        Thread t = handle.threadFactory().newThread(() -> { });
        assertEquals("watchtower-storage-db", t.getName(), "the handle holds the common factory");
        assertTrue(t.isDaemon());
        assertFalse(t.isAlive(), "made, not started");
    }

    @Test
    void aNormalOpenGivesTheHandleTheCommonFactory() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        open();
        assertFalse(WatchtowerStorage.degraded());
        assertCommonFactory(StorageHandles.find(server).orElseThrow());
    }

    @Test
    void aRebindThatMakesTheHandleGivesItTheCommonFactory() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        open();
        // Drop the handle the open made, so the rebind has to make its own.
        StorageHandles.find(server).orElseThrow().close();
        assertTrue(StorageHandles.find(server).isEmpty());

        WatchtowerStorage.enterDegraded(StorageHealth.Cause.STOPPED_SAVING, "forced for the test");

        assertTrue(WatchtowerStorage.degraded());
        assertCommonFactory(StorageHandles.find(server).orElseThrow());
    }

    @Test
    void aBootEntryIntoDegradedModeGivesTheHandleTheCommonFactory() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        Files.createDirectories(WatchtowerFiles.root(server));
        Files.write(WatchtowerFiles.database(server), new byte[] {1, 2, 3});
        WatchtowerStorage.engineOpenForTest = request -> new StorageOpenResult(null,
                SqliteStartException.Reason.LIBRARY_BAD, "forced for the test", false, null, null);

        open();

        assertTrue(WatchtowerStorage.degraded());
        assertCommonFactory(StorageHandles.find(server).orElseThrow());
        assertTrue(StateStores.at(WatchtowerFiles.state(server)) instanceof dev.mcstatus.watchtower.core.report.InMemoryStateStore);
    }
}
