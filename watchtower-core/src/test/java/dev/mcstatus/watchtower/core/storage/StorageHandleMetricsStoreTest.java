package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.live.MetricsStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R51 T5e-2: the handle decides which live metrics store a world gets (D29, D30). */
class StorageHandleMetricsStoreTest {

    @TempDir
    Path dir;

    private StorageHandle handle;

    @AfterEach
    void close() {
        if (handle != null) {
            handle.close();
        }
    }

    @Test
    void aJsonWorldGetsNoStoreFromTheHandle() {
        handle = StorageHandles.of(dir);
        assertNull(handle.newMetricsStore(), "JSON charts live in files; the caller keeps its own file store");
    }

    @Test
    void aMemoryWorldGetsAnInMemoryStoreEachTime() {
        handle = StorageHandles.of(dir);
        handle.bindEmptyMemory();
        MetricsStore first = handle.newMetricsStore();
        assertInstanceOf(InMemoryMetricsStore.class, first);
        assertNotSame(first, handle.newMetricsStore());
    }

    @Test
    void resetHealthStartsAFreshRecord() {
        handle = StorageHandles.of(dir);
        StorageHealth old = handle.health();
        old.enter(StorageHealth.Cause.DAMAGED, "x", Instant.now());
        StorageHealth fresh = handle.resetHealth();
        assertNotSame(old, fresh);
        assertSame(fresh, handle.health());
        assertTrue(fresh.current().isEmpty());
    }

    @Test
    void healthIsNotUnknownWithoutAnEngine() {
        handle = StorageHandles.of(dir);
        assertFalse(handle.healthUnknown());
        assertNull(handle.sqliteEngine());
    }

    /** R51 T5e-2 fix round 1 (m4): a SQLite world gets the database metrics store through the handle. */
    @Test
    void aSqliteWorldGetsTheDatabaseStore() {
        Path server = dir.resolve("sqlite");
        SqliteOpenRequest req = SqliteOpenRequest.defaults(dev.mcstatus.watchtower.core.WatchtowerFiles.root(server),
                SqliteTestSupport.realSource()).withNativeDir(SqliteTestSupport.nativeDir());
        StorageHandles.Opened opened = StorageHandles.open(req, null, () -> false,
                java.time.Clock.systemUTC());
        SqliteWriter writer = null;
        try {
            assertFalse(opened.memory(), String.valueOf(opened.notice()));
            handle = opened.handle();
            assertEquals(StorageHandle.Engine.SQLITE, handle.engine());
            assertNotNull(handle.sqliteEngine(), "the open hands its engine to the handle");
            writer = new SqliteWriter(opened.engine().connection(), opened.engine().driver());
            writer.start();
            opened.engine().attachWriter(writer);
            MetricsStore made = handle.newMetricsStore();
            assertInstanceOf(dev.mcstatus.watchtower.core.live.SqliteMetricsStore.class, made);
        } finally {
            if (writer != null) {
                opened.engine().releaseAfterWriter(writer.finish(10_000));
            }
            opened.close();
        }
    }
}
