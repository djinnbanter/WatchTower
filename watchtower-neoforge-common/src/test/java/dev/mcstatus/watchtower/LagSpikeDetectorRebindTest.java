package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.report.JsonStateStore;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** R51 T5c (D31): a detector pass holds its ops store while a disk task is queued, so it holds the handle's view. */
class LagSpikeDetectorRebindTest {

    @TempDir
    Path server;

    @Test
    void aPassBuiltBeforeARebindWritesToMemoryAfterIt() throws Exception {
        StorageHandle handle = StorageHandles.of(server);
        try {
            Path state = WatchtowerFiles.state(server);
            Path opsFile = WatchtowerFiles.opsCache(server);
            Files.createDirectories(opsFile.getParent());
            Files.writeString(opsFile, "{\"schema_version\":1}");
            handle.install(Kind.STATE, new JsonStateStore(state));
            handle.install(Kind.OPS, new JsonOpsStore(opsFile, state));
            LagSpikeDetector.PathRefs paths = new LagSpikeDetector.PathRefs(new FakeServerContext(server));
            assertSame(handle.ops(), paths.ops(), "the pass holds the handle's view, not a raw store");

            handle.rebindToMemory(new StorageHandle.RebindListener() { });
            String fileBefore = Files.readString(opsFile);
            paths.ops().save(save -> save.document().addProperty("probe", "after"));

            assertEquals(fileBefore, Files.readString(opsFile), "the old file store gets no write after the rebind");
            assertEquals("after", handle.ops().readDocument().get("probe").getAsString());
            assertSame(InMemoryOpsStore.class, handle.current(Kind.OPS).getClass());
        } finally {
            handle.close();
        }
    }
}
