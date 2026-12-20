package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import org.junit.jupiter.api.Test;

class IssueListBuilderTest {

    private static final List<Rule> RULES = RulebookService.builtinBook().rules().stream()
            .filter(r -> "issues".equals(r.showsOn())).toList();

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    private static JsonArray build(String ops, String peek) {
        return IssueListBuilder.build(json(ops), json(peek), RULES);
    }

    private static List<String> queueKeys(JsonArray list) {
        List<String> out = new ArrayList<>();
        list.forEach(e -> {
            JsonObject r = e.getAsJsonObject();
            if (r.get("in_queue").getAsBoolean()) {
                out.add(r.get("key").getAsString());
            }
        });
        return out;
    }

    private static JsonObject row(JsonArray list, String key) {
        for (var e : list) {
            if (e.getAsJsonObject().get("key").getAsString().equals(key)) {
                return e.getAsJsonObject();
            }
        }
        throw new AssertionError("no row " + key + " in " + list);
    }

    @Test
    void peekLagDroppedWhenLedgerLagOpen() {
        JsonArray list = build("{\"issues_live\":[{\"id\":\"issue.lag.tick\",\"severity\":\"critical\",\"status\":\"open\","
                + "\"message\":\"Ticks are slow\",\"last_seen\":\"2026-11-01T10:00:00Z\"}]}",
                "{\"lag_issues\":[{\"incident_id\":\"a1\",\"title\":\"Lag spike\",\"severity\":\"warning\"}]}");
        assertEquals(List.of("issue:issue.lag.tick"), queueKeys(list));
        assertFalse(row(list, "lag:a1").get("in_queue").getAsBoolean());
        assertEquals("live", row(list, "issue:issue.lag.tick").get("link").getAsString());
    }

    @Test
    void peekLagShownWithNoLedgerLag() {
        JsonArray list = build("{}", "{\"lag_issues\":[{\"incident_id\":\"a1\",\"title\":\"Lag spike\","
                + "\"severity\":\"warning\",\"hints\":[\"one\",\"two\"],\"started_at\":\"2026-11-01T10:00:00Z\"},"
                + "{\"incident_id\":\"a2\",\"resolved\":true}]}");
        assertEquals(List.of("lag:a1"), queueKeys(list));
        JsonObject r = row(list, "lag:a1");
        assertEquals("medium", r.get("confidence").getAsString());
        assertEquals("Lag spike", r.get("title").getAsString());
        assertEquals("Lag incident", row(list, "lag:a2").get("title").getAsString());
    }

    @Test
    void modPeekDroppedForMatchingModLogRow() {
        JsonArray list = build("{\"issues_live\":[{\"id\":\"issue.mod.log.sodium\",\"severity\":\"warning\","
                + "\"status\":\"open\",\"message\":\"Sodium errors\"}]}",
                "{\"mod_issues\":[{\"mod_id\":\"Sodium\",\"title\":\"Sodium\"},{\"mod_id\":\"create\",\"title\":\"Create\"}]}");
        assertEquals(List.of("issue:issue.mod.log.sodium", "mod:create"), queueKeys(list));
        assertFalse(row(list, "mod:Sodium").get("in_queue").getAsBoolean());
        assertEquals("mods", row(list, "mod:create").get("link").getAsString());
        assertEquals("create", row(list, "mod:create").get("link_mod").getAsString());
    }

    @Test
    void modPeekDroppedWhenItsLedgerRowIsResolved() {
        JsonArray list = build("{\"issues_live\":[{\"id\":\"issue.mod.log.createcasing\",\"severity\":\"warning\","
                + "\"status\":\"resolved\",\"message\":\"createcasing errors\"}]}",
                "{\"mod_issues\":[{\"mod_id\":\"createcasing\",\"title\":\"Tidy up\"}]}");
        assertEquals(List.of(), queueKeys(list), "the server's lifecycle state wins over the peek row");
        assertFalse(row(list, "mod:createcasing").get("in_queue").getAsBoolean());
    }

