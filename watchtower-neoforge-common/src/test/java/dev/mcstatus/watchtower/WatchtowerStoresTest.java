package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.StateManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The mod layer's one way to get the ops store for a server. */
class WatchtowerStoresTest {

    @TempDir
    Path temp;

    private Path bound;

    @AfterEach
    void unbind() {
        if (bound != null) {
            OpsStores.unbind(bound);
        }
    }

    @Test
    void opsByDirectoryWritesTheStandardFile() throws Exception {
        WatchtowerStores.ops(temp).save(s -> s.document().addProperty("x", 1));
        assertTrue(Files.exists(WatchtowerPaths.opsCachePath(temp)));
    }

    @Test
    void opsByDirectoryBumpsTheStandardStateFile() throws Exception {
        WatchtowerStores.ops(temp).save(s -> s.bumpSeq());
        assertEquals(1, StateManager.loadStateObject(WatchtowerPaths.statePath(temp))
                .get("ops_cache_seq").getAsInt());
    }

    @Test
    void boundStoreIsReturned() {
        InMemoryOpsStore memory = new InMemoryOpsStore();
        bound = WatchtowerFiles.opsCache(temp);
        OpsStores.bind(bound, memory);
        OpsStore store = WatchtowerStores.ops(temp);
        assertSame(memory, store);
    }
}
