package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the admin-facing sentences FactsBuilder builds, byte for byte. Written against the Java-literal
 * version and kept unchanged when the words moved into the rulebook text files.
 */
class FactsBuilderTest {

    // ------------------------------------------------------------------ helpers

    private static JsonObject build(String stagingJson) {
        JsonObject staging = JsonParser.parseString(stagingJson).getAsJsonObject();
        return FactsBuilder.buildFacts(staging, Instant.parse("2026-07-28T15:00:00Z"),
                LimitResolver.bookOnly(RulebookService.builtin().current()));
    }

    private static JsonObject issue(JsonObject facts, String id) {
        JsonArray issues = facts.getAsJsonArray("issues");
        for (JsonElement el : issues) {
            JsonObject o = el.getAsJsonObject();
            if (id.equals(o.get("id").getAsString())) {
                return o;
            }
        }
        return null;
    }

    private static String msg(JsonObject facts, String id) {
        JsonObject o = issue(facts, id);
        assertNotNull(o, "issue " + id + " not raised");
        return o.get("message").getAsString();
    }

    private static List<String> actions(String id) {
        return FactsBuilder.actions(id);
    }

    private static JsonObject rec(JsonObject facts, String modId) {
        JsonArray recs = facts.getAsJsonObject("optional").getAsJsonArray("mod_recommendations");
        for (JsonElement el : recs) {
            JsonObject o = el.getAsJsonObject();
            if (modId.equals(o.get("mod_id").getAsString())) {
                return o;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ down and stop

    @Test
    void oneRowForOneStop() {
        // 23 Nov ruling: server not running only when the abnormal stop row is not raised for the same stop.
        JsonObject f = build("{\"flags\":{\"java_running\":false},"
                + "\"minecraft\":{\"log_had_activity_in_window\":true,\"server_started\":\"2026-07-28T10:00:00Z\"}}");
        assertEquals("Logs stopped without a clean shutdown message.", msg(f, "issue.server.abnormal-stop"));
        assertNull(issue(f, "issue.server.down"), "no second row for the same stop");
    }

    @Test
    void serverDownWhenTheLogShowsACleanStopButJavaIsGone() {
        JsonObject f = build("{\"flags\":{\"java_running\":false},"
                + "\"minecraft\":{\"log_had_activity_in_window\":true,\"clean_shutdown_seen\":true,"
                + "\"server_started\":\"2026-07-28T10:00:00Z\"}}");
        assertEquals("Minecraft Java process is not running but logs show activity in the lookback window.",
                msg(f, "issue.server.down"));
        assertNull(issue(f, "issue.server.abnormal-stop"));
    }

    @Test
    void neverReachedDoneKeepsTheStartupWording() {
        JsonObject f = build("{\"flags\":{\"java_running\":false},"
                + "\"minecraft\":{\"log_had_activity_in_window\":true}}");
        assertEquals("The server never reached \"Done!\" in the log and stopped without a clean shutdown. It most likely failed during startup.",
                msg(f, "issue.server.abnormal-stop"));
        assertNull(issue(f, "issue.server.down"));
    }

    @Test
    void abnormalStopComesBeforeServerDownInTheRulebookOrder() {
        // Both ids can still be raised by different stops over time; when they are, the stop row is listed first.
        JsonArray order = build("{\"flags\":{\"java_running\":false},"
                + "\"minecraft\":{\"log_had_activity_in_window\":true}}").getAsJsonArray("issues");
        assertEquals("issue.server.abnormal-stop", order.get(0).getAsJsonObject().get("id").getAsString());
    }

    @Test
    void abnormalStopGapMinutes() {
        JsonObject f = build("{\"flags\":{\"java_running\":false},\"health_log_gap_minutes\":45.4,\"minecraft\":{}}");
        assertEquals("Logging stopped ~45 minutes ago with no clean shutdown.", msg(f, "issue.server.abnormal-stop"));
    }

    @Test
    void logStale() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"health_log_gap_minutes\":20.6,\"minecraft\":{}}");
        assertEquals("Last log entry was 21 minutes ago while Java is still running.", msg(f, "issue.log.stale"));
    }

    @Test
    void staleLogRaisedWhenJavaRunsAndNoPlayerDataExists() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"health_log_gap_minutes\":20.0,\"minecraft\":{}}");
        assertTrue(f.getAsJsonArray("issues").toString().contains("issue.log.stale"));
        JsonObject none = build("{\"flags\":{\"java_running\":true},\"health_log_gap_minutes\":20.0,"
                + "\"minecraft\":{\"players_online_now\":0}}");
        assertFalse(none.getAsJsonArray("issues").toString().contains("issue.log.stale"), "nobody online");
        JsonObject two = build("{\"flags\":{\"java_running\":true},\"health_log_gap_minutes\":20.0,"
                + "\"minecraft\":{\"players_online_now\":2}}");
        assertTrue(two.getAsJsonArray("issues").toString().contains("issue.log.stale"));
    }

    @Test
    void reportPlayersOnlineIsMinusOneWhenTheCountIsUnknown() {
        // B1.4a: an unknown count is -1, so "not equal to 0" still raises the stale row.
        assertEquals(-1.0, ((Number) FactsBuilder.serverReportBag(JsonParser.parseString(
                "{\"flags\":{\"java_running\":true},\"minecraft\":{}}").getAsJsonObject())
                .get("report.players.online").orElseThrow()).doubleValue());
        assertEquals(0.0, ((Number) FactsBuilder.serverReportBag(JsonParser.parseString(
                "{\"flags\":{\"java_running\":true},\"minecraft\":{\"players_online_now\":0}}").getAsJsonObject())
                .get("report.players.online").orElseThrow()).doubleValue());
    }

    @Test
    void unknownJavaNote() {
        JsonObject f = build("{\"flags\":{\"java_running_unknown\":true},\"minecraft\":{}}");
        assertEquals("Could not tell whether the server is running.",
                f.getAsJsonObject("health").get("java_running_note").getAsString());
    }

    // ------------------------------------------------------------------ session close, OOM, crash

    @Test
    void sessionAttach() {
        JsonObject f = build("{\"flags\":{\"java_running\":false},"
                + "\"minecraft\":{\"last_log_time\":\"2026-07-28T10:00:00Z\"},"
                + "\"events\":[{\"type\":\"session_close\",\"subtype\":\"other\",\"detail\":\"x\"}]}");
        assertEquals("A user session closed around the time the server stopped — common when the panel runs inside SSH/su.",
                msg(f, "issue.session.attach"));
    }

    @Test
    void sessionAttachHistoricalPlural() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{\"last_log_time\":\"2026-07-28T10:00:00Z\"},"
                + "\"events\":[{\"type\":\"session_close\",\"subtype\":\"su_crafty\",\"time\":\"2026-07-28T09:00:00Z\"},"
                + "{\"type\":\"session_close\",\"subtype\":\"su_crafty\",\"time\":\"2026-07-28T09:30:00Z\"}]}");
        assertEquals("Crafty su session closed (2 instances in window) — server has since recovered.",
                msg(f, "issue.session.attach-historical"));
        String quote = issue(f, "issue.session.attach-historical").getAsJsonArray("evidence").get(0)
                .getAsJsonObject().get("quote").getAsString();
        assertTrue(quote.startsWith("2 su crafty session close(s): "), quote);
    }

    @Test
    void sessionAttachHistoricalSingular() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{\"last_log_time\":\"2026-07-28T10:00:00Z\"},"
                + "\"events\":[{\"type\":\"session_close\",\"subtype\":\"su_crafty\",\"time\":\"2026-07-28T09:00:00Z\"}]}");
        assertEquals("Crafty su session closed (1 instance in window) — server has since recovered.",
                msg(f, "issue.session.attach-historical"));
        String quote = issue(f, "issue.session.attach-historical").getAsJsonArray("evidence").get(0)
                .getAsJsonObject().get("quote").getAsString();
        assertTrue(quote.startsWith("1 su crafty session close(s): "), quote);
    }

    @Test
    void outOfMemory() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{\"oom_in_logs\":true}}");
        assertEquals("Out-of-memory condition detected in logs or kernel journal.", msg(f, "issue.memory.oom"));
    }

    @Test
    void crashReportWithoutAndWithLabel() {
        JsonObject plain = build("{\"flags\":{\"java_running\":true},\"minecraft\":{\"new_crash_reports\":["
                + "{\"file\":\"crash-a.txt\"},{\"file\":\"crash-b.txt\"}]}}");
        assertEquals("New crash report(s) in lookback window: crash-a.txt, crash-b.txt", msg(plain, "issue.crash.report-waiting"));
        JsonObject labelled = build("{\"flags\":{\"java_running\":true},\"minecraft\":{\"new_crash_reports\":["
                + "{\"file\":\"crash-a.txt\",\"summary\":\"Ticking entity\"}]}}");
        String m = msg(labelled, "issue.crash.report-waiting");
        assertEquals("New crash report(s) in lookback window: crash-a.txt — Latest: Ticking entity", m);
    }

    @Test
    void modUpdateConflictDefaultSentence() throws Exception {
        Class<?> ctxClass = Class.forName("dev.mcstatus.watchtower.core.analyze.FactsBuilder$IssueContext");
        java.lang.reflect.Constructor<?> ctor = ctxClass.getDeclaredConstructor(JsonArray.class, java.util.Set.class);
        ctor.setAccessible(true);
        JsonArray issues = new JsonArray();
        Object ctx = ctor.newInstance(issues, new java.util.HashSet<String>());
        Method m = FactsBuilder.class.getDeclaredMethod("addModUpdateConflictIssue", ctxClass, JsonArray.class,
                JsonObject.class, JsonArray.class, GatheredInputs.class, JsonObject.class, LimitResolver.class);
        m.setAccessible(true);
        JsonArray recs = JsonParser.parseString("[{\"mod_id\":\"x\",\"category\":\"recipe_compat\"}]").getAsJsonArray();
        m.invoke(null, ctx, recs, new JsonObject(), null, null, null, LimitResolver.bookOnly(RulebookService.builtin().current()));
        assertEquals(1, issues.size());
        assertEquals("Mod version or compat conflict detected.",
                issues.get(0).getAsJsonObject().get("message").getAsString());
    }

    @Test
    void oomHeapAndNative() {
        JsonObject heap = build("{\"flags\":{\"java_running\":true},\"minecraft\":{\"new_crash_reports\":["
                + "{\"file\":\"c.txt\",\"exception\":\"java.lang.OutOfMemoryError: Java heap space\"}]}}");
        assertEquals("Java ran out of heap memory (the game's main memory).", msg(heap, "issue.memory.oom-heap"));
        JsonObject nat = build("{\"flags\":{\"java_running\":true},\"minecraft\":{\"new_crash_reports\":["
                + "{\"file\":\"c.txt\",\"exception\":\"java.lang.OutOfMemoryError: Direct buffer memory\"}]}}");
        assertEquals("Java ran out of memory outside the heap (direct buffers, threads or native memory).",
                msg(nat, "issue.memory.oom-native"));
        JsonObject meta = build("{\"flags\":{\"java_running\":true},\"minecraft\":{\"new_crash_reports\":["
                + "{\"file\":\"c.txt\",\"exception\":\"java.lang.OutOfMemoryError: Metaspace\"}]}}");
        assertEquals("Java ran out of Metaspace, the memory that holds loaded classes. Raising -Xmx will not fix it.",
                msg(meta, "issue.memory.oom-metaspace"));
        assertNull(issue(meta, "issue.memory.oom-heap"));
        assertNull(issue(meta, "issue.memory.oom-native"));
    }

    // ------------------------------------------------------------------ disk, memory, tick

    @Test
    void diskAndMemory() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},"
                + "\"system\":{\"disk_use_pct\":91.6,\"mem_available_gb\":1.4}}");
        assertEquals("Disk usage is 92% on the server volume.", msg(f, "issue.disk.high"));
        assertEquals("Only ~1 GB RAM available.", msg(f, "issue.memory.low"));
    }

    private static Double availPct(String stagingJson) {
        JsonObject staging = JsonParser.parseString(stagingJson).getAsJsonObject();
        return FactsBuilder.hostReportBag(staging).get("report.memory.available_pct")
                .map(v -> ((Number) v).doubleValue()).orElse(null);
    }

    @Test
    void availablePctIsComputedFromTotal() {
        String head = "{\"flags\":{\"java_running\":true},\"minecraft\":{},\"system\":{";
        String low = head + "\"mem_available_gb\":1.0,\"mem_total_gb\":8.0}}";
        assertEquals(12.5, availPct(low), 0.001);
        assertNotNull(issue(build(low), "issue.memory.low"));
        // 1.5 of 8 is 18.75%: not low any more.
        assertNull(issue(build(head + "\"mem_available_gb\":1.5,\"mem_total_gb\":8.0}}"), "issue.memory.low"));
        // No total (or a zero total): no percent, the GB line alone decides as before.
        assertNull(availPct(head + "\"mem_available_gb\":1.0}}"));
        assertNull(availPct(head + "\"mem_available_gb\":1.0,\"mem_total_gb\":0}}"));
        assertNotNull(issue(build(head + "\"mem_available_gb\":1.0,\"mem_total_gb\":0}}"), "issue.memory.low"));
        // C-9: in a container the total is the cgroup limit and the free figure is the host's: no percent.
        String cg = head + "\"ram_source\":\"cgroup_v2\",\"mem_total_gb\":4.0,\"mem_available_gb\":20.0}}";
        assertNull(availPct(cg));
        assertNull(issue(build(cg), "issue.memory.low"));
        String lowCg = head + "\"ram_source\":\"cgroup_v2\",\"mem_total_gb\":64.0,\"mem_available_gb\":1.5}}";
        assertNull(availPct(lowCg));
        assertNotNull(issue(build(lowCg), "issue.memory.low"));
        // The same numbers without a cgroup source (the /proc MemTotal path): the percent is written.
        assertEquals(50.0, availPct(head + "\"mem_total_gb\":4.0,\"mem_available_gb\":2.0}}"), 0.001);
    }

    @Test
    void tickLagSessionAndHistorical() {
        JsonObject s = build("{\"flags\":{\"java_running\":true},\"minecraft\":{\"cant_keep_up_session_count\":7}}");
        assertEquals("'Can't keep up' appeared 7 time(s) in the current session.", msg(s, "issue.lag.cant-keep-up"));
        JsonObject h = build("{\"flags\":{\"java_running\":true},"
                + "\"minecraft\":{\"cant_keep_up_session_count\":0,\"cant_keep_up_historical_count\":6}}");
        assertEquals("'Can't keep up' appeared 6 time(s) in logs (before current session).", msg(h, "issue.lag.cant-keep-up"));
    }

    @Test
    void tpsNineteenRaisesNoRowAndCostsNoGrade() {
        // D10: the TPS band is 18 (warn) and 16 (danger). 19.0 is calm, so it raises nothing and the issue list
        // (the grade reads only the issue list) is the same as for 20.0. The tps-low rule has one severity.
        String head = "{\"flags\":{\"java_running\":true},\"minecraft\":{\"tps\":{\"overworld\":{\"tps\":";
        JsonObject calm = build(head + "20.0}}}}");
        JsonObject nineteen = build(head + "19.0}}}}");
        assertEquals(java.util.List.of(), java.util.stream.StreamSupport
                .stream(nineteen.getAsJsonArray("issues").spliterator(), false)
                .map(e -> e.getAsJsonObject().get("id").getAsString())
                .filter("issue.lag.tps-low"::equals).toList());
        assertEquals(calm.getAsJsonArray("issues").toString(), nineteen.getAsJsonArray("issues").toString());
        assertEquals("warning", issue(build(head + "17.0}}}}"), "issue.lag.tps-low").get("severity").getAsString());
        assertEquals("warning", issue(build(head + "15.0}}}}"), "issue.lag.tps-low").get("severity").getAsString());
    }

    @Test
    void msptAndTps() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{\"tps\":{\"overworld\":"
                + "{\"mspt\":62.34,\"tps\":17.256}}}}");
        assertEquals("Ticks are slow right now: each one takes 62.3 ms, and a healthy tick is under 50 ms.",
                msg(f, "issue.lag.mspt-now"));
        assertEquals("Current TPS is 17.26 (warn < 18.0).", msg(f, "issue.lag.tps-low"));
    }

    @Test
    void diskFillProjectedDefault() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},\"optional\":{\"disk_projection\":"
                + "{\"verdict\":\"filling\",\"confidence\":\"high\",\"days_until_full\":3.0}},"
                + "\"thresholds\":{\"disk_fill_warn_days\":14.0}}");
        assertEquals("Disk projected to fill within 14 days.", msg(f, "issue.disk.fill-projected"));
    }

    /** R11 A1: the report raiser reads limit.disk.fill_warning_days (3): warning inside three days, info past it. */
    @Test
    void diskFillSeverityFollowsTheLimit() {
        String head = "{\"flags\":{\"java_running\":true},\"minecraft\":{},\"optional\":{\"disk_projection\":"
                + "{\"verdict\":\"filling\",\"confidence\":\"high\",\"days_until_full\":";
        String tail = "}},\"thresholds\":{\"disk_fill_warn_days\":14.0}}";
        assertEquals("warning", issue(build(head + "3.0" + tail), "issue.disk.fill-projected")
                .get("severity").getAsString());
        assertEquals("info", issue(build(head + "3.5" + tail), "issue.disk.fill-projected")
                .get("severity").getAsString());
    }

    // ------------------------------------------------------------------ client-only recs

    @Test
    void clientOnlyRecommendations() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},\"optional\":{"
                + "\"client_only_mods_summary\":{\"likely_removable_count\":2,\"test_remove_count\":1}}}");
        JsonObject a = rec(f, "client_only_mods");
        assertEquals("Some mods on the server look like mods for the game client. A client-only mod that loads fine is not a problem.", a.get("why").getAsString());
        assertEquals("No fix is needed. Optional: back up the server first, then remove the ones no other mod needs (see CLIENT-ONLY MODS ON SERVER).",
                a.get("fix").getAsString());
        assertEquals("If you remove any, remove one at a time and restart to check.", a.get("install_hint").getAsString());
        assertEquals("info", a.get("severity").getAsString());
        assertEquals("informational", a.get("worry_level").getAsString());
        assertFalse(a.get("action_needed").getAsBoolean());
        JsonObject b = rec(f, "client_only_mods_test");
        assertEquals("Some mods could not be classified confidently as client-only.", b.get("why").getAsString());
        assertEquals("No fix is needed. Optional: back up the server first, then try without them one at a time.",
                b.get("fix").getAsString());
    }

    // ------------------------------------------------------------------ mod issues

    @Test
    void modLoadFailedAndSingleConflict() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},\"optional\":{\"mod_log_errors\":["
                + "{\"mod_id\":\"badmod\",\"total\":5,\"by_category\":{\"mod_load_failed\":5}}]}}");
        String fix = rec(f, "badmod").get("fix").getAsString();
        assertEquals("Mod issue(s) detected: badmod: " + fix, msg(f, "issue.mod.load-failed"));
        JsonObject r = rec(f, "badmod");
        String expected = r.has("action_detail") ? r.get("action_detail").getAsString() : fix;
        assertEquals(expected, msg(f, "issue.mod.update-conflict"));
    }

    @Test
    void modLoadFailedJoinsSeveralWithPipe() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},\"optional\":{\"mod_log_errors\":["
                + "{\"mod_id\":\"badmod\",\"total\":9,\"by_category\":{\"mod_load_failed\":9}},"
                + "{\"mod_id\":\"othermod\",\"total\":5,\"by_category\":{\"mod_load_failed\":5}}]}}");
        String m = msg(f, "issue.mod.load-failed");
        assertTrue(m.startsWith("Mod issue(s) detected: badmod: "), m);
        assertTrue(m.contains(" | othermod: "), m);
        assertEquals("2 mod update or compat conflicts — see Mods tab for actions.", msg(f, "issue.mod.update-conflict"));
    }

    @Test
    void createFlywheelPairDetail() throws Exception {
        Method m = FactsBuilder.class.getDeclaredMethod("ensurePairRelated", JsonObject.class, JsonArray.class, String.class);
        m.setAccessible(true);
        JsonArray mods = JsonParser.parseString("[{\"mod_id\":\"create\",\"id\":\"create\"},{\"mod_id\":\"flywheel\",\"id\":\"flywheel\"}]")
                .getAsJsonArray();
        JsonObject fix = new JsonObject();
        m.invoke(null, fix, mods, "create");
        assertEquals("pair_update", fix.get("action").getAsString());
        assertEquals("Align Create and Flywheel — remove conflicting separate Flywheel jars; Create bundles a matching build.",
                fix.get("action_detail").getAsString());
    }

    // ------------------------------------------------------------------ backups

    @Test
    void backupNotConfigured() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},\"meta\":{\"backup_local_configured\":false}}");
        assertEquals("WatchTower cannot see any backups. Set up regular backups with your host or a backup tool, then tell WatchTower where they go.", msg(f, "issue.backup.not-configured"));
    }

    @Test
    void backupNotFoundLocal() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},"
                + "\"meta\":{\"backup_local_configured\":true},\"optional\":{\"last_backup\":{\"status\":\"not_found\"}}}");
        assertEquals("No backup archive found.", msg(f, "issue.backup.not-found"));
    }

    @Test
    void backupExternalMissing() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},"
                + "\"meta\":{\"backup_external_configured\":true},"
                + "\"optional\":{\"backup_external\":{\"configured\":true,\"status\":\"missing\"}}}");
        assertEquals("No external backup heartbeat received yet.", msg(f, "issue.backup.not-found"));
    }

    @Test
    void backupExternalFailedDefaultAndDetail() {
        JsonObject d = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},"
                + "\"meta\":{\"backup_external_configured\":true},"
                + "\"optional\":{\"backup_external\":{\"configured\":true,\"status\":\"failed\"}}}");
        assertEquals("External backup reported failure.", msg(d, "issue.backup.not-found"));
        JsonObject e = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},"
                + "\"meta\":{\"backup_external_configured\":true},"
                + "\"optional\":{\"backup_external\":{\"configured\":true,\"status\":\"failed\",\"detail\":\"disk full\"}}}");
        assertEquals("disk full", msg(e, "issue.backup.not-found"));
    }

    @Test
    void backupExternalStale() {
        JsonObject withSource = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},"
                + "\"meta\":{\"backup_external_configured\":true},\"optional\":{\"backup_external\":"
                + "{\"configured\":true,\"status\":\"stale\",\"stale\":true,\"age_days\":3.25,\"source\":\"restic\"}}}");
        assertEquals("External backup is 3.3 days old (warn > 7 days): restic", msg(withSource, "issue.backup.stale"));
        JsonObject bare = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},"
                + "\"meta\":{\"backup_external_configured\":true},\"optional\":{\"backup_external\":"
                + "{\"configured\":true,\"status\":\"stale\",\"stale\":true}}}");
        assertEquals("External backup is ? days old (warn > 7 days)", msg(bare, "issue.backup.stale"));
    }

    @Test
    void backupLocalStale() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},"
                + "\"meta\":{\"backup_local_configured\":true},\"optional\":{\"last_backup\":"
                + "{\"status\":\"success\",\"stale\":true,\"age_days\":9.54,\"warn_days\":5,\"path\":\"/b/world.zip\"}}}");
        assertEquals("Newest backup is 9.54 days old (warn > 5 days): /b/world.zip", msg(f, "issue.backup.stale"));
        JsonObject bare = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},"
                + "\"meta\":{\"backup_local_configured\":true},\"optional\":{\"last_backup\":"
                + "{\"status\":\"success\",\"stale\":true}}}");
        assertEquals("Newest backup is ? days old (warn > 7 days): ?", msg(bare, "issue.backup.stale"));
    }

    @Test
    void backupOlderThan24Hours() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},"
                + "\"meta\":{\"backup_local_configured\":true},\"optional\":{\"last_backup\":"
                + "{\"status\":\"success\",\"age_hours\":30.0}}}");
        assertEquals("No backup in the last 24 hours.", msg(f, "issue.backup.stale"));
    }

    // ------------------------------------------------------------------ pregen

    @Test
    void dhPregenStallAndThrottle() {
        JsonObject s = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},\"optional\":{\"dh_pregen\":"
                + "{\"hours_since_last\":3.25,\"pregen_paused\":false,\"pregen_active\":false}}}");
        assertEquals("DH pregen last logged 3.3h ago — may be paused or stalled.", msg(s, "issue.pregen.dh-stall"));
        JsonObject both = build("{\"flags\":{\"java_running\":true},\"minecraft\":{\"worst_tick_lag_ms\":6200.0},"
                + "\"system\":{\"host_cpu_pct_now\":97.2},\"optional\":{\"dh_pregen\":{\"pregen_active\":true}}}");
        assertEquals("DH pregen active during high load (CPU 97%, tick lag 6200ms) — consider throttling.",
                msg(both, "issue.pregen.dh-throttle"));
        JsonObject cpu = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},"
                + "\"system\":{\"host_cpu_pct_now\":99.0},\"optional\":{\"dh_pregen\":{\"pregen_active\":true}}}");
        assertEquals("DH pregen active during high load (CPU 99%) — consider throttling.",
                msg(cpu, "issue.pregen.dh-throttle"));
    }

    @Test
    void chunkyStallActiveAndPaused() {
        JsonObject a = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},\"optional\":{\"chunky_pregen\":"
                + "{\"hours_since_last\":0.5,\"pregen_active\":true}}}");
        assertEquals("Chunky pregen has not logged progress for 30 minutes.", msg(a, "issue.pregen.chunky-stall"));
        JsonObject p = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},\"optional\":{\"chunky_pregen\":"
                + "{\"hours_since_last\":2.25,\"pregen_active\":false,\"pregen_paused\":true,\"last\":{\"quote\":\"x\"}}}}");
        assertEquals("Chunky pregen last logged 2.3h ago — may be paused or stalled.", msg(p, "issue.pregen.chunky-stall"));
    }

    @Test
    void chunkyDegradedFloorAndAverage() {
        JsonObject floor = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},\"optional\":{\"chunky_pregen\":"
                + "{\"hours_since_last\":0.01,\"pregen_active\":true,\"last\":{\"rate\":2.0}}}}");
        assertEquals("Chunky rate 2.0 cps is below 5.0 cps floor.", msg(floor, "issue.pregen.chunky-degraded"));
        JsonObject avg = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},\"optional\":{\"chunky_pregen\":"
                + "{\"hours_since_last\":0.01,\"pregen_active\":true,\"cps_avg\":20.0,\"last\":{\"rate\":6.0}}}}");
        assertEquals("Chunky rate 6.0 cps is below 50% of recent average (20.0 cps).",
                msg(avg, "issue.pregen.chunky-degraded"));
    }

    @Test
    void pregenChunkErrorsIsAWarningWithSteps() {
        String doc = "{\"flags\":{\"java_running\":true},\"optional\":{\"chunky_pregen\":"
                + "{\"hours_since_last\":0.01,\"pregen_active\":true,\"chunk_gen_failures\":%d,\"last\":{\"rate\":9.0}}}}";
        JsonObject three = build(String.format(doc, 3));
        assertEquals("warning", issue(three, "issue.pregen.chunk-errors").get("severity").getAsString());
        assertNull(issue(build(String.format(doc, 2)), "issue.pregen.chunk-errors"));
        String steps = "";
        for (var rule : RulebookService.builtin().current().rules()) {
            if (rule.id().equals("issue.pregen.chunk-errors")) {
                steps = String.valueOf(rule.textSpec().get("fix_steps"));
            }
        }
        for (String step : new String[] {"Pause Chunky with /chunky pause, then check latest.log for the first error.",
                "Back up the world first.", "If the error names a mod, update or remove that mod before you restart the pregeneration."}) {
            assertTrue(steps.contains(step), step);
        }
    }

    @Test
    void chunkyThrottleAndFailures() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{\"worst_tick_lag_ms\":7000.0},"
                + "\"system\":{\"host_cpu_pct_now\":98.0},\"optional\":{\"chunky_pregen\":"
                + "{\"hours_since_last\":0.01,\"pregen_active\":true,\"chunk_gen_failures\":4,\"last\":{\"rate\":9.0}}}}");
        assertEquals("Chunky pregen active during high load (CPU 98%, tick lag 7000ms) — consider pausing.",
                msg(f, "issue.pregen.chunky-throttle"));
        assertEquals("4 chunk generation failures logged during Chunky pregen.", msg(f, "issue.pregen.chunk-errors"));
        JsonObject lag = build("{\"flags\":{\"java_running\":true},\"minecraft\":{\"worst_tick_lag_ms\":7000.0},"
                + "\"optional\":{\"chunky_pregen\":{\"hours_since_last\":0.01,\"pregen_active\":true,\"last\":{\"rate\":9.0}}}}");
        assertEquals("Chunky pregen active during high load (tick lag 7000ms) — consider pausing.",
                msg(lag, "issue.pregen.chunky-throttle"));
    }

    // ------------------------------------------------------------------ reboot message

    @Test
    void rebootMessages() throws Exception {
        Method m = FactsBuilder.class.getDeclaredMethod("buildRebootIssueMessage", String.class, String.class);
        m.setAccessible(true);
        assertEquals("Machine rebooted at 10:00", m.invoke(null, "10:00", ""));
        assertEquals("Machine rebooted at 10:00 — kernel boot", m.invoke(null, "10:00", "kernel boot"));
        assertEquals("System reboot recorded during lookback window — kernel boot", m.invoke(null, "", "kernel boot"));
        assertEquals("System reboot recorded during lookback window.", m.invoke(null, "", ""));
        assertEquals("System reboot recorded during lookback window.", m.invoke(null, null, null));
    }

    @Test
    void rebootIssueFromEvent() {
        JsonObject f = build("{\"flags\":{\"java_running\":true},\"minecraft\":{},\"events\":["
                + "{\"type\":\"reboot\",\"time\":\"2026-07-28T10:00:00Z\",\"detail\":\"kernel boot\"}]}");
        assertEquals("Machine rebooted at 2026-07-28T10:00:00Z — kernel boot", msg(f, "issue.host.manual-reboot"));
    }

    // ------------------------------------------------------------------ recommended actions

    @Test
    void actionLists() {
        assertEquals(List.of("Start the server from your panel or service manager.",
                "Check full report for last log lines and crash reports."), actions("issue.server.down"));
        assertEquals(List.of(
                "Server stopped without a clean 'Stopping server' message — likely crash, hang, or process kill.",
                "Avoid running the server attached to an SSH terminal; use systemd, screen, or tmux.",
                "Check panel/service logs and kernel OOM entries in the full report."), actions("issue.server.abnormal-stop"));
        assertEquals(List.of("Panel or server process may be tied to an SSH/su session that closed.",
                "Run Crafty/your panel as a systemd service so disconnects do not kill Minecraft."),
                actions("issue.session.attach"));
        assertEquals(List.of("A past su/SSH session kill was recorded in this window — ensure Crafty runs as a service."),
                actions("issue.session.attach-historical"));
        assertEquals(List.of("Review JVM heap (-Xmx) and reduce chunk loaders / pregen aggressiveness.",
                "Check for OutOfMemoryError or kernel OOM lines in the full report."), actions("issue.memory.oom"));
        assertEquals(List.of("Back up the server first. Raise -Xmx only if the machine still has free RAM after it; leave about 1 to 1.5 GB for the operating system.",
                "If it comes back after a bigger -Xmx, a mod may be leaking memory: take a Spark heap summary (/spark heapsummary) and look at the top entries."), actions("issue.memory.oom-heap"));
        assertEquals(List.of("Do not raise -Xmx first. If the error says \"unable to create native thread\", the machine either ran out of memory or hit a limit on how many threads or processes the server may start. Ask your host about the process limit, and check free RAM. If it says \"Direct buffer memory\", check -XX:MaxDirectMemorySize and free RAM.",
                "Review mods that allocate off-heap buffers; prefer FerriteCore / ModernFix guidance."),
                actions("issue.memory.oom-native"));
        assertEquals(List.of("Raising -Xmx will not help. Check -XX:MaxMetaspaceSize in your start flags and raise it or remove it.",
                "If you did not set it, a mod may be loading classes without end. Look at the mods added before the crashes began."),
                actions("issue.memory.oom-metaspace"));
        assertEquals(List.of("Stop the server. Move the mod's jar out of mods/ (keep a copy if you want to report it). Scan the machine. From a different device, change the passwords for the server, panel, SSH and any account used on that machine. Start the server only after that.",
                "Turn on two-step sign-in (2FA) for those accounts. If the scan finds anything, rebuild the machine from a clean install."),
                actions("issue.security.backdoor-mod"));
        assertEquals(List.of("A mod failed to load. Open the Mods page to see which one, and read the lines under the error in latest.log."), actions("issue.mod.load-failed"));
        assertEquals(List.of("Update or align mod versions cited in Mods → Update conflicts.",
                "If updates do not help, back up the server, then move one conflicting mod out of mods/ and start again. Check that no other mod needs it first."),
                actions("issue.mod.update-conflict"));
        assertEquals(List.of("Open the new crash report under crash-reports/ and address the mod or config cited.",
                "Acknowledge each report after review so health reflects current risk."), actions("issue.crash.report-waiting"));
        assertEquals(List.of("Configure automated world backups in your control panel.",
                "Verify BACKUP_DIR in watchtower/watchtower.conf points to where archives are stored."),
                actions("issue.backup.not-found"));
        assertEquals(List.of("Set BACKUP_DIR in watchtower/watchtower.conf to your panel backup folder.",
                "Enable scheduled backups in Crafty or your panel."), actions("issue.backup.not-configured"));
        assertEquals(List.of("Free disk space on the server volume; world backups and logs can fill the disk."),
                actions("issue.disk.high"));
        assertEquals(List.of("Prune old logs, crash reports, and local backups on the server volume.",
                "Expand the volume or move large worlds/backups off the primary disk.",
                "Check dimension growth on Insights → Storage if the world is the main driver."),
                actions("issue.disk.fill-projected"));
        assertEquals(List.of("Available system RAM is low — reduce heap, players, or loaded chunks."), actions("issue.memory.low"));
        assertEquals(List.of("Check Live → GC health for pause % of wall and heap pressure.",
                "Heap-bound: raise -Xmx (leave OS headroom) or find a leak; GC-bound: adopt Paper/flags.sh Aikar G1 flags (Xms=Xmx) or fix ≥12G overrides.",
                "Confirm with /spark gcmonitor; do not throw RAM at single-thread/mod lag."), actions("issue.gc.pressure"));
        assertEquals(List.of("Server logged 'Can't keep up' warnings — reduce MSPT load, factories, or view distance."),
                actions("issue.lag.cant-keep-up"));
        assertEquals(List.of("Run a Spark profile while the server is slow to see what is using the time. If it stays slow, lower the simulation distance or the number of loaded chunks."),
                actions("issue.lag.mspt-now"));
        assertEquals(List.of("TPS is below 20 — investigate tick time (MSPT), entity counts, and chunk loaders."),
                actions("issue.lag.tps-low"));
        assertEquals(List.of("Consider: dh pregen stop minecraft:overworld — high CPU or tick lag during DH pregen.",
                "Resume pregen when load drops: dh pregen start minecraft:overworld"), actions("issue.pregen.dh-throttle"));
        assertEquals(List.of("Nothing has been written to latest.log for a while. If nobody is online this is normal. If players say the server is frozen, check whether the Java process uses CPU, and try /spark tps or a console command."),
                actions("issue.log.stale"));
        assertEquals(List.of("Management panel is not running — restart the panel service before using the web UI."),
                actions("issue.panel.down"));
        assertEquals(List.of("The machine restarted during this period. If you did not plan it, check for power loss or automatic updates, and make sure the server starts on boot."), actions("issue.host.manual-reboot"));
        assertEquals(List.of("DH pregen has not logged progress recently — run /dh pregen status in console."),
                actions("issue.pregen.dh-stall"));
        assertEquals(List.of("Run /dh pregen status in console to confirm progress and resume if needed."),
                actions("DH_PREGEN_INFO"));
        assertEquals(List.of("Run /chunky progress. If it is paused, run /chunky continue. If it stays stuck, stop the server cleanly, then start it and continue."),
                actions("issue.pregen.chunky-stall"));
        assertEquals(List.of("Chunky generation rate is low — check CPU, mods, and chunk errors in logs."),
                actions("issue.pregen.chunky-degraded"));
        assertEquals(List.of("Consider /chunky pause while tick lag or CPU is high, then continue when load drops."),
                actions("issue.pregen.chunky-throttle"));
        assertEquals(List.of("Chunk generation errors during pregen. Pause Chunky with /chunky pause, then check latest.log for the first error.",
                "Back up the world first.",
                "If the error names a mod, update or remove that mod before you restart the pregeneration."),
                actions("issue.pregen.chunk-errors"));
        assertNull(actions("NO_SUCH_ISSUE"));
    }

    @Test
    void actionListsCoverEveryIssueIdExactlyOnce() {
        List<String> ids = new ArrayList<>(List.of("issue.server.down", "issue.server.abnormal-stop", "issue.session.attach",
                "issue.session.attach-historical", "issue.memory.oom", "issue.memory.oom-heap", "issue.memory.oom-native", "issue.memory.oom-metaspace", "issue.security.backdoor-mod",
                "issue.mod.load-failed", "issue.mod.update-conflict", "issue.crash.report-waiting", "issue.backup.not-found",
                "issue.backup.not-configured", "issue.disk.high", "issue.disk.fill-projected", "issue.memory.low", "issue.gc.pressure", "issue.lag.cant-keep-up",
                "issue.lag.mspt-now", "issue.lag.tps-low", "issue.pregen.dh-throttle", "issue.log.stale", "issue.panel.down", "issue.host.manual-reboot",
                "issue.pregen.dh-stall", "DH_PREGEN_INFO", "issue.pregen.chunky-stall", "issue.pregen.chunky-degraded",
                "issue.pregen.chunky-throttle", "issue.pregen.chunk-errors"));
        for (String id : ids) {
            assertNotNull(actions(id), id);
        }
        assertEquals(31, ids.size());
    }

    // ------------------------------------------------------------------ R15b task 11: rule ids only

    /** The one Java-only key {@code actions()} still answers: it has no rule (R11 D14, R15b D10). */
    private static final String NON_RULE_KEY = "DH_PREGEN_INFO";

    /** Each old upper-case id that had an action list before R15b task 11, and the report rule id that replaced it. */
    private static Map<String, String> headActionIds() {
        Map<String, String> m = new LinkedHashMap<>();
        for (String old : List.of("SERVER_DOWN", "ABNORMAL_STOP", "SESSION_ATTACH", "SESSION_ATTACH_HISTORICAL",
                "OOM", "OOM_HEAP", "OOM_NATIVE", "SECURITY_BACKDOOR_MOD", "MOD_LOAD_FAILED", "MOD_UPDATE_CONFLICT",
                "CRASH_REPORT", "BACKUP_NOT_FOUND", "BACKUP_NOT_CONFIGURED", "DISK_HIGH", "DISK_FILL_PROJECTED",
                "MEM_LOW", "GC_PRESSURE", "TICK_LAG", "MSPT_HIGH", "TPS_LOW", "DH_PREGEN_THROTTLE", "LOG_STALE",
                "PANEL_DOWN", "MANUAL_REBOOT", "DH_PREGEN_STALL", "CHUNKY_PREGEN_STALL", "CHUNKY_PREGEN_DEGRADED",
                "CHUNKY_PREGEN_THROTTLE", "CHUNK_GEN_DURING_PREGEN")) {
            m.put(old, IssueIdMoves.reportId(old));
        }
        return m;
    }

    private static String factsBuilderSource() throws IOException {
        Path cwd = Path.of("").toAbsolutePath();
        String rel = "src/main/java/dev/mcstatus/watchtower/core/analyze/FactsBuilder.java";
        for (Path root : new Path[] {cwd, cwd.resolve("watchtower-core"), cwd.resolve("../watchtower-core")}) {
            Path p = root.resolve(rel);
            if (Files.exists(p)) {
                return Files.readString(p, StandardCharsets.UTF_8);
            }
        }
        throw new IOException("FactsBuilder.java not found from " + cwd);
    }

    @Test
    void noOldIdLeft() throws IOException {
        String src = factsBuilderSource();
        assertFalse(src.contains("IssueIdMoves"), "FactsBuilder.java still calls IssueIdMoves");
        Set<String> olds = new TreeSet<>();
        for (String target : IssueIdMoves.fixedTargets()) {
            olds.addAll(IssueIdMoves.legacyIds(target));
        }
        olds.addAll(headActionIds().keySet());
        assertTrue(olds.size() >= 40, "too few old ids from the move table: " + olds);
        List<String> left = new ArrayList<>();
        for (String old : olds) {
            if (!old.equals(NON_RULE_KEY) && src.contains("\"" + old + "\"")) {
                left.add(old);
            }
        }
        assertEquals(List.of(), left, "old upper-case issue id literals left in FactsBuilder.java");
    }

    @Test
    void actionsByRuleId() {
        Map<String, String> ids = headActionIds();
        assertEquals(29, ids.size());
        assertEquals("issue.lag.cant-keep-up", ids.get("TICK_LAG"));
        assertEquals("issue.lag.mspt-now", ids.get("MSPT_HIGH"));
        for (Map.Entry<String, String> e : ids.entrySet()) {
            assertNotNull(actions(e.getValue()), e.getValue());
            assertNull(actions(e.getKey()), e.getKey() + " still answers by its old id");
        }
        // The live halves of the split ids have no report actions; they never had any.
        for (String live : List.of("issue.lag.tick", "issue.lag.mspt-high", "issue.disk.jump")) {
            assertNull(actions(live), live);
        }
        assertNotNull(actions(NON_RULE_KEY));
        assertEquals(NON_RULE_KEY, FactsBuilder.DH_PREGEN_INFO);
    }

    @Test
    void historicalIdsAreRuleIds() throws IOException {
        assertEquals(Set.of("issue.crash.report-waiting", "issue.host.manual-reboot",
                "issue.session.attach-historical"), FactsBuilder.HISTORICAL_ISSUE_IDS);
        String src = factsBuilderSource();
        int at = src.indexOf("HISTORICAL_ISSUE_IDS = Set.of(");
        assertTrue(at >= 0, "HISTORICAL_ISSUE_IDS declaration not found");
        String decl = src.substring(at, src.indexOf(");", at));
        assertFalse(decl.contains("reportId("), "HISTORICAL_ISSUE_IDS still maps old ids: " + decl);
    }
}