    @Test
    void bootRowsKeepTheirKeys() {
        JsonArray list = build("{\"updated_at\":\"2026-11-01T09:00:00Z\",\"startup_profile\":{\"done_at\":\"2026-11-01T08:00:00Z\","
                + "\"warnings\":[{\"id\":\"slow-mod\",\"title\":\"Slow mod\",\"mod_id\":\"create\",\"detail\":\"Took 40s\","
                + "\"link\":\"mods\",\"sample\":\"x\"},{\"id\":\"cfg\",\"title\":\"Config\",\"link\":\"configs\"}],"
                + "\"errors\":[{\"mod_id\":\"badmod\",\"kind\":\"load\",\"title\":\"Failed\",\"blocking\":true,\"detail\":\"boom\"}]}}", "{}");
        assertEquals(List.of("BOOT_ERR:badmod:load:0", "BOOT_WARN:slow-mod:create", "BOOT_WARN:cfg"), queueKeys(list));
        JsonObject warn = row(list, "BOOT_WARN:slow-mod:create");
        assertEquals("Slow mod · create", warn.get("title").getAsString());
        assertEquals("info", warn.get("severity").getAsString());
        assertEquals("mods", warn.get("link").getAsString());
        assertEquals("create", warn.get("link_mod").getAsString());
        assertEquals("Sample: x", warn.getAsJsonArray("steps").get(1).getAsString());
        assertEquals("insights.configs", row(list, "BOOT_WARN:cfg").get("link").getAsString());
        JsonObject err = row(list, "BOOT_ERR:badmod:load:0");
        assertEquals("badmod — Failed", err.get("title").getAsString());
        assertEquals("critical", err.get("severity").getAsString());
        assertEquals("2026-11-01T08:00:00Z", err.get("when").getAsString());
    }

    @Test
    void bootWarningsOfOneKindAreOneRowWithTheWholeBootCount() {
        StringBuilder warnings = new StringBuilder();
        for (int i = 0; i < 22; i++) {
            warnings.append(i == 0 ? "" : ",").append("{\"id\":\"loot_parse\",\"title\":\"Loot table parse failure\","
                    + "\"detail\":\"d\",\"link\":\"logs\",\"sample\":\"line ").append(i).append("\"}");
        }
        warnings.append(",{\"id\":\"client_on_server\",\"title\":\"Client code\",\"link\":\"mods\",\"sample\":\"c\"}");
        String ops = "{\"startup_profile\":{\"done_at\":\"2026-12-14T08:59:00Z\",\"warnings\":[" + warnings + "],"
                + "\"warning_totals\":{\"loot_parse\":277,\"client_on_server\":2}}}";
        JsonArray list = build(ops, "{}");
        assertEquals(List.of("BOOT_WARN:loot_parse", "BOOT_WARN:client_on_server"), queueKeys(list));
        JsonObject loot = row(list, "BOOT_WARN:loot_parse");
        assertEquals("Loot table parse failure, 277 lines in the startup log", loot.get("title").getAsString());
        assertEquals("info", loot.get("severity").getAsString());
        assertEquals("Sample: line 0", loot.getAsJsonArray("steps").get(1).getAsString());
    }

    @Test
    void bootWarningsAnOpenIssueAlreadyShowsGetNoRow() {
        String ops = "{\"issues_live\":[{\"id\":\"issue.mod.data-files\",\"status\":\"open\",\"severity\":\"warning\"},"
                + "{\"id\":\"issue.known.client-class-skipped\",\"status\":\"open\",\"severity\":\"info\"}],"
                + "\"startup_profile\":{\"warnings\":[{\"id\":\"loot_parse\",\"title\":\"Loot\"},"
                + "{\"id\":\"recipe_parse\",\"title\":\"Recipe\"},{\"id\":\"client_on_server\",\"title\":\"Client\"},"
                + "{\"id\":\"registry_missing\",\"title\":\"Registry\"}]}}";
        List<String> keys = queueKeys(build(ops, "{}"));
        assertFalse(keys.contains("BOOT_WARN:loot_parse"));
        assertFalse(keys.contains("BOOT_WARN:recipe_parse"));
        assertFalse(keys.contains("BOOT_WARN:client_on_server"));
        assertTrue(keys.contains("BOOT_WARN:registry_missing"));
    }

