package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStoreTestAdapters;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeyMoves;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeys;
import dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle;
import dev.mcstatus.watchtower.core.ops.issues.Pass;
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

/**
 * R44 task 6: a join-clinic row is one per kind and mod set, the players live on the row, the old per-player rows
 * close as superseded, and saved acknowledgements and mutes follow to the new key.
 */
class JoinClinicKeyTest {

    private static final String T0 = "2026-11-08T12:00:00Z";
    private static final String KIND = "missing_mod";
    private static final String OLD_ALICE = "JOIN_SYNC:missing_mod|Alice|create,jei";
    private static final String OLD_BOB = "JOIN_SYNC:missing_mod|Bob|create,jei";
    private static final String OLD_OTHER = "JOIN_SYNC:missing_mod|Cleo|sodium";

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

    private static JsonObject entry(String player, String time, String... mods) {
        JsonObject e = new JsonObject();
        e.addProperty("key", KIND + "|" + player + "|" + String.join(",", mods));
        e.addProperty("kind", KIND);
        e.addProperty("player", player);
        e.addProperty("time", time);
        JsonArray missing = new JsonArray();
        for (String m : mods) {
            JsonObject o = new JsonObject();
            o.addProperty("mod_id", m);
            missing.add(o);
        }
        e.add("missing", missing);
        e.add("extra", new JsonArray());
        e.add("wrong_version", new JsonArray());
        return e;
    }

    /** The join rows the built-in rules raise (the old Java raiser is gone). */
    private static List<IssuesLiveRecord> joinRows(JsonObject cache) {
        return dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise(cache).stream()
                .filter(r -> r.ruleId().startsWith("issue.join.")).toList();
    }

    /** The row key a rule gives the group an old {@code JOIN_SYNC:<kind>|<hash>} key stands for. */
    private static String ruleKey(String oldKey) {
        return dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves.live(oldKey).orElseThrow().key();
    }

    private static JsonObject cacheOf(JsonObject... entries) {
        JsonArray arr = new JsonArray();
        for (JsonObject e : entries) {
            arr.add(e);
        }
        JsonObject block = new JsonObject();
        block.add("entries", arr);
        JsonObject cache = new JsonObject();
        cache.add("join_clinic", block);
        return cache;
    }

    @Test
    void samePlayersOneRow() {
        // Newest first, as the analyzer lists them: Cleo hit a different mod set.
        JsonObject cache = cacheOf(
                entry("Alice", "2026-11-08T11:50:00Z", "create", "jei"),
                entry("Cleo", "2026-11-08T11:40:00Z", "sodium"),
                entry("Bob", "2026-11-08T11:30:00Z", "jei", "create"));
        List<IssuesLiveRecord> rows = joinRows(cache);
        assertEquals(2, rows.size(), "one row per mod set, not per player");

        IssuesLiveRecord pack = rows.get(0);
        String expected = IssueKeyMoves.joinKey(KIND, List.of("create", "jei"));
        assertEquals(ruleKey(expected), pack.key(), "the rule row sits on the moved key");
        assertEquals(expected, pack.legacyKey(), "and keeps the old key for a conf mute");
        assertTrue(expected.matches("JOIN_SYNC:missing_mod\\|[0-9a-f]{12}"), expected);
        assertEquals(List.of("Alice", "Bob"), pack.players(), "newest first");
        assertEquals(ruleKey(IssueKeyMoves.joinKey(KIND, List.of("sodium"))), rows.get(1).key());
        assertEquals(List.of("Cleo"), rows.get(1).players());

        // The key does not depend on the order or the case of the mod ids.
        assertEquals(expected, IssueKeyMoves.joinKey(KIND, List.of("JEI", "Create")));
        assertFalse(expected.equals(IssueKeyMoves.joinKey("wrong_version", List.of("create", "jei"))));
        // The players survive a round trip through the stored row.
        assertEquals(List.of("Alice", "Bob"), IssuesLiveRecord.fromJson(pack.toJson()).players());
    }

    @Test
    void playersCappedAtTwenty() {
        JsonObject[] many = new JsonObject[25];
        for (int i = 0; i < many.length; i++) {
            many[i] = entry("P" + i, "2026-11-08T11:00:00Z", "create");
        }
        List<IssuesLiveRecord> rows = joinRows(cacheOf(many));
        assertEquals(1, rows.size());
        assertEquals(IssueKeyMoves.PLAYER_CAP, rows.get(0).players().size());
        assertEquals("P0", rows.get(0).players().get(0));
        assertTrue(rows.get(0).message().contains("and 24 others"),
                "the count is the real total, not the capped list: " + rows.get(0).message());
    }

    @Test
    void oldRowsSuperseded() {
        IssuesLiveRecord alice = oldRow(OLD_ALICE);
        IssuesLiveRecord bob = oldRow(OLD_BOB);
        IssuesLiveRecord cleo = oldRow(OLD_OTHER);
        JsonObject cache = cacheOf(
                entry("Alice", "2026-11-08T11:50:00Z", "create", "jei"),
                entry("Bob", "2026-11-08T11:30:00Z", "create", "jei"));
        List<IssuesLiveRecord> detected = joinRows(cache);
        assertEquals(1, detected.size());
        String newKey = detected.get(0).key();

        IssueLifecycle life = new IssueLifecycle(LimitResolver.bookOnly(RulebookService.builtin().current()));
        JsonObject ops = new JsonObject();
        ops.add("join_clinic", new JsonObject());
        List<IssuesLiveRecord> out = life.apply(List.of(alice, bob, cleo),
                Pass.builder(IssueKeys.LIVE, IssueKeys.LIVE, T0).ops(ops).detected(detected).build());

        for (String old : List.of(OLD_ALICE, OLD_BOB)) {
            IssuesLiveRecord r = find(out, old);
            assertEquals(IssuesLiveSchema.STATUS_RESOLVED, r.status(), old);
            assertEquals(IssueLifecycle.REASON_SUPERSEDED, r.resolvedReason(), old);
            assertEquals(newKey, r.supersededBy(), old);
        }
        assertEquals(IssuesLiveSchema.STATUS_OPEN, find(out, newKey).status());
        assertEquals(List.of("Alice", "Bob"), find(out, newKey).players());
        // A different mod set is not touched by this pass's detection.
        assertEquals(IssuesLiveSchema.STATUS_OPEN, find(out, OLD_OTHER).status());
    }

