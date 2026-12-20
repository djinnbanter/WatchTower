package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * R65 T10 (REP-02, STO-06): an empty record slot builds a JSON store only in JSON mode. In SQLite mode it throws, so
 * a reader that runs while the database is opening or stopping never writes a JSON substitute beside the database.
 */
class SwappableStoresTest {

    @TempDir
    Path server;

    private StorageHandle handle;

    @AfterEach
    void closeHandle() {
        if (handle != null) {
            handle.close();
        }
    }

    /** One call per slot that WatchtowerStorage binds at open: ops, state, audit, incidents, reports, snapshots. */
    private Map<String, Executable> sixCalls() {
        Map<String, Executable> calls = new LinkedHashMap<>();
        calls.put("OPS", () -> handle.ops().readDocument());
        calls.put("STATE", () -> handle.state().read());
        calls.put("AUDIT", () -> handle.audit().recent(1));
        calls.put("INCIDENTS", () -> handle.incidents().listSummaries(1));
        calls.put("REPORTS", () -> handle.reports().listReports());
        calls.put("SNAPSHOTS", () -> handle.snapshots().read("snapshot"));
        return calls;
    }

    @Test
    void unboundSlotThrowsInSqliteMode() {
        handle = StorageHandles.of(server);
        handle.engine(StorageHandle.Engine.SQLITE);
        sixCalls().forEach((kind, call) -> {
            IllegalStateException e = assertThrows(IllegalStateException.class, call, kind);
            assertEquals(SwappableStores.STOPPED_MESSAGE, e.getMessage(), kind);
        });
    }

    @Test
    void unboundSlotStillLazyInJsonMode() {
        handle = StorageHandles.of(server);
        assertEquals(StorageHandle.Engine.JSON, handle.engine());
        sixCalls().forEach((kind, call) -> assertDoesNotThrow(call, kind));
    }

    @Test
    void rollupsSlotStaysLazy() {
        handle = StorageHandles.of(server);
        handle.engine(StorageHandle.Engine.SQLITE);
        assertNotNull(assertDoesNotThrow(() -> handle.rollups().rollupsForHours(1)));
    }

    @Test
    void anInstalledStoreAnswersInSqliteMode() {
        handle = StorageHandles.of(server);
        handle.engine(StorageHandle.Engine.SQLITE);
        handle.install(SwappableStores.Kind.STATE, new InMemoryStateStore());
        assertDoesNotThrow(() -> handle.state().read());
    }

    @Test
    void lateCallAfterStopGetsStoppedMessage() {
        handle = StorageHandles.of(server);
        handle.engine(StorageHandle.Engine.SQLITE);
        handle.close();
        sixCalls().forEach((kind, call) -> {
            IllegalStateException e = assertThrows(IllegalStateException.class, call, kind);
            assertEquals(SwappableStores.STOPPED_MESSAGE, e.getMessage(), kind);
        });
    }

    @Test
    void unboundSlotThrowsInMemoryModeAndWritesNoJsonFile() throws Exception {
        handle = StorageHandles.of(server);
        handle.engine(StorageHandle.Engine.MEMORY);
        sixCalls().forEach((kind, call) -> {
            IllegalStateException e = assertThrows(IllegalStateException.class, call, kind);
            assertEquals(SwappableStores.STOPPED_MESSAGE, e.getMessage(), kind);
        });
        try (var files = java.nio.file.Files.walk(server)) {
            assertEquals(java.util.List.of(), files.filter(java.nio.file.Files::isRegularFile).toList(),
                    "a memory world must not get a JSON file beside it");
        }
    }

    @Test
    void rollupsSlotStaysLazyInMemoryMode() {
        handle = StorageHandles.of(server);
        handle.engine(StorageHandle.Engine.MEMORY);
        assertNotNull(assertDoesNotThrow(() -> handle.rollups().rollupsForHours(1)));
    }

    @Test
    void onlyRollupsMayStayLazy() {
        for (SwappableStores.Kind kind : SwappableStores.Kind.values()) {
            assertEquals(kind != SwappableStores.Kind.ROLLUPS, kind.refusesWhenEmpty(), kind.name());
        }
    }
}
