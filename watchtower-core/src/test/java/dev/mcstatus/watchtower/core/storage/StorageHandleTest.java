package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.audit.InMemoryAuditStore;
import dev.mcstatus.watchtower.core.audit.SqliteAuditStore;
import dev.mcstatus.watchtower.core.collect.InMemorySnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.collect.SqliteSnapshotStore;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.incident.InMemoryIncidentStore;
import dev.mcstatus.watchtower.core.incident.SqliteIncidentStore;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.live.RollupSource;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.ops.SqliteOpsStore;
import dev.mcstatus.watchtower.core.report.InMemoryReportStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.JsonStateStore;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.SqliteReportStore;
import dev.mcstatus.watchtower.core.report.SqliteStateStore;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R51 T2: one handle per world, swappable store references, rebind to memory for one key only. */
class StorageHandleTest {

    @TempDir
    Path temp;

    private final List<StorageHandle> opened = new ArrayList<>();
    private final List<SqliteStoreFixture> fixtures = new ArrayList<>();

    private StorageHandle open(Path serverDir) {
        StorageHandle h = StorageHandles.of(serverDir);
        opened.add(h);
        return h;
    }

    @AfterEach
    void cleanUp() throws Exception {
        for (StorageHandle h : opened) {
            h.close();
        }
        for (SqliteStoreFixture f : fixtures) {
            f.close();
        }
    }

    /** All six record stores on one real SQLite writer, installed in the handle; rollups are in memory. */
    private SqliteStoreFixture installSqlite(StorageHandle h, Path fixtureDir) throws Exception {
        Files.createDirectories(fixtureDir);
        SqliteStoreFixture fx = SqliteStoreFixture.open(fixtureDir);
        fixtures.add(fx);
        SqliteWriter w = fx.writer();
        h.install(Kind.STATE, SqliteStateStore.open(w));
        h.install(Kind.OPS, SqliteOpsStore.open(w, WatchtowerFiles.state(h.serverDir())));
        h.install(Kind.AUDIT, SqliteAuditStore.open(w));
        h.install(Kind.INCIDENTS, SqliteIncidentStore.open(w));
        h.install(Kind.REPORTS, SqliteReportStore.open(w));
        h.install(Kind.SNAPSHOTS, SqliteSnapshotStore.open(w));
        h.install(Kind.ROLLUPS, new InMemoryMetricsStore());
        return fx;
    }

    private static final StorageHandle.RebindListener PLAIN = new StorageHandle.RebindListener() {
    };

    private static final StorageHandle.RebindListener WITH_ROLLUPS = new StorageHandle.RebindListener() {
        @Override
        public boolean movesRollups() {
            return true;
        }

        @Override
        public RollupSource rollupsToMemory(RollupSource current) {
            return new InMemoryMetricsStore();
        }
    };

    @Test
    void sameDirOpenReturnsTheSameHandle() {
        StorageHandle a = open(temp.resolve("world"));
        StorageHandle b = StorageHandles.of(temp.resolve("world"));
        StorageHandle c = StorageHandles.of(temp.resolve("world").resolve("sub").resolve(".."));
        assertSame(a, b);
        assertSame(a, c, "the key is the absolute normalised directory (D16)");
    }

    @Test
    void twoDirsGiveTwoHandles() {
        StorageHandle a = open(temp.resolve("one"));
        StorageHandle b = open(temp.resolve("two"));
        assertNotSame(a, b);
        assertTrue(StorageHandles.find(temp.resolve("one")).isPresent());
        assertTrue(StorageHandles.find(temp.resolve("two")).isPresent());
    }

    @Test
    void closeRemovesTheKey() {
        Path dir = temp.resolve("world");
        StorageHandle a = open(dir);
        a.close();
        assertTrue(a.isClosed());
        assertTrue(StorageHandles.find(dir).isEmpty());
        StorageHandle b = open(dir);
        assertNotSame(a, b);
    }

    @Test
    void secondOpenKeepsTheFirstThreadFactory() {
        Path dir = temp.resolve("world");
        java.util.concurrent.ThreadFactory first = r -> new Thread(r, "first");
        java.util.concurrent.ThreadFactory second = r -> new Thread(r, "second");
        StorageHandle a = StorageHandles.of(dir, first);
        opened.add(a);
        StorageHandle b = StorageHandles.of(dir, second);
        assertSame(a, b);
        assertSame(first, b.threadFactory());
    }

