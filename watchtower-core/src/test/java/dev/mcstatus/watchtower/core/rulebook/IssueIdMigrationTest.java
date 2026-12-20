package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.condition.ConditionSuppress;
import dev.mcstatus.watchtower.core.ops.IssuesLiveEvaluators;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStoreTestAdapters;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeyMoves;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeys;
import dev.mcstatus.watchtower.core.ops.issues.Resolve;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.StateStoreTestAdapters;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * R11 (D6): the carry from the old issue ids to the new rule ids, on the json, in-memory and sqlite engines.
 * A moved row gets the fingerprint the new rule produces, so a reviewed or muted row is not reopened.
 */
class IssueIdMigrationTest {

    private static final String CRASH_FILE = "crash-2026-10-20_12.00.00-server.txt";
    private static final String NEW_CRASH = "crash.create.contraption-null-axis";
    private static final String OLD_SEEN = "2026-11-01T12:00:00Z";
    private static final String HASH_KEY = IssueKeyMoves.joinKey("missing_mod", List.of("farmersdelight", "jei"));
    private static final String HASH = HASH_KEY.substring(HASH_KEY.indexOf('|') + 1);

    @TempDir
    Path temp;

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

    private static String row(String key, String status, String window, String source, String fp) {
        return "{\"id\":\"" + key + "\",\"key\":\"" + key + "\",\"status\":\"" + status + "\",\"window\":\""
                + window + "\",\"source\":\"" + source + "\",\"severity\":\"warning\",\"message\":\"m\","
                + "\"evidence_fingerprint\":\"" + fp + "\",\"first_seen\":\"2026-10-05T00:00:00Z\","
                + "\"last_seen\":\"" + OLD_SEEN + "\"}";
    }

    private static void seed(Engine e, JsonObject state, String... rows) throws IOException {
        e.state().write(state);
        e.ops().save(save -> {
            JsonArray live = new JsonArray();
            for (String r : rows) {
                live.add(obj(r));
            }
            save.document().add("issues_live", live);
        });
    }

    private static JsonObject ack() {
        return obj("{\"ackedAt\":\"2026-10-20T13:00:00+00:00\",\"by\":\"wtadmin\"}");
    }

    private static JsonObject stateWith(String suppressedJson, String... ackKeys) {
        JsonObject state = new JsonObject();
        if (suppressedJson != null) {
            state.add("suppressed_issues", JsonParser.parseString(suppressedJson).getAsJsonArray());
        }
        JsonObject acks = new JsonObject();
        for (String k : ackKeys) {
            acks.add(k, ack());
        }
        state.add("acknowledged_issues", acks);
        return state;
    }

    private static List<JsonObject> rows(OpsStore ops, String key) throws IOException {
        List<JsonObject> out = new ArrayList<>();
        for (JsonElement el : ops.readDocument().getAsJsonArray("issues_live")) {
            JsonObject r = el.getAsJsonObject();
            if (key.equalsIgnoreCase(r.get("key").getAsString())) {
                out.add(r);
            }
        }
        return out;
    }

    private static JsonObject one(OpsStore ops, String key) throws IOException {
        List<JsonObject> found = rows(ops, key);
        assertEquals(1, found.size(), "one row under " + key);
        return found.get(0);
    }

    private static String str(JsonObject o, String f) {
        return o.has(f) && !o.get(f).isJsonNull() ? o.get(f).getAsString() : null;
    }

    private static List<String> suppressedIds(StateStore state) throws IOException {
        List<String> out = new ArrayList<>();
        JsonObject doc = state.read();
        if (doc.has("suppressed_issues")) {
            for (JsonElement el : doc.getAsJsonArray("suppressed_issues")) {
                out.add(el.getAsJsonObject().get("id").getAsString());
            }
        }
        return out;
    }

    // ------------------------------------------------------------ crash replaces

