package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.JsonAuditStore;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.JsonStateStore;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandle.Engine;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import dev.mcstatus.watchtower.http.routes.ReportRoutesTestAccess;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R51 T5d: the HTTP layer and the dashboard audit reach the stores through the storage handle (D27), not through the
 * static registries. Rebind (D31) and engine-kind (D30) checks for the callers that hold a store or ask for a kind.
 */
class HttpLayerStorageHandleTest {

    private static final Path MAIN = Path.of("src/main/java/dev/mcstatus/watchtower");

    /** The 15 T5d files. */
    private static final List<String> FILES = List.of(
            "http/routes/BackupRoutes.java", "http/routes/CrashRoutes.java", "DashboardAudit.java",
            "DashboardAuthHttp.java", "DashboardHttpServer.java", "http/routes/DataSourcesRoutes.java",
            "http/routes/HealthRoutes.java", "http/routes/IncidentRoutes.java", "http/routes/IssueRoutes.java",
            "http/routes/ModRoutes.java", "http/routes/OverviewRoutes.java", "http/routes/ReportRoutes.java",
            "RulebookRoutes.java", "http/routes/SettingsRoutes.java", "http/routes/WeeklyDigestRoutes.java");

    private static final Pattern STATIC_STORE = Pattern.compile(
            "\\b(?:(?:Ops|State|Audit|Incident|Report|Snapshot|Watchtower)Stores\\s*\\.\\s*[a-zA-Z]+"
                    + "|MetricsStores\\s*\\.\\s*[a-zA-Z]+)\\s*\\(|instanceof\\s+Sqlite");

