package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SqliteSnapshotStoreTest {

    @TempDir
    Path dir;

    private SqliteStoreFixture fixture;

    @BeforeEach
    void setUp() throws Exception {
        fixture = SqliteStoreFixture.open(dir);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (fixture != null) {
            fixture.close();
        }
    }

    private String updatedAt(String name) throws Exception {
        try (Connection c = fixture.readConnection();
                Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT updated_at FROM system_snapshots WHERE name = '" + name + "'")) {
            return rs.next() ? rs.getString(1) : "<no row>";
        }
    }

    @Test
    void unknownSnapshotNameLogs() throws Exception {
        try (Connection c = fixture.readConnection(); Statement st = c.createStatement()) {
            st.executeUpdate("INSERT INTO system_snapshots(name, updated_at, payload)"
                    + " VALUES ('mystery', '2026-10-17T10:00:00Z', '{}')");
        }
        List<String> messages = new java.util.ArrayList<>();
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger(SqliteSnapshotStore.class.getName());
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord r) {
                if (r.getLevel().intValue() >= java.util.logging.Level.WARNING.intValue()) {
                    messages.add(r.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        try {
            SqliteSnapshotStore.open(fixture.writer());
        } finally {
            logger.removeHandler(handler);
        }
        assertEquals(List.of("WatchTower left out a saved snapshot named \"mystery\" because it does not know"
                + " that name. It is still in the database."), messages);
    }

    @Test
    void updatedAtIsPolledAtWhenPresent() throws Exception {
        long commit = Instant.parse("2026-10-17T10:15:31Z").toEpochMilli();
        SqliteSnapshotStore store = SqliteSnapshotStore.open(fixture.writer(), () -> commit);
        store.write("snapshot", "{\"source\":\"watchtower\",\"polled_at\":\"2026-10-17T10:15:30Z\"}\n");
        store.write("platform", "{\"loader\":\"neoforge\"}\n");
        assertEquals("2026-10-17T10:15:30Z", updatedAt("snapshot"));
        assertEquals(Instant.ofEpochMilli(commit).toString(), updatedAt("platform"));
        assertEquals(commit, store.savedAtMs("snapshot"));
        assertEquals(commit, store.savedAtMs("platform"));
    }

    @Test
    void savedAtMsAfterReopenIsTheStoredTime() throws Exception {
        SqliteSnapshotStore store = SqliteSnapshotStore.open(fixture.writer(),
                () -> Instant.parse("2026-10-17T10:15:31Z").toEpochMilli());
        store.write("snapshot", "{\"polled_at\":\"2026-10-17T10:15:30Z\"}");
        store.write("platform", "{}");
        store.close();
        SqliteSnapshotStore again = SqliteSnapshotStore.open(fixture.writer());
        assertEquals(Instant.parse("2026-10-17T10:15:30Z").toEpochMilli(), again.savedAtMs("snapshot"));
        assertEquals(Instant.parse("2026-10-17T10:15:31Z").toEpochMilli(), again.savedAtMs("platform"));
    }

    @Test
    void futurePolledAtGivesTheCommitTimeAfterReopen() throws Exception {
        SqliteSnapshotStore store = SqliteSnapshotStore.open(fixture.writer(), () -> 9_000_000L);
        store.write("snapshot", "{\"polled_at\":\"2999-01-01T00:00:00Z\"}");
        assertEquals(9_000_000L, store.savedAtMs("snapshot"));
        store.close();
        assertEquals(9_000_000L, SqliteSnapshotStore.open(fixture.writer()).savedAtMs("snapshot"));
    }

    @Test
    void polledAtThatIsNotAnInstantFallsBackToTheCommitTime() throws Exception {
        SqliteSnapshotStore store = SqliteSnapshotStore.open(fixture.writer(), () -> 9_000_000L);
        store.write("snapshot", "{\"polled_at\":\"yesterday\"}");
        store.write("platform", "{\"polled_at\":5}");
        store.close();
        SqliteSnapshotStore again = SqliteSnapshotStore.open(fixture.writer());
        assertEquals(9_000_000L, again.savedAtMs("snapshot"));
        assertEquals(9_000_000L, again.savedAtMs("platform"));
        SqliteSnapshotStore notJson = SqliteSnapshotStore.open(fixture.writer(), () -> 7_000_000L);
        notJson.write("snapshot", "not json");
        notJson.close();
        assertEquals(7_000_000L, SqliteSnapshotStore.open(fixture.writer()).savedAtMs("snapshot"));
    }

    @Test
    void failedSaveLeavesMemoryUnchanged() throws Exception {
        SqliteSnapshotStore store = SqliteSnapshotStore.open(fixture.writer(), () -> 9_000_000L);
        store.write("snapshot", "{\"v\":1}");
        fixture.writer().submitJob(() -> {
            try (java.sql.Statement st = fixture.writer().connectionOnWriter().createStatement()) {
                st.execute("DROP TABLE system_snapshots");
            }
            return null;
        }).await(10_000L, 10_000L);
        assertThrows(IOException.class, () -> store.write("snapshot", "{\"v\":2}"));
        assertEquals("{\"v\":1}", store.read("snapshot"));
        assertEquals(9_000_000L, store.savedAtMs("snapshot"));
    }

    @Test
    void textRoundTripsThroughReopen() throws Exception {
        String snapshot = "{\"name\":\"café ☃ 😀\"}\r\n";
        String platform = "{\"loader\":\"neoforge\"}";
        SqliteSnapshotStore store = SqliteSnapshotStore.open(fixture.writer());
        store.write("snapshot", snapshot);
        store.write("platform", platform);
        store.close();
        SqliteSnapshotStore again = SqliteSnapshotStore.open(fixture.writer());
        assertEquals(snapshot, again.read("snapshot"));
        assertEquals(platform, again.read("platform"));
    }

    @Test
    void writeAfterCloseFails() throws Exception {
        SqliteSnapshotStore store = SqliteSnapshotStore.open(fixture.writer());
        store.write("snapshot", "{\"v\":1}");
        store.close();
        assertThrows(IOException.class, () -> store.write("snapshot", "{\"v\":2}"));
        assertEquals("{\"v\":1}", store.read("snapshot"));
        assertEquals("{\"v\":1}", SqliteSnapshotStore.open(fixture.writer()).read("snapshot"));
    }

    @Test
    void toMemoryCopiesWhatReadsReturn() throws Exception {
        SqliteSnapshotStore store = SqliteSnapshotStore.open(fixture.writer(), () -> 9_000_000L);
        store.write("snapshot", "{\"a\":1}");
        store.write("platform", "{\"loader\":\"neoforge\"}");
        InMemorySnapshotStore copy = store.toMemory();
        for (String name : List.of("snapshot", "platform")) {
            assertEquals(store.read(name), copy.read(name));
            assertEquals(store.savedAtMs(name), copy.savedAtMs(name));
        }
        assertEquals(9_000_000L, copy.savedAtMs("snapshot"));
    }
}
