package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.OpsChange;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStoreTestAdapters;
import dev.mcstatus.watchtower.core.report.CrashReviewState;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.StateStoreTestAdapters;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Saved history follows a rule rename. Every migration test runs on the json, in-memory and sqlite stores. */
class RuleIdMigrationTest {

    private static final String CRASH_FILE = "crash-2026-10-20_12.00.00-server.txt";
    private static final String OLD_CRASH = "create-contraption-npe";
    private static final String NEW_CRASH = "crash.create.contraption-null-axis";

    /** One engine: a state store and an ops store of the same kind. */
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

    private static Rulebook realMergedBook() {
        return RulebookSources.merge(RulebookService.builtin().current(), null, Switches.none());
    }

    private static IssueSuppressionStore noConf() {
        return IssueSuppressionStore.load(null, "", "");
    }

    // ------------------------------------------------------------ named test

    @ParameterizedTest
    @MethodSource("engines")
    void crashReviewFollowsReplaces(Engine e) throws IOException {
        JsonObject state = new JsonObject();
        JsonObject acks = new JsonObject();
        acks.add(CRASH_FILE, obj("{\"ackedAt\":\"2026-10-20T13:00:00+00:00\",\"by\":\"wtadmin\",\"rule_id\":\""
                + OLD_CRASH + "\"}"));
        state.add("acknowledged_crashes", acks);
        JsonObject groups = new JsonObject();
        groups.add(OLD_CRASH + "|create|NullPointerException|",
                obj("{\"ackedAt\":\"2026-10-20T13:00:00+00:00\",\"by\":\"wtadmin\",\"member_count\":2}"));
        state.add("acknowledged_groups", groups);
        e.state().write(state);

        Map<String, String> map = RuleIdMigration.fromReplaces(realMergedBook());
        assertEquals(NEW_CRASH, map.get(OLD_CRASH), "the real built-in rule must declare replaces");

        MigrationReport first = RuleIdMigration.apply(map, e.state(), noConf(), e.ops());
        assertEquals(1, first.crashReviews());
        assertEquals(1, first.crashGroups());
        assertTrue(first.pairsApplied().contains(OLD_CRASH + "->" + NEW_CRASH));

        JsonObject after = e.state().read();
        JsonObject acksAfter = after.getAsJsonObject("acknowledged_crashes");
        assertEquals(NEW_CRASH, acksAfter.getAsJsonObject(CRASH_FILE).get("rule_id").getAsString());
        assertEquals("wtadmin", acksAfter.getAsJsonObject(CRASH_FILE).get("by").getAsString());
        JsonObject groupsAfter = after.getAsJsonObject("acknowledged_groups");
        assertTrue(groupsAfter.has(NEW_CRASH + "|create|NullPointerException|"));
        assertFalse(groupsAfter.has(OLD_CRASH + "|create|NullPointerException|"));
        assertEquals(2, groupsAfter.getAsJsonObject(NEW_CRASH + "|create|NullPointerException|")
                .get("member_count").getAsInt());
        assertTrue(CrashReviewState.isCrashAcked(acksAfter, CRASH_FILE));
        assertNotNull(after.getAsJsonObject("rulebook_migrations").get(OLD_CRASH + "->" + NEW_CRASH));

        MigrationReport second = RuleIdMigration.apply(map, e.state(), noConf(), e.ops());
        assertEquals(0, second.crashReviews());
        assertEquals(0, second.crashGroups());
        assertEquals(0, second.issueAcks());
        assertEquals(0, second.stateSuppressions());
        assertEquals(0, second.issuesLive());
        assertTrue(second.pairsApplied().isEmpty());
    }

    // ------------------------------------------------------------ other places

    @ParameterizedTest
    @MethodSource("engines")
    void prefixedAndCasedIdsMigrate(Engine e) throws IOException {
        JsonObject state = new JsonObject();
        JsonObject acks = new JsonObject();
        acks.add("issue:OLD.ID", obj("{\"ackedAt\":\"2026-10-20T13:00:00+00:00\",\"by\":\"a\"}"));
        state.add("acknowledged_issues", acks);
        JsonArray sup = new JsonArray();
        sup.add(obj("{\"id\":\"old.id\",\"at\":\"2026-10-20T13:00:00+00:00\",\"by\":\"a\"}"));
        state.add("suppressed_issues", sup);
        e.state().write(state);

        MigrationReport r = RuleIdMigration.apply(Map.of("old.id", "issue.x.y"), e.state(), noConf(), e.ops());
        assertEquals(1, r.issueAcks());
        assertEquals(1, r.stateSuppressions());
        JsonObject after = e.state().read();
        assertTrue(after.getAsJsonObject("acknowledged_issues").has("issue:issue.x.y"));
        assertFalse(after.getAsJsonObject("acknowledged_issues").has("issue:OLD.ID"));
        assertEquals("issue.x.y",
                after.getAsJsonArray("suppressed_issues").get(0).getAsJsonObject().get("id").getAsString());
    }