    @ParameterizedTest
    @MethodSource("engines")
    void modRuntimeCreateFollowsReplaces(Engine e) throws IOException {
        JsonObject state = new JsonObject();
        JsonObject acks = new JsonObject();
        acks.add(CRASH_FILE, obj("{\"ackedAt\":\"2026-10-20T13:00:00+00:00\",\"by\":\"wtadmin\","
                + "\"rule_id\":\"MOD_RUNTIME_CREATE\"}"));
        state.add("acknowledged_crashes", acks);
        JsonObject groups = new JsonObject();
        groups.add("MOD_RUNTIME_CREATE|create|NullPointerException|", obj("{\"ackedAt\":\"2026-10-20T13:00:00+00:00\","
                + "\"by\":\"wtadmin\",\"member_count\":2}"));
        state.add("acknowledged_groups", groups);
        JsonObject issueAcks = new JsonObject();
        issueAcks.add("issue:MOD_RUNTIME_CREATE", ack());
        state.add("acknowledged_issues", issueAcks);
        state.add("suppressed_issues", JsonParser.parseString(
                "[{\"id\":\"MOD_RUNTIME_CREATE\",\"at\":\"2026-10-20T13:00:00Z\",\"by\":\"admin\"}]"));
        seed(e, state, row("MOD_RUNTIME_CREATE", "open", "", "ops", "mod_runtime_create"));

        Map<String, String> map = RuleIdMigration.fromReplaces(
                RulebookSources.merge(RulebookService.builtin().current(), null, Switches.none()));
        assertEquals(NEW_CRASH, map.get("create-contraption-npe"));
        assertEquals(NEW_CRASH, map.get("MOD_RUNTIME_CREATE"));
        assertEquals(NEW_CRASH, idMap().get("MOD_RUNTIME_CREATE"), "the id-map row for MOD_RUNTIME_CREATE");

        MigrationReport first = RuleIdMigration.apply(map, e.state(), IssueSuppressionStore.load(null, "", ""), e.ops());
        assertEquals(1, first.crashReviews());
        assertEquals(1, first.crashGroups());
        assertEquals(1, first.issueAcks());
        assertEquals(1, first.stateSuppressions());
        assertEquals(1, first.issuesLive());
        JsonObject after = e.state().read();
        assertEquals(NEW_CRASH, after.getAsJsonObject("acknowledged_crashes").getAsJsonObject(CRASH_FILE)
                .get("rule_id").getAsString());
        assertTrue(after.getAsJsonObject("acknowledged_groups").has(NEW_CRASH + "|create|NullPointerException|"));
        assertTrue(after.getAsJsonObject("acknowledged_issues").has("issue:" + NEW_CRASH));
        assertEquals(List.of(NEW_CRASH), suppressedIds(e.state()));
        assertEquals(1, rows(e.ops(), NEW_CRASH).size());
        assertTrue(rows(e.ops(), "MOD_RUNTIME_CREATE").isEmpty());
        assertTrue(after.getAsJsonObject("rulebook_migrations").has("MOD_RUNTIME_CREATE->" + NEW_CRASH));

        String stateText = after.toString();
        String opsText = e.ops().readDocument().toString();
        MigrationReport second = RuleIdMigration.apply(map, e.state(), IssueSuppressionStore.load(null, "", ""), e.ops());
        assertEquals(0, second.crashReviews() + second.crashGroups() + second.issueAcks()
                + second.stateSuppressions() + second.issuesLive());
        assertEquals(stateText, e.state().read().toString());
        assertEquals(opsText, e.ops().readDocument().toString());
    }

    /** The old report row for a Create mod runtime error resolves after the hold-down, as MOD_* did. */
    @ParameterizedTest
    @MethodSource("engines")
    void movedCreateRowResolves(Engine e) throws IOException {
        seed(e, new JsonObject(), row("MOD_RUNTIME_CREATE", "open", "", "ops", "mod_runtime_create"));
        Map<String, String> map = RuleIdMigration.fromReplaces(
                RulebookSources.merge(RulebookService.builtin().current(), null, Switches.none()));
        RuleIdMigration.apply(map, e.state(), IssueSuppressionStore.load(null, "", ""), e.ops());
        assertEquals("report", str(one(e.ops(), NEW_CRASH), "window"));

        IssueSuppressionStore none = IssueSuppressionStore.load(null, "", "");
        Rulebook base = RulebookService.builtin().current();
        RulebookService service = new RulebookService(quickHold(base, base.rules(), base.factsRead()));
        OpsCacheWriter.refreshIssuesLive(e.ops(), true, 7.0, null, 48.0, none, service);
        assertEquals("open", str(one(e.ops(), NEW_CRASH), "status"), "one clean pass is not enough");
        OpsCacheWriter.refreshIssuesLive(e.ops(), true, 7.0, null, 48.0, none, service);
        assertEquals("resolved", str(one(e.ops(), NEW_CRASH), "status"));
        assertEquals(Resolve.AFTER_HOLD_DOWN, IssueKeys.find(NEW_CRASH, IssueKeys.REPORT).orElseThrow().resolve());
    }

    /** A27: a live-window row moved onto a crash id is moved to the report window, where the crash id has its def. */
    @ParameterizedTest
    @MethodSource("engines")
    void aLiveWindowRowMovedOntoACrashIdIsRewindowed(Engine e) throws IOException {
        seed(e, new JsonObject(), row("MOD_RUNTIME_CREATE", "open", "live", "ops", "mod_runtime_create"));
        Map<String, String> map = RuleIdMigration.fromReplaces(
                RulebookSources.merge(RulebookService.builtin().current(), null, Switches.none()));
        RuleIdMigration.apply(map, e.state(), IssueSuppressionStore.load(null, "", ""), e.ops());
        assertEquals("report", str(one(e.ops(), NEW_CRASH), "window"));
    }

    private static Map<String, String> idMap() throws IOException {
        Path p = Path.of("..", "rulebook", "id-map.tsv");
        if (!Files.exists(p)) {
            p = Path.of("rulebook", "id-map.tsv");
        }
        try (InputStream in = Files.newInputStream(p)) {
            return RuleIdMigration.readIdMap(in);
        }
    }

    // ------------------------------------------------------------ the two splits

