package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.runtime.ServerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** R51 T5-0 (D27): {@link ServerContext#storage()} is the one way common code reaches a world's handle. */
class ServerContextStorageTest {

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        StorageHandles.find(server).ifPresent(StorageHandle::close);
    }

    @Test
    void storageIsTheHandleForTheServerDirectory() {
        ServerContext ctx = new FakeServerContext(server);
        StorageHandle handle = ctx.storage();
        assertNotNull(handle);
        assertSame(handle, ctx.storage(), "one handle per world");
        assertSame(handle, StorageHandles.find(server).orElseThrow());
        assertSame(handle, WatchtowerStorage.handle(server));
    }

    @Test
    void aHandleMadeThroughTheContextHoldsTheCommonThreadFactory() {
        StorageHandle handle = new FakeServerContext(server).storage();
        Thread t = handle.threadFactory().newThread(() -> { });
        assertEquals(WatchtowerStorage.HANDLE_THREAD_NAME, t.getName());
    }

    /** R51 T5b (D33): after a close, storage() is the closed handle. It does not make a fresh unbound JSON handle. */
    @Test
    void afterACloseStorageIsTheClosedHandleThatRefuses() {
        ServerContext ctx = new FakeServerContext(server);
        StorageHandle handle = ctx.storage();
        handle.close();

        StorageHandle again = ctx.storage();
        assertSame(handle, again, "the closed handle, not a new one");
        assertTrue(again.isClosed());
        assertTrue(StorageHandles.find(server).isEmpty(), "nothing was opened");
        assertThrows(IllegalStateException.class, () -> again.ops().readDocument());
        assertSame(handle, WatchtowerStorage.handle(server));
    }

    /** R51 T5b (D33): a new open after the close makes a new handle again. */
    @Test
    void aNewOpenAfterTheCloseMakesANewHandle() {
        ServerContext ctx = new FakeServerContext(server);
        StorageHandle first = ctx.storage();
        first.close();
        StorageHandle second = StorageHandles.of(server);
        assertNotSame(first, second);
        assertSame(second, ctx.storage());
        assertFalse(ctx.storage().isClosed());
    }
}