    @ParameterizedTest
    @MethodSource("engines")
    void issuesLiveHistoryMoves(Engine e) throws IOException {
        e.ops().save(save -> {
            JsonArray live = new JsonArray();
            live.add(obj("{\"id\":\"OLD.ID\",\"key\":\"OLD.ID\",\"severity\":\"warn\",\"status\":\"open\","
                    + "\"first_seen\":\"2026-10-01T00:00:00Z\",\"last_seen\":\"2026-10-20T00:00:00Z\"}"));
            save.document().add("issues_live", live);
        });
        MigrationReport r = RuleIdMigration.apply(Map.of("old.id", "issue.x.y"), e.state(), noConf(), e.ops());
        assertEquals(1, r.issuesLive());
        JsonArray live = e.ops().readDocument().getAsJsonArray("issues_live");
        assertEquals(1, live.size());
        JsonObject rec = live.get(0).getAsJsonObject();
        assertEquals("issue.x.y", rec.get("key").getAsString());
        assertEquals("issue.x.y", rec.get("id").getAsString());
        assertEquals("2026-10-01T00:00:00Z", rec.get("first_seen").getAsString());
        assertEquals("2026-10-20T00:00:00Z", rec.get("last_seen").getAsString());
    }

    @ParameterizedTest
    @MethodSource("engines")
    void renamedWindowedRowDoesNotMergeWithWindowlessRow(Engine e) throws IOException {
        e.ops().save(save -> {
            JsonArray live = new JsonArray();
            live.add(obj("{\"id\":\"OLD.ID\",\"key\":\"OLD.ID\",\"status\":\"open\",\"window\":\"live\"}"));
            live.add(obj("{\"id\":\"issue.x.y\",\"key\":\"issue.x.y\",\"status\":\"open\"}"));
            save.document().add("issues_live", live);
        });
        RuleIdMigration.apply(Map.of("old.id", "issue.x.y"), e.state(), noConf(), e.ops());
        assertEquals(2, e.ops().readDocument().getAsJsonArray("issues_live").size());
    }

    @ParameterizedTest
    @MethodSource("engines")
    void renamedWindowedRowMergesWithSameWindow(Engine e) throws IOException {
        e.ops().save(save -> {
            JsonArray live = new JsonArray();
            live.add(obj("{\"id\":\"OLD.ID\",\"key\":\"OLD.ID\",\"status\":\"open\",\"window\":\"live\"}"));
            live.add(obj("{\"id\":\"issue.x.y\",\"key\":\"issue.x.y\",\"status\":\"open\",\"window\":\"live\"}"));
            save.document().add("issues_live", live);
        });
        RuleIdMigration.apply(Map.of("old.id", "issue.x.y"), e.state(), noConf(), e.ops());
        assertEquals(1, e.ops().readDocument().getAsJsonArray("issues_live").size());
    }

    @ParameterizedTest
    @MethodSource("engines")
    void ackClashKeepsEarlier(Engine e) throws IOException {
        JsonObject state = new JsonObject();
        JsonObject acks = new JsonObject();
        acks.add("issue:old.id", obj("{\"ackedAt\":\"2026-10-01T10:00:00+00:00\",\"by\":\"early\"}"));
        acks.add("issue:issue.x.y", obj("{\"ackedAt\":\"2026-10-05T10:00:00+00:00\",\"by\":\"late\"}"));
        state.add("acknowledged_issues", acks);
        e.state().write(state);

        RuleIdMigration.apply(Map.of("old.id", "issue.x.y"), e.state(), noConf(), e.ops());
        JsonObject after = e.state().read().getAsJsonObject("acknowledged_issues");
        assertEquals(1, after.size());
        assertEquals("2026-10-01T10:00:00+00:00",
                after.getAsJsonObject("issue:issue.x.y").get("ackedAt").getAsString());
    }