    @ParameterizedTest
    @MethodSource("engines")
    void diskHighSuppressionFollows(Engine e) throws IOException {
        seed(e, stateWith("[{\"id\":\"DISK_HIGH\",\"at\":\"2026-10-20T13:00:00Z\",\"by\":\"admin\"}]", "DISK_HIGH"),
                row("DISK_HIGH", "suppressed", "live", "ops", "disk_jump"),
                row("DISK_HIGH", "suppressed", "report", "catchup", "disk_high:85"));

        MigrationReport report = IssueIdMigration.apply(e.state(), e.ops());
        assertFalse(report.failed());
        assertEquals(2, report.issuesLive());

        JsonObject live = one(e.ops(), "issue.disk.jump");
        assertEquals("issue.disk.jump", str(live, "id"));
        assertEquals("issue.disk.jump", str(live, "rule_id"));
        assertEquals("builtin", str(live, "rule_source"));
        assertEquals("live", str(live, "window"));
        assertEquals("issue.disk.jump", str(live, "evidence_fingerprint"));
        assertEquals("suppressed", str(live, "status"));
        JsonObject high = one(e.ops(), "issue.disk.high");
        assertEquals("report", str(high, "window"));
        assertEquals("suppressed", str(high, "status"));
        assertTrue(rows(e.ops(), "DISK_HIGH").isEmpty());

        List<String> muted = suppressedIds(e.state());
        assertTrue(muted.contains("issue.disk.jump") && muted.contains("issue.disk.high"), muted.toString());
        assertFalse(muted.contains("DISK_HIGH"));
        JsonObject acks = e.state().read().getAsJsonObject("acknowledged_issues");
        assertTrue(acks.has("issue.disk.jump") && acks.has("issue.disk.high") && !acks.has("DISK_HIGH"));

        IssueSuppressionStore conf = IssueSuppressionStore.load(null, "DISK_HIGH", "");
        assertEquals("conf", conf.mutedBy("issue.disk.jump"));
        assertEquals("conf", conf.mutedBy("issue.disk.high"));
        assertEquals("", conf.mutedBy("issue.disk.fill-projected"));
    }

    @ParameterizedTest
    @MethodSource("engines")
    void tickLagSplitsByWindow(Engine e) throws IOException {
        seed(e, new JsonObject(),
                row("TICK_LAG", "reviewed", "live", "live", "lag:c"),
                row("TICK_LAG", "reviewed", "report", "catchup", "lag:c"),
                row("TICK_LAG", "open", "", "catchup", "lag:c"));
        IssueIdMigration.apply(e.state(), e.ops());
        assertEquals("issue.lag.tick", str(one(e.ops(), "issue.lag.tick"), "rule_id"));
        List<JsonObject> cant = rows(e.ops(), "issue.lag.cant-keep-up");
        assertEquals(1, cant.size(), "report window and blank-window catchup rows land in one report slot and merge");
        assertNull(str(cant.get(0), "rule_id"));
        assertEquals("reviewed", str(cant.get(0), "status"));
    }

    // ------------------------------------------------------------ pattern rows

    @ParameterizedTest
    @MethodSource("engines")
    void worldPressureOneDimension(Engine e) throws IOException {
        String ow = "WORLD_PRESSURE:item_storm:minecraft:overworld";
        String nether = "WORLD_PRESSURE:item_storm:minecraft:the_nether";
        seed(e, stateWith(null, ow),
                row(ow, "reviewed", "live", "ops", "world_pressure:item_storm:minecraft:overworld"),
                row(nether, "open", "live", "ops", "world_pressure:item_storm:minecraft:the_nether"));
        IssueIdMigration.apply(e.state(), e.ops());

        JsonObject overworld = one(e.ops(), "issue.world.item-storm.minecraft-overworld");
        assertEquals("reviewed", str(overworld, "status"));
        assertEquals("issue.world.item-storm", str(overworld, "rule_id"));
        assertEquals("issue.world.item-storm", str(overworld, "evidence_fingerprint"));
        assertEquals("open", str(one(e.ops(), "issue.world.item-storm.minecraft-the-nether"), "status"));
        JsonObject acks = e.state().read().getAsJsonObject("acknowledged_issues");
        assertTrue(acks.has("issue.world.item-storm.minecraft-overworld"));
        assertFalse(acks.has(ow));

        IssueSuppressionStore conf = IssueSuppressionStore.load(null, ow, "");
        assertEquals("conf", conf.mutedBy("issue.world.item-storm.minecraft-overworld"));
        assertEquals("", conf.mutedBy("issue.world.item-storm.minecraft-the-nether"));
    }

