package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.incident.IncidentStore;
import dev.mcstatus.watchtower.core.live.RollupSource;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.ReportStore;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R51 T5b fix round 1: the stopped-world rule (D34), the no-counter ops view (D35), a rebind test for every slot
 * a record lookup hands out (m4), the reopen order (M3, m2), the empty-state-slot refusal and the relative-path
 * key (M4), and the order of {@code bindEmptyMemory} (M5).
 */
class StorageHandlesFixRound1Test {

    @TempDir
    Path server;

    private StorageHandle handle;

    @AfterEach
    void closeHandle() {
        if (handle != null) {
            handle.close();
        }
    }

    /** A store of {@code type} that counts calls and answers each with an empty value. It cannot copy itself. */
    @SuppressWarnings("unchecked")
    private static <T> T recorder(Class<T> type, AtomicInteger calls) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return method.getName().equals("equals") ? proxy == args[0] : System.identityHashCode(proxy);
            }
            calls.incrementAndGet();
            Class<?> r = method.getReturnType();
            if (r == boolean.class) {
                return false;
            }
            if (r == int.class) {
                return 0;
            }
            if (r == long.class) {
                return 0L;
            }
            if (r == List.class) {
                return List.of();
            }
            if (r == JsonObject.class) {
                return new JsonObject();
            }
            return null;
        });
    }

    private static final StorageHandle.RebindListener PLAIN = new StorageHandle.RebindListener() { };

    @Test
    void everyClosedViewSaysTheStoppedSentenceInPlainWords() {
        handle = StorageHandles.of(server);
        handle.close();
        List<Executable> calls = List.of(
                () -> StorageHandles.opsStoreForServer(server).readDocument(),
                () -> StorageHandles.opsStoreForServer(server, null).readDocument(),
                () -> StorageHandles.reportStore(WatchtowerFiles.reportDir(server)).listReports(),
                () -> StorageHandles.snapshotStore(WatchtowerFiles.root(server)).read("snapshot"),
                () -> StorageHandles.incidentStore(WatchtowerFiles.incidentsDir(server)).listSummaries(1),
                () -> StorageHandles.rollupSource(WatchtowerFiles.performanceRollups(server)).rollupsForHours(1),
                () -> StorageHandles.stateView(WatchtowerFiles.state(server)).read());
        for (Executable call : calls) {
            IllegalStateException e = assertThrows(IllegalStateException.class, call);
            assertEquals("WatchTower storage for this world has stopped.", e.getMessage());
        }
        assertThrows(StorageStoppedException.class, () -> StorageHandles.stateStore(WatchtowerFiles.state(server)));
    }

    @Test
    void aReopenGivesTheOpenHandlesViewsAndNoTombstone() throws Exception {
        handle = StorageHandles.of(server);
        handle.close();
        assertTrue(StorageHandles.closed(server).isPresent());
        handle = StorageHandles.of(server);
        assertFalse(StorageHandles.closed(server).isPresent(), "the reopen trims the tombstones");
        assertSame(handle.reports(), StorageHandles.reportStore(WatchtowerFiles.reportDir(server)));
        assertSame(handle.rollups(), StorageHandles.rollupSource(WatchtowerFiles.performanceRollups(server)));
        assertNotNull(StorageHandles.stateStore(WatchtowerFiles.state(server)));
    }

    @Test
    void aHeldOpsViewFollowsARebindWithAndWithoutTheCounter() throws Exception {
        handle = StorageHandles.of(server);
        AtomicInteger calls = new AtomicInteger();
        handle.install(Kind.OPS, recorder(OpsStore.class, calls));
        OpsStore withCounter = StorageHandles.opsStore(WatchtowerFiles.opsCache(server), WatchtowerFiles.state(server));
        OpsStore noCounter = StorageHandles.opsStoreForServer(server, null);
        assertNotSame(handle.ops(), noCounter, "a view of its own, so it can drop the counter");
        withCounter.readDocument();
        noCounter.readDocument();
        assertEquals(2, calls.get());

        handle.rebindToMemory(PLAIN);

        assertNotNull(withCounter.readDocument());
        assertNotNull(noCounter.readDocument());
        assertEquals(2, calls.get(), "neither held view reaches the replaced store");
    }

    @Test
    void aHeldReportViewFollowsARebind() throws Exception {
        handle = StorageHandles.of(server);
        AtomicInteger calls = new AtomicInteger();
        handle.install(Kind.REPORTS, recorder(ReportStore.class, calls));
        ReportStore held = StorageHandles.reportStore(WatchtowerFiles.reportDir(server));
        held.listReports();
        handle.rebindToMemory(PLAIN);
        assertTrue(held.listReports().isEmpty());
        assertEquals(1, calls.get());
    }

    @Test
    void aHeldIncidentViewFollowsARebind() throws Exception {
        handle = StorageHandles.of(server);
        AtomicInteger calls = new AtomicInteger();
        handle.install(Kind.INCIDENTS, recorder(IncidentStore.class, calls));
        IncidentStore held = StorageHandles.incidentStore(WatchtowerFiles.incidentsDir(server));
        held.listSummaries(5);
        handle.rebindToMemory(PLAIN);
        assertTrue(held.listSummaries(5).isEmpty());
        assertEquals(1, calls.get());
    }

    @Test
    void aHeldRollupViewFollowsARebindThatMovesRollups() {
        handle = StorageHandles.of(server);
        AtomicInteger oldCalls = new AtomicInteger();
        AtomicInteger twinCalls = new AtomicInteger();
        RollupSource twin = recorder(RollupSource.class, twinCalls);
        handle.install(Kind.ROLLUPS, recorder(RollupSource.class, oldCalls));
        RollupSource held = StorageHandles.rollupSource(WatchtowerFiles.performanceRollups(server));
        held.rollupsForHours(1);
        handle.rebindToMemory(new StorageHandle.RebindListener() {
            @Override
            public boolean movesRollups() {
                return true;
            }

            @Override
            public RollupSource rollupsToMemory(RollupSource current) {
                return twin;
            }
        });
        held.rollupsForHours(1);
        assertEquals(1, oldCalls.get());
        assertEquals(1, twinCalls.get());
    }

    @Test
    void aHeldStateViewFollowsARebind() throws Exception {
        handle = StorageHandles.of(server);
        AtomicInteger calls = new AtomicInteger();
        handle.install(Kind.STATE, recorder(StateStore.class, calls));
        StateStore held = StorageHandles.stateView(WatchtowerFiles.state(server));
        held.read();
        handle.rebindToMemory(PLAIN);
        assertNotNull(held.read());
        assertEquals(1, calls.get());
    }

    @Test
    void aDatabaseOrMemoryWorldWithAnEmptiedStateSlotRefusesStateStore() {
        handle = StorageHandles.of(server);
        handle.bindEmptyMemory();
        assertEquals(StorageHandle.Engine.MEMORY, handle.engine());
        assertTrue(handle.isBound(Kind.STATE), "the slot is bound by the time the kind says MEMORY (M5)");
        handle.unbind(Kind.STATE);
        assertThrows(StorageStoppedException.class, () -> StorageHandles.stateStore(WatchtowerFiles.state(server)));
    }

    @Test
    void aRelativeServerPathKeysTheSameHandleAsItsAbsoluteForm() throws Exception {
        Path relative = Path.of("build", "t5b-relative-" + System.nanoTime());
        Files.createDirectories(relative);
        try {
            handle = StorageHandles.of(relative);
            assertSame(handle, StorageHandles.find(relative.toAbsolutePath()).orElseThrow());
            assertSame(handle.reports(), StorageHandles.reportStore(WatchtowerFiles.reportDir(relative)));
            assertSame(handle.reports(),
                    StorageHandles.reportStore(WatchtowerFiles.reportDir(relative.toAbsolutePath())));
            assertNotNull(StorageHandles.stateStore(WatchtowerFiles.state(relative)));
        } finally {
            handle.close();
            handle = null;
            try (var walk = Files.walk(relative)) {
                walk.sorted(Comparator.reverseOrder()).forEach(q -> q.toFile().delete());
            }
        }
    }
}