    @ParameterizedTest
    @MethodSource("engines")
    void confIsNeverRewritten(Engine e) throws IOException {
        Path conf = Files.createTempFile("watchtower", ".conf");
        try {
            Files.writeString(conf, "issue_suppressions=old.id,other\n");
            byte[] before = Files.readAllBytes(conf);
            IssueSuppressionStore sup = IssueSuppressionStore.load(null, "old.id,other", "");
            MigrationReport r = RuleIdMigration.apply(Map.of("old.id", "issue.x.y"), e.state(), sup, e.ops());
            assertEquals(List.of("old.id"), r.confEntriesNamingOldIds());
            assertArrayEquals(before, Files.readAllBytes(conf));
        } finally {
            Files.deleteIfExists(conf);
        }
    }

    /** Counts writes so a test can prove none happened. */
    private static final class CountingState implements StateStore {
        final StateStore inner;
        int writes;

        CountingState(StateStore inner) {
            this.inner = inner;
        }

        @Override public JsonObject read() throws IOException { return inner.read(); }

        @Override public void write(JsonObject state) throws IOException {
            writes++;
            inner.write(state);
        }

        @Override public void flush() throws IOException { inner.flush(); }

        @Override public void close() throws IOException { inner.close(); }
    }

    private static final class CountingOps implements OpsStore {
        final OpsStore inner;
        int saves;

        CountingOps(OpsStore inner) {
            this.inner = inner;
        }

        @Override public JsonObject readDocument() throws IOException { return inner.readDocument(); }

        @Override public JsonElement readSection(String s) throws IOException { return inner.readSection(s); }

        @Override public JsonObject save(OpsChange c) throws IOException {
            saves++;
            return inner.save(c);
        }

        @Override public void flush() throws IOException { inner.flush(); }

        @Override public void close() throws IOException { inner.close(); }
    }

    @ParameterizedTest
    @MethodSource("engines")
    void failedApplyIsMarkedFailedAndNoOpIsNot(Engine e) throws IOException {
        JsonObject state = new JsonObject();
        state.add("acknowledged_issues", obj("{\"issue:OLD.ID\":{\"ackedAt\":\"2026-10-20T13:00:00+00:00\"}}"));
        e.state().write(state);
        StateStore broken = new StateStore() {
            @Override public JsonObject read() throws IOException { return e.state().read(); }
            @Override public void write(JsonObject s) throws IOException { throw new IOException("disk full"); }
            @Override public void flush() throws IOException { }
            @Override public void close() throws IOException { }
        };
        MigrationReport failed = RuleIdMigration.apply(Map.of("old.id", "issue.x.y"), broken, noConf(), e.ops());
        assertTrue(failed.failed());
        MigrationReport noOp = RuleIdMigration.apply(Map.of(), e.state(), noConf(), e.ops());
        assertFalse(noOp.failed());
    }

    @ParameterizedTest
    @MethodSource("engines")
    void emptyMapWritesNothing(Engine e) throws IOException {
        JsonObject state = new JsonObject();
        state.add("acknowledged_issues", obj("{\"issue:A\":{\"ackedAt\":\"2026-10-01T10:00:00+00:00\"}}"));
        e.state().write(state);
        JsonObject stateBefore = e.state().read();
        JsonObject opsBefore = e.ops().readDocument();

        CountingState cs = new CountingState(e.state());
        CountingOps co = new CountingOps(e.ops());
        MigrationReport r = RuleIdMigration.apply(Map.of(), cs, noConf(), co);
        assertEquals(0, cs.writes);
        assertEquals(0, co.saves);
        assertEquals(stateBefore, e.state().read());
        assertEquals(opsBefore, e.ops().readDocument());
        assertTrue(r.pairsApplied().isEmpty());
    }

    @ParameterizedTest
    @MethodSource("engines")
    void nothingToRewriteWritesNothing(Engine e) throws IOException {
        JsonObject stateBefore = e.state().read();
        CountingState cs = new CountingState(e.state());
        MigrationReport r = RuleIdMigration.apply(Map.of("old.id", "issue.x.y"), cs, noConf(), e.ops());
        assertEquals(0, cs.writes);
        assertEquals(stateBefore, e.state().read());
        assertTrue(r.pairsApplied().isEmpty());
    }