    @ParameterizedTest
    @MethodSource("engines")
    void joinGroupKeyFollows(Engine e) throws IOException {
        seed(e, stateWith(null, HASH_KEY),
                row(HASH_KEY, "reviewed", "live", "ops", "join_sync:missing_mod|" + HASH));
        IssueIdMigration.apply(e.state(), e.ops());

        String key = "issue.join.missing-mod." + HASH;
        JsonObject moved = one(e.ops(), key);
        assertEquals("reviewed", str(moved, "status"));
        assertEquals("issue.join.missing-mod", str(moved, "rule_id"));
        assertEquals("issue.join.missing-mod", str(moved, "evidence_fingerprint"));
        assertTrue(e.state().read().getAsJsonObject("acknowledged_issues").has(key));

        assertEquals("conf", IssueSuppressionStore.load(null, HASH_KEY, "").mutedBy(key));
        String jeiKey = IssueKeyMoves.joinKey("missing_mod", List.of("jei"));
        String jeiHash = jeiKey.substring(jeiKey.indexOf('|') + 1);
        assertEquals("conf", IssueSuppressionStore.load(null, "JOIN_SYNC:missing_mod|Steve|jei", "")
                .mutedBy("issue.join.missing-mod." + jeiHash));
    }

    @ParameterizedTest
    @MethodSource("engines")
    void twoJarRowsWithOneSegmentStayTwoRows(Engine e) throws IOException {
        // A38: both old keys clean up to "create-jar". Each carried row gets the tag the producer writes.
        seed(e, new JsonObject(),
                row("MOD_JAR_DRIFT:create.jar", "open", "live", "ops", "mod_jar_drift:create.jar"),
                row("MOD_JAR_DRIFT:create_jar", "open", "live", "ops", "mod_jar_drift:create_jar"),
                row("MOD_JAR_DRIFT:jei-2.jar", "open", "live", "ops", "mod_jar_drift:jei-2.jar"));
        IssueIdMigration.apply(e.state(), e.ops());

        String a = "issue.mod.jar-drift.create-jar." + IssueIdMoves.clashHash("create.jar");
        String b = "issue.mod.jar-drift.create-jar." + IssueIdMoves.clashHash("create_jar");
        assertEquals("MOD_JAR_DRIFT:create.jar", str(one(e.ops(), a), "legacy_key"));
        assertEquals("MOD_JAR_DRIFT:create_jar", str(one(e.ops(), b), "legacy_key"));
        assertEquals(1, rows(e.ops(), "issue.mod.jar-drift.jei-2-jar").size(), "a unique jar keeps its plain key");
        assertEquals(3, e.ops().readDocument().getAsJsonArray("issues_live").size());
    }

    // ------------------------------------------------------------ the carried row behaves

    private Rulebook diskJumpBook() throws IOException {
        Path p = temp.resolve("rules").resolve("issue/disk/jump.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, "id: issue.disk.jump\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: system.disk_use_pct, above: 80 }\n"
                + "result: { severity: warning }\n"
                + "text: { title: Disk, summary: Disk jumped. }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(temp, Source.BUILTIN);
        assertEquals(List.of(), r.diagnostics());
        return quickHold(RulebookService.builtin().current(), r.book().rules(), r.book().factsRead());
    }

    /** The built-in limit defs, with a hold-down of two passes and no minute floor so a test need not wait. */
    private static Rulebook quickHold(Rulebook base, List<Rule> rules, java.util.Set<String> factsRead) {
        Map<String, LimitDef> defs = new java.util.LinkedHashMap<>(base.limitDefs());
        defs.put("limit.issue.hold_down_passes", new LimitDef(2, "test.hold_down_passes", false, null, null));
        defs.put("limit.issue.hold_down_minutes", new LimitDef(0, "test.hold_down_minutes", false, null, null));
        return new Rulebook("b", "1", rules, base.limits(), base.lists(), base.text(),
                factsRead, base.minWatchtower(), base.maxWatchtower(), defs,
                base.limitSources(), base.listSources(), base.textSources(), base.textArgs(), null);
    }

    private static void seedDisk(OpsStore ops, int pct) throws IOException {
        ops.save(save -> {
            JsonObject jump = new JsonObject();
            jump.addProperty("disk_use_pct", pct);
            save.document().add("disk_jump", jump);
        });
    }

    private static void pass(OpsStore ops, RulebookService service) throws IOException {
        pass(ops, service, IssueSuppressionStore.load(null, "", ""));
    }

    private static void pass(OpsStore ops, RulebookService service, IssueSuppressionStore mutes) throws IOException {
        OpsCacheWriter.refreshIssuesLive(ops, true, 7.0, null, 48.0, mutes, service);
    }

    @ParameterizedTest
    @MethodSource("engines")
    void migratedReviewedRowStaysReviewed(Engine e) throws IOException {
        seed(e, new JsonObject(), row("DISK_HIGH", "reviewed", "live", "ops", "disk_jump"));
        seedDisk(e.ops(), 90);
        IssueIdMigration.apply(e.state(), e.ops());
        pass(e.ops(), new RulebookService(diskJumpBook()));

        JsonObject moved = one(e.ops(), "issue.disk.jump");
        assertEquals("reviewed", str(moved, "status"), "the rule sends the same fingerprint, so no reopen");
        assertEquals("builtin", str(moved, "rule_source"));
    }