    private static final java.util.function.Consumer<String> DEFAULT_WARN = DashboardAudit.warnSink;

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        DashboardAuthServices.setAuditPathForTest(null);
        DashboardAudit.clearPendingForTest();
        DashboardAudit.warnSink = DEFAULT_WARN;
        RulebookRuntime.clearForTest();
        StorageHandles.find(server).ifPresent(StorageHandle::close);
    }

    @Test
    void theHttpLayerFilesUseNoStaticStoreAndNoSqliteInstanceCheck() throws IOException {
        List<String> found = new ArrayList<>();
        for (String file : FILES) {
            Path p = MAIN.resolve(file);
            assertTrue(Files.exists(p), "missing " + p.toAbsolutePath());
            String code = Files.readString(p).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
            if (STATIC_STORE.matcher(code).find()) {
                found.add(file);
            }
        }
        assertEquals(List.of(), found, "these still call a static store registry or test for a Sqlite class");
    }

    @Test
    void anAuditRowAfterARebindToMemoryReachesMemoryAndNoFile() throws Exception {
        Path auditFile = WatchtowerFiles.auditLog(server);
        DashboardAuthServices.setAuditPathForTest(auditFile);
        StorageHandle handle = WatchtowerStorage.handle(server);
        JsonAuditStore raw = new JsonAuditStore(auditFile);
        handle.install(Kind.AUDIT, raw);

        DashboardAudit.recordAnonymous("login_ok", "alice", null, "127.0.0.1", AuditEvent.OK);
        assertEquals(1, new JsonAuditStore(auditFile).recent(10).size());

        handle.rebindToMemory(new StorageHandle.RebindListener() { });
        DashboardAudit.recordAnonymous("login_ok", "bob", null, "127.0.0.1", AuditEvent.OK);

        assertEquals(1, new JsonAuditStore(auditFile).recent(10).size(), "no row reaches the file after the move");
        // a store that cannot copy itself starts empty in memory, so only the new row is there
        assertEquals(1, handle.audit().recent(10).size(), "the new row is in the memory store");
        assertEquals("bob", handle.audit().recent(10).get(0).actor());
        assertSame(handle.audit(), DashboardAuthServices.auditStore(), "the audit log route reads the same view");
    }

    @Test
    void anAuditRowAfterTheCloseIsKeptInMemoryAndNoFileIsWritten() throws Exception {
        Path auditFile = WatchtowerFiles.auditLog(server);
        DashboardAuthServices.setAuditPathForTest(auditFile);
        StorageHandle handle = WatchtowerStorage.handle(server);
        handle.close();

        DashboardAudit.recordAnonymous("login_ok", "alice", null, "127.0.0.1", AuditEvent.OK);

        assertFalse(Files.exists(auditFile), "a stopped world writes no audit file");
        assertEquals(1, DashboardAudit.pendingRows().size(), "the row is kept, never lost");
        assertEquals("alice", DashboardAudit.pendingRows().get(0).actor());
    }

    @Test
    void theRulebookContextFollowsTheNewSlotAfterARebind() throws Exception {
        RulebookRuntime.install(RulebookService.builtin(), List.of());
        FakeServerContext ctx = new FakeServerContext(server);
        Path statePath = WatchtowerPaths.statePath(ctx);
        StorageHandle handle = StorageHandles.of(server);
        handle.install(Kind.STATE, new JsonStateStore(statePath));
        handle.install(Kind.OPS, new JsonOpsStore(WatchtowerPaths.opsCachePath(ctx), statePath));
        Object oldState = handle.current(Kind.STATE);
        Object oldOps = handle.current(Kind.OPS);

        RulebookRoutes.Context held = RulebookRoutes.contextFor(ctx);
        handle.rebindToMemory(new StorageHandle.RebindListener() { });

        assertNotSame(oldState, handle.current(Kind.STATE), "the state slot moved to memory");
        assertNotSame(oldOps, handle.current(Kind.OPS), "the ops slot moved to memory");
        // a context that cached the raw store would write to the old file store; the held view reaches the new slot
        JsonObject marker = new JsonObject();
        marker.addProperty("marker", 1);
        held.state().write(marker);
        assertEquals(1, ((StateStore) handle.current(Kind.STATE)).read().get("marker").getAsInt(),
                "the held state view writes into the new slot");
        assertFalse(new JsonStateStore(statePath).read().has("marker"), "the old file store sees nothing");
        held.ops().save(save -> save.document().addProperty("rebindMarker", 1));
        assertTrue(((OpsStore) handle.current(Kind.OPS)).readDocument().has("rebindMarker"),
                "the held ops view saves into the new slot");
        assertTrue(RulebookRoutes.contextFor(ctx).state() == handle.state(), "a new context uses the same view");
    }

    /** A list-backed audit store that can be told to fail and can be slow, so a race shows. */
    private static final class ListAuditStore implements dev.mcstatus.watchtower.core.audit.AuditStore {
        final java.util.List<AuditEvent> rows = java.util.Collections.synchronizedList(new ArrayList<>());
        volatile boolean failing;
        volatile boolean slow;
        volatile IllegalStateException refuse;
        volatile IOException stopped;

        @Override
        public void append(AuditEvent event) throws IOException {
            if (stopped != null) {
                throw stopped;
            }
            if (refuse != null) {
                throw refuse;
            }
            if (failing) {
                throw new IOException("disk full");
            }
            if (slow) {
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            rows.add(event);
        }

        @Override
        public java.util.List<AuditEvent> recent(int limit) {
            return List.copyOf(rows);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    private static void row(String target) {
        DashboardAudit.recordAnonymous("login_ok", "u", target, "127.0.0.1", AuditEvent.OK);
    }

    private ListAuditStore readyStore() throws Exception {
        DashboardAuthServices.setAuditPathForTest(WatchtowerFiles.auditLog(server));
        ListAuditStore store = new ListAuditStore();
        StorageHandles.of(server).install(Kind.AUDIT, store);
        return store;
    }

    @Test
    void twoThreadsRecoveringWriteEachPendingRowExactlyOnceInOrder() throws Exception {
        DashboardAuthServices.setAuditPathForTest(null);
        for (int i = 0; i < 40; i++) {
            row("pending-" + i); // storage not ready: the rows wait in memory
        }
        ListAuditStore store = readyStore();
        store.slow = true;
        Thread a = new Thread(() -> row("live-a"));
        Thread b = new Thread(() -> row("live-b"));
        a.start();
        b.start();
        a.join();
        b.join();

        List<String> targets = new ArrayList<>();
        for (AuditEvent e : store.rows) {
            targets.add(e.target());
        }
        assertEquals(42, targets.size(), "no row written twice, none lost: " + targets);
        assertEquals(42, new java.util.HashSet<>(targets).size(), "no duplicate row: " + targets);
        for (int i = 0; i < 40; i++) {
            assertEquals("pending-" + i, targets.get(i), "pending rows come first, in time order");
        }
        assertEquals(List.of(), DashboardAudit.pendingRows());
    }

    @Test
    void aFlushIoErrorKeepsTheCurrentRowAfterThePendingOnes() throws Exception {
        DashboardAuthServices.setAuditPathForTest(null);
        row("first");
        ListAuditStore store = readyStore();
        store.failing = true;
        row("second");
        assertEquals(0, store.rows.size());
        assertEquals(List.of("first", "second"),
                DashboardAudit.pendingRows().stream().map(AuditEvent::target).toList(), "the current row is kept");

        store.failing = false;
        row("third");
        assertEquals(List.of("first", "second", "third"), store.rows.stream().map(AuditEvent::target).toList());
        assertEquals(List.of(), DashboardAudit.pendingRows());
    }

    @Test
    void theClosedWarningIsOnlyForTheStoppedRefusal() throws Exception {
        List<String> warnings = new java.util.concurrent.CopyOnWriteArrayList<>();
        DashboardAudit.warnSink = warnings::add;
        ListAuditStore store = readyStore();
        store.refuse = new IllegalStateException(dev.mcstatus.watchtower.core.storage.SwappableStores.STOPPED_MESSAGE);
        row("kept-stopped");
        assertEquals(List.of("kept-stopped"), DashboardAudit.pendingRows().stream().map(AuditEvent::target).toList());
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("closed"), warnings.get(0));
    }

    @Test
    void twoStoppedRefusalsInARowStillSayClosed() throws Exception {
        List<String> warnings = new java.util.concurrent.CopyOnWriteArrayList<>();
        DashboardAudit.warnSink = warnings::add;
        ListAuditStore store = readyStore();
        store.stopped = new dev.mcstatus.watchtower.core.storage.StorageStoppedException("stopped", null);
        row("kept-twice");
        assertEquals(List.of("kept-twice"), DashboardAudit.pendingRows().stream().map(AuditEvent::target).toList());
        assertEquals(1, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("closed"), warnings.get(0));
        assertFalse(warnings.get(0).contains("not ready"), warnings.get(0));
    }

    @Test
    void anotherIllegalStateKeepsTheRowButDoesNotSayClosed() throws Exception {
        List<String> warnings = new java.util.concurrent.CopyOnWriteArrayList<>();
        DashboardAudit.warnSink = warnings::add;
        ListAuditStore store = readyStore();
        store.refuse = new IllegalStateException("something else broke");
        row("kept-other");
        assertEquals(List.of("kept-other"), DashboardAudit.pendingRows().stream().map(AuditEvent::target).toList());
        assertEquals(1, warnings.size(), warnings.toString());
        assertFalse(warnings.get(0).contains("closed"), warnings.get(0));
        assertTrue(warnings.get(0).contains("not ready"), warnings.get(0));
    }

    @Test
    void anOverflowLogsOnceAndTheCountOnRecovery() throws Exception {
        List<String> warnings = new java.util.concurrent.CopyOnWriteArrayList<>();
        DashboardAudit.warnSink = warnings::add;
        DashboardAuthServices.setAuditPathForTest(null);
        int extra = 3;
        for (int i = 0; i < DashboardAudit.PENDING_LIMIT + extra; i++) {
            row("r" + i);
        }
        assertEquals(DashboardAudit.PENDING_LIMIT, DashboardAudit.pendingRows().size());
        assertEquals(2, warnings.size(), "one warning for the wait, one for the first drop, none per row: " + warnings);
        assertTrue(warnings.get(1).contains("dropped"), warnings.toString());

        ListAuditStore store = readyStore();
        row("after");
        assertEquals(DashboardAudit.PENDING_LIMIT + 1, store.rows.size());
        assertEquals(3, warnings.size(), warnings.toString());
        assertTrue(warnings.get(2).contains(String.valueOf(extra)), "the count is in the message: " + warnings.get(2));
    }

    @Test
    void theReportListOrderFollowsTheEngineKind() {
        StorageHandle handle = StorageHandles.of(server);
        FakeServerContext ctx = new FakeServerContext(server);

        handle.engine(Engine.SQLITE);
        assertTrue(ReportRoutesTestAccess.sqliteOrder(ctx), "a SQLite world lists equal times in SQLite order");
        handle.engine(Engine.JSON);
        assertFalse(ReportRoutesTestAccess.sqliteOrder(ctx));
        handle.engine(Engine.MEMORY);
        assertFalse(ReportRoutesTestAccess.sqliteOrder(ctx), "memory after a degraded stop does not reverse");
        assertNotEquals(Engine.SQLITE, handle.engine());
    }
}