    @ParameterizedTest
    @MethodSource("engines")
    void groupKeyRewritesFirstSegmentOnly(Engine e) throws IOException {
        JsonObject state = new JsonObject();
        JsonObject groups = new JsonObject();
        groups.add("other|old.id|x|", obj("{\"by\":\"a\"}"));
        groups.add("old.id", obj("{\"by\":\"b\"}"));
        state.add("acknowledged_groups", groups);
        e.state().write(state);
        MigrationReport r = RuleIdMigration.apply(Map.of("old.id", "issue.x.y"), e.state(), noConf(), e.ops());
        assertEquals(1, r.crashGroups());
        JsonObject after = e.state().read().getAsJsonObject("acknowledged_groups");
        assertTrue(after.has("other|old.id|x|"));
        assertTrue(after.has("issue.x.y"));
        assertFalse(after.has("old.id"));
    }

    // ------------------------------------------------------------ id-map.tsv

    private static Path repoFile(String rel) {
        Path p = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6 && p != null; i++, p = p.getParent()) {
            Path c = p.resolve(rel);
            if (Files.isRegularFile(c)) {
                return c;
            }
        }
        throw new IllegalStateException("not found: " + rel);
    }

    @Test
    void idMapParses() throws IOException {
        Map<String, String> map;
        try (InputStream in = Files.newInputStream(repoFile("rulebook/id-map.tsv"))) {
            map = RuleIdMigration.readIdMap(in);
        }
        assertEquals(NEW_CRASH, map.get(OLD_CRASH));
        assertEquals("crash.mod.runtime", map.get("mod_runtime"));
        assertFalse(map.isEmpty());
        for (Map.Entry<String, String> row : map.entrySet()) {
            assertTrue(RulebookSchema.isValidRuleId(row.getValue()), row.getKey() + " -> " + row.getValue());
        }
    }

    // ------------------------------------------------------------ a live rule is never renamed

    /** pregen and fired are both live built-in rules, so a reviewed plain watchdog group keeps its key. */
    @ParameterizedTest
    @MethodSource("engines")
    void aReviewedWatchdogGroupKeepsItsKey(Engine e) throws IOException {
        JsonObject state = new JsonObject();
        JsonObject acks = new JsonObject();
        acks.add(CRASH_FILE, obj("{\"ackedAt\":\"2026-11-08T13:00:00+00:00\",\"by\":\"wtadmin\",\"rule_id\":\"crash.watchdog.fired\"}"));
        state.add("acknowledged_crashes", acks);
        JsonObject groups = new JsonObject();
        groups.add("crash.watchdog.fired|minecraft|ServerHangWatchdog|",
                obj("{\"ackedAt\":\"2026-11-08T13:00:00+00:00\",\"by\":\"wtadmin\",\"member_count\":1}"));
        state.add("acknowledged_groups", groups);
        e.state().write(state);

        Map<String, String> map = RuleIdMigration.fromReplaces(realMergedBook());
        assertFalse(map.containsKey("crash.watchdog.fired"), "crash.watchdog.fired is a live rule: " + map);
        RuleIdMigration.apply(map, e.state(), noConf(), e.ops());

        JsonObject after = e.state().read();
        assertTrue(after.getAsJsonObject("acknowledged_groups").has("crash.watchdog.fired|minecraft|ServerHangWatchdog|"));
        assertEquals("crash.watchdog.fired", after.getAsJsonObject("acknowledged_crashes").getAsJsonObject(CRASH_FILE)
                .get("rule_id").getAsString());
    }

    /** A replaces line that names a rule still in the book is not a rename, so it moves nothing. */
    @Test
    void anOldIdThatIsStillARuleIsNotMapped(@org.junit.jupiter.api.io.TempDir Path dir) throws IOException {
        writeRule(dir, "issue/example/old.yaml", "issue.example.old", "");
        writeRule(dir, "issue/example/new.yaml", "issue.example.new", "replaces: issue.example.old\n");
        writeRule(dir, "issue/example/renamed.yaml", "issue.example.renamed", "replaces: issue.example.gone\n");
        LoadResult r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        Rulebook book = new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead());
        assertEquals(Map.of("issue.example.gone", "issue.example.renamed"), RuleIdMigration.fromReplaces(book));
    }

    private static void writeRule(Path dir, String file, String id, String extra) throws IOException {
        Path p = dir.resolve("rules").resolve(file);
        Files.createDirectories(p.getParent());
        Files.writeString(p, "id: " + id + "\n" + extra
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: issues.open_count, at_least: 3 }\n"
                + "result: { severity: warning }\n"
                + "text: { title: Many, summary: Many issues are open. }\n", java.nio.charset.StandardCharsets.UTF_8);
    }
}