    @Test
    void crashPointerNamesTheNewestUnreviewedCrash() {
        JsonObject r = row(build("{\"crashes\":{\"unreviewed\":1,\"latest\":{\"display_label\":\"Reviewed newest\"},"
                + "\"latest_unreviewed\":{\"display_label\":\"Older unreviewed\"}}}", "{}"), "crash:unreviewed");
        assertEquals("Older unreviewed", r.get("summary").getAsString());
        r = row(build("{\"crashes\":{\"unreviewed\":1,\"latest\":{\"display_label\":\"Only latest\"}}}", "{}"), "crash:unreviewed");
        assertEquals("Only latest", r.get("summary").getAsString());
    }

    @Test
    void crashPointerCountsGroups() {
        assertEquals("2 crashes need review", row(build("{\"crashes\":{\"unreviewed_groups\":2,\"unreviewed\":5}}", "{}"),
                "crash:unreviewed").get("title").getAsString());
        assertEquals("3 crash reports need review", row(build("{\"crashes\":{\"unreviewed\":3}}", "{}"),
                "crash:unreviewed").get("title").getAsString());
        assertEquals("1 crash report needs review", row(build("{\"crashes\":{\"unreviewed\":1}}", "{}"),
                "crash:unreviewed").get("title").getAsString());
        assertEquals("1 crash needs review", row(build("{\"crashes\":{\"unreviewed_groups\":1}}", "{}"),
                "crash:unreviewed").get("title").getAsString());
        assertEquals(List.of(), queueKeys(build("{\"crashes\":{\"unreviewed\":0}}", "{}")));
        JsonObject r = row(build("{\"crashes\":{\"unreviewed\":2,\"scanned_at\":\"2026-11-01T10:00:00Z\"}}", "{}"),
                "crash:unreviewed");
        assertEquals("crashes", r.get("link").getAsString());
        assertEquals("2026-11-01T10:00:00Z", r.get("when").getAsString());
    }

    @Test
    void sameOrderAsDesk() {
        JsonArray list = build("{\"issues_live\":["
                + "{\"id\":\"issue.backup.stale\",\"severity\":\"warning\",\"status\":\"open\",\"last_seen\":\"2026-11-01T10:00:00Z\"},"
                + "{\"id\":\"issue.disk.high\",\"severity\":\"warning\",\"status\":\"open\",\"last_seen\":\"2026-11-02T10:00:00Z\"},"
                + "{\"id\":\"issue.config.corrupt\",\"severity\":\"info\",\"status\":\"open\"},"
                + "{\"id\":\"issue.server.soft-hang\",\"severity\":\"critical\",\"status\":\"open\"},"
                + "{\"id\":\"issue.mod.log.old\",\"severity\":\"warning\",\"status\":\"resolved\"}]}", "{}");
        assertEquals(List.of("issue:issue.server.soft-hang", "issue:issue.disk.high", "issue:issue.backup.stale",
                "issue:issue.config.corrupt"), queueKeys(list));
        // The resolved row stays in the list, after the queue, so reviewed lookups still find it.
        assertEquals(4, list.asList().stream().filter(e -> e.getAsJsonObject().get("in_queue").getAsBoolean()).count());
        assertFalse(list.get(3).getAsJsonObject().get("key").getAsString().equals("issue:issue.mod.log.old"));
        assertTrue(list.get(4).getAsJsonObject().get("key").getAsString().equals("issue:issue.mod.log.old"));
        assertTrue(row(list, "issue:issue.mod.log.old").get("ledger").getAsBoolean());
        assertEquals("resolved", row(list, "issue:issue.mod.log.old").get("status").getAsString());
    }

