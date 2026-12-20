package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.storage.SqliteStartException;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
import dev.mcstatus.watchtower.core.storage.StorageOpenResult;
import dev.mcstatus.watchtower.runtime.ServerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R51 T5-0 (D29, review I1): the real boot path, {@link WatchtowerStorage#open}, sets the handle's engine kind on
 * every route, so a caller that asks the handle gets the truth. {@link ServerContext#storage()} reports the same.
 */
class WatchtowerStorageEngineKindTest {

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

    private StorageHandle viaContext() {
        return new FakeServerContext(server).storage();
    }

    private void assertKind(StorageHandle.Engine expected) {
        StorageHandle handle = StorageHandles.find(server).orElseThrow();
        assertEquals(expected, handle.engine());
        ServerContext ctx = new FakeServerContext(server);
        assertSame(handle, ctx.storage());
        assertEquals(expected, ctx.storage().engine(), "the context reports the same kind");
    }

    private void refusedWith(SqliteStartException.Reason reason) throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        Files.createDirectories(WatchtowerFiles.root(server));
        Files.write(WatchtowerFiles.database(server), new byte[] {1, 2, 3});
        WatchtowerStorage.engineOpenForTest = request -> new StorageOpenResult(null, reason, "forced for the test",
                false, null, null);
        open();
        assertKind(StorageHandle.Engine.MEMORY);
    }

    /** R65 T10 (REP-02): the kind is SQLITE before the first slot is bound, so an early reader throws, not builds JSON. */
    @Test
    void openSetsSqliteBeforeTheFirstBind() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        java.util.concurrent.atomic.AtomicReference<StorageHandle.Engine> seen = new java.util.concurrent.atomic.AtomicReference<>();
        WatchtowerStorage.afterOpsBind = () -> seen.set(StorageHandles.find(server).orElseThrow().engine());
        try {
            open();
        } finally {
            WatchtowerStorage.afterOpsBind = null;
        }
        assertEquals(StorageHandle.Engine.SQLITE, seen.get(), "engine kind when the ops store has just been bound");
        assertKind(StorageHandle.Engine.SQLITE);
    }

    @Test
    void aSqliteBootIsSqlite() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        open();
        assertTrue(WatchtowerStorage.engine() != null);
        assertKind(StorageHandle.Engine.SQLITE);
    }

    @Test
    void aJsonBootIsJsonByChoiceNotByDefault() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=json\n");
        open();
        assertKind(StorageHandle.Engine.JSON);
    }

    @Test
    void aBootWithNoEngineKeyAndNoRecordsIsSqlite() throws Exception {
        // decision of 14 Dec 2026: a new install defaults to SQLite
        open();
        assertKind(StorageHandle.Engine.SQLITE);
    }

    @Test
    void aSqliteWorldThatDegradesLaterIsMemory() throws Exception {
        ImportBootKit.conf(server, "STORAGE_ENGINE=sqlite\n");
        open();
        WatchtowerStorage.enterDegraded(StorageHealth.Cause.STOPPED_SAVING, "forced for the test");
        assertKind(StorageHandle.Engine.MEMORY);
    }

    @Test
    void aLibraryThatWillNotLoadIsMemory() throws Exception {
        refusedWith(SqliteStartException.Reason.LIBRARY_BAD);
    }

    @Test
    void aLockHeldElsewhereIsMemory() throws Exception {
        refusedWith(SqliteStartException.Reason.LOCK_HELD);
    }

    @Test
    void aNewerDatabaseIsMemory() throws Exception {
        refusedWith(SqliteStartException.Reason.NEWER_DATABASE);
    }

    @Test
    void aColumnCheckFailureIsMemory() throws Exception {
        refusedWith(SqliteStartException.Reason.PRAGMA_MISMATCH);
    }

    @Test
    void anOpenFailureIsMemory() throws Exception {
        refusedWith(SqliteStartException.Reason.OTHER);
    }

    @Test
    void aContextAskedBeforeAnyOpenSeesJson() {
        assertEquals(StorageHandle.Engine.JSON, viaContext().engine());
    }
}