    @Test
    void anUnboundHandleHandsOutJsonStores() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        for (Kind kind : Kind.values()) {
            assertFalse(h.isBound(kind));
            assertNull(h.current(kind));
        }
        org.junit.jupiter.api.Assertions.assertNotNull(h.ops().readDocument(), "a view reads a store");
        assertTrue(h.state().read().keySet().isEmpty());
        // the old registries must still give today's JSON store, not a view
        assertInstanceOf(JsonOpsStore.class, OpsStores.forServer(dir));
        assertInstanceOf(JsonStateStore.class, StateStores.at(WatchtowerFiles.state(dir)));
    }

    @Test
    void registriesReadThroughTheHandle() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        InMemoryOpsStore ops = InMemoryOpsStore.seeded(OpsCacheReader.empty(), WatchtowerFiles.state(dir));
        InMemoryStateStore state = InMemoryStateStore.seeded(new JsonObject());
        InMemoryAuditStore audit = InMemoryAuditStore.seeded(List.of());
        InMemoryIncidentStore incidents = InMemoryIncidentStore.seeded(Map.of(), Map.of());
        InMemoryReportStore reports = InMemoryReportStore.seeded(List.of());
        InMemorySnapshotStore snapshots = InMemorySnapshotStore.seeded(Map.of(), Map.of());
        InMemoryMetricsStore rollups = new InMemoryMetricsStore();
        h.install(Kind.OPS, ops);
        h.install(Kind.STATE, state);
        h.install(Kind.AUDIT, audit);
        h.install(Kind.INCIDENTS, incidents);
        h.install(Kind.REPORTS, reports);
        h.install(Kind.SNAPSHOTS, snapshots);
        h.install(Kind.ROLLUPS, rollups);

        assertSame(ops, OpsStores.forServer(dir));
        assertSame(state, StateStores.at(WatchtowerFiles.state(dir)));
        assertSame(audit, AuditStores.at(WatchtowerFiles.auditLog(dir)));
        assertSame(incidents, IncidentStores.at(WatchtowerFiles.incidentsDir(dir)));
        assertSame(reports, ReportStores.at(WatchtowerFiles.reportDir(dir)));
        assertSame(snapshots, SnapshotStores.at(WatchtowerFiles.root(dir)));
        assertSame(rollups, MetricsStores.rollupsAt(WatchtowerFiles.performanceRollups(dir)));
    }

    @Test
    void registryBindAndUnbindGoToTheHandleThatOwnsThePath() {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        InMemoryStateStore state = InMemoryStateStore.seeded(new JsonObject());
        StateStores.bind(WatchtowerFiles.state(dir), state);
        assertSame(state, h.current(Kind.STATE));
        StateStores.unbind(WatchtowerFiles.state(dir));
        assertNull(h.current(Kind.STATE));
        assertInstanceOf(JsonStateStore.class, StateStores.at(WatchtowerFiles.state(dir)));
        // a path no handle owns keeps the registry's own binding, as before
        Path other = temp.resolve("not-a-world").resolve("state.json");
        InMemoryStateStore loose = InMemoryStateStore.seeded(new JsonObject());
        StateStores.bind(other, loose);
        try {
            assertSame(loose, StateStores.at(other));
        } finally {
            StateStores.unbind(other);
        }
    }

    @Test
    void rebindSwapsAllSeven() throws Exception {
        StorageHandle h = open(temp.resolve("world"));
        installSqlite(h, temp.resolve("fx"));
        RollupSource before = (RollupSource) h.current(Kind.ROLLUPS);
        Object[] views = new Object[Kind.values().length];
        for (Kind k : Kind.values()) {
            assertTrue(h.isBound(k));
            views[k.ordinal()] = h.stores().view(k);
        }
        h.rebindToMemory(WITH_ROLLUPS);
        assertInstanceOf(InMemoryStateStore.class, h.current(Kind.STATE));
        assertInstanceOf(InMemoryOpsStore.class, h.current(Kind.OPS));
        assertInstanceOf(InMemoryAuditStore.class, h.current(Kind.AUDIT));
        assertInstanceOf(InMemoryIncidentStore.class, h.current(Kind.INCIDENTS));
        assertInstanceOf(InMemoryReportStore.class, h.current(Kind.REPORTS));
        assertInstanceOf(InMemorySnapshotStore.class, h.current(Kind.SNAPSHOTS));
        assertInstanceOf(InMemoryMetricsStore.class, h.current(Kind.ROLLUPS));
        assertNotSame(before, h.current(Kind.ROLLUPS));
        for (Kind k : Kind.values()) {
            assertSame(views[k.ordinal()], h.stores().view(k), "the view never changes, only the slot");
        }
    }

    @Test
    void rebindLeavesRollupsAloneWhenTheListenerGivesNoTwin() throws Exception {
        StorageHandle h = open(temp.resolve("world"));
        installSqlite(h, temp.resolve("fx"));
        Object rollups = h.current(Kind.ROLLUPS);
        h.rebindToMemory(PLAIN);
        assertSame(rollups, h.current(Kind.ROLLUPS));
    }

    @Test
    void heldReferenceFollowsRebind() throws Exception {
        StorageHandle h = open(temp.resolve("world"));
        installSqlite(h, temp.resolve("fx"));
        OpsStore held = h.ops();
        SqliteOpsStore sqlite = (SqliteOpsStore) h.current(Kind.OPS);
        held.save(save -> save.document().addProperty("marker", "before"));

        h.rebindToMemory(PLAIN);

        held.save(save -> save.document().addProperty("marker", "after"));
        assertEquals("after", held.readDocument().get("marker").getAsString(), "the held view reads and writes memory");
        assertEquals("before", sqlite.readDocument().get("marker").getAsString(),
                "the closed-over SQLite store did not get the write");
        assertInstanceOf(InMemoryOpsStore.class, h.current(Kind.OPS));
    }

    @Test
    void aRebindAffectsOnlyItsOwnKey() throws Exception {
        StorageHandle one = open(temp.resolve("one"));
        StorageHandle two = open(temp.resolve("two"));
        installSqlite(one, temp.resolve("fx1"));
        installSqlite(two, temp.resolve("fx2"));
        Object twoOps = two.current(Kind.OPS);
        one.rebindToMemory(PLAIN);
        assertInstanceOf(InMemoryOpsStore.class, one.current(Kind.OPS));
        assertSame(twoOps, two.current(Kind.OPS));
        assertInstanceOf(SqliteOpsStore.class, OpsStores.forServer(two.serverDir()));
    }

    @Test
    void aFailedCopyStartsThatStoreEmptyAndTheRestStillSwitch() throws Exception {
        StorageHandle h = open(temp.resolve("world"));
        installSqlite(h, temp.resolve("fx"));
        List<String> failed = new ArrayList<>();
        h.rebindToMemory(new StorageHandle.RebindListener() {
            @Override
            public void beforeCopy(String name) {
                if (name.equals("the audit log")) {
                    throw new IllegalStateException("copy broke");
                }
            }

            @Override
            public void copyFailed(String name, Throwable cause) {
                failed.add(name);
            }
        });
        assertEquals(List.of("the audit log"), failed);
        assertInstanceOf(InMemoryAuditStore.class, h.current(Kind.AUDIT));
        assertInstanceOf(InMemoryReportStore.class, h.current(Kind.REPORTS));
    }

    @Test
    void bindEmptyMemoryBindsTheSixRecordSlots() {
        StorageHandle h = open(temp.resolve("world"));
        h.bindEmptyMemory();
        for (Kind k : List.of(Kind.OPS, Kind.STATE, Kind.AUDIT, Kind.INCIDENTS, Kind.REPORTS, Kind.SNAPSHOTS)) {
            assertTrue(h.isBound(k), k.name());
        }
        assertFalse(h.isBound(Kind.ROLLUPS));
    }

    @Test
    void rebindDoesNotTakeTheOpsOrStatePathLocks() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        CountDownLatch held = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            for (Path p : List.of(WatchtowerFiles.opsCache(dir), WatchtowerFiles.state(dir))) {
                pool.submit(() -> {
                    synchronized (WatchtowerPathLocks.lockFor(p)) {
                        held.countDown();
                        try {
                            release.await(20, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                });
            }
            assertTrue(held.await(5, TimeUnit.SECONDS));
            CompletableFuture<Void> rebind = CompletableFuture.runAsync(() -> h.rebindToMemory(PLAIN), pool);
            rebind.get(5, TimeUnit.SECONDS); // a rebind that wanted either lock would time out here
            assertInstanceOf(InMemoryOpsStore.class, h.current(Kind.OPS));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    /** Runs a batch on a pool thread that parks inside its first edit until {@code release}. */
    private CompletableFuture<Void> parkedBatch(ExecutorService pool, Path statePath, CountDownLatch inBatch,
            CountDownLatch release, AtomicReference<Throwable> failure, AtomicInteger runs) {
        return CompletableFuture.runAsync(() -> {
            try {
                StateManager.batch(statePath, edit -> {
                    runs.incrementAndGet();
                    inBatch.countDown();
                    try {
                        release.await(20, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    edit.setLagBreachStreak(7);
                });
            } catch (Throwable t) {
                failure.set(t);
            }
        }, pool);
    }

    @Test
    void aRebindDuringAnOpenStateBatchLandsTheEditInTheMemoryStore() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        Path statePath = WatchtowerFiles.state(dir);
        CountDownLatch inBatch = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger runs = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> batch = parkedBatch(pool, statePath, inBatch, release, failure, runs);
            assertTrue(inBatch.await(5, TimeUnit.SECONDS));
            // I8: the batch holds the state path lock. The rebind must not need it.
            CompletableFuture.runAsync(() -> h.rebindToMemory(PLAIN), pool).get(5, TimeUnit.SECONDS);
            release.countDown();
            batch.get(10, TimeUnit.SECONDS);
            assertNull(failure.get(), "the batch finishes cleanly after the swap");
            assertInstanceOf(InMemoryStateStore.class, h.current(Kind.STATE));
            assertEquals(7, h.state().read().get("lag_breach_streak").getAsInt(),
                    "D19: the edit is in the memory store, where the world now lives");
            assertEquals(2, runs.get(), "the edit ran again on the new store");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void aMemoryWriteMadeAfterTheSwapIsNotOverwrittenByTheBatch() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        Path statePath = WatchtowerFiles.state(dir);
        CountDownLatch inBatch = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> batch = parkedBatch(pool, statePath, inBatch, release, failure,
                    new AtomicInteger());
            assertTrue(inBatch.await(5, TimeUnit.SECONDS));
            h.rebindToMemory(PLAIN);
            JsonObject newer = new JsonObject();
            newer.addProperty("written_after_the_swap", 1);
            h.state().write(newer);
            release.countDown();
            batch.get(10, TimeUnit.SECONDS);
            assertNull(failure.get());
            JsonObject now = h.state().read();
            assertEquals(1, now.get("written_after_the_swap").getAsInt(), "the newer memory write survives");
            assertEquals(7, now.get("lag_breach_streak").getAsInt(), "and the batch edit is on top of it");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void aBatchThatSeesTheStoreChangeTwiceFailsWithAClearError() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        Path statePath = WatchtowerFiles.state(dir);
        AtomicInteger runs = new AtomicInteger();
        java.io.IOException e = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> StateManager.batch(statePath, edit -> {
                    runs.incrementAndGet();
                    h.rebindToMemory(PLAIN); // every run is overtaken by another swap
                    edit.setLagBreachStreak(7);
                }));
        assertTrue(e.getMessage().contains("replaced twice"), e.getMessage());
        assertEquals(2, runs.get(), "one re-run, then it gives up");
    }

    /** A rebind that parks after state is copied and before it is swapped, until {@code releaseCopy}. */
    private StorageHandle.RebindListener holdStateCopyOpen(CountDownLatch inCopyWindow, CountDownLatch releaseCopy) {
        return new StorageHandle.RebindListener() {
            @Override
            public void afterCopy(String name) {
                if ("state".equals(name)) {
                    inCopyWindow.countDown();
                    try {
                        releaseCopy.await(20, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        };
    }

    private static void awaitStreak(StorageHandle h, int streak) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < end) {
            var v = h.state().read().get("lag_breach_streak");
            if (v != null && v.getAsInt() == streak) {
                return;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("the batch write never reached the store");
    }

    @RepeatedTest(20)
    void aBatchWriteMadeInsideTheCopyWindowLandsInTheNewStore() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        Path statePath = WatchtowerFiles.state(dir);
        CountDownLatch inBatch = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch inCopyWindow = new CountDownLatch(1);
        CountDownLatch releaseCopy = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger runs = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            CompletableFuture<Void> batch = parkedBatch(pool, statePath, inBatch, release, failure, runs);
            assertTrue(inBatch.await(5, TimeUnit.SECONDS));
            CompletableFuture<Void> rebind = CompletableFuture.runAsync(
                    () -> h.rebindToMemory(holdStateCopyOpen(inCopyWindow, releaseCopy)), pool);
            assertTrue(inCopyWindow.await(5, TimeUnit.SECONDS), "state is copied and not yet swapped");
            release.countDown();
            awaitStreak(h, 7); // the batch wrote to the old store, after the copy was taken
            releaseCopy.countDown();
            rebind.get(10, TimeUnit.SECONDS);
            batch.get(10, TimeUnit.SECONDS);
            assertNull(failure.get());
            assertInstanceOf(InMemoryStateStore.class, h.current(Kind.STATE));
            assertEquals(7, h.state().read().get("lag_breach_streak").getAsInt(),
                    "D21: a write inside the copy window is re-run on the new store");
            assertEquals(2, runs.get());
        } finally {
            release.countDown();
            releaseCopy.countDown();
            pool.shutdownNow();
        }
    }

    @RepeatedTest(20)
    void aBatchGivesUpWithAClearErrorWhenTheMoveDoesNotFinishInTime() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        h.moveWait(java.time.Duration.ofMillis(200));
        Path statePath = WatchtowerFiles.state(dir);
        CountDownLatch inBatch = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch inCopyWindow = new CountDownLatch(1);
        CountDownLatch releaseCopy = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            CompletableFuture<Void> batch = parkedBatch(pool, statePath, inBatch, release, failure,
                    new AtomicInteger());
            assertTrue(inBatch.await(5, TimeUnit.SECONDS));
            CompletableFuture<Void> rebind = CompletableFuture.runAsync(
                    () -> h.rebindToMemory(holdStateCopyOpen(inCopyWindow, releaseCopy)), pool);
            assertTrue(inCopyWindow.await(5, TimeUnit.SECONDS));
            release.countDown();
            batch.get(10, TimeUnit.SECONDS); // the copy is still held, so the wait runs out
            assertInstanceOf(java.io.IOException.class, failure.get());
            assertTrue(failure.get().getMessage().contains("still being switched"), failure.get().getMessage());
            releaseCopy.countDown();
            rebind.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            releaseCopy.countDown();
            pool.shutdownNow();
        }
    }

    /** What a world stop does inside a batch: {@code stop} runs on the main thread while the batch is parked. */
    private void stopDuringBatch(java.util.function.Consumer<StorageHandle> stop) throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        Path statePath = WatchtowerFiles.state(dir);
        CountDownLatch inBatch = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger runs = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> batch = parkedBatch(pool, statePath, inBatch, release, failure, runs);
            assertTrue(inBatch.await(5, TimeUnit.SECONDS));
            stop.accept(h);
            release.countDown();
            batch.get(10, TimeUnit.SECONDS);
            assertNull(failure.get(), "a normal stop is not an error");
            assertEquals(1, runs.get(), "the edit is not re-run after a stop");
            assertFalse(Files.exists(statePath), "no state.json is made in a SQLite world");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @RepeatedTest(20)
    void anUnbindDuringABatchWritesNoJsonFileAndDoesNotThrow() throws Exception {
        stopDuringBatch(h -> h.unbind(Kind.STATE));
    }

    @RepeatedTest(20)
    void aCloseDuringABatchWritesNoJsonFileAndDoesNotThrow() throws Exception {
        stopDuringBatch(StorageHandle::close);
    }

    @RepeatedTest(20)
    void anUnbindAndACloseInsideOneBatchDoNotThrow() throws Exception {
        stopDuringBatch(h -> {
            h.unbind(Kind.STATE);
            h.close();
        });
    }

    @Test
    void aBatchOnAnInstalledJsonStoreStillWritesTheFileUnderItsLock() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        Path statePath = WatchtowerFiles.state(dir);
        Files.createDirectories(statePath.getParent());
        h.install(Kind.STATE, new JsonStateStore(statePath));
        StateManager.batch(statePath, edit -> edit.setLagBreachStreak(3));
        assertEquals(3, new JsonStateStore(statePath).read().get("lag_breach_streak").getAsInt());
        assertEquals(3, h.state().read().get("lag_breach_streak").getAsInt());
    }

    @Test
    void aClosedHandlesViewRefusesWritesInsteadOfMakingAJsonStore() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        StateStore held = h.state();
        h.close();
        JsonObject doc = new JsonObject();
        doc.addProperty("x", 1);
        IllegalStateException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> held.write(doc));
        assertEquals("WatchTower storage for this world has stopped.", e.getMessage());
        assertFalse(Files.exists(WatchtowerFiles.state(dir)), "no JSON file was written");
    }

    @Test
    void everyInMemoryStoreCarriesTheMemoryMarkerAndSurvivesARebindAsItIs() {
        StorageHandle h = open(temp.resolve("world"));
        h.bindEmptyMemory();
        h.install(Kind.ROLLUPS, new InMemoryMetricsStore());
        for (Kind kind : Kind.values()) {
            assertInstanceOf(MemoryBacked.class, h.current(kind), kind + " is a memory store");
        }
        Object[] before = new Object[Kind.values().length];
        for (Kind kind : Kind.values()) {
            before[kind.ordinal()] = h.current(kind);
        }
        h.rebindToMemory(PLAIN);
        for (Kind kind : Kind.values()) {
            if (kind != Kind.ROLLUPS) {
                assertSame(before[kind.ordinal()], h.current(kind), kind + " was kept, not copied or emptied");
            }
        }
    }

    @Test
    void statusStampStillStampsThroughTheSwappableOpsAfterARebind() throws Exception {
        StorageHandle h = open(temp.resolve("world"));
        installSqlite(h, temp.resolve("fx"));
        OpsStore ops = h.ops();
        AtomicInteger saves = new AtomicInteger();
        JsonObject first = StatusStamp.save(ops, save -> save.document().addProperty("n", saves.incrementAndGet()));
        assertTrue(first.has("status"), "stamped before the rebind");
        assertInstanceOf(SqliteOpsStore.class, h.current(Kind.OPS));

        h.rebindToMemory(PLAIN);

        JsonObject second = StatusStamp.save(ops, save -> save.document().addProperty("n", saves.incrementAndGet()));
        assertTrue(second.has("status"), "stamped after the rebind, through the same reference");
        assertEquals(2, ops.readDocument().get("n").getAsInt());
        assertTrue(ops.readDocument().has("status"));
        assertInstanceOf(InMemoryOpsStore.class, h.current(Kind.OPS));
    }

    /** Runs a batch on a pool thread that sets the streak to 7 without parking. */
    private CompletableFuture<Void> plainBatch(ExecutorService pool, Path statePath, AtomicReference<Throwable> failure,
            AtomicInteger runs) {
        return CompletableFuture.runAsync(() -> {
            try {
                StateManager.batch(statePath, edit -> {
                    runs.incrementAndGet();
                    edit.setLagBreachStreak(7);
                });
            } catch (Throwable t) {
                failure.set(t);
            }
        }, pool);
    }

    @RepeatedTest(20)
    void aBatchThatStartsWhileTheMoveIsParkedLandsInTheNewStore() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        Path statePath = WatchtowerFiles.state(dir);
        CountDownLatch inCopyWindow = new CountDownLatch(1);
        CountDownLatch releaseCopy = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger runs = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> rebind = CompletableFuture.runAsync(
                    () -> h.rebindToMemory(holdStateCopyOpen(inCopyWindow, releaseCopy)), pool);
            assertTrue(inCopyWindow.await(5, TimeUnit.SECONDS), "state is copied and not yet swapped");
            assertEquals(1L, h.stateGeneration() % 2, "D22: the generation is odd while the move runs");
            CompletableFuture<Void> batch = plainBatch(pool, statePath, failure, runs);
            awaitStateWaiters(h, 1); // M1: the batch is asleep in the settle wait, not just late
            assertFalse(batch.isDone(), "D22: a batch that starts inside a move waits for it to settle");
            releaseCopy.countDown();
            rebind.get(10, TimeUnit.SECONDS);
            batch.get(10, TimeUnit.SECONDS);
            assertNull(failure.get());
            assertInstanceOf(InMemoryStateStore.class, h.current(Kind.STATE));
            assertEquals(7, h.state().read().get("lag_breach_streak").getAsInt(),
                    "N6: the edit is in the new store, not lost in the old one");
            assertEquals(1, runs.get(), "it waited first, so it wrote once, to the new store");
            assertEquals(0L, h.stateGeneration() % 2, "the generation is even once the move is done");
        } finally {
            releaseCopy.countDown();
            pool.shutdownNow();
        }
    }

    @RepeatedTest(20)
    void aMoveWhoseCopyFailsMidCopyLeavesTheGenerationEvenAndTheWaitingBatchRunsOnce() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        Path statePath = WatchtowerFiles.state(dir);
        CountDownLatch inCopyWindow = new CountDownLatch(1);
        CountDownLatch releaseCopy = new CountDownLatch(1);
        AtomicReference<Throwable> reported = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger runs = new AtomicInteger();
        StorageHandle.RebindListener breaksMidCopy = new StorageHandle.RebindListener() {
            @Override
            public void afterCopy(String name) {
                if ("state".equals(name)) {
                    inCopyWindow.countDown();
                    try {
                        releaseCopy.await(20, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    throw new IllegalStateException("the copy broke");
                }
            }

            @Override
            public void copyFailed(String name, Throwable cause) {
                if ("state".equals(name)) {
                    reported.set(cause);
                }
            }
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> rebind = CompletableFuture.runAsync(() -> h.rebindToMemory(breaksMidCopy), pool);
            assertTrue(inCopyWindow.await(5, TimeUnit.SECONDS));
            assertEquals(1L, h.stateGeneration() % 2, "odd while the move runs");
            CompletableFuture<Void> batch = plainBatch(pool, statePath, failure, runs);
            awaitStateWaiters(h, 1); // M1: the batch is asleep in the settle wait, not just late
            assertFalse(batch.isDone(), "the batch waits for the failing move too");
            releaseCopy.countDown();
            rebind.get(10, TimeUnit.SECONDS);
            batch.get(10, TimeUnit.SECONDS);
            assertInstanceOf(IllegalStateException.class, reported.get(), "the copy failure was reported");
            assertNull(failure.get(), "the batch does not hang or fail");
            assertEquals(0L, h.stateGeneration() % 2, "the generation is even after a failed copy");
            assertInstanceOf(InMemoryStateStore.class, h.current(Kind.STATE));
            assertEquals(7, h.state().read().get("lag_breach_streak").getAsInt(),
                    "the edit is in the empty memory store the failed copy left");
            assertEquals(1, runs.get(), "no wrong re-run");
        } finally {
            releaseCopy.countDown();
            pool.shutdownNow();
        }
    }

    @RepeatedTest(20)
    void aMoveThatEndsWithoutASwapLeavesTheGenerationEvenAndTheBatchRunsOnce() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        Path statePath = WatchtowerFiles.state(dir);
        Object before = h.current(Kind.STATE);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger runs = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        boolean ended = false;
        h.stores().beginMove(Kind.STATE);
        try {
            long odd = h.stateGeneration();
            assertEquals(1L, odd % 2, "beginMove makes the generation odd");
            CompletableFuture<Void> batch = plainBatch(pool, statePath, failure, runs);
            awaitStateWaiters(h, 1); // M1: the batch is asleep in the settle wait, not just late
            assertFalse(batch.isDone(), "the batch waits while the slot is odd");
            h.stores().endMove(Kind.STATE); // the move threw before its swap: only the finally runs
            ended = true;
            assertEquals(odd + 1, h.stateGeneration(), "endMove makes it even");
            batch.get(10, TimeUnit.SECONDS);
            assertNull(failure.get(), "the batch neither hangs nor fails");
            assertEquals(1, runs.get(), "the store did not change, so nothing re-runs");
            assertSame(before, h.current(Kind.STATE));
            assertEquals(7, h.state().read().get("lag_breach_streak").getAsInt());
            assertEquals(odd + 1, h.stateGeneration(), "the batch itself does not move the generation");
        } finally {
            if (!ended) {
                h.stores().endMove(Kind.STATE);
            }
            pool.shutdownNow();
        }
    }

    /** Runs a batch on a thread bound as the server thread; returns the error it threw, or null. */
    private static Throwable batchOnTheServerThread(Path statePath, java.util.function.Consumer<StateManager.StateEdit>
            edits, java.util.concurrent.atomic.AtomicLong tookNanos) throws Exception {
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread server = new Thread(() -> {
            dev.mcstatus.watchtower.core.util.ServerThread.bind(Thread.currentThread());
            long t0 = System.nanoTime();
            try {
                StateManager.batch(statePath, edits);
            } catch (Throwable t) {
                err.set(t);
            } finally {
                tookNanos.set(System.nanoTime() - t0);
                dev.mcstatus.watchtower.core.util.ServerThread.unbind();
            }
        }, "Server thread");
        server.start();
        server.join(15_000);
        assertFalse(server.isAlive(), "the server-thread batch returned");
        return err.get();
    }

    private static final String SWITCHING =
            "The state store is being switched; the change was not saved and will be retried.";

    @Test
    void onTheServerThreadABatchDoesNotWaitForARunningMove() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        h.install(Kind.STATE, InMemoryStateStore.seeded(new JsonObject()));
        Path statePath = WatchtowerFiles.state(dir);
        AtomicInteger runs = new AtomicInteger();
        java.util.concurrent.atomic.AtomicLong took = new java.util.concurrent.atomic.AtomicLong();
        h.stores().beginMove(Kind.STATE);
        try {
            Throwable err = batchOnTheServerThread(statePath, edit -> {
                runs.incrementAndGet();
                edit.setLagBreachStreak(7);
            }, took);
            assertInstanceOf(java.io.IOException.class, err);
            assertEquals(SWITCHING, err.getMessage());
            assertTrue(took.get() < TimeUnit.SECONDS.toNanos(2), "D23: no wait on the tick (moveWait is 10 s)");
            assertEquals(0, runs.get(), "nothing was written into the store being moved");
        } finally {
            h.stores().endMove(Kind.STATE);
        }
        assertFalse(h.state().read().has("lag_breach_streak"));
    }

    @Test
    void onTheServerThreadABatchWhoseStoreMovedFailsInsteadOfReRunning() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        h.install(Kind.STATE, InMemoryStateStore.seeded(new JsonObject()));
        Path statePath = WatchtowerFiles.state(dir);
        AtomicInteger runs = new AtomicInteger();
        java.util.concurrent.atomic.AtomicLong took = new java.util.concurrent.atomic.AtomicLong();
        Throwable err = batchOnTheServerThread(statePath, edit -> {
            if (runs.incrementAndGet() == 1) {
                h.install(Kind.STATE, InMemoryStateStore.seeded(new JsonObject())); // the store moves under it
            }
            edit.setLagBreachStreak(7);
        }, took);
        assertInstanceOf(java.io.IOException.class, err);
        assertEquals(SWITCHING, err.getMessage());
        assertEquals(1, runs.get(), "D23: no re-run on the server thread");
        assertEquals(0L, h.stateGeneration() % 2);
    }

    @Test
    void anInterruptWhileWaitingForAMoveGivesItsOwnErrorAndKeepsTheFlag() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        h.install(Kind.STATE, InMemoryStateStore.seeded(new JsonObject()));
        Path statePath = WatchtowerFiles.state(dir);
        AtomicInteger runs = new AtomicInteger();
        AtomicReference<Throwable> err = new AtomicReference<>();
        AtomicReference<Boolean> flagAfter = new AtomicReference<>();
        h.stores().beginMove(Kind.STATE);
        try {
            Thread worker = new Thread(() -> {
                try {
                    StateManager.batch(statePath, edit -> {
                        runs.incrementAndGet();
                        edit.setLagBreachStreak(7);
                    });
                } catch (Throwable t) {
                    err.set(t);
                }
                flagAfter.set(Thread.currentThread().isInterrupted());
            }, "state batch");
            worker.start();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (worker.getState() != Thread.State.TIMED_WAITING && worker.isAlive() && System.nanoTime() < end) {
                Thread.sleep(5);
            }
            assertTrue(worker.isAlive(), "the batch waits while the slot is odd");
            worker.interrupt();
            worker.join(5_000);
            assertFalse(worker.isAlive());
            assertInstanceOf(java.io.IOException.class, err.get());
            assertTrue(err.get().getMessage().contains("interrupted"), err.get().getMessage());
            assertTrue(err.get().getMessage().contains("the change was not saved"), err.get().getMessage());
            assertEquals(Boolean.TRUE, flagAfter.get(), "M7: the interrupt flag is restored");
            assertEquals(0, runs.get());
        } finally {
            h.stores().endMove(Kind.STATE);
        }
    }

    /** M1: waits until {@code n} threads sleep in the state slot's settle wait (a probe, not a sleep). */
    private static void awaitStateWaiters(StorageHandle h, int n) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (h.stateWaiters() < n) {
            if (System.nanoTime() > end) {
                throw new AssertionError("no batch is waiting for the move (waiters " + h.stateWaiters() + ")");
            }
            Thread.sleep(2);
        }
    }

    /** A bump that meets a stop never ran its edit; it must fail, not hand back 0 as a sequence number. */
    @Test
    void anOpsCounterBumpThatMeetsAStopFailsInsteadOfReturningZero() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        Path statePath = WatchtowerFiles.state(dir);
        ExecutorService pool = Executors.newFixedThreadPool(1);
        h.stores().beginMove(Kind.STATE);
        try {
            java.util.concurrent.Future<Object> bump = pool.submit(() -> {
                try {
                    return dev.mcstatus.watchtower.core.report.SequenceState.incrementOpsCacheSeq(statePath);
                } catch (Throwable t) {
                    return t;
                }
            });
            awaitStateWaiters(h, 1);
            h.unbind(Kind.STATE);
            Object result = bump.get(10, TimeUnit.SECONDS);
            assertInstanceOf(dev.mcstatus.watchtower.core.storage.StorageStoppedException.class, result, "got " + result);
        } finally {
            h.stores().endMove(Kind.STATE);
            pool.shutdownNow();
        }
    }

    /** I1, M3: a stop that lands while the batch waits for a move. */
    private void stopWhileTheBatchWaits(java.util.function.Consumer<StorageHandle> stop) throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        Path statePath = WatchtowerFiles.state(dir);
        CountDownLatch inCopyWindow = new CountDownLatch(1);
        CountDownLatch releaseCopy = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger runs = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> rebind = CompletableFuture.runAsync(
                    () -> h.rebindToMemory(holdStateCopyOpen(inCopyWindow, releaseCopy)), pool);
            assertTrue(inCopyWindow.await(5, TimeUnit.SECONDS));
            CompletableFuture<Void> batch = plainBatch(pool, statePath, failure, runs);
            awaitStateWaiters(h, 1);
            stop.accept(h);
            batch.get(10, TimeUnit.SECONDS);
            assertNull(failure.get(), "D21: a normal stop is not an error");
            assertEquals(0, runs.get(), "I1: nothing runs after a stop that ended the wait");
            assertFalse(Files.exists(statePath), "I1: no state.json is made in a SQLite world");
            releaseCopy.countDown();
            rebind.get(10, TimeUnit.SECONDS);
            assertFalse(Files.exists(statePath));
        } finally {
            releaseCopy.countDown();
            pool.shutdownNow();
        }
    }

    @RepeatedTest(20)
    void anUnbindWhileTheBatchWaitsForAMoveWritesNothingAndDoesNotThrow() throws Exception {
        stopWhileTheBatchWaits(h -> h.unbind(Kind.STATE));
    }

    @RepeatedTest(20)
    void aCloseWhileTheBatchWaitsForAMoveWritesNothingAndDoesNotThrow() throws Exception {
        stopWhileTheBatchWaits(StorageHandle::close);
    }

    @RepeatedTest(20)
    void aWorkerBatchWaitingOnAMoveDoesNotBlockAServerThreadBatch() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        Path statePath = WatchtowerFiles.state(dir);
        CountDownLatch inCopyWindow = new CountDownLatch(1);
        CountDownLatch releaseCopy = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger runs = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> rebind = CompletableFuture.runAsync(
                    () -> h.rebindToMemory(holdStateCopyOpen(inCopyWindow, releaseCopy)), pool);
            assertTrue(inCopyWindow.await(5, TimeUnit.SECONDS));
            CompletableFuture<Void> worker = plainBatch(pool, statePath, failure, runs);
            awaitStateWaiters(h, 1); // the worker waits for the move (10 s moveWait)
            java.util.concurrent.atomic.AtomicLong took = new java.util.concurrent.atomic.AtomicLong();
            AtomicInteger serverRuns = new AtomicInteger();
            Throwable err = batchOnTheServerThread(statePath, edit -> {
                serverRuns.incrementAndGet();
                edit.setLagBreachStreak(9);
            }, took);
            assertInstanceOf(java.io.IOException.class, err);
            assertEquals(SWITCHING, err.getMessage());
            assertTrue(took.get() < TimeUnit.SECONDS.toNanos(2),
                    "I2: the server thread is not held behind the waiting worker (took "
                            + took.get() / 1_000_000 + " ms)");
            assertEquals(0, serverRuns.get());
            assertFalse(worker.isDone(), "the worker is still waiting");
            releaseCopy.countDown();
            rebind.get(10, TimeUnit.SECONDS);
            worker.get(10, TimeUnit.SECONDS);
            assertNull(failure.get());
            assertEquals(7, h.state().read().get("lag_breach_streak").getAsInt(), "the worker edit landed after");
            assertEquals(1, runs.get());
        } finally {
            releaseCopy.countDown();
            pool.shutdownNow();
        }
    }

    @RepeatedTest(20)
    void twoRebindsOfOneSlotRunOneAfterTheOtherAndTheSecondCopiesTheFirstsResult() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        long before = h.stateGeneration();
        CountDownLatch inCopyWindow = new CountDownLatch(1);
        CountDownLatch releaseCopy = new CountDownLatch(1);
        AtomicReference<Object> secondSaw = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        StorageHandle.RebindListener second = new StorageHandle.RebindListener() {
            @Override
            public void beforeCopy(String name) {
                if ("state".equals(name)) {
                    secondSaw.set(h.current(Kind.STATE));
                }
            }
        };
        ExecutorService pool = Executors.newFixedThreadPool(1);
        Thread secondThread = new Thread(() -> {
            try {
                h.rebindToMemory(second);
            } catch (Throwable t) {
                failure.set(t);
            }
        }, "second rebind");
        try {
            CompletableFuture<Void> first = CompletableFuture.runAsync(
                    () -> h.rebindToMemory(holdStateCopyOpen(inCopyWindow, releaseCopy)), pool);
            assertTrue(inCopyWindow.await(5, TimeUnit.SECONDS));
            secondThread.start();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (secondThread.getState() != Thread.State.WAITING && System.nanoTime() < end) {
                Thread.sleep(2);
            }
            assertEquals(Thread.State.WAITING, secondThread.getState(), "the second move waits for the first");
            assertNull(secondSaw.get(), "the second has not started copying");
            assertEquals(before + 1, h.stateGeneration(), "still odd from the first move only");
            releaseCopy.countDown();
            first.get(10, TimeUnit.SECONDS);
            secondThread.join(10_000);
            assertFalse(secondThread.isAlive());
            assertNull(failure.get());
            assertInstanceOf(InMemoryStateStore.class, secondSaw.get(), "the second copies the first's memory store");
            assertSame(secondSaw.get(), h.current(Kind.STATE), "a memory store is kept, not copied from stale SQLite");
            assertEquals(before + 4, h.stateGeneration(), "two moves, each odd then even");
        } finally {
            releaseCopy.countDown();
            pool.shutdownNow();
        }
    }


    // ---- T3b-race: N3, M2 and close ordering, M-D, M1 (core part) ----------------------------------------------

    /** A state store whose every write fails as a stopped SQLite writer's would. */
    private static final class StoppedStateStore implements StateStore {
        final AtomicInteger writes = new AtomicInteger();
        final AtomicInteger closes = new AtomicInteger();
        volatile Runnable onWrite;

        @Override
        public JsonObject read() {
            return new JsonObject();
        }

        @Override
        public void write(JsonObject state) throws java.io.IOException {
            writes.incrementAndGet();
            Runnable hook = onWrite;
            if (hook != null) {
                hook.run();
            }
            throw new StorageStoppedException("the database writer stopped", new IllegalStateException("test"));
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
            closes.incrementAndGet();
        }
    }

    @RepeatedTest(20)
    void aStoppedSaveOnRunOneIsRedoneOnTheNewStoreOnceTheRebindLands() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        StoppedStateStore dead = new StoppedStateStore();
        h.install(Kind.STATE, dead);
        Path statePath = WatchtowerFiles.state(dir);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger runs = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            CompletableFuture<Void> batch = plainBatch(pool, statePath, failure, runs);
            awaitStateWaiters(h, 1); // N3: run 1 failed as stopped; the batch waits for the switch, off the path lock
            assertEquals(1, dead.writes.get());
            h.rebindToMemory(PLAIN); // what the writer's failure listener does
            batch.get(10, TimeUnit.SECONDS);
            assertNull(failure.get(), "N3: a stopped save is redone on the new store, not a failure");
            assertInstanceOf(InMemoryStateStore.class, h.current(Kind.STATE));
            assertEquals(7, h.state().read().get("lag_breach_streak").getAsInt());
            assertEquals(2, runs.get(), "one redo (D19's bound)");
            assertFalse(Files.exists(statePath));
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(20)
    void aStoppedSaveWhoseRebindLandedDuringTheWriteIsRedoneAtOnce() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        StoppedStateStore dead = new StoppedStateStore();
        dead.onWrite = () -> h.rebindToMemory(PLAIN); // the switch lands before the error reaches the batch
        h.install(Kind.STATE, dead);
        Path statePath = WatchtowerFiles.state(dir);
        AtomicInteger runs = new AtomicInteger();
        StateManager.batch(statePath, edit -> {
            runs.incrementAndGet();
            edit.setLagBreachStreak(7);
        });
        assertEquals(2, runs.get());
        assertEquals(1, dead.writes.get());
        assertEquals(7, h.state().read().get("lag_breach_streak").getAsInt());
    }

    @RepeatedTest(20)
    void aClosedOldStoreOnRunOneIsRedoneOnTheNewStore() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        Path statePath = WatchtowerFiles.state(dir);
        SqliteStateStore old = (SqliteStateStore) h.current(Kind.STATE);
        AtomicInteger runs = new AtomicInteger();
        StateManager.batch(statePath, edit -> {
            if (runs.incrementAndGet() == 1) {
                h.rebindToMemory(PLAIN);
                old.close(); // a rebind that closes the old store: run 1's write now fails
            }
            edit.setLagBreachStreak(7);
        });
        assertEquals(2, runs.get());
        assertEquals(7, h.state().read().get("lag_breach_streak").getAsInt());
    }

    @Test
    void aStoppedSaveWithNoSwitchFailsWithTheStoppedErrorAfterTheWait() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        h.moveWait(java.time.Duration.ofMillis(200));
        StoppedStateStore dead = new StoppedStateStore();
        h.install(Kind.STATE, dead);
        AtomicInteger runs = new AtomicInteger();
        java.io.IOException e = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> StateManager.batch(WatchtowerFiles.state(dir), edit -> {
                    runs.incrementAndGet();
                    edit.setLagBreachStreak(7);
                }));
        assertInstanceOf(StorageStoppedException.class, e, "the real cause, not a switching message");
        assertEquals(1, runs.get());
    }

    @RepeatedTest(20)
    void aStoppedSaveThenAWorldStopFailsAtOnceAsBefore() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        StoppedStateStore dead = new StoppedStateStore();
        h.install(Kind.STATE, dead);
        Path statePath = WatchtowerFiles.state(dir);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger runs = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            CompletableFuture<Void> batch = plainBatch(pool, statePath, failure, runs);
            awaitStateWaiters(h, 1);
            long t0 = System.nanoTime();
            h.close();
            batch.get(10, TimeUnit.SECONDS);
            assertTrue(System.nanoTime() - t0 < TimeUnit.SECONDS.toNanos(2), "the stop wakes the wait (moveWait 10 s)");
            assertInstanceOf(StorageStoppedException.class, failure.get(), "D21: a write that failed fails as today");
            assertEquals(1, runs.get());
            assertFalse(Files.exists(statePath));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void onTheServerThreadAStoppedSaveIsNotWaitedOn() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        StoppedStateStore dead = new StoppedStateStore();
        h.install(Kind.STATE, dead);
        AtomicInteger runs = new AtomicInteger();
        java.util.concurrent.atomic.AtomicLong took = new java.util.concurrent.atomic.AtomicLong();
        Throwable err = batchOnTheServerThread(WatchtowerFiles.state(dir), edit -> {
            runs.incrementAndGet();
            edit.setLagBreachStreak(7);
        }, took);
        assertInstanceOf(StorageStoppedException.class, err);
        assertTrue(took.get() < TimeUnit.SECONDS.toNanos(2), "D23: no wait on the tick");
        assertEquals(1, runs.get());
    }

    @Test
    void aStoreThatStopsOnBothRunsGivesUpAfterOneRedo() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        StoppedStateStore first = new StoppedStateStore();
        StoppedStateStore second = new StoppedStateStore();
        StoppedStateStore third = new StoppedStateStore();
        first.onWrite = () -> h.install(Kind.STATE, second);
        second.onWrite = () -> h.install(Kind.STATE, third);
        h.install(Kind.STATE, first);
        AtomicInteger runs = new AtomicInteger();
        java.io.IOException e = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> StateManager.batch(WatchtowerFiles.state(dir), edit -> {
                    runs.incrementAndGet();
                    edit.setLagBreachStreak(7);
                }));
        assertEquals(2, runs.get(), "D19: one redo, then it gives up");
        assertEquals(0, third.writes.get());
        assertTrue(e.getMessage().contains("replaced twice"), e.getMessage());
    }

    @RepeatedTest(20)
    void anUnbindDuringAMoveIsNotUndoneByTheMovesSwap() throws Exception {
        StorageHandle h = open(temp.resolve("world"));
        installSqlite(h, temp.resolve("fx"));
        CountDownLatch inCopyWindow = new CountDownLatch(1);
        CountDownLatch releaseCopy = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            CompletableFuture<Void> rebind = CompletableFuture.runAsync(
                    () -> h.rebindToMemory(holdStateCopyOpen(inCopyWindow, releaseCopy)), pool);
            assertTrue(inCopyWindow.await(5, TimeUnit.SECONDS));
            h.unbind(Kind.STATE);
            releaseCopy.countDown();
            rebind.get(10, TimeUnit.SECONDS);
            assertNull(h.current(Kind.STATE), "M2: the move's swap does not re-bind an unbound slot");
            assertEquals(0L, h.stateGeneration() % 2, "settled");
            assertInstanceOf(InMemoryOpsStore.class, h.current(Kind.OPS), "the other slots still switch");
        } finally {
            releaseCopy.countDown();
            pool.shutdownNow();
        }
    }

    @RepeatedTest(20)
    void aCloseDuringAMoveLeavesEverySlotEmpty() throws Exception {
        StorageHandle h = open(temp.resolve("world"));
        installSqlite(h, temp.resolve("fx"));
        StateStore view = h.state();
        CountDownLatch inCopyWindow = new CountDownLatch(1);
        CountDownLatch releaseCopy = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            CompletableFuture<Void> rebind = CompletableFuture.runAsync(
                    () -> h.rebindToMemory(holdStateCopyOpen(inCopyWindow, releaseCopy)), pool);
            assertTrue(inCopyWindow.await(5, TimeUnit.SECONDS));
            h.close();
            releaseCopy.countDown();
            rebind.get(10, TimeUnit.SECONDS);
            for (Kind kind : Kind.values()) {
                assertNull(h.current(kind), "M2: nothing is put back into a closed handle (" + kind + ")");
            }
            assertEquals(0L, h.stateGeneration() % 2);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, view::read,
                    "the closed view refuses calls");
        } finally {
            releaseCopy.countDown();
            pool.shutdownNow();
        }
    }

    @RepeatedTest(20)
    void aPlainInstallDuringAMoveIsNotOverwrittenByTheMovesCopy() throws Exception {
        StorageHandle h = open(temp.resolve("world"));
        installSqlite(h, temp.resolve("fx"));
        InMemoryStateStore newer = InMemoryStateStore.seeded(new JsonObject());
        CountDownLatch inCopyWindow = new CountDownLatch(1);
        CountDownLatch releaseCopy = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            CompletableFuture<Void> rebind = CompletableFuture.runAsync(
                    () -> h.rebindToMemory(holdStateCopyOpen(inCopyWindow, releaseCopy)), pool);
            assertTrue(inCopyWindow.await(5, TimeUnit.SECONDS));
            h.install(Kind.STATE, newer);
            releaseCopy.countDown();
            rebind.get(10, TimeUnit.SECONDS);
            assertSame(newer, h.current(Kind.STATE), "M2: the newer install wins over the move's older copy");
            assertEquals(0L, h.stateGeneration() % 2);
        } finally {
            releaseCopy.countDown();
            pool.shutdownNow();
        }
    }

    @RepeatedTest(20)
    void aBatchWaitingOnAMoveWhoseSlotIsUnboundStaysStoppedAfterTheSwap() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        installSqlite(h, temp.resolve("fx"));
        Path statePath = WatchtowerFiles.state(dir);
        CountDownLatch inCopyWindow = new CountDownLatch(1);
        CountDownLatch releaseCopy = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger runs = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> rebind = CompletableFuture.runAsync(
                    () -> h.rebindToMemory(holdStateCopyOpen(inCopyWindow, releaseCopy)), pool);
            assertTrue(inCopyWindow.await(5, TimeUnit.SECONDS));
            CompletableFuture<Void> batch = plainBatch(pool, statePath, failure, runs);
            awaitStateWaiters(h, 1);
            h.unbind(Kind.STATE);
            releaseCopy.countDown(); // the swap now lands whatever the waiter saw first
            rebind.get(10, TimeUnit.SECONDS);
            batch.get(10, TimeUnit.SECONDS);
            assertNull(failure.get());
            assertEquals(0, runs.get(), "the stop stands; nothing is written into a re-bound slot");
            assertNull(h.current(Kind.STATE));
            assertFalse(Files.exists(statePath));
        } finally {
            releaseCopy.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void onTheServerThreadAStopThatOverlapsAMoveReturnsQuietly() throws Exception {
        Path dir = temp.resolve("world");
        StorageHandle h = open(dir);
        h.install(Kind.STATE, InMemoryStateStore.seeded(new JsonObject()));
        Path statePath = WatchtowerFiles.state(dir);
        AtomicInteger runs = new AtomicInteger();
        java.util.concurrent.atomic.AtomicLong took = new java.util.concurrent.atomic.AtomicLong();
        h.stores().beginMove(Kind.STATE);
        try {
            h.unbind(Kind.STATE); // the world stops while state is moving
            Throwable err = batchOnTheServerThread(statePath, edit -> {
                runs.incrementAndGet();
                edit.setLagBreachStreak(7);
            }, took);
            assertNull(err, "M-D: a normal stop is quiet on the server thread too");
            assertEquals(0, runs.get());
            assertFalse(Files.exists(statePath));
        } finally {
            h.stores().endMove(Kind.STATE);
        }
        assertNull(h.current(Kind.STATE));
    }

    @Test
    void theHandleNeverClosesTheStoresItHoldsOnRebindOrClose() throws Exception {
        StorageHandle h = open(temp.resolve("world"));
        StoppedStateStore held = new StoppedStateStore();
        h.install(Kind.STATE, held);
        h.rebindToMemory(PLAIN);
        assertEquals(0, held.closes.get(), "M1: a rebind leaves closing to whoever opened the engine");
        h.install(Kind.STATE, held);
        h.close();
        assertEquals(0, held.closes.get(), "M1: a handle close does not close stores a second time");
    }

    @Test
    void theMoveWaitSetterIsNotPublic() throws Exception {
        java.lang.reflect.Method setter = StorageHandle.class.getDeclaredMethod("moveWait", java.time.Duration.class);
        assertFalse(java.lang.reflect.Modifier.isPublic(setter.getModifiers()), "M8: tests only");
    }
}