    @Test
    void ledgerRowKeepsDeskFields() {
        JsonObject r = row(build("{\"issues_live\":[{\"id\":\"issue.backup.stale\",\"severity\":\"warning\",\"status\":\"open\","
                + "\"message\":\"Backup is out of date\",\"narrative\":\"No backup in 3 days.\",\"detail\":\"d\","
                + "\"fix_steps\":[\"a\",\"b\",\"c\"],\"rule_id\":\"issue.backup.stale\",\"rule_source\":\"builtin\","
                + "\"first_seen\":\"2026-11-01T00:00:00Z\"}]}", "{}"), "issue:issue.backup.stale");
        assertEquals("issue", r.get("kind").getAsString());
        assertEquals("ops", r.get("source").getAsString());
        assertEquals("Backup is out of date", r.get("title").getAsString());
        assertEquals("No backup in 3 days.", r.get("summary").getAsString());
        assertEquals("high", r.get("confidence").getAsString());
        assertEquals("backups", r.get("link").getAsString());
        assertEquals("2026-11-01T00:00:00Z", r.get("when").getAsString());
        assertEquals("issue.backup.stale", r.get("issue_id").getAsString());
        assertEquals("builtin", r.get("rule_source").getAsString());
    }

    @Test
    void softHangGetsItsDetail() {
        JsonObject r = row(build("{\"soft_hang\":{\"phase\":\"world-save\",\"stall_seconds\":12,\"active\":true},"
                + "\"issues_live\":[{\"id\":\"issue.server.soft-hang\",\"severity\":\"critical\",\"status\":\"open\"}]}", "{}"),
                "issue:issue.server.soft-hang");
        assertEquals("Stalled about 12s · Phase: world-save · No hang dump on disk (enable SOFT_HANG_THREAD_DUMP to capture one).",
                r.get("detail").getAsString());
        assertEquals(12, r.getAsJsonObject("metrics").get("soft_hang_stall_seconds").getAsInt());
        assertTrue(r.get("link").isJsonNull(), "no button is null on the wire");
    }

    @Test
    void staleLogWithNobodyOnlineRaisesNoFallbackRow() {
        // B1: a quiet log on an empty server is normal. players_online 0 gives no row; a missing count keeps it.
        JsonArray empty = build("{}", "{\"log_stale\":{\"active\":true,\"players_online\":0}}");
        assertFalse(row(empty, "log_stale").get("in_queue").getAsBoolean());
        JsonArray unknown = build("{}", "{\"log_stale\":{\"active\":true}}");
        assertEquals(List.of("log_stale"), queueKeys(unknown));
        JsonArray two = build("{}", "{\"log_stale\":{\"active\":true,\"players_online\":2}}");
        assertEquals(List.of("log_stale"), queueKeys(two));
        assertTrue(dev.mcstatus.watchtower.core.ops.LogStaleEvaluator.emptyServer(json("{\"players_online\":0}")));
        assertFalse(dev.mcstatus.watchtower.core.ops.LogStaleEvaluator.emptyServer(json("{\"active\":true}")));
        assertFalse(dev.mcstatus.watchtower.core.ops.LogStaleEvaluator.emptyServer(json("{\"players_online\":1}")));
    }

