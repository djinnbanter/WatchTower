package dev.mcstatus.watchtower.core.audit;

import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The rules every {@link AuditStore} adapter must keep. Each test runs once per adapter. */
class AuditStoreContractTest {

    record Adapter(String name, AuditStore store, Path auditPath) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static final List<Path> TEMP_DIRS = new ArrayList<>();

    private static final List<SqliteStoreFixture> FIXTURES = new ArrayList<>();

    private static final List<AuditStore> SQLITE_STORES = new ArrayList<>();

    @AfterAll
    static void deleteTempDirs() throws Exception {
        synchronized (FIXTURES) {
            for (AuditStore store : SQLITE_STORES) {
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
        Path dir = Files.createTempDirectory("audit-store-contract");
        synchronized (TEMP_DIRS) {
            TEMP_DIRS.add(dir);
        }
        Path auditPath = dir.resolve("audit-log.jsonl");
        Adapter json = new Adapter("json", new JsonAuditStore(auditPath), auditPath);
        Adapter memory = new Adapter("in-memory", new InMemoryAuditStore(), auditPath);
        SqliteStoreFixture fixture = SqliteStoreFixture.open(dir);
        AuditStore sqliteStore = SqliteAuditStore.open(fixture.writer());
        synchronized (FIXTURES) {
            FIXTURES.add(fixture);
            SQLITE_STORES.add(sqliteStore);
        }
        Adapter sqlite = new Adapter("sqlite", sqliteStore, auditPath);
        return Stream.of(json, memory, sqlite);
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void newestFirst(Adapter a) throws Exception {
        a.store().append(AuditEvent.of("settings_changed", "ella", "acc_1", AccountRole.OWNER,
                "tps_warn", "19.5 -> 18.5", "10.0.0.4", "ok"));
        a.store().append(AuditEvent.of("issue_acked", "marco", "acc_2", AccountRole.ADMIN,
                "DISK_LOW", null, "10.0.0.9", "ok"));

        List<AuditEvent> rows = a.store().recent(10);

        assertEquals(2, rows.size());
        assertEquals("issue_acked", rows.get(0).event());
        assertEquals("settings_changed", rows.get(1).event());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void capKeepsTheLast2000(Adapter a) throws Exception {
        for (int i = 0; i < AuditLog.MAX_ENTRIES + 1; i++) {
            a.store().append(AuditEvent.of("api_write", "ella", "acc_1", AccountRole.OWNER,
                    "POST /api/crashes/scan", "n=" + i, "10.0.0.4", "ok"));
        }

        assertEquals("n=" + AuditLog.MAX_ENTRIES, a.store().recent(1).get(0).detail());
        assertEquals(AuditLog.MAX_ENTRIES, a.store().recent(0).size());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void olderThan90DaysIsDropped(Adapter a) throws Exception {
        String staleAt = Instant.now().minus(91, ChronoUnit.DAYS).toString();
        a.store().append(new AuditEvent(staleAt, "login_ok", "ghost", null, null, null, null, null, "ok"));
        a.store().append(AuditEvent.of("login_ok", "ella", "acc_1", AccountRole.OWNER,
                null, null, "10.0.0.4", "ok"));

        List<AuditEvent> rows = a.store().recent(10);

        assertEquals(1, rows.size());
        assertEquals("ella", rows.get(0).actor());
    }

    @ParameterizedTest
    @MethodSource("adapters")
    void nullEventIsIgnored(Adapter a) {
        assertDoesNotThrow(() -> a.store().append(null));
        assertEquals(0, a.store().recent(10).size());
    }
}
