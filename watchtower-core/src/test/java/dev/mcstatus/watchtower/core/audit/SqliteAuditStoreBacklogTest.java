package dev.mcstatus.watchtower.core.audit;


import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import dev.mcstatus.watchtower.core.storage.StorageStoppedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteAuditStoreBacklogTest {

    @TempDir
    Path dir;

    private SqliteStoreFixture fixture;
    private SqliteAuditStore store;

    @BeforeEach
    void setUp() throws Exception {
        fixture = SqliteStoreFixture.open(dir);
        store = SqliteAuditStore.open(fixture.writer(), 60_000, dev.mcstatus.watchtower.core.storage.StorageTestHooks.threadJobs());
    }

    @AfterEach
    void tearDown() throws Exception {
        StorageTestHooks.resume(fixture.writer());
        store.close();
        fixture.close();
    }

    private static AuditEvent event(int n) {
        return AuditEvent.of("api_write", "ella", "acc_1", AccountRole.OWNER, "POST /api/crashes/scan", "n=" + n,
                "10.0.0.4", "ok");
    }

    private static boolean retryThreadAlive() {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(t -> t.isAlive() && "storage-audit-retry".equals(t.getName()));
    }

    @Test
    void pendingIsCappedAtMaxEntries() throws Exception {
        StorageTestHooks.pause(fixture.writer());
        for (int i = 1; i <= 2050; i++) {
            store.append(event(i));
        }
        assertEquals(AuditLog.MAX_ENTRIES, store.pendingCountForTest());
        List<AuditEvent> all = store.recent(0);
        assertEquals("n=2050", all.get(0).detail());
        assertEquals("n=51", all.get(all.size() - 1).detail());
    }

    @Test
    void handOverMovesShownAndPendingAndStopsRetry() throws Exception {
        StorageTestHooks.pause(fixture.writer());
        for (int i = 1; i <= 5; i++) {
            store.append(event(i));
        }
        assertTrue(retryThreadAlive());
        InMemoryAuditStore copy = store.toMemory();
        assertEquals(5, copy.recent(10).size());
        assertEquals("n=5", copy.recent(10).get(0).detail());
        long deadline = System.currentTimeMillis() + 1_000;
        while (retryThreadAlive() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertFalse(retryThreadAlive());
        // Ruling 46: a cached reference refuses the append out loud, like the other five stores
        assertThrows(StorageStoppedException.class, () -> store.append(event(6)));
        assertEquals(5, copy.recent(10).size());
    }

    @Test
    void appendAfterHandOverThrowsWithTheWriterFailure() throws Exception {
        store.append(event(1));
        StorageTestHooks.fail(fixture.writer(), new Error("x"));
        InMemoryAuditStore copy = store.toMemory();

        StorageStoppedException e = assertThrows(StorageStoppedException.class, () -> store.append(event(2)));
        assertEquals("Error: x", e.detail());
        assertEquals(1, copy.recent(10).size(), "the refused entry is not in the copy");
        assertEquals(1, store.recent(10).size(), "the refused entry is not shown by the old store either");
    }

    @Test
    void closeAfterHandOverLogsNothing() throws Exception {
        StorageTestHooks.pause(fixture.writer());
        store.append(event(1));
        store.beginStop();
        store.toMemory();
        java.util.List<java.util.logging.LogRecord> records = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        java.util.logging.Logger log = java.util.logging.Logger.getLogger(SqliteAuditStore.class.getName());
        log.addHandler(handler);
        try {
            store.close();
            store.close(false);
        } finally {
            log.removeHandler(handler);
        }
        assertTrue(records.isEmpty(), records.toString());
    }
}
