package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.SnapshotStore;
import dev.mcstatus.watchtower.core.report.ReportKind;
import dev.mcstatus.watchtower.core.report.ReportStore;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R51 T5b (D31, D33): the record lookups the record readers use in place of the path-keyed registries. They give the
 * store installed now on every call (so a reader that asks again follows a rebind), and refuse in a closed world.
 */
class StorageHandlesRecordLookupTest {

    @TempDir
    Path server;

    private StorageHandle handle;

    @AfterEach
    void closeHandle() {
        if (handle != null) {
            handle.close();
        }
    }

    /** A store that is neither a copyable SQLite store nor a memory one, so a rebind starts memory empty. */
    private static final class PlainSnapshotStore implements SnapshotStore {
        final Map<String, String> texts = new java.util.HashMap<>();
        int writes;

        @Override
        public void write(String name, String text) {
            writes++;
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
    void aReaderThatKeepsTheStoreAcrossARebindReachesMemoryAfterIt() throws Exception {
        handle = StorageHandles.of(server);
        PlainSnapshotStore first = new PlainSnapshotStore();
        first.write("snapshot", "{\"a\":1}");
        handle.install(Kind.SNAPSHOTS, first);
        Path root = WatchtowerFiles.root(server);
        SnapshotStore held = StorageHandles.snapshotStore(root);
        assertSame(handle.snapshots(), held, "the handle's stable view, not the raw store");
        assertEquals("{\"a\":1}", held.read("snapshot"));

        handle.rebindToMemory(new StorageHandle.RebindListener() { });

        assertEquals(null, held.read("snapshot"), "a store that cannot copy itself starts empty in memory");
        held.write("snapshot", "{\"b\":2}");
        assertEquals(1, first.writes, "the old store gets no more writes after the rebind");
        assertEquals("{\"b\":2}", StorageHandles.snapshotStore(root).read("snapshot"));
        assertFalse(Files.exists(root.resolve("snapshot.json")), "nothing reaches a file");
    }

    @Test
    void theOpsLookupKeepsTheRegistryStoreWhenNoCounterIsAsked() throws Exception {
        handle = StorageHandles.of(server);
        Path ops = WatchtowerFiles.opsCache(server);
        assertSame(handle.ops(), StorageHandles.opsStore(ops, WatchtowerFiles.state(server)));
        assertSame(handle.ops(), StorageHandles.opsStoreForServer(server));
        assertNotSame(handle.ops(), StorageHandles.opsStore(ops, null), "no counter: the registry's store");
    }

    @Test
    void aClosedWorldRefusesEveryKindAndMakesNoFiles() throws Exception {
        handle = StorageHandles.of(server);
        handle.close();

        assertThrows(IllegalStateException.class,
                () -> StorageHandles.opsStoreForServer(server).readDocument());
        assertThrows(IllegalStateException.class,
                () -> StorageHandles.opsStore(WatchtowerFiles.opsCache(server), null).readDocument());
        assertThrows(IllegalStateException.class,
                () -> StorageHandles.reportStore(WatchtowerFiles.reportDir(server)).listReports());
        assertThrows(IllegalStateException.class,
                () -> StorageHandles.reportStore(WatchtowerFiles.reportDir(server))
                        .save(ReportKind.REPORT, "x", "{}", "b"));
        assertThrows(IllegalStateException.class,
                () -> StorageHandles.snapshotStore(WatchtowerFiles.root(server)).read("snapshot"));
        assertThrows(IllegalStateException.class,
                () -> StorageHandles.incidentStore(WatchtowerFiles.incidentsDir(server)).listSummaries(5));
        assertThrows(IllegalStateException.class,
                () -> StorageHandles.rollupSource(WatchtowerFiles.performanceRollups(server)).rollupsForHours(1));
        assertFalse(Files.exists(WatchtowerFiles.root(server)), "a stopped world makes no watchtower folder");
    }

    @Test
    void aNewOpenAfterTheCloseWorksAgain() throws Exception {
        handle = StorageHandles.of(server);
        handle.close();
        handle = StorageHandles.of(server);

        ReportStore reports = StorageHandles.reportStore(WatchtowerFiles.reportDir(server));
        assertTrue(reports.listReports().isEmpty());
        assertTrue(StorageHandles.rollupSource(WatchtowerFiles.performanceRollups(server)).rollupsForHours(1).isEmpty());
    }

    @Test
    void aPathNoHandleOwnedStillGetsTheRegistryStore(@TempDir Path other) throws Exception {
        assertEquals(null, StorageHandles.snapshotStore(WatchtowerFiles.root(other)).read("snapshot"));
        assertTrue(StorageHandles.rollupSource(null).rollupsForHours(1).isEmpty());
        assertTrue(StorageHandles.reportStore(WatchtowerFiles.reportDir(other)).listReports().isEmpty());
        StorageHandles.opsStore(null, null).readDocument(); // a null path still reads empty and does not throw
    }
}