    @ParameterizedTest
    @MethodSource("engines")
    void muteCarriedToNewKey(Engine e) throws IOException {
        String newKey = IssueKeyMoves.joinKey(KIND, List.of("create", "jei"));
        String otherKey = IssueKeyMoves.joinKey(KIND, List.of("sodium"));
        JsonObject state = new JsonObject();
        JsonObject acks = new JsonObject();
        acks.add("issue:" + OLD_ALICE, obj("{\"ackedAt\":\"2026-11-02T10:00:00+00:00\",\"by\":\"early\"}"));
        acks.add("issue:" + OLD_BOB, obj("{\"ackedAt\":\"2026-11-05T10:00:00+00:00\",\"by\":\"late\"}"));
        state.add("acknowledged_issues", acks);
        JsonArray muted = new JsonArray();
        muted.add(obj("{\"id\":\"" + OLD_ALICE + "\",\"at\":\"2026-11-02T10:00:00+00:00\",\"by\":\"a\"}"));
        muted.add(obj("{\"id\":\"" + OLD_BOB + "\",\"at\":\"2026-11-03T10:00:00+00:00\",\"by\":\"b\"}"));
        muted.add(obj("{\"id\":\"" + OLD_OTHER + "\",\"at\":\"2026-11-03T10:00:00+00:00\",\"by\":\"b\"}"));
        state.add("suppressed_issues", muted);
        e.state().write(state);
        e.ops().save(save -> {
            JsonArray live = new JsonArray();
            live.add(obj("{\"id\":\"" + OLD_ALICE + "\",\"key\":\"" + OLD_ALICE + "\",\"status\":\"reviewed\","
                    + "\"window\":\"live\",\"first_seen\":\"2026-11-02T00:00:00Z\"}"));
            live.add(obj("{\"id\":\"" + OLD_BOB + "\",\"key\":\"" + OLD_BOB + "\",\"status\":\"suppressed\","
                    + "\"window\":\"live\",\"first_seen\":\"2026-11-01T00:00:00Z\"}"));
            save.document().add("issues_live", live);
        });

        MigrationReport first = IssueKeyMigration.apply(e.state(), e.ops());
        assertFalse(first.failed());

        JsonObject after = e.state().read();
        JsonObject acksAfter = after.getAsJsonObject("acknowledged_issues");
        assertEquals(1, acksAfter.size(), "two old acknowledgements became one");
        assertEquals("early", acksAfter.getAsJsonObject("issue:" + newKey).get("by").getAsString());
        JsonArray mutedAfter = after.getAsJsonArray("suppressed_issues");
        assertEquals(2, mutedAfter.size());
        assertEquals(newKey, mutedAfter.get(0).getAsJsonObject().get("id").getAsString());
        assertEquals(otherKey, mutedAfter.get(1).getAsJsonObject().get("id").getAsString());
        JsonArray live = e.ops().readDocument().getAsJsonArray("issues_live");
        assertEquals(1, live.size(), "reviewed and muted old rows merged onto the new key");
        assertEquals(newKey, live.get(0).getAsJsonObject().get("key").getAsString());
        assertEquals("2026-11-01T00:00:00Z", live.get(0).getAsJsonObject().get("first_seen").getAsString());

        // The marker keeps it to one run.
        assertTrue(after.getAsJsonObject("rulebook_migrations").has(IssueKeyMigration.MARKER));
        MigrationReport second = IssueKeyMigration.apply(e.state(), e.ops());
        assertEquals(0, second.issueAcks());
        assertEquals(0, second.stateSuppressions());
        assertEquals(0, second.issuesLive());
        assertTrue(second.pairsApplied().isEmpty());

        // watchtower.conf is never rewritten: old per-player ids there still mute the grouped key. Many old ids
        // map to one new key. (The conf list is comma separated, so only one-mod ids can be written there.)
        IssueSuppressionStore conf = IssueSuppressionStore.load(null,
                "JOIN_SYNC:missing_mod|Zed|sodium,JOIN_SYNC:missing_mod|Yan|sodium", "");
        assertTrue(conf.isSuppressed(otherKey));
        assertFalse(conf.isSuppressed(newKey));
        assertFalse(conf.isSuppressed(IssueKeyMoves.joinKey(KIND, List.of("other"))));
    }

    private static IssuesLiveRecord oldRow(String key) {
        return IssuesLiveRecord.builder().id(key).key(key).severity("warning").message("old " + key)
                .status(IssuesLiveSchema.STATUS_OPEN).window(IssueKeys.LIVE)
                .firstSeen("2026-11-07T00:00:00Z").lastSeen("2026-11-08T11:00:00Z").build();
    }

    private static IssuesLiveRecord find(List<IssuesLiveRecord> rows, String key) {
        return rows.stream().filter(r -> r.normalizedKey().equalsIgnoreCase(key)).findFirst().orElseThrow();
    }
}
