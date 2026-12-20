package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsChange;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.IssueAckState;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R15 T9 (ruling D23): a reload migration runs beside live writers. A state write that lands while the migration
 * saves ops must survive the migration's own state write.
 */
class RuleIdMigrationRaceTest {

    private static final String FILE = "crash-2026-10-20_12.00.00-server.txt";

    @TempDir
    Path dir;

    /** Runs {@code during} on another thread inside each save, and waits for it, so the interleave is forced. */
    private static OpsStore acksDuringSave(OpsStore inner, Runnable during, AtomicReference<Throwable> failed) {
        return new OpsStore() {
            @Override
            public JsonObject readDocument() throws IOException {
                return inner.readDocument();
            }

            @Override
            public JsonElement readSection(String section) throws IOException {
                return inner.readSection(section);
            }

            @Override
            public JsonObject save(OpsChange change) throws IOException {
                JsonObject out = inner.save(change);
                Thread t = new Thread(() -> {
                    try {
                        during.run();
                    } catch (Throwable e) {
                        failed.set(e);
                    }
                });
                t.start();
                try {
                    t.join(5_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                assertFalse(t.isAlive(), "the concurrent ack must not wait on the migration (no lock held over ops)");
                return out;
            }

            @Override
            public void flush() throws IOException {
                inner.flush();
            }

            @Override
            public void close() throws IOException {
                inner.close();
            }
        };
    }

    private static JsonObject seed() {
        return JsonParser.parseString("{\"acknowledged_crashes\":{\"" + FILE
                + "\":{\"ackedAt\":\"2026-10-20T13:00:00+00:00\",\"by\":\"wtadmin\",\"rule_id\":\"t9.old\"}}}")
                .getAsJsonObject();
    }

    @Test
    void concurrentAckDuringMigrationIsNotLost() throws Exception {
        Path statePath = dir.resolve("watchtower/state.json");
        Files.createDirectories(statePath.getParent());
        StateFile.write(statePath, seed());
        assertAckSurvives(statePath);
    }

    /** Same race with the state document in watchtower.db: the guard is the same state path lock. */
    @Test
    void concurrentAckDuringMigrationIsNotLostOnSqlite() throws Exception {
        Path statePath = dir.resolve("watchtower/state.json");
        Files.createDirectories(dir.resolve("db"));
        dev.mcstatus.watchtower.core.storage.SqliteStoreFixture fixture =
                dev.mcstatus.watchtower.core.storage.SqliteStoreFixture.open(dir.resolve("db"));
        try {
            StateStores.bind(statePath, dev.mcstatus.watchtower.core.report.SqliteStateStore.open(fixture.writer()));
            StateStores.at(statePath).write(seed());
            assertAckSurvives(statePath);
        } finally {
            StateStores.unbind(statePath);
            fixture.close();
        }
    }

    private void assertAckSurvives(Path statePath) throws Exception {
        StateStore state = StateStores.at(statePath);
        AtomicReference<Throwable> failed = new AtomicReference<>();
        OpsStore ops = acksDuringSave(new InMemoryOpsStore(), () -> {
            try {
                IssueAckState.acknowledgeIssue(statePath, "issue:race", Instant.parse("2026-11-12T10:00:00Z"), "racer");
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }, failed);

        // The callback the mod side passes (RulebookRuntime.migrateRuleIds): the state path lock, then read and write.
        RuleIdMigration.LockedStateUpdate locked = change -> {
            synchronized (dev.mcstatus.watchtower.core.util.WatchtowerPathLocks.lockFor(statePath)) {
                JsonObject doc = state.read();
                if (change.test(doc)) {
                    state.write(doc);
                }
            }
        };
        MigrationReport report = RuleIdMigration.apply(Map.of("t9.old", "t9.new"), state, null, ops, locked);

        assertEquals(null, failed.get());
        assertFalse(report.failed());
        JsonObject after = StateStores.at(statePath).read();
        assertTrue(after.has("acknowledged_issues") && after.getAsJsonObject("acknowledged_issues").has("issue:race"),
                "the ack written during the ops save survives: " + after);
        assertEquals("t9.new", after.getAsJsonObject("acknowledged_crashes").getAsJsonObject(FILE)
                .get("rule_id").getAsString());
        assertTrue(after.getAsJsonObject("rulebook_migrations").size() > 0, "the pair is marked done");
    }
}
