package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.SnapshotStore;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.SwappableStores;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** R51 T5b (D31): a pack source set built before a rebind reads and writes memory after it; after a close it refuses. */
class SupportSourcesRebindTest {

    @TempDir
    Path server;

    private StorageHandle handle;

    @AfterEach
    void closeHandle() {
        if (handle != null) {
            handle.close();
        }
    }

    /** A snapshot store that cannot copy itself, so a rebind swaps it for an empty memory one. */
    private static final class PlainSnapshotStore implements SnapshotStore {
        final java.util.Map<String, String> texts = new java.util.HashMap<>();

        @Override
        public void write(String name, String text) {
            texts.put(name, text);
        }

        @Override
        public String read(String name) {
            return texts.get(name);
        }

        @Override
        public long savedAtMs(String name) {
            return -1;
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    @Test
    void aSourceSetBuiltBeforeARebindFollowsItToMemory() throws Exception {
        handle = StorageHandles.of(server);
        PlainSnapshotStore first = new PlainSnapshotStore();
        handle.install(SwappableStores.Kind.SNAPSHOTS, first);
        SupportSources sources = SupportSources.forServer(server, "files");
        sources.snapshots().write("platform", "{\"a\":1}");

        handle.rebindToMemory(new StorageHandle.RebindListener() { });

        assertNull(sources.snapshots().read("platform"), "the held view reaches the memory store, which starts empty");
        sources.snapshots().write("platform", "{\"m\":1}");
        assertEquals("{\"m\":1}", sources.snapshots().read("platform"));
        assertEquals("{\"a\":1}", first.texts.get("platform"), "the old store gets no write after the rebind");
        assertSame(handle.state(), sources.state(), "state is the handle's stable view");
    }

    @Test
    void aSourceSetAfterACloseRefuses() throws Exception {
        handle = StorageHandles.of(server);
        handle.close();
        SupportSources sources = SupportSources.forServer(server, "files");
        assertThrows(IllegalStateException.class, () -> sources.snapshots().read("platform"));
        assertThrows(IllegalStateException.class, () -> sources.reports().listReports());
        assertFalse(Files.exists(WatchtowerFiles.root(server)));
    }
}