    @ParameterizedTest
    @MethodSource("engines")
    void migratedRowResolvesAfterHoldDown(Engine e) throws IOException {
        seed(e, new JsonObject(), row("DISK_HIGH", "open", "live", "ops", "disk_jump"));
        seedDisk(e.ops(), 10);
        IssueIdMigration.apply(e.state(), e.ops());
        RulebookService service = new RulebookService(diskJumpBook());

        pass(e.ops(), service);
        assertEquals("open", str(one(e.ops(), "issue.disk.jump"), "status"), "one clean pass is not enough");
        pass(e.ops(), service);
        assertEquals("resolved", str(one(e.ops(), "issue.disk.jump"), "status"));
    }

    // ------------------------------------------------------------ conf

    @ParameterizedTest
    @MethodSource("engines")
    void confMuteOnOldIdStillConfAfterRename(Engine e) throws IOException {
        String conf = "DISK_HIGH,MOD-create,WORLD_PRESSURE:item_storm:minecraft:overworld";
        String ow = "WORLD_PRESSURE:item_storm:minecraft:overworld";
        String by = "{\"suppressed_by\":\"conf\",";
        seed(e, new JsonObject(),
                row("DISK_HIGH", "suppressed", "live", "ops", "disk_jump").replace("{", by),
                row("MOD-create", "suppressed", "live", "ops", "mod:MOD-create").replace("{", by),
                row(ow, "suppressed", "live", "ops", "world_pressure:item_storm:minecraft:overworld")
                        .replace("{", by));
        IssueIdMigration.apply(e.state(), e.ops());

        IssueSuppressionStore store = IssueSuppressionStore.load(null, conf, "");
        List<IssuesLiveRecord> after = IssuesLiveStore.readAll(e.ops().readDocument());
        assertEquals(3, after.size());
        for (IssuesLiveRecord r : ConditionSuppress.liftStaleMutes(after, store, "2026-11-09T10:00:00Z")) {
            assertEquals("suppressed", r.status(), r.key());
            assertEquals("conf", r.suppressedBy(), r.key());
            assertEquals("conf", store.mutedBy(r.key()), r.key());
        }
        for (IssuesLiveRecord r : ConditionSuppress.liftStaleMutes(after, IssueSuppressionStore.load(null, "", ""),
                "2026-11-09T10:00:00Z")) {
            assertEquals("open", r.status(), r.key());
        }
        assertEquals("issue.mod.log.create", one(e.ops(), "issue.mod.log.create").get("key").getAsString());
    }

    /** A later rule that lists an owned old id under replaces must not steal the ack and the mute. */
    @ParameterizedTest
    @MethodSource("engines")
    void ruleIdMigrationSkipsOwnedAcksAndMutes(Engine e) throws IOException {
        seed(e, stateWith("[{\"id\":\"DISK_HIGH\",\"at\":\"2026-10-20T13:00:00Z\",\"by\":\"admin\"}]", "DISK_HIGH"),
                row("DISK_HIGH", "suppressed", "live", "ops", "disk_jump"));
        // What fromReplaces gives for a probe issue rule with replaces: DISK_HIGH.
        Map<String, String> map = Map.of("DISK_HIGH", "issue.disk.high");
        MigrationReport rename = RuleIdMigration.apply(map, e.state(), IssueSuppressionStore.load(null, "", ""), e.ops());
        assertEquals(0, rename.issueAcks());
        assertEquals(0, rename.stateSuppressions());
        assertEquals(0, rename.issuesLive());

        assertFalse(IssueIdMigration.apply(e.state(), e.ops()).failed());
        JsonObject acks = e.state().read().getAsJsonObject("acknowledged_issues");
        assertTrue(acks.has("issue.disk.jump") && acks.has("issue.disk.high"), acks.toString());
        List<String> muted = suppressedIds(e.state());
        assertTrue(muted.contains("issue.disk.jump") && muted.contains("issue.disk.high"), muted.toString());
        assertEquals("suppressed", str(one(e.ops(), "issue.disk.jump"), "status"));
    }

    /** An ISSUE_SUPPRESSION_REGEX written for old ids keeps muting the carried rows (Q2). */
    @ParameterizedTest
    @MethodSource("engines")
    void confRegexOnOldIdStillMutesAfterCarry(Engine e) throws IOException {
        String by = "{\"suppressed_by\":\"conf\",";
        seed(e, new JsonObject(),
                row("DISK_HIGH", "suppressed", "live", "ops", "disk_jump").replace("{", by),
                row("WORLD_PRESSURE:item_storm:minecraft:overworld", "suppressed", "live", "ops",
                        "world_pressure:item_storm:minecraft:overworld").replace("{", by),
                row("MOD-sable", "suppressed", "live", "ops", "mod:MOD-sable").replace("{", by));
        seedDisk(e.ops(), 90);
        IssueIdMigration.apply(e.state(), e.ops());

        IssueSuppressionStore conf = IssueSuppressionStore.load(null, "", "^(DISK_HIGH|WORLD_PRESSURE:.*|MOD-.*)$");
        assertEquals("conf", conf.mutedBy("issue.disk.jump"));
        assertEquals("conf", conf.mutedBy("issue.world.item-storm.minecraft-overworld",
                "WORLD_PRESSURE:item_storm:minecraft:overworld"));
        assertEquals("conf", conf.mutedBy("issue.mod.log.sable", "MOD-sable"));
        assertEquals("", conf.mutedBy("issue.mod.log.sable", "MOD_LOG:other"));
        assertEquals("", conf.mutedBy("issue.disk.fill-projected"));

        pass(e.ops(), new RulebookService(diskJumpBook()), conf);
        for (IssuesLiveRecord r : IssuesLiveStore.readAll(e.ops().readDocument())) {
            assertEquals("suppressed", r.status(), r.key());
            assertEquals("conf", r.suppressedBy(), r.key());
        }
        assertEquals(3, IssuesLiveStore.readAll(e.ops().readDocument()).size());
    }

