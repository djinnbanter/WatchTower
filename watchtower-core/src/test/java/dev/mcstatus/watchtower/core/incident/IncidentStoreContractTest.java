package dev.mcstatus.watchtower.core.incident;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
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

/** The rules every {@link IncidentStore} adapter must keep. Each test runs once per adapter. */
class IncidentStoreContractTest {

    record Adapter(String name, IncidentStore store, Path incidentsDir) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static final List<Path> TEMP_DIRS = new ArrayList<>();

    private static final List<SqliteStoreFixture> FIXTURES = new ArrayList<>();

    private static final List<IncidentStore> SQLITE_STORES = new ArrayList<>();

    @AfterAll
    static void deleteTempDirs() throws Exception {
        synchronized (FIXTURES) {
            for (IncidentStore store : SQLITE_STORES) {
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
        Path dir = Files.createTempDirectory("incident-store-contract");
        synchronized (TEMP_DIRS) {
            TEMP_DIRS.add(dir);
        }
        Path incidentsDir = dir.resolve("incidents");
        Adapter json = new Adapter("json", new JsonIncidentStore(incidentsDir), incidentsDir);
        Adapter memory = new Adapter("in-memory", new InMemoryIncidentStore(), incidentsDir);
        SqliteStoreFixture fixture = SqliteStoreFixture.open(dir);
        IncidentStore sqliteStore = SqliteIncidentStore.open(fixture.writer());
        synchronized (FIXTURES) {
            FIXTURES.add(fixture);
            SQLITE_STORES.add(sqliteStore);
        }
        Adapter sqlite = new Adapter("sqlite", sqliteStore, incidentsDir);
        return Stream.of(json, memory, sqlite);
    }

    private static JsonObject incident(String id, String pinnedAt) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("pinned_at", pinnedAt);
        o.addProperty("source", "lag_spike");
        o.addProperty("severity", "warn");
        return o;
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void listSummariesNonPositiveLimitIsEmpty(Adapter a) throws IOException {
        a.store().write(incident("inc-a", "2026-10-15T10:00:00+01:00"), 10);
        a.store().write(incident("inc-b", "2026-10-15T11:00:00+01:00"), 10);
        assertEquals(List.of(), a.store().listSummaries(0));
        assertEquals(List.of(), a.store().listSummaries(-1));
        assertEquals(2, a.store().listSummaries(10).size());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void roundTrip(Adapter a) throws IOException {
        JsonObject doc = incident("inc-a", "2026-10-15T10:00:00+01:00");
        a.store().write(doc, 100);
        assertEquals(doc, a.store().load("inc-a"));
        List<JsonObject> summaries = a.store().listSummaries(10);
        assertEquals(1, summaries.size());
        assertEquals("inc-a", summaries.get(0).get("id").getAsString());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void unknownIdIsNull(Adapter a) throws IOException {
        assertNull(a.store().load("missing"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void blankIdIsNull(Adapter a) throws IOException {
        assertNull(a.store().load(""));
        assertNull(a.store().load("   "));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void listIsNewestWriteFirstNotIdOrder(Adapter a) throws IOException {
        Assumptions.assumeTrue(!"json".equals(a.name()));

        a.store().write(incident("b", "2026-10-15T10:00:01+01:00"), 100);
        a.store().write(incident("a", "2026-10-15T10:00:02+01:00"), 100);

        List<JsonObject> listed = a.store().listSummaries(10);
        assertEquals("a", listed.get(0).get("id").getAsString());

        a.store().trim(1);
        listed = a.store().listSummaries(10);
        assertEquals(1, listed.size());
        assertEquals("a", listed.get(0).get("id").getAsString());
        assertNull(a.store().load("b"));
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void nonPositiveMaxDoesNotTrim(Adapter a) throws IOException {
        a.store().write(incident("b", "2026-10-15T10:00:01+01:00"), 100);
        a.store().write(incident("a", "2026-10-15T10:00:02+01:00"), 100);

        a.store().trim(0);
        assertEquals(2, a.store().listSummaries(10).size());

        a.store().trim(-1);
        assertEquals(2, a.store().listSummaries(10).size());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void loadStripsTheId(Adapter a) throws IOException {
        a.store().write(incident("inc-a", "2026-10-15T10:00:00+01:00"), 100);
        assertNull(a.store().load("inc-a/x"));
    }
}
