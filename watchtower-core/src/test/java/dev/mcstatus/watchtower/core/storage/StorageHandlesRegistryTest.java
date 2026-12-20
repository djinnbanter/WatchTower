package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.audit.InMemoryAuditStore;
import dev.mcstatus.watchtower.core.collect.InMemorySnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.incident.InMemoryIncidentStore;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.live.RollupSource;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.InMemoryReportStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * R65 T10 (REP-02): the seven path registries hold no map of their own. A bind goes through the handle that owns the
 * path; a bind for a path no handle owns goes to the one registry in {@link StorageHandles}.
 */
class StorageHandlesRegistryTest {

    @TempDir
    Path server;

    @TempDir
    Path elsewhere;

    private StorageHandle handle;

    @AfterEach
    void closeHandle() {
        if (handle != null) {
            handle.close();
        }
    }

    @Test
    void bindThenAtReturnsTheStoreThroughTheHandle() {
        handle = StorageHandles.of(server);

        InMemoryOpsStore ops = new InMemoryOpsStore();
        OpsStores.bindServer(server, ops);
        assertSame(ops, handle.current(Kind.OPS));
        assertSame(ops, OpsStores.forServer(server));

        InMemoryStateStore state = new InMemoryStateStore();
        StateStores.bind(WatchtowerFiles.state(server), state);
        assertSame(state, handle.current(Kind.STATE));
        assertSame(state, StateStores.at(WatchtowerFiles.state(server)));

        InMemoryAuditStore audit = new InMemoryAuditStore();
        AuditStores.bind(WatchtowerFiles.auditLog(server), audit);
        assertSame(audit, handle.current(Kind.AUDIT));
        assertSame(audit, AuditStores.at(WatchtowerFiles.auditLog(server)));

        InMemoryIncidentStore incidents = new InMemoryIncidentStore();
        IncidentStores.bind(WatchtowerFiles.incidentsDir(server), incidents);
        assertSame(incidents, handle.current(Kind.INCIDENTS));
        assertSame(incidents, IncidentStores.at(WatchtowerFiles.incidentsDir(server)));

        InMemoryReportStore reports = new InMemoryReportStore();
        ReportStores.bind(WatchtowerFiles.reportDir(server), reports);
        assertSame(reports, handle.current(Kind.REPORTS));
        assertSame(reports, ReportStores.at(WatchtowerFiles.reportDir(server)));

        InMemorySnapshotStore snapshots = new InMemorySnapshotStore();
        SnapshotStores.bind(WatchtowerFiles.root(server), snapshots);
        assertSame(snapshots, handle.current(Kind.SNAPSHOTS));
        assertSame(snapshots, SnapshotStores.at(WatchtowerFiles.root(server)));

        RollupSource rollups = MetricsStores.fileSource(WatchtowerFiles.performanceRollups(server));
        MetricsStores.bind(WatchtowerFiles.performanceRollups(server), rollups);
        assertSame(rollups, handle.current(Kind.ROLLUPS));
        assertSame(rollups, MetricsStores.rollupsAt(WatchtowerFiles.performanceRollups(server)));
    }

    @Test
    void aPathNoHandleOwnsIsBoundInTheOneStandaloneRegistry() {
        Path file = WatchtowerFiles.state(elsewhere);
        InMemoryStateStore state = new InMemoryStateStore();
        StateStores.bind(file, state);
        try {
            assertSame(state, StateStores.at(file));
            assertSame(state, StorageHandles.bound(Kind.STATE, file, InMemoryStateStore.class));
        } finally {
            StateStores.unbind(file);
        }
        assertNull(StorageHandles.bound(Kind.STATE, file, InMemoryStateStore.class));
    }

    @Test
    void unbindEmptiesTheHandleSlot() {
        handle = StorageHandles.of(server);
        StateStores.bind(WatchtowerFiles.state(server), new InMemoryStateStore());
        StateStores.unbind(WatchtowerFiles.state(server));
        assertNull(handle.current(Kind.STATE));
    }

    @Test
    void theRegistryAlsoRefusesAnEmptyOwnedSlotInSqliteMode() {
        handle = StorageHandles.of(server);
        handle.engine(StorageHandle.Engine.SQLITE);
        Path state = WatchtowerFiles.state(server);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> StateStores.at(state));
        assertEquals(SwappableStores.STOPPED_MESSAGE, e.getMessage());
    }

    @Test
    void theRegistryRefusesAnEmptyOwnedSlotInMemoryModeToo() {
        handle = StorageHandles.of(server);
        handle.engine(StorageHandle.Engine.MEMORY);
        assertStopped(() -> OpsStores.at(OpsStores.serverFile(server), null));
        assertStopped(() -> StateStores.at(WatchtowerFiles.state(server)));
        assertStopped(() -> AuditStores.at(WatchtowerFiles.auditLog(server)));
        assertStopped(() -> IncidentStores.at(WatchtowerFiles.incidentsDir(server)));
        assertStopped(() -> ReportStores.at(WatchtowerFiles.reportDir(server)));
        assertStopped(() -> SnapshotStores.at(WatchtowerFiles.root(server)));
        assertNull(StorageHandles.at(Kind.ROLLUPS, WatchtowerFiles.performanceRollups(server), RollupSource.class));
    }

    private static void assertStopped(org.junit.jupiter.api.function.Executable call) {
        IllegalStateException e = assertThrows(IllegalStateException.class, call);
        assertEquals(SwappableStores.STOPPED_MESSAGE, e.getMessage());
    }

    @Test
    void aStandaloneBindingDoesNotComeBackAfterAHandleOwnedTheSamePath() {
        Path file = WatchtowerFiles.state(server);
        StateStores.bind(file, new InMemoryStateStore()); // no handle yet: standalone
        handle = StorageHandles.of(server); // the handle takes the path over
        handle.close();
        handle = null;
        assertNull(StorageHandles.bound(Kind.STATE, file, InMemoryStateStore.class),
                "the old standalone store must not reappear after the handle closes");
    }
}