    /**
     * A conf regex written against an old id with a character the new key loses (underscore, dot, slash, a colon
     * inside the id) still mutes the carried row. The row holds its exact old key in legacy_key.
     */
    private void regexMutesCarriedRow(Engine e, String oldKey, String newKey, String regex) throws IOException {
        seed(e, new JsonObject(),
                row(oldKey, "suppressed", "live", "ops", "x").replace("{", "{\"suppressed_by\":\"conf\","));
        seedDisk(e.ops(), 90);
        IssueIdMigration.apply(e.state(), e.ops());

        JsonObject moved = one(e.ops(), newKey);
        assertEquals(oldKey, str(moved, "legacy_key"));
        IssueSuppressionStore conf = IssueSuppressionStore.load(null, "", regex);
        pass(e.ops(), new RulebookService(diskJumpBook()), conf);
        JsonObject after = one(e.ops(), newKey);
        assertEquals("suppressed", str(after, "status"));
        assertEquals("conf", str(after, "suppressed_by"));
        assertEquals(oldKey, str(after, "legacy_key"));
    }

    @ParameterizedTest
    @MethodSource("engines")
    void confRegexTheNetherStillMutes(Engine e) throws IOException {
        regexMutesCarriedRow(e, "WORLD_PRESSURE:mob_spike:minecraft:the_nether",
                "issue.world.mob-spike.minecraft-the-nether", "WORLD_PRESSURE:mob_spike:minecraft:the_nether");
    }

    @ParameterizedTest
    @MethodSource("engines")
    void confRegexUnderscoreModStillMutes(Engine e) throws IOException {
        regexMutesCarriedRow(e, "MOD-create_sa", "issue.mod.log.create-sa", "^MOD-create_sa$");
    }

    @ParameterizedTest
    @MethodSource("engines")
    void confRegexKillSubtypeStillMutes(Engine e) throws IOException {
        regexMutesCarriedRow(e, "EXTERNAL_KILL:sigterm_unknown", "issue.external.other.sigterm-unknown",
                "^EXTERNAL_KILL:sigterm_unknown$");
    }

    @ParameterizedTest
    @MethodSource("engines")
    void confRegexJarNameStillMutes(Engine e) throws IOException {
        regexMutesCarriedRow(e, "MOD_JAR_DRIFT:create-1.0.jar", "issue.mod.jar-drift.create-1-0-jar",
                "^MOD_JAR_DRIFT:create-1[.]0[.]jar$");
    }

    @ParameterizedTest
    @MethodSource("engines")
    void confRegexScriptPathStillMutes(Engine e) throws IOException {
        regexMutesCarriedRow(e, "SILENT_FAIL:kubejs|server_scripts/a.js",
                "issue.script.kubejs.server-scripts-a-js", "^SILENT_FAIL:kubejs[|]server_scripts/a[.]js$");
    }

    /** A row with no legacy_key is written as before: the field is absent, not empty. */
    @ParameterizedTest
    @MethodSource("engines")
    void rowsWithoutLegacyKeyStayByteIdentical(Engine e) throws IOException {
        String plain = row("issue.rulebook.local-broken", "open", "live", "ops", "x");
        seed(e, new JsonObject(), plain, row("DISK_HIGH", "open", "live", "ops", "disk_jump"));
        seedDisk(e.ops(), 90);
        IssueIdMigration.apply(e.state(), e.ops());
        assertFalse(one(e.ops(), "issue.rulebook.local-broken").has("legacy_key"));
        assertEquals("DISK_HIGH", str(one(e.ops(), "issue.disk.jump"), "legacy_key"));
        IssuesLiveRecord r = IssuesLiveRecord.fromJson(one(e.ops(), "issue.rulebook.local-broken"));
        assertFalse(r.toJson().has("legacy_key"));
    }

