package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The ops store for a server comes from its storage handle (the old WatchtowerStores door is gone, R51 T5e-3). */
class WatchtowerStoresTest {

    @TempDir
    Path temp;

    @AfterEach
    void closeHandle() {
        StorageHandles.find(temp).ifPresent(StorageHandle::close);
    }

    @Test
    void opsByDirectoryWritesTheStandardFile() throws Exception {
        StorageHandles.of(temp).ops().save(s -> s.document().addProperty("x", 1));
        assertTrue(Files.exists(WatchtowerPaths.opsCachePath(temp)));
    }

    @Test
    void opsByDirectoryBumpsTheStandardStateFile() throws Exception {
        StorageHandles.of(temp).ops().save(s -> s.bumpSeq());
        assertEquals(1, StateManager.loadStateObject(WatchtowerPaths.statePath(temp))
                .get("ops_cache_seq").getAsInt());
    }

    @Test
    void boundStoreIsReturned() {
        InMemoryOpsStore memory = new InMemoryOpsStore();
        StorageHandle handle = StorageHandles.of(temp);
        handle.install(Kind.OPS, memory);
        assertSame(memory, handle.current(Kind.OPS));
        assertSame(handle.ops(), StorageHandles.of(temp).ops());
    }
}