    @Test
    void logStaleRowOnlyInQueueWhenActive() {
        JsonArray off = build("{}", "{}");
        assertFalse(row(off, "log_stale").get("in_queue").getAsBoolean());
        JsonArray on = build("{}", "{\"log_stale\":{\"active\":true,\"title\":\"Log output stale\","
                + "\"narrative\":\"31 minutes since latest.log was last written\",\"at\":\"2026-11-01T10:00:00Z\"}}");
        assertEquals(List.of("log_stale"), queueKeys(on));
        assertEquals("logs", row(on, "log_stale").get("link").getAsString());
        assertEquals(3, row(on, "log_stale").getAsJsonArray("steps").size());
        JsonArray covered = build("{\"issues_live\":[{\"id\":\"issue.log.stale\",\"severity\":\"warning\",\"status\":\"open\"}]}",
                "{\"log_stale\":{\"active\":true}}");
        assertEquals(List.of("issue:issue.log.stale"), queueKeys(covered));
        assertNotNull(covered);
    }

    // ---- RF2 ----

    private static Path sliceFile(String set) {
        Path p = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6 && p != null; i++, p = p.getParent()) {
            Path f = p.resolve("web").resolve("dashboard-archive-2026-12").resolve("src").resolve("features").resolve("issues")
                    .resolve("__fixtures__").resolve(set + ".json");
            if (Files.isRegularFile(f)) {
                return f;
            }
        }
        assumeTrue(false, "the preview slices are not in this tree");
        return null;
    }

    private static final Gson WIRE_GSON = new GsonBuilder().create();

    /** The server list equals the frozen preview list the Desk goldens were made from, for each slice. */
    @Test
    void javaListEqualsFrozenPreviewListOverTheFourSlices() throws IOException {
        for (String set : new String[] {"good", "middle", "bad", "empty"}) {
            JsonObject routes = JsonParser.parseString(Files.readString(sliceFile(set), StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("routes");
            JsonObject ops = routes.getAsJsonObject("/api/ops-cache").deepCopy();
            JsonArray expected = ops.remove("issues_list").getAsJsonArray();
            JsonObject peek = routes.has("/api/issues/peek") ? routes.getAsJsonObject("/api/issues/peek") : new JsonObject();
            // Compare wire to wire: the jar sends through plain Gson without serializeNulls (DashboardHttpServer.java:97 and sendJson at :526-527), which drops null members.
            JsonArray got = JsonParser.parseString(WIRE_GSON.toJson(IssueListBuilder.build(ops, peek, RULES))).getAsJsonArray();
            assertEquals(expected.size(), got.size(), set + " row count");
            for (int i = 0; i < expected.size(); i++) {
                assertEquals(expected.get(i), got.get(i), set + " row " + i + " " + expected.get(i).getAsJsonObject().get("key"));
            }
        }
    }

    @Test
    void unknownOrMissingStatusIsNotQueued() {
        JsonArray list = build("{\"issues_live\":["
                + "{\"id\":\"issue.disk.high\",\"status\":\"snoozed\",\"severity\":\"warning\"},"
                + "{\"id\":\"issue.backup.stale\",\"severity\":\"warning\"},"
                + "{\"id\":\"issue.config.corrupt\",\"status\":\"open\",\"severity\":\"warning\"}]}", "{}");
        assertEquals(List.of("issue:issue.config.corrupt"), queueKeys(list));
    }

    @Test
    void legacyModIdDropsTheModPeekRow() {
        JsonArray list = build("{\"issues_live\":[{\"id\":\"MOD-create\",\"severity\":\"warning\","
                + "\"status\":\"open\",\"message\":\"create errors\"}]}",
                "{\"mod_issues\":[{\"mod_id\":\"create\",\"title\":\"create errors\"}]}");
        assertEquals(List.of("issue:MOD-create"), queueKeys(list));
    }

    @Test
    void everyLagIdCountsOnceWithAPeekLagRow() {
        for (String id : new String[] {"TICK_LAG", "MSPT_HIGH", "TPS_LOW", "issue.lag.tick", "issue.lag.mspt-high",
                "issue.lag.tps-low", "issue.lag.cant-keep-up", "issue.lag.mspt-now"}) {
            JsonArray list = build("{\"issues_live\":[{\"id\":\"" + id
                    + "\",\"status\":\"open\",\"severity\":\"critical\",\"message\":\"Lag\"}]}",
                    "{\"lag_issues\":[{\"incident_id\":\"inc-1\",\"title\":\"Lag spike\",\"severity\":\"critical\"}]}");
            assertEquals(List.of("issue:" + id), queueKeys(list), id);
        }
    }

    @Test
    void everyLogStaleIdCountsOnceWithAnActivePeekRow() {
        for (String id : new String[] {"LOG_STALE", "issue.log.stale"}) {
            JsonArray list = build("{\"issues_live\":[{\"id\":\"" + id
                    + "\",\"status\":\"open\",\"severity\":\"warning\"}]}",
                    "{\"log_stale\":{\"active\":true,\"title\":\"Log output stale\"}}");
            assertEquals(List.of("issue:" + id), queueKeys(list), id);
        }
    }

    @Test
    void legacySoftHangIdsGetTheStallAndDumpPath() {
        for (String id : new String[] {"issue.server.soft-hang", "SOFT_HANG"}) {
            JsonObject r = row(build("{\"soft_hang\":{\"active\":true,\"phase\":\"tick\",\"stall_seconds\":42,"
                    + "\"dump_path\":\"watchtower/hang.txt\"},\"issues_live\":[{\"id\":\"" + id
                    + "\",\"severity\":\"critical\",\"status\":\"open\",\"message\":\"Hung\"}]}", "{}"), "issue:" + id);
            assertEquals(42, r.getAsJsonObject("metrics").get("soft_hang_stall_seconds").getAsInt(), id);
            assertTrue(r.get("detail").getAsString().startsWith("Stalled about 42s"), id);
        }
    }

    @Test
    void ackedLogStaleRowWithAnEmptyPeekReadsMarkedReviewed() {
        JsonObject r = row(build("{}", "{}"), "log_stale");
        assertEquals("Log output stale", r.get("title").getAsString());
        assertEquals("Marked reviewed.", r.get("summary").getAsString());
        JsonObject on = row(build("{}", "{\"log_stale\":{\"active\":true}}"), "log_stale");
        assertFalse("Marked reviewed.".equals(on.get("summary").getAsString()));
    }

    @Test
    void noButtonIsNullOnTheWire() {
        JsonObject r = row(build("{\"issues_live\":[{\"id\":\"issue.world.risk-disabled.x\",\"status\":\"open\","
                + "\"severity\":\"warning\"}]}", "{}"), "issue:issue.world.risk-disabled.x");
        assertTrue(r.get("link").isJsonNull());
    }

    @Test
    void dateWithoutAZoneStillCounts() {
        JsonObject r = row(build("{\"crashes\":{\"unreviewed\":1,\"updated_at\":\"2026-11-01T10:00:00\"}}", "{}"),
                "crash:unreviewed");
        assertEquals("2026-11-01T10:00:00", r.get("when").getAsString());
    }

    @Test
    void crashTimeIsTheCrashNotTheScan() {
        // 25 Nov 2026 13:29:05 UTC, scanned at boot on 14 Dec.
        JsonObject r = row(build("{\"crashes\":{\"unreviewed\":3,\"scanned_at\":\"2026-12-14T00:21:12Z\","
                + "\"latest_unreviewed\":{\"mtime\":1795613345}}}", "{}"), "crash:unreviewed");
        assertEquals("2026-11-25T13:29:05Z", r.get("when").getAsString());
    }

    @Test
    void crashTimeFallsBackToNewestUnreviewedEntry() {
        JsonObject r = row(build("{\"crashes\":{\"unreviewed\":2,\"scanned_at\":\"2026-12-14T00:21:12Z\","
                + "\"entries\":[{\"mtime\":1795613345,\"acknowledged\":false},"
                + "{\"mtime\":1795613000,\"acknowledged\":false},{\"mtime\":1796000000,\"acknowledged\":true}]}}", "{}"),
                "crash:unreviewed");
        assertEquals("2026-11-25T13:29:05Z", r.get("when").getAsString());
    }

    @Test
    void everyKeyAppearsOnce() {
        JsonArray list = build("{\"issues_live\":[{\"id\":\"issue.disk.high\",\"status\":\"resolved\"},"
                + "{\"id\":\"issue.disk.high\",\"status\":\"resolved\"}]}",
                "{\"mod_issues\":[{\"mod_id\":\"create\",\"resolved\":true},{\"mod_id\":\"create\",\"resolved\":true}],"
                        + "\"lag_issues\":[{\"incident_id\":\"a\",\"resolved\":true},{\"incident_id\":\"a\",\"resolved\":true}]}");
        Set<String> seen = new HashSet<>();
        for (var e : list) {
            String k = e.getAsJsonObject().get("key").getAsString();
            assertTrue(seen.add(k), "duplicate key " + k);
        }
    }

    @Test
    void ledgerRowCarriesTheOccurrenceCount() {
        JsonArray list = build("{\"issues_live\":[{\"id\":\"issue.disk.high\",\"status\":\"open\","
                + "\"severity\":\"warning\",\"message\":\"Disk\",\"occurrences\":3},"
                + "{\"id\":\"issue.mem.old\",\"status\":\"open\",\"message\":\"Old row\"}]}", "{}");
        assertEquals(3, row(list, "issue:issue.disk.high").get("occurrences").getAsInt());
        assertFalse(row(list, "issue:issue.mem.old").has("occurrences"));
    }

    @Test
    void crashRowGetsATeleportFromTheNewestTickingSpot() {
        JsonArray list = build("{\"crashes\":{\"unreviewed_groups\":1,\"latest\":{\"display_label\":\"Create crash\","
                + "\"ticking\":{\"kind\":\"block_entity\",\"type\":\"create:belt\",\"pos\":\"812, 64, -2210\","
                + "\"player\":true,\"player_name\":\"Alex\"}}}}", "{}");
        JsonArray cmds = row(list, "crash:unreviewed").getAsJsonArray("copy_commands");
        assertEquals(1, cmds.size());
        assertEquals("/tp @s 812 64 -2210", cmds.get(0).getAsJsonObject().get("text").getAsString());
        assertFalse(cmds.toString().contains("Alex"));
    }

    @Test
    void crashRowWithoutPositionHasNoCommands() {
        JsonArray list = build("{\"crashes\":{\"unreviewed_groups\":1,\"latest\":{\"display_label\":\"Crash\"}}}", "{}");
        assertFalse(row(list, "crash:unreviewed").has("copy_commands"));
    }

    @Test
    void heapRowGetsAnXmxFlagFromTheRamAdvice() {
        JsonArray list = IssueListBuilder.build(json("{\"issues_live\":[{\"id\":\"issue.memory.oom-heap\","
                + "\"status\":\"open\",\"severity\":\"critical\",\"message\":\"Out of heap\"},"
                + "{\"id\":\"issue.disk.high\",\"status\":\"open\",\"message\":\"Disk\"}]}"), json("{}"), RULES,
                json("{\"verdict\":\"under\",\"suggested_xmx_gb_min\":16,\"suggested_xmx_gb_max\":18}"));
        JsonArray cmds = row(list, "issue:issue.memory.oom-heap").getAsJsonArray("copy_commands");
        assertEquals("-Xmx16G", cmds.get(0).getAsJsonObject().get("text").getAsString());
        assertFalse(row(list, "issue:issue.disk.high").has("copy_commands"));
        assertFalse(build("{\"issues_live\":[{\"id\":\"issue.memory.oom-heap\",\"status\":\"open\"}]}", "{}")
                .get(0).getAsJsonObject().has("copy_commands"));
    }
}