    /** For each family the helper gives the key the old Java raiser wrote (see IssuesLiveEvaluators and R44). */
    @Test
    void legacyKeyForMatchesOldWriter() {
        assertEquals("DISK_HIGH", IssueIdMoves.legacyKeyFor("issue.disk.jump").orElseThrow());
        assertEquals("DISK_HIGH", IssueIdMoves.legacyKeyFor("issue.disk.high").orElseThrow());
        assertEquals("TICK_LAG", IssueIdMoves.legacyKeyFor("issue.lag.cant-keep-up").orElseThrow());
        assertEquals("EXTERNAL_KILL:oom", IssueIdMoves.legacyKeyFor("issue.external.oom").orElseThrow());
        assertEquals("EXTERNAL_KILL:panel_watchdog",
                IssueIdMoves.legacyKeyFor("issue.external.panel-watchdog").orElseThrow());
        assertEquals("EXTERNAL_KILL:sigterm_unknown",
                IssueIdMoves.legacyKeyFor("issue.external.other", "sigterm_unknown").orElseThrow());
        assertEquals("MOD-create_sa", IssueIdMoves.legacyKeyFor("issue.mod.log", "create_sa").orElseThrow());
        assertEquals("CLIENT_ON_SERVER:Oculus",
                IssueIdMoves.legacyKeyFor("issue.mod.client-on-server", "Oculus").orElseThrow());
        assertEquals("MOD_JAR_DRIFT:create-1.0.jar",
                IssueIdMoves.legacyKeyFor("issue.mod.jar-drift", "create-1.0.jar").orElseThrow());
        assertEquals("WORLD_RISK_DISABLED:create",
                IssueIdMoves.legacyKeyFor("issue.world.risk-disabled", "create").orElseThrow());
        assertEquals("WORLD_PRESSURE:mob_spike:minecraft:the_nether",
                IssueIdMoves.legacyKeyFor("issue.world.mob-spike", "minecraft:the_nether").orElseThrow());
        assertEquals("SILENT_FAIL:kubejs|server_scripts/a.js:12",
                IssueIdMoves.legacyKeyFor("issue.script.kubejs", "server_scripts/a.js:12").orElseThrow());
        assertEquals("SILENT_FAIL:reload_failed", IssueIdMoves.legacyKeyFor("issue.script.reload-failed").orElseThrow());
        assertEquals(IssueKeyMoves.joinKey("missing_mod", List.of("jei", "farmersdelight")),
                IssueIdMoves.legacyKeyFor("issue.join.missing-mod", "jei", "farmersdelight").orElseThrow());
        assertTrue(IssueIdMoves.legacyKeyFor("issue.rulebook.local-broken").isEmpty());
        assertTrue(IssueIdMoves.legacyKeyFor("issue.mod.log").isEmpty());
        // The key the helper builds moves back to the key the carry gives the same old id.
        assertEquals("issue.world.mob-spike.minecraft-the-nether", IssueIdMoves
                .live(IssueIdMoves.legacyKeyFor("issue.world.mob-spike", "minecraft:the_nether").orElseThrow())
                .orElseThrow().key());
    }

    /**
     * The helper builds the keys the old raisers wrote. The unknown-kind join row and the MOD_LOG: fallback are
     * compared with what the real Java raisers produce, not with typed strings.
     */
    @Test
    void legacyKeyMatchesRealRaiserOutput() {
        JsonObject join = obj("{\"join_clinic\":{\"entries\":[{\"key\":\"odd_kind|Steve|jei,farmersdelight\","
                + "\"kind\":\"odd_kind\",\"player\":\"Steve\",\"missing\":[\"jei\"]}]}}");
        List<IssuesLiveRecord> joinRows = dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise(join);
        assertEquals(1, joinRows.size());
        String oldWriterKey = dev.mcstatus.watchtower.core.ops.issues.IssueKeyMoves
                .joinKey("odd_kind", List.of("jei", "farmersdelight"));
        assertEquals("issue.join.unknown", joinRows.getFirst().ruleId());
        assertEquals(oldWriterKey, joinRows.getFirst().legacyKey(),
                "an unknown kind still gets the key the old writer gave it");
        assertEquals(oldWriterKey,
                IssueIdMoves.legacyKeyFor("issue.join.odd-kind", "jei", "farmersdelight").orElseThrow());

        JsonObject withId = obj("{\"mod_issues\":{\"entries\":[{\"id\":\"MOD-create\",\"mod_id\":\"create\","
                + "\"message\":\"m\"}]}}");
        IssuesLiveRecord modRow = dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise(withId).getFirst();
        assertEquals(modRow.legacyKey(), IssueIdMoves.legacyKeyFor("issue.mod.log", "create").orElseThrow());
        assertEquals("MOD-create", modRow.legacyKey());

        // An old MOD_LOG:<mod> row moves to the same key a MOD-<mod> row gets.
        assertEquals(IssueIdMoves.live("MOD_LOG:create").orElseThrow().key(),
                IssueIdMoves.live(IssueIdMoves.legacyKeyFor("issue.mod.log", "create").orElseThrow())
                        .orElseThrow().key());
    }

    @Test
    void ownedIdsAreKnown() {
        assertTrue(IssueIdMoves.owns("DISK_HIGH"));
        assertTrue(IssueIdMoves.owns("WORLD_PRESSURE:item_storm:minecraft:overworld"));
        assertTrue(IssueIdMoves.owns("MOD-create"));
        assertFalse(IssueIdMoves.owns("MOD_RUNTIME_CREATE"));
        assertFalse(IssueIdMoves.owns("STORAGE_FALLBACK"));
    }

