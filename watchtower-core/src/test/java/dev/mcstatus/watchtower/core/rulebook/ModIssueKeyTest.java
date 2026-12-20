package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.ModIssuePeekBuilder;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStoreTestAdapters;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.StateStoreTestAdapters;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import java.io.IOException;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** R44 task 6: a mod issue id is MOD-&lt;mod&gt; with no rank, and saved history follows the rename. */
class ModIssueKeyTest {

    record Engine(String name, StateStore state, OpsStore ops) {
        @Override
        public String toString() {
            return name;
        }
    }

    @AfterAll
    static void cleanUp() throws Exception {
        StateStoreTestAdapters.cleanUp();
        OpsStoreTestAdapters.cleanUp();
    }

    static Stream<Arguments> engines() throws Exception {
        List<StateStoreTestAdapters.Named> states = StateStoreTestAdapters.all();
        List<OpsStoreTestAdapters.Named> ops = OpsStoreTestAdapters.all();
        assertEquals(states.size(), ops.size());
        return Stream.iterate(0, i -> i + 1).limit(states.size())
                .map(i -> Arguments.of(new Engine(states.get(i).name(), states.get(i).store(), ops.get(i).store())));
    }

    private static JsonObject obj(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    void modIssueIdDropsRank() {
        LimitResolver limits = LimitResolver.bookOnly(RulebookService.builtin().current());
        JsonObject row = obj("{\"mod_id\":\"create\",\"total\":2,\"top_category\":\"logger_error\"}");
        assertEquals("MOD-create", ModIssuePeekBuilder.buildPeekEntry(row, 1, limits).get("id").getAsString());
        assertEquals("MOD-create", ModIssuePeekBuilder.buildPeekEntry(row, 7, limits).get("id").getAsString(),
                "the same mod keeps the same id whatever its rank in the list");
        assertEquals("MOD-create", ModIssuePeekBuilder.buildPeekEntry(row, limits).get("id").getAsString());
    }

    @ParameterizedTest
    @MethodSource("engines")
    void modAckCarried(Engine e) throws IOException {
        JsonObject state = new JsonObject();
        JsonObject acks = new JsonObject();
        acks.add("issue:MOD-create-3", obj("{\"ackedAt\":\"2026-11-02T10:00:00+00:00\",\"by\":\"wtadmin\"}"));
        acks.add("issue:MOD-lucky-block-1", obj("{\"ackedAt\":\"2026-11-02T10:00:00+00:00\",\"by\":\"wtadmin\"}"));
        acks.add("issue:TICK_LAG", obj("{\"ackedAt\":\"2026-11-02T10:00:00+00:00\",\"by\":\"wtadmin\"}"));
        state.add("acknowledged_issues", acks);
        JsonArray muted = new JsonArray();
        muted.add(obj("{\"id\":\"MOD-create-2\",\"at\":\"2026-11-02T10:00:00+00:00\",\"by\":\"a\"}"));
        state.add("suppressed_issues", muted);
        e.state().write(state);
        e.ops().save(save -> {
            JsonArray live = new JsonArray();
            live.add(obj("{\"id\":\"MOD-create-3\",\"key\":\"MOD-create-3\",\"status\":\"open\",\"window\":\"live\","
                    + "\"first_seen\":\"2026-11-01T00:00:00Z\"}"));
            live.add(obj("{\"id\":\"MOD-create-1\",\"key\":\"MOD-create-1\",\"status\":\"resolved\","
                    + "\"window\":\"live\",\"first_seen\":\"2026-10-20T00:00:00Z\"}"));
            live.add(obj("{\"id\":\"TICK_LAG\",\"key\":\"TICK_LAG\",\"status\":\"open\",\"window\":\"live\"}"));
            save.document().add("issues_live", live);
        });

        MigrationReport first = IssueKeyMigration.apply(e.state(), e.ops());
        assertFalse(first.failed());
        assertEquals(2, first.issueAcks());

        JsonObject acksAfter = e.state().read().getAsJsonObject("acknowledged_issues");
        assertTrue(acksAfter.has("issue:MOD-create"));
        assertTrue(acksAfter.has("issue:MOD-lucky-block"), "a dash inside the mod id is kept");
        assertTrue(acksAfter.has("issue:TICK_LAG"));
        assertFalse(acksAfter.has("issue:MOD-create-3"));
        assertEquals("MOD-create", e.state().read().getAsJsonArray("suppressed_issues").get(0)
                .getAsJsonObject().get("id").getAsString());
        JsonArray live = e.ops().readDocument().getAsJsonArray("issues_live");
        assertEquals(2, live.size(), "the two create rows of one window merged");
        assertEquals("2026-10-20T00:00:00Z", live.get(0).getAsJsonObject().get("first_seen").getAsString());
        assertEquals("MOD-create", live.get(0).getAsJsonObject().get("key").getAsString());

        // Once: a second boot changes nothing, even though MOD-create-style ids could now exist.
        MigrationReport second = IssueKeyMigration.apply(e.state(), e.ops());
        assertEquals(0, second.issueAcks());
        assertEquals(0, second.issuesLive());

        // watchtower.conf is not rewritten: the old ranked id there still mutes the new id.
        IssueSuppressionStore conf = IssueSuppressionStore.load(null, "MOD-create-3", "");
        assertTrue(conf.isSuppressed("MOD-create"));
        assertFalse(conf.isSuppressed("MOD-other"));
    }

    @ParameterizedTest
    @MethodSource("engines")
    void mixedStatesKeepTheStrongest(Engine e) throws IOException {
        e.state().write(new JsonObject());
        e.ops().save(save -> {
            JsonArray live = new JsonArray();
            live.add(obj("{\"id\":\"MOD-create-1\",\"key\":\"MOD-create-1\",\"status\":\"open\",\"window\":\"live\","
                    + "\"first_seen\":\"2026-10-01T00:00:00Z\"}"));
            live.add(obj("{\"id\":\"MOD-create-2\",\"key\":\"MOD-create-2\",\"status\":\"reviewed\",\"window\":\"live\","
                    + "\"first_seen\":\"2026-10-10T00:00:00Z\",\"reviewed_by\":\"wtadmin\"}"));
            live.add(obj("{\"id\":\"MOD-sable-1\",\"key\":\"MOD-sable-1\",\"status\":\"suppressed\",\"window\":\"live\","
                    + "\"first_seen\":\"2026-10-12T00:00:00Z\",\"suppressed_by\":\"user\"}"));
            live.add(obj("{\"id\":\"MOD-sable-2\",\"key\":\"MOD-sable-2\",\"status\":\"reviewed\",\"window\":\"live\","
                    + "\"first_seen\":\"2026-10-20T00:00:00Z\"}"));
            save.document().add("issues_live", live);
        });
        assertFalse(IssueKeyMigration.apply(e.state(), e.ops()).failed());
        JsonArray live = e.ops().readDocument().getAsJsonArray("issues_live");
        assertEquals(2, live.size());
        JsonObject create = byKey(live, "MOD-create");
        assertEquals("reviewed", create.get("status").getAsString(), "the open row must not win over the reviewed one");
        assertEquals("wtadmin", create.get("reviewed_by").getAsString());
        assertEquals("2026-10-01T00:00:00Z", create.get("first_seen").getAsString(), "earliest first_seen");
        JsonObject sable = byKey(live, "MOD-sable");
        assertEquals("suppressed", sable.get("status").getAsString(), "suppressed beats reviewed");
        assertEquals("user", sable.get("suppressed_by").getAsString());
        assertEquals("2026-10-12T00:00:00Z", sable.get("first_seen").getAsString());
    }

    private static JsonObject byKey(JsonArray live, String key) {
        for (var el : live) {
            if (key.equals(el.getAsJsonObject().get("key").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        throw new AssertionError("no row " + key);
    }

    /** A state store whose first write throws, to prove the carry finishes on the next boot. */
    private static final class FlakyState implements StateStore {
        private final StateStore inner;
        private boolean failNext = true;

        FlakyState(StateStore inner) {
            this.inner = inner;
        }

        @Override
        public JsonObject read() throws IOException {
            return inner.read();
        }

        @Override
        public void write(JsonObject state) throws IOException {
            if (failNext) {
                failNext = false;
                throw new IOException("disk full (test)");
            }
            inner.write(state);
        }

        @Override
        public void flush() throws IOException {
            inner.flush();
        }

        @Override
        public void close() throws IOException {
            inner.close();
        }
    }

    @ParameterizedTest
    @MethodSource("engines")
    void rerunAfterFailedStateWrite(Engine e) throws IOException {
        JsonObject state = new JsonObject();
        JsonObject acks = new JsonObject();
        acks.add("issue:MOD-create-1", obj("{\"ackedAt\":\"2026-11-02T10:00:00+00:00\",\"by\":\"a\"}"));
        acks.add("issue:MOD-create-2", obj("{\"ackedAt\":\"2026-11-03T10:00:00+00:00\",\"by\":\"b\"}"));
        state.add("acknowledged_issues", acks);
        e.state().write(state);
        e.ops().save(save -> {
            JsonArray live = new JsonArray();
            live.add(obj("{\"id\":\"MOD-create-1\",\"key\":\"MOD-create-1\",\"status\":\"open\",\"window\":\"live\"}"));
            live.add(obj("{\"id\":\"MOD-create-2\",\"key\":\"MOD-create-2\",\"status\":\"open\",\"window\":\"live\"}"));
            save.document().add("issues_live", live);
        });
        FlakyState flaky = new FlakyState(e.state());

        MigrationReport first = IssueKeyMigration.apply(flaky, e.ops());
        assertTrue(first.failed(), "the state write threw");
        assertFalse(e.state().read().has("rulebook_migrations"), "no marker after a failed write");
        assertTrue(e.state().read().getAsJsonObject("acknowledged_issues").has("issue:MOD-create-1"),
                "state is untouched");
        assertEquals(1, e.ops().readDocument().getAsJsonArray("issues_live").size(),
                "ops was already moved and merged");

        MigrationReport second = IssueKeyMigration.apply(flaky, e.ops());
        assertFalse(second.failed());
        JsonObject after = e.state().read();
        assertTrue(after.getAsJsonObject("rulebook_migrations").has(IssueKeyMigration.MARKER));
        JsonObject acksAfter = after.getAsJsonObject("acknowledged_issues");
        assertEquals(1, acksAfter.size(), "two acks became one");
        assertEquals("a", acksAfter.getAsJsonObject("issue:MOD-create").get("by").getAsString(), "earlier ack wins");
        assertEquals(1, e.ops().readDocument().getAsJsonArray("issues_live").size(), "no double count");

        assertEquals(0, IssueKeyMigration.apply(flaky, e.ops()).issueAcks(), "and it stays once");
    }
}
