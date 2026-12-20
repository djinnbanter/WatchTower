package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rules every {@link SnapshotStore} adapter must keep. Each test runs once per adapter. */
class SnapshotStoreContractTest {

    record Adapter(String name, SnapshotStore store, Path watchtowerDir) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static final List<Path> TEMP_DIRS = new ArrayList<>();

    private static final List<SqliteStoreFixture> FIXTURES = new ArrayList<>();

    private static final List<SnapshotStore> SQLITE_STORES = new ArrayList<>();

    @AfterAll
    static void deleteTempDirs() throws Exception {
        synchronized (FIXTURES) {
            for (SnapshotStore store : SQLITE_STORES) {
                store.close();
            }
            SQLITE_STORES.clear();
            for (SqliteStoreFixture fixture : FIXTURES) {
                fixture.close();
            }
            FIXTURES.clear();
        }
        synchronized (TEMP_DIRS) {
            for (Path dir : TEMP_DIRS) {
                if (!Files.exists(dir)) {
                    continue;
                }
                try (Stream<Path> walk = Files.walk(dir)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // Best effort on Windows.
                        }
                    });
                } catch (IOException ignored) {
                    // Best effort.
                }
            }
            TEMP_DIRS.clear();
        }
    }

    static Stream<Adapter> adapters() throws Exception {
        Path dir = Files.createTempDirectory("snapshot-store-contract");
        synchronized (TEMP_DIRS) {
            TEMP_DIRS.add(dir);
        }
        Adapter json = new Adapter("json", new JsonSnapshotStore(dir), dir);
        Adapter memory = new Adapter("in-memory", new InMemorySnapshotStore(), dir);
        SqliteStoreFixture fixture = SqliteStoreFixture.open(dir);
        SnapshotStore sqliteStore = SqliteSnapshotStore.open(fixture.writer());
        synchronized (FIXTURES) {
            FIXTURES.add(fixture);
            SQLITE_STORES.add(sqliteStore);
        }
        Adapter sqlite = new Adapter("sqlite", sqliteStore, dir);
        return Stream.of(json, memory, sqlite);
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void savedAtMsAbsentIsMinusOne(Adapter a) throws IOException {
        assertEquals(-1L, a.store().savedAtMs("snapshot"));
        assertEquals(-1L, a.store().savedAtMs("platform"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void savedAtMsMovesOnWrite(Adapter a) throws Exception {
        long before = System.currentTimeMillis();
        a.store().write("snapshot", "{\"a\":1}\n");
        long first = a.store().savedAtMs("snapshot");
        assertTrue(first >= before - 2_000L && first <= System.currentTimeMillis() + 2_000L);
        assertEquals(-1L, a.store().savedAtMs("platform"));
        long deadline = System.currentTimeMillis() + 2_000L;
        boolean moved = false;
        while (!moved && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
            a.store().write("snapshot", "{\"a\":2}\n");
            moved = a.store().savedAtMs("snapshot") > first;
        }
        assertTrue(moved, "savedAtMs never moved past " + first);
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void savedAtMsThirdNameThrows(Adapter a) {
        assertThrows(IllegalArgumentException.class, () -> a.store().savedAtMs("other"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void textRoundTrips(Adapter a) throws IOException {
        String snapshotText = "{\"source\":\"watchtower\"}\n";
        String platformText = "{\"loader\":\"neoforge\"}\n";
        a.store().write("snapshot", snapshotText);
        a.store().write("platform", platformText);
        assertEquals(snapshotText, a.store().read("snapshot"));
        assertEquals(platformText, a.store().read("platform"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void missingNameReadsNull(Adapter a) throws IOException {
        assertNull(a.store().read("snapshot"));
        assertNull(a.store().read("platform"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void thirdNameThrowsAndWritesNothing(Adapter a) throws IOException {
        assertThrows(IllegalArgumentException.class, () -> a.store().write("other", "x"));
        if ("json".equals(a.name())) {
            Path other = a.watchtowerDir().resolve("other.json");
            assertEquals(false, Files.exists(other));
        }
    }
}