    // ------------------------------------------------------------ both carries, in order

    @ParameterizedTest
    @MethodSource("engines")
    void preR44ServerRunsBothCarriesInOrder(Engine e) throws IOException {
        String oldJoin = "JOIN_SYNC:missing_mod|Steve|farmersdelight,jei";
        seed(e, stateWith("[{\"id\":\"MOD-create-3\",\"at\":\"2026-10-20T13:00:00Z\",\"by\":\"admin\"}]",
                        "MOD-create-3", oldJoin),
                row("MOD-create-3", "reviewed", "live", "ops", "mod:MOD-create-3"),
                row(oldJoin, "reviewed", "live", "ops", "join_sync:missing_mod|Steve|farmersdelight,jei"));

        assertFalse(IssueKeyMigration.apply(e.state(), e.ops()).failed());
        assertFalse(IssueIdMigration.apply(e.state(), e.ops()).failed());

        JsonObject mod = one(e.ops(), "issue.mod.log.create");
        assertEquals("reviewed", str(mod, "status"));
        assertEquals("issue.mod.log", str(mod, "rule_id"));
        assertEquals("issue.mod.log", str(mod, "evidence_fingerprint"));
        JsonObject join = one(e.ops(), "issue.join.missing-mod." + HASH);
        assertEquals("reviewed", str(join, "status"));
        assertEquals("issue.join.missing-mod", str(join, "evidence_fingerprint"));

        JsonObject doc = e.state().read();
        assertNotNull(doc.getAsJsonObject("rulebook_migrations").get(IssueKeyMigration.MARKER));
        assertNotNull(doc.getAsJsonObject("rulebook_migrations").get(IssueIdMigration.MARKER));
        JsonObject acks = doc.getAsJsonObject("acknowledged_issues");
        assertTrue(acks.has("issue.mod.log.create") && acks.has("issue.join.missing-mod." + HASH), acks.toString());
        assertEquals(List.of("issue.mod.log.create"), suppressedIds(e.state()));
    }

    @ParameterizedTest
    @MethodSource("engines")
    void secondRunChangesNothing(Engine e) throws IOException {
        seed(e, stateWith("[{\"id\":\"DISK_HIGH\",\"at\":\"2026-10-20T13:00:00Z\",\"by\":\"admin\"}]", "DISK_HIGH"),
                row("DISK_HIGH", "suppressed", "live", "ops", "disk_jump"),
                row("WORLD_PRESSURE:mob_spike:minecraft:overworld", "open", "live", "ops",
                        "world_pressure:mob_spike:minecraft:overworld"));
        MigrationReport first = IssueIdMigration.apply(e.state(), e.ops());
        assertEquals(2, first.issuesLive());
        assertTrue(first.pairsApplied().contains(IssueIdMigration.MARKER));
        String state = e.state().read().toString();
        String ops = e.ops().readDocument().toString();

        MigrationReport second = IssueIdMigration.apply(e.state(), e.ops());
        assertEquals(0, second.issuesLive());
        assertEquals(0, second.issueAcks());
        assertEquals(0, second.stateSuppressions());
        assertFalse(second.failed());
        assertEquals(state, e.state().read().toString());
        assertEquals(ops, e.ops().readDocument().toString());
    }

    // ------------------------------------------------------------ the table matches id-map.tsv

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
    void everyIdMapIssueRowIsInTheMoveTable() throws IOException {
        Map<String, String> map;
        try (InputStream in = Files.newInputStream(repoFile("rulebook/id-map.tsv"))) {
            map = RuleIdMigration.readIdMap(in);
        }
        int checked = 0;
        for (Map.Entry<String, String> row : map.entrySet()) {
            String old = row.getKey();
            String ruleId = row.getValue();
            if (!ruleId.startsWith("issue.") || old.contains("{") || old.contains("|") || old.contains("<")) {
                continue;
            }
            checked++;
            boolean live = IssueIdMoves.live(old).map(IssueIdMoves.Move::ruleId).filter(ruleId::equals).isPresent();
            boolean report = IssueIdMoves.report(old).map(IssueIdMoves.Move::ruleId).filter(ruleId::equals).isPresent();
            assertTrue(live || report, old + " -> " + ruleId + " is missing from IssueIdMoves");
        }
        assertTrue(checked > 30, "checked " + checked);
        assertEquals("issue.world.item-storm", IssueIdMoves.live("WORLD_PRESSURE:item_storm:minecraft:overworld")
                .orElseThrow().ruleId());
        assertEquals("issue.join.missing-mod", IssueIdMoves.live(HASH_KEY).orElseThrow().ruleId());
        assertEquals("issue.mod.log.create", IssueIdMoves.live("MOD-create").orElseThrow().key());
        assertEquals("issue.external.other.weird", IssueIdMoves.live("EXTERNAL_KILL:weird").orElseThrow().key());
    }
}
