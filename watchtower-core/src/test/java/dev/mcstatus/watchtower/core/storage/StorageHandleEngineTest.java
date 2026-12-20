package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.live.MetricsStore;
import dev.mcstatus.watchtower.core.live.RollupSource;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R51 T5-0 (D29, D31): the handle says which engine it is on, owns its health, and carries the metrics slot. */
class StorageHandleEngineTest {

    @TempDir
    Path temp;

    private final List<StorageHandles.Opened> opened = new ArrayList<>();
    private final List<StorageHandle> handles = new ArrayList<>();

    @AfterEach
    void closeAll() {
        for (StorageHandles.Opened o : opened) {
            o.close();
        }
        for (StorageHandle h : handles) {
            h.close();
        }
    }

    private StorageHandle handle(String name) {
        StorageHandle h = StorageHandles.of(temp.resolve(name));
        handles.add(h);
        return h;
    }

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
    void aNewHandleIsOnJson() {
        assertEquals(StorageHandle.Engine.JSON, handle("json").engine());
    }

    @Test
    void aSqliteOpenIsSqlite() {
        Path server = temp.resolve("sqlite");
        Path wt = WatchtowerFiles.root(server);
        SqliteOpenRequest req = SqliteOpenRequest.defaults(wt, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir());
        StorageHandles.Opened o = StorageHandles.open(req, null, () -> false, Clock.fixed(Instant.parse(
                "2026-11-15T10:00:00Z"), java.time.ZoneOffset.UTC));
        opened.add(o);
        assertFalse(o.memory(), String.valueOf(o.notice()));
        assertEquals(StorageHandle.Engine.SQLITE, o.handle().engine());
    }

    @Test
    void aFailedOpenIsMemory() throws Exception {
        Path server = temp.resolve("failed");
        Path wt = WatchtowerFiles.root(server);
        java.nio.file.Files.createDirectories(wt);
        SqliteLockFile holder = SqliteLockFile.tryAcquire(wt.resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME));
        assertTrue(holder != null);
        try {
            SqliteOpenRequest req = SqliteOpenRequest.defaults(wt, SqliteTestSupport.realSource())
                    .withNativeDir(SqliteTestSupport.nativeDir());
            StorageHandles.Opened o = StorageHandles.open(req, null, () -> false, Clock.systemUTC());
            opened.add(o);
            assertTrue(o.memory());
            assertEquals(StorageHandle.Engine.MEMORY, o.handle().engine());
        } finally {
            holder.close();
        }
    }

    @Test
    void rebindToMemoryMovesTheKindToMemory() {
        StorageHandle h = handle("rebind");
        h.engine(StorageHandle.Engine.SQLITE);
        h.install(Kind.STATE, InMemoryStateStore.seeded(new JsonObject()));
        h.rebindToMemory(new StorageHandle.RebindListener() {
        });
        assertEquals(StorageHandle.Engine.MEMORY, h.engine());
    }

    @Test
    void bindEmptyMemoryIsMemory() {
        StorageHandle h = handle("empty");
        h.bindEmptyMemory();
        assertEquals(StorageHandle.Engine.MEMORY, h.engine());
    }

    @Test
    void healthIsOnePerHandle() {
        StorageHandle a = handle("health-a");
        StorageHandle b = handle("health-b");
        assertSame(a.health(), a.health());
        assertTrue(a.health().current().isEmpty());
        a.health().enter(StorageHealth.Cause.STOPPED_SAVING, "writer stopped", Instant.parse("2026-11-15T10:00:00Z"));
        assertTrue(a.health().current().isPresent());
        assertTrue(b.health().current().isEmpty(), "another world's handle has its own health");
    }

    @Test
    void theMetricsSlotIsEmptyUntilAStoreIsInstalled() {
        StorageHandle h = handle("metrics-empty");
        assertFalse(h.isMetricsBound());
        MetricsStore view = h.metrics();
        assertThrows(IllegalStateException.class, view::rollupsEmpty);
    }

    @Test
    void theMetricsViewReadsTheInstalledStoreAndSurvivesARebind() {
        StorageHandle h = handle("metrics");
        InMemoryMetricsStore before = new InMemoryMetricsStore();
        JsonObject row = new JsonObject();
        row.addProperty("t", Instant.now().getEpochSecond() / 60L * 60L);
        row.addProperty("samples", 1);
        before.appendRollup(row);
        h.install(Kind.ROLLUPS, before);
        MetricsStore view = h.metrics();
        assertTrue(h.isMetricsBound());
        assertFalse(view.rollupsEmpty());
        assertSame(view, h.metrics(), "one stable view");

        h.rebindToMemory(WITH_ROLLUPS);

        assertSame(view, h.metrics(), "D31: the view is the same object after the rebind");
        assertTrue(view.rollupsEmpty(), "the view now reads the store the rebind installed");
        assertTrue(h.rollups().rollupsForHours(1).isEmpty());
    }

    @Test
    void theNarrowReadViewAndTheMetricsViewAgree() {
        StorageHandle h = handle("narrow");
        InMemoryMetricsStore store = new InMemoryMetricsStore();
        h.install(Kind.ROLLUPS, store);
        assertEquals(store.droppedRollups(), h.rollups().droppedRollups());
        assertEquals(store.rollupsEmpty(), h.metrics().rollupsEmpty());
    }

    /** R51 T5-0 m2: the view is an ordinary object for equality, hashing and printing, across a rebind. */
    @Test
    void theMetricsViewIsEqualToItselfAndHashesTheSameAcrossARebind() {
        StorageHandle h = handle("identity");
        h.install(Kind.ROLLUPS, new InMemoryMetricsStore());
        MetricsStore view = h.metrics();
        int hash = view.hashCode();
        assertTrue(view.equals(view));
        assertFalse(view.equals(new InMemoryMetricsStore()), "not equal to the store it reads");
        assertFalse(view.equals(null));
        assertEquals(hash, System.identityHashCode(view));

        h.rebindToMemory(WITH_ROLLUPS);

        assertTrue(view.equals(h.metrics()));
        assertEquals(hash, view.hashCode(), "the hash does not move with the store");
        java.util.Set<MetricsStore> set = new java.util.HashSet<>();
        set.add(view);
        assertTrue(set.contains(h.metrics()));
    }

    @Test
    void theMetricsViewPrintsItsNameAndTheStoreItReadsNow() {
        StorageHandle h = handle("print");
        assertTrue(h.metrics().toString().contains("none installed"), h.metrics().toString());
        h.install(Kind.ROLLUPS, new InMemoryMetricsStore());
        String text = h.metrics().toString();
        assertTrue(text.contains("metrics view"), text);
        assertTrue(text.contains("InMemoryMetricsStore"), text);
    }
}
