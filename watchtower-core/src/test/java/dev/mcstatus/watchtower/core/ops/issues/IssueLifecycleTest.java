package dev.mcstatus.watchtower.core.ops.issues;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.DetectorSettings;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The lifecycle: hold-down, supersede, evaluated keys, windows, clean boot. Time comes from the pass. */
class IssueLifecycleTest {

    private static final Instant T0 = Instant.parse("2026-11-08T12:00:00Z");

    private static final IssueLifecycle LIFE =
            new IssueLifecycle(LimitResolver.bookOnly(RulebookService.builtin().current()));

    private static String at(long minutes) {
        return T0.plusSeconds(minutes * 60).toString();
    }

    private static IssuesLiveRecord row(String key) {
        return IssuesLiveRecord.builder().id(key).key(key).severity("warning").message("m " + key)
                .evidenceFingerprint("fp").build();
    }

    private static JsonObject ops(String... blocks) {
        JsonObject o = new JsonObject();
        for (String b : blocks) {
            o.add(b, new JsonObject());
        }
        return o;
    }

    private static Pass.Builder live(String nowIso, JsonObject ops, IssuesLiveRecord... detected) {
        return Pass.builder(IssueKeys.LIVE, IssueKeys.LIVE, nowIso).ops(ops).detected(List.of(detected));
    }

    private static IssuesLiveRecord only(List<IssuesLiveRecord> rows, String key) {
        List<IssuesLiveRecord> hit = rows.stream().filter(r -> r.normalizedKey().equals(key)).toList();
        assertEquals(1, hit.size(), key + " rows: " + hit.size());
        return hit.get(0);
    }

    private static void assertBlank(String v, String... label) {
        assertTrue(v == null || v.isEmpty(), (label.length > 0 ? label[0] + ": " : "") + "expected blank, was " + v);
    }

    private static List<IssuesLiveRecord> open(String key, String window) {
        return List.of(row(key).toBuilder().status(IssuesLiveSchema.STATUS_OPEN).window(window)
                .firstSeen(at(-60)).lastSeen(at(-1)).build());
    }

    @Test
    void detectedUpsertsAsToday() {
        List<IssuesLiveRecord> a = LIFE.apply(List.of(), live(at(0), ops("disk_jump"), row("DISK_HIGH")).build());
        IssuesLiveRecord r = only(a, "DISK_HIGH");
        assertEquals("open", r.status());
        assertEquals(at(0), r.firstSeen());
        assertEquals("live", r.window());
        List<IssuesLiveRecord> b = LIFE.apply(a, live(at(5), ops("disk_jump"), row("DISK_HIGH")).build());
        IssuesLiveRecord r2 = only(b, "DISK_HIGH");
        assertEquals(at(0), r2.firstSeen());
        assertEquals(at(5), r2.lastSeen());
        IssuesLiveRecord viaStore = only(
                IssuesLiveStore.upsert(a, row("DISK_HIGH").toBuilder().window("live").build(), at(5)), "DISK_HIGH");
        assertEquals(viaStore.toJson(), r2.toJson());
    }

    @Test
    void oneClearPassKeepsOpen() {
        List<IssuesLiveRecord> a = LIFE.apply(open("DISK_HIGH", "live"), live(at(0), ops("disk_jump")).build());
        IssuesLiveRecord r = only(a, "DISK_HIGH");
        assertEquals("open", r.status());
        assertEquals(1, r.clearPasses());
        assertEquals(at(0), r.clearSince());
    }

    @Test
    void twoClearPassesTenMinutesResolves() {
        List<IssuesLiveRecord> a = LIFE.apply(open("DISK_HIGH", "live"), live(at(0), ops("disk_jump")).build());
        a = LIFE.apply(a, live(at(10), ops("disk_jump")).build());
        IssuesLiveRecord r = only(a, "DISK_HIGH");
        assertEquals("resolved", r.status());
        assertEquals("cleared", r.resolvedReason());
        assertEquals(at(10), r.resolvedAt());
    }

    @Test
    void twoPassesFiveMinutesKeepsOpen() {
        List<IssuesLiveRecord> a = LIFE.apply(open("DISK_HIGH", "live"), live(at(0), ops("disk_jump")).build());
        a = LIFE.apply(a, live(at(5), ops("disk_jump")).build());
        IssuesLiveRecord r = only(a, "DISK_HIGH");
        assertEquals("open", r.status());
        assertEquals(2, r.clearPasses());
        a = LIFE.apply(a, live(at(10), ops("disk_jump")).build());
        assertEquals("resolved", only(a, "DISK_HIGH").status());
    }

    @Test
    void holdDownSurvivesRestart() {
        List<IssuesLiveRecord> a = LIFE.apply(open("DISK_HIGH", "live"), live(at(0), ops("disk_jump")).build());
        List<IssuesLiveRecord> reloaded = a.stream()
                .map(r -> IssuesLiveRecord.fromJson(JsonParser.parseString(r.toJson().toString()).getAsJsonObject()))
                .toList();
        reloaded = LIFE.apply(reloaded, live(at(12), ops("disk_jump")).build());
        assertEquals("resolved", only(reloaded, "DISK_HIGH").status());
    }

    @Test
    void lagFlipSupersedes() {
        List<IssuesLiveRecord> a = LIFE.apply(open("TICK_LAG", "live"),
                live(at(0), ops("lag_issues"), row("MSPT_HIGH")).build());
        IssuesLiveRecord old = only(a, "TICK_LAG");
        assertEquals("resolved", old.status());
        assertEquals("superseded", old.resolvedReason());
        assertEquals("MSPT_HIGH", old.supersededBy());
        assertEquals("open", only(a, "MSPT_HIGH").status());
    }

    @Test
    void liveLagSupersedesReportLagRows() {
        // Another lag row replaced the report's rows; their condition did not clear. Production raises the live lag
        // row through the rule pass with the built-in ids, so this drives that pass.
        List<IssuesLiveRecord> a = new java.util.ArrayList<>(open("issue.lag.cant-keep-up", "report"));
        a.addAll(open("issue.lag.mspt-now", "report"));
        a.addAll(open("issue.lag.tps-low", "report"));
        IssuesLiveRecord tick = builtinRow("issue.lag.tick").toBuilder().status(null).build();
        a = LIFE.apply(a, Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, at(0)).ops(ops("lag_issues"))
                .detected(List.of(tick)).evaluatedKeys(Set.of("ISSUE.LAG.TICK")).build());
        for (String k : List.of("ISSUE.LAG.CANT-KEEP-UP", "ISSUE.LAG.MSPT-NOW", "ISSUE.LAG.TPS-LOW")) {
            IssuesLiveRecord r = only(a, k);
            assertEquals("resolved", r.status(), k);
            assertEquals("superseded", r.resolvedReason(), k);
            assertEquals("issue.lag.tick", r.supersededBy(), k);
        }
        assertEquals("open", only(a, "ISSUE.LAG.TICK").status());
    }

    @Test
    void lagHoldDownIsOnePass() {
        List<IssuesLiveRecord> a = LIFE.apply(open("TICK_LAG", "live"), live(at(0), ops("lag_issues")).build());
        IssuesLiveRecord r = only(a, "TICK_LAG");
        assertEquals("resolved", r.status());
        assertEquals("cleared", r.resolvedReason());
    }

    @Test
    void backupKeysResolveAlone() {
        List<IssuesLiveRecord> start = List.of(
                row("BACKUP_STALE").toBuilder().window("live").build(),
                row("BACKUP_VERIFY_FAILED").toBuilder().window("live").build());
        List<IssuesLiveRecord> a = LIFE.apply(start,
                live(at(0), ops("backups_live"), row("BACKUP_VERIFY_FAILED")).build());
        assertEquals("open", only(a, "BACKUP_STALE").status());
        a = LIFE.apply(a, live(at(10), ops("backups_live"), row("BACKUP_VERIFY_FAILED")).build());
        assertEquals("resolved", only(a, "BACKUP_STALE").status());
        assertEquals("open", only(a, "BACKUP_VERIFY_FAILED").status());
    }

    @Test
    void backupNotFoundMeansOtherBackupKeysNotEvaluated() {
        List<IssuesLiveRecord> a = LIFE.apply(open("BACKUP_STALE", "live"),
                live(at(0), ops("backups_live"), row("BACKUP_NOT_FOUND")).build());
        a = LIFE.apply(a, live(at(30), ops("backups_live"), row("BACKUP_NOT_FOUND")).build());
        IssuesLiveRecord stale = only(a, "BACKUP_STALE");
        assertEquals("open", stale.status());
        assertEquals(0, stale.clearPasses());
    }

    @Test
    void disabledDetectorResolvesAsDetectorOff() {
        DetectorSettings off = new DetectorSettings(false, true, true, true, true, true);
        List<IssuesLiveRecord> a = LIFE.apply(open("CLIENT_ON_SERVER:foo", "live"),
                live(at(0), ops("mods_light")).detectors(off).build());
        IssuesLiveRecord r = only(a, "CLIENT_ON_SERVER:FOO");
        assertEquals("resolved", r.status());
        assertEquals("detector_off", r.resolvedReason());

        List<IssuesLiveRecord> b = LIFE.apply(open("BACKUP_STALE", "live"),
                live(at(0), ops()).backupTracking(false).build());
        assertEquals("detector_off", only(b, "BACKUP_STALE").resolvedReason());
    }

    @Test
    void noInputBlockNotEvaluated() {
        List<IssuesLiveRecord> a = open("CLIENT_ON_SERVER:foo", "live");
        for (int i = 0; i < 4; i++) {
            a = LIFE.apply(a, live(at(i * 20L), ops()).build());
        }
        IssuesLiveRecord r = only(a, "CLIENT_ON_SERVER:FOO");
        assertEquals("open", r.status());
        assertEquals(0, r.clearPasses());
    }

    @Test
    void reportPassLeavesLiveRow() {
        // The report pass never resolves a live-window row.
        List<IssuesLiveRecord> a = open("DISK_HIGH", "live");
        for (int i = 0; i < 3; i++) {
            a = LIFE.apply(a, Pass.builder(IssueKeys.REPORT, IssueKeys.REPORT, at(i * 20L))
                    .evaluatedKeys(Set.of("DISK_HIGH")).build());
        }
        IssuesLiveRecord liveRow = only(a, "DISK_HIGH");
        assertEquals("open", liveRow.status());
        assertEquals(0, liveRow.clearPasses());

        // Ruling Q3: the live pass still resolves a report row for a key it owns.
        List<IssuesLiveRecord> r = open("DISK_HIGH", "report");
        r = LIFE.apply(r, live(at(0), ops("disk_jump")).build());
        assertEquals("open", only(r, "DISK_HIGH").status());
        r = LIFE.apply(r, live(at(10), ops("disk_jump")).build());
        assertEquals("resolved", only(r, "DISK_HIGH").status());
    }

    @Test
    void liveKeepsReportRowOpenWhileLiveConditionPresent() {
        // Task 5 fix round 1 (ruling I1): one row per key until R11. The live pass claims the report's row
        // instead of opening a second one, and keeps it open while the condition is present.
        List<IssuesLiveRecord> r = open("DISK_HIGH", "report");
        for (int i = 0; i < 3; i++) {
            r = LIFE.apply(r, live(at(i * 20L), ops("disk_jump"), row("DISK_HIGH")).build());
        }
        assertEquals(1, r.size());
        IssuesLiveRecord one = only(r, "DISK_HIGH");
        assertEquals("live", one.window());
        assertEquals("open", one.status());
        assertEquals(at(-60), one.firstSeen());
        assertEquals(0, one.clearPasses());
    }

    @Test
    void reportOnlyKeysAreLeftAlone() {
        List<IssuesLiveRecord> r = open("OOM", "report");
        for (int i = 0; i < 3; i++) {
            r = LIFE.apply(r, live(at(i * 20L), ops("lag_issues", "disk_jump", "backups_live")).build());
        }
        assertEquals("open", only(r, "OOM").status());
        assertEquals(0, only(r, "OOM").clearPasses());
    }

    @Test
    void modLoadFailedNeedsCleanBoot() {
        List<IssuesLiveRecord> start = List.of(row("MOD_LOAD_FAILED").toBuilder().window("report")
                .lastSeen(at(0)).firstSeen(at(0)).build());
        // no startup profile: not evaluated
        List<IssuesLiveRecord> a = LIFE.apply(start, live(at(30), ops()).build());
        assertEquals("open", only(a, "MOD_LOAD_FAILED").status());
        // the boot finished before the row was last seen
        JsonObject old = JsonParser.parseString(
                "{\"status\":\"ok\",\"done_at\":\"" + at(-5) + "\",\"errors\":[]}").getAsJsonObject();
        a = LIFE.apply(a, live(at(31), ops()).startupProfile(old).build());
        assertEquals("open", only(a, "MOD_LOAD_FAILED").status());
        // a boot after it, with a mod-load error: not clean
        JsonObject bad = JsonParser.parseString("{\"status\":\"warnings\",\"done_at\":\"" + at(20)
                + "\",\"errors\":[{\"mod_id\":\"x\",\"kind\":\"mod_load_failed\",\"blocking\":true}]}").getAsJsonObject();
        a = LIFE.apply(a, live(at(32), ops()).startupProfile(bad).build());
        assertEquals("open", only(a, "MOD_LOAD_FAILED").status());
        // a clean boot after it: closes on this pass, no hold-down
        JsonObject clean = JsonParser.parseString(
                "{\"status\":\"ok\",\"done_at\":\"" + at(25) + "\",\"errors\":[]}").getAsJsonObject();
        a = LIFE.apply(a, live(at(33), ops()).startupProfile(clean).build());
        IssuesLiveRecord r = only(a, "MOD_LOAD_FAILED");
        assertEquals("resolved", r.status());
        assertEquals("clean_boot", r.resolvedReason());
    }

    private static List<IssuesLiveRecord> reviewedDiskHigh() {
        return List.of(row("DISK_HIGH").toBuilder().window("live")
                .status(IssuesLiveSchema.STATUS_REVIEWED).firstSeen(at(-60)).lastSeen(at(-1)).build());
    }

    /** Was reviewedRowKeepsState: its passes carried no detected row, so the condition had cleared. It stays reviewed only while detected. */
    @Test
    void reviewedRowStaysWhileConditionHolds() {
        List<IssuesLiveRecord> a = reviewedDiskHigh();
        for (int i = 0; i < 3; i++) {
            a = LIFE.apply(a, live(at(i * 20L), ops("disk_jump"), row("DISK_HIGH")).build());
        }
        IssuesLiveRecord r = only(a, "DISK_HIGH");
        assertEquals("reviewed", r.status());
        assertEquals(0, r.clearPasses());
    }

    @Test
    void reviewedRowClosesWhenConditionClears() {
        List<IssuesLiveRecord> a = LIFE.apply(reviewedDiskHigh(), live(at(0), ops("disk_jump")).build());
        a = LIFE.apply(a, live(at(10), ops("disk_jump")).build());
        IssuesLiveRecord r = only(a, "DISK_HIGH");
        assertEquals("resolved", r.status());
        assertEquals("cleared", r.resolvedReason());
    }

    @Test
    void returningConditionOpensUnreviewed() {
        List<IssuesLiveRecord> a = LIFE.apply(reviewedDiskHigh(), live(at(0), ops("disk_jump")).build());
        a = LIFE.apply(a, live(at(10), ops("disk_jump")).build());
        assertEquals("resolved", only(a, "DISK_HIGH").status());
        a = LIFE.apply(a, live(at(20), ops("disk_jump"), row("DISK_HIGH")).build());
        IssuesLiveRecord r = only(a, "DISK_HIGH");
        assertEquals("open", r.status());
        assertEquals(null, r.resolvedAt());
    }

    @Test
    void conditionReturningMidClearResetsCounterAndKeepsReviewed() {
        List<IssuesLiveRecord> a = LIFE.apply(reviewedDiskHigh(), live(at(0), ops("disk_jump")).build());
        assertEquals(1, only(a, "DISK_HIGH").clearPasses());
        assertEquals("reviewed", only(a, "DISK_HIGH").status());
        a = LIFE.apply(a, live(at(10), ops("disk_jump"), row("DISK_HIGH")).build());
        IssuesLiveRecord r = only(a, "DISK_HIGH");
        assertEquals("reviewed", r.status());
        assertEquals(0, r.clearPasses());
        assertBlank(r.clearSince(), "clearSince");
        // The count starts again: one clear pass is not enough to close it.
        a = LIFE.apply(a, live(at(20), ops("disk_jump")).build());
        assertEquals("reviewed", only(a, "DISK_HIGH").status());
        assertEquals(1, only(a, "DISK_HIGH").clearPasses());
    }

    @Test
    void reviewedMissingBackupHoldsOtherBackupRows() {
        // The report's backup row is read by the live pass. A missing-backup row that is only reviewed is still the
        // rule pass raising it, so the stale row is not counted down.
        IssuesLiveRecord stale = row("ISSUE.BACKUP.STALE").toBuilder().status(IssuesLiveSchema.STATUS_OPEN)
                .window("report").firstSeen(at(-60)).lastSeen(at(-1)).build();
        IssuesLiveRecord missing = row("ISSUE.BACKUP.NOT-FOUND").toBuilder().status(IssuesLiveSchema.STATUS_REVIEWED)
                .window("live").firstSeen(at(-60)).lastSeen(at(-1)).build();
        // Control: with no missing-backup row the stale row counts down, so the pass does reach the check.
        List<IssuesLiveRecord> control = LIFE.apply(List.of(stale), live(at(0), ops("backups_live")).build());
        assertEquals(1, only(control, "ISSUE.BACKUP.STALE").clearPasses());
        List<IssuesLiveRecord> a = List.of(stale, missing);
        for (int i = 0; i < 3; i++) {
            a = LIFE.apply(a, live(at(i * 20L), ops("backups_live")).build());
        }
        IssuesLiveRecord r = only(a, "ISSUE.BACKUP.STALE");
        assertEquals("open", r.status());
        assertEquals(0, r.clearPasses());
    }

    @Test
    void suppressedRowNeverCloses() {
        List<IssuesLiveRecord> a = List.of(row("DISK_HIGH").toBuilder().window("live")
                .status(IssuesLiveSchema.STATUS_SUPPRESSED).firstSeen(at(-60)).lastSeen(at(-1)).build());
        a = LIFE.apply(a, live(at(0), ops("disk_jump")).build());
        a = LIFE.apply(a, live(at(10), ops("disk_jump")).build());
        a = LIFE.apply(a, live(at(20), ops("disk_jump")).build());
        assertEquals("suppressed", only(a, "DISK_HIGH").status());
    }

    private static JsonObject projection(double days) {
        JsonObject o = new JsonObject();
        JsonObject p = new JsonObject();
        p.addProperty("verdict", "filling");
        p.addProperty("confidence", "ok");
        p.addProperty("days_until_full", days);
        o.add("disk_projection", p);
        return o;
    }

    private static List<IssuesLiveRecord> passes(List<IssuesLiveRecord> start, double days, double warn, int count) {
        List<IssuesLiveRecord> a = start;
        for (int i = 0; i < count; i++) {
            a = LIFE.apply(a, live(at(i * 10L), projection(days)).diskFillWarnDays(warn).build());
        }
        return a;
    }

    @Test
    void diskFillHysteresis() {
        // warn 14, margin 2: between 14 and 16 days the row keeps its state.
        IssuesLiveRecord inBand = only(passes(open("DISK_FILL_PROJECTED", "live"), 15, 14, 3), "DISK_FILL_PROJECTED");
        assertEquals("open", inBand.status());
        assertEquals(0, inBand.clearPasses());
        IssuesLiveRecord clear = only(passes(open("DISK_FILL_PROJECTED", "live"), 17, 14, 3), "DISK_FILL_PROJECTED");
        assertEquals("resolved", clear.status());
        // a closed row stays closed in the band
        List<IssuesLiveRecord> closed = passes(open("DISK_FILL_PROJECTED", "live"), 17, 14, 3);
        closed = passes(closed, 15, 14, 3);
        assertEquals("resolved", only(closed, "DISK_FILL_PROJECTED").status());
    }

    @Test
    void diskHysteresisFollowsWarnSetting() {
        // warn set to 30: 31 and 32 days are in the band, 33 is clear.
        assertEquals("open",
                only(passes(open("DISK_FILL_PROJECTED", "live"), 31, 30, 3), "DISK_FILL_PROJECTED").status());
        assertEquals("open",
                only(passes(open("DISK_FILL_PROJECTED", "live"), 32, 30, 3), "DISK_FILL_PROJECTED").status());
        assertEquals("resolved",
                only(passes(open("DISK_FILL_PROJECTED", "live"), 33, 30, 3), "DISK_FILL_PROJECTED").status());
        // the same 31 days is clear when warn is 14
        assertEquals("resolved",
                only(passes(open("DISK_FILL_PROJECTED", "live"), 31, 14, 3), "DISK_FILL_PROJECTED").status());
    }

    @Test
    void insufficientProjectionNotEvaluated() {
        JsonObject o = new JsonObject();
        JsonObject p = new JsonObject();
        p.addProperty("verdict", "insufficient");
        p.addProperty("confidence", "insufficient");
        o.add("disk_projection", p);
        List<IssuesLiveRecord> a = open("DISK_FILL_PROJECTED", "live");
        for (int i = 0; i < 3; i++) {
            a = LIFE.apply(a, live(at(i * 20L), o).build());
        }
        assertEquals("open", only(a, "DISK_FILL_PROJECTED").status());
        assertEquals(0, only(a, "DISK_FILL_PROJECTED").clearPasses());
    }

    @Test
    void ruleRowUsesAuthorPassCount() {
        IssuesLiveRecord rule = IssuesLiveRecord.builder().id("crash.x").key("crash.x").ruleId("crash.x")
                .ruleSource("official").ruleResolveAfter(3).message("m").window("live").build();
        List<IssuesLiveRecord> a = List.of(rule);
        // three passes inside four seconds: no minute floor for rule rows
        for (int i = 1; i <= 2; i++) {
            a = LIFE.apply(a, Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, T0.plusSeconds(i).toString())
                    .evaluatedKeys(Set.of("CRASH.X")).build());
            assertEquals("open", only(a, "CRASH.X").status(), "pass " + i);
        }
        a = LIFE.apply(a, Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, T0.plusSeconds(3).toString())
                .evaluatedKeys(Set.of("CRASH.X")).build());
        assertEquals("resolved", only(a, "CRASH.X").status());
        assertEquals("cleared", only(a, "CRASH.X").resolvedReason());
    }

    @Test
    void ruleRowNotEvaluatedKeepsCount() {
        IssuesLiveRecord rule = IssuesLiveRecord.builder().id("crash.x").key("crash.x").ruleId("crash.x")
                .ruleSource("official").ruleResolveAfter(1).message("m").window("live").build();
        List<IssuesLiveRecord> a = LIFE.apply(List.of(rule), Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, at(0)).build());
        assertEquals("open", only(a, "CRASH.X").status());
        // a live pass never touches a rule row
        a = LIFE.apply(a, live(at(1), ops("lag_issues", "disk_jump")).build());
        assertEquals("open", only(a, "CRASH.X").status());
    }

    private static IssuesLiveRecord ruleRow(String key, String ruleId, String source, int resolveAfter) {
        return IssuesLiveRecord.builder().id(key).key(key).ruleId(ruleId).ruleSource(source)
                .ruleResolveAfter(resolveAfter).severity("warning").message("m").status(IssuesLiveSchema.STATUS_OPEN)
                .window("live").firstSeen(at(-60)).lastSeen(at(-1)).build();
    }

    private static IssuesLiveRecord builtinRow(String id) {
        return ruleRow(id, id, "builtin", 1);
    }

    /** A rule-pass run over one open rule row: it was looked at and no rule raised it again. */
    private static Pass.Builder rulePass(String nowIso, JsonObject ops, IssuesLiveRecord looked) {
        return Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, nowIso).ops(ops)
                .evaluatedKeys(Set.of(looked.normalizedKey()));
    }

    @Test
    void builtinRuleRowHoldsDownTwoPassesTenMinutes() {
        // The rule author's resolve_after_scans (1 here) does not apply to a built-in row: it keeps the old key's hold-down.
        IssuesLiveRecord row = builtinRow("issue.disk.jump");
        JsonObject o = ops("disk_jump");
        List<IssuesLiveRecord> a = LIFE.apply(List.of(row), rulePass(at(0), o, row).build());
        assertEquals("open", only(a, "ISSUE.DISK.JUMP").status());
        a = LIFE.apply(a, rulePass(at(5), o, row).build());
        assertEquals("open", only(a, "ISSUE.DISK.JUMP").status());
        a = LIFE.apply(a, rulePass(at(10), o, row).build());
        IssuesLiveRecord r = only(a, "ISSUE.DISK.JUMP");
        assertEquals("resolved", r.status());
        assertEquals("cleared", r.resolvedReason());
    }

    @Test
    void builtinLagRuleRowSupersedes() {
        IssuesLiveRecord tick = builtinRow("issue.lag.tick");
        IssuesLiveRecord mspt = builtinRow("issue.lag.mspt-high").toBuilder().status(null).build();
        List<IssuesLiveRecord> a = LIFE.apply(List.of(tick), Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, at(0))
                .ops(ops("lag_issues")).detected(List.of(mspt))
                .evaluatedKeys(Set.of("ISSUE.LAG.TICK", "ISSUE.LAG.MSPT-HIGH")).build());
        IssuesLiveRecord old = only(a, "ISSUE.LAG.TICK");
        assertEquals("resolved", old.status());
        assertEquals("superseded", old.resolvedReason());
        assertEquals("issue.lag.mspt-high", old.supersededBy());
        assertEquals("open", only(a, "ISSUE.LAG.MSPT-HIGH").status());

        // A lag row that no rule raises again closes on the first clean pass.
        IssuesLiveRecord tps = builtinRow("issue.lag.tps-low");
        List<IssuesLiveRecord> b = LIFE.apply(List.of(tps), rulePass(at(0), ops("lag_issues"), tps).build());
        assertEquals("resolved", only(b, "ISSUE.LAG.TPS-LOW").status());
        assertEquals("cleared", only(b, "ISSUE.LAG.TPS-LOW").resolvedReason());
    }

    @Test
    void reviewedLagRowIsSupersededByItsFamilyMember() {
        // A reviewed row is still active: when another row of its exclusive family is raised, the older one closes.
        IssuesLiveRecord tick = builtinRow("issue.lag.tick").toBuilder().status(IssuesLiveSchema.STATUS_REVIEWED).build();
        IssuesLiveRecord mspt = builtinRow("issue.lag.mspt-high").toBuilder().status(null).build();
        List<IssuesLiveRecord> a = LIFE.apply(List.of(tick), Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, at(0))
                .ops(ops("lag_issues")).detected(List.of(mspt))
                .evaluatedKeys(Set.of("ISSUE.LAG.TICK", "ISSUE.LAG.MSPT-HIGH")).build());
        assertEquals("resolved", only(a, "ISSUE.LAG.TICK").status());
        assertEquals("superseded", only(a, "ISSUE.LAG.TICK").resolvedReason());
    }

    @Test
    void reviewedLegacyJoinRowIsNotSupersededAndStaysReviewed() {
        // The one-time carry moves reviewed legacy join rows to the new key; the supersede step only closes open ones.
        String oldJoin = "JOIN_SYNC:missing_mod|Steve|farmersdelight,jei";
        String moved = IssueIdMoves.live(IssueKeyMoves.joinKey("missing_mod", List.of("farmersdelight", "jei")))
                .orElseThrow().key();
        IssuesLiveRecord reviewed = row(oldJoin).toBuilder().status(IssuesLiveSchema.STATUS_REVIEWED).window("live")
                .firstSeen(at(-60)).lastSeen(at(-1)).build();
        List<IssuesLiveRecord> a = LIFE.apply(List.of(reviewed), live(at(0), ops(), row(moved)).build());
        IssuesLiveRecord kept = only(a, oldJoin.toUpperCase(java.util.Locale.ROOT));
        assertEquals("reviewed", kept.status());
        assertBlank(kept.resolvedReason(), "reviewed legacy row is not closed as superseded");
        // Control: the same row left open is superseded by the moved key.
        IssuesLiveRecord openRow = reviewed.toBuilder().status(IssuesLiveSchema.STATUS_OPEN).build();
        List<IssuesLiveRecord> b = LIFE.apply(List.of(openRow), live(at(0), ops(), row(moved)).build());
        assertEquals("superseded", only(b, oldJoin.toUpperCase(java.util.Locale.ROOT)).resolvedReason());
    }

    @Test
    void builtinReportOnlyRuleRowWaitsForReview() {
        IssuesLiveRecord stop = builtinRow("issue.server.abnormal-stop");
        List<IssuesLiveRecord> a = List.of(stop);
        for (int i = 0; i < 4; i++) {
            a = LIFE.apply(a, rulePass(at(i * 20L), ops(), stop).build());
        }
        IssuesLiveRecord r = only(a, "ISSUE.SERVER.ABNORMAL-STOP");
        assertEquals("open", r.status());
        assertEquals(0, r.clearPasses());

        // A mod that failed to load closes on the first clean boot, as MOD_LOAD_FAILED does.
        IssuesLiveRecord load = builtinRow("issue.mod.load-failed").toBuilder().firstSeen(at(0)).lastSeen(at(0)).build();
        JsonObject clean = JsonParser.parseString(
                "{\"status\":\"ok\",\"done_at\":\"" + at(25) + "\",\"errors\":[]}").getAsJsonObject();
        List<IssuesLiveRecord> b = LIFE.apply(List.of(load), rulePass(at(30), ops(), load).startupProfile(clean).build());
        assertEquals("resolved", only(b, "ISSUE.MOD.LOAD-FAILED").status());
        assertEquals("clean_boot", only(b, "ISSUE.MOD.LOAD-FAILED").resolvedReason());
    }

    @Test
    void builtinRuleRowOffDetectorClosesDetectorOff() {
        DetectorSettings off = new DetectorSettings(false, true, true, true, true, true);
        IssuesLiveRecord row = builtinRow("issue.mod.client-on-server");
        // The rule did not run (its group is off), so it is not in the evaluated set.
        List<IssuesLiveRecord> a = LIFE.apply(List.of(row), Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, at(0))
                .ops(ops("mods_light")).detectors(off).build());
        assertEquals("resolved", only(a, "ISSUE.MOD.CLIENT-ON-SERVER").status());
        assertEquals("detector_off", only(a, "ISSUE.MOD.CLIENT-ON-SERVER").resolvedReason());

        IssuesLiveRecord backup = builtinRow("issue.backup.stale");
        List<IssuesLiveRecord> b = LIFE.apply(List.of(backup), Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, at(0))
                .ops(ops("backups_live")).backupTracking(false).build());
        assertEquals("detector_off", only(b, "ISSUE.BACKUP.STALE").resolvedReason());
    }

    @Test
    void builtinRuleRowMissingBlockNotEvaluated() {
        IssuesLiveRecord row = builtinRow("issue.mod.client-on-server");
        List<IssuesLiveRecord> a = List.of(row);
        for (int i = 0; i < 4; i++) {
            a = LIFE.apply(a, rulePass(at(i * 20L), ops(), row).build());
        }
        IssuesLiveRecord r = only(a, "ISSUE.MOD.CLIENT-ON-SERVER");
        assertEquals("open", r.status());
        assertEquals(0, r.clearPasses());
        // The alternative block counts too: with it present the row counts down.
        a = LIFE.apply(a, rulePass(at(100), ops("modrinth_scan"), row).build());
        assertEquals(1, only(a, "ISSUE.MOD.CLIENT-ON-SERVER").clearPasses());
    }

    @Test
    void builtinBackupEarlyReturn() {
        // A missing backup ends the backup check early: the other backup rows were not looked at.
        IssuesLiveRecord stale = builtinRow("issue.backup.stale");
        IssuesLiveRecord missing = builtinRow("issue.backup.not-found").toBuilder().status(null).build();
        List<IssuesLiveRecord> a = List.of(stale);
        for (int i = 0; i < 3; i++) {
            a = LIFE.apply(a, Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, at(i * 30L)).ops(ops("backups_live"))
                    .detected(List.of(missing))
                    .evaluatedKeys(Set.of("ISSUE.BACKUP.STALE", "ISSUE.BACKUP.NOT-FOUND")).build());
        }
        IssuesLiveRecord r = only(a, "ISSUE.BACKUP.STALE");
        assertEquals("open", r.status());
        assertEquals(0, r.clearPasses());
        // Without the missing-backup row the stale row counts down as usual.
        a = LIFE.apply(a, rulePass(at(120), ops("backups_live"), stale).build());
        assertEquals(1, only(a, "ISSUE.BACKUP.STALE").clearPasses());
    }

    private static List<IssuesLiveRecord> builtinFillPasses(double days, double warn, int count) {
        IssuesLiveRecord fill = builtinRow("issue.disk.fill-projected");
        List<IssuesLiveRecord> a = List.of(fill);
        for (int i = 0; i < count; i++) {
            a = LIFE.apply(a, rulePass(at(i * 10L), projection(days), fill).diskFillWarnDays(warn).build());
        }
        return a;
    }

    @Test
    void builtinDiskFillMargin() {
        // warn 14, margin 2: between 14 and 16 days the row keeps its state; past 16 it counts down and closes.
        IssuesLiveRecord inBand = only(builtinFillPasses(15, 14, 3), "ISSUE.DISK.FILL-PROJECTED");
        assertEquals("open", inBand.status());
        assertEquals(0, inBand.clearPasses());
        IssuesLiveRecord clear = only(builtinFillPasses(17, 14, 3), "ISSUE.DISK.FILL-PROJECTED");
        assertEquals("resolved", clear.status());
        assertEquals("cleared", clear.resolvedReason());
    }

    @Test
    void builtinDiskFillBlockNotEvaluated() {
        JsonObject unusable = new JsonObject();
        JsonObject p = new JsonObject();
        p.addProperty("verdict", "insufficient");
        p.addProperty("confidence", "insufficient");
        unusable.add("disk_projection", p);
        IssuesLiveRecord fill = builtinRow("issue.disk.fill-projected");
        List<IssuesLiveRecord> a = List.of(fill);
        for (int i = 0; i < 3; i++) {
            a = LIFE.apply(a, rulePass(at(i * 20L), unusable, fill).build());
        }
        assertEquals("open", only(a, "ISSUE.DISK.FILL-PROJECTED").status());
        assertEquals(0, only(a, "ISSUE.DISK.FILL-PROJECTED").clearPasses());
        // No projection block at all: not evaluated either.
        List<IssuesLiveRecord> b = List.of(fill);
        for (int i = 0; i < 3; i++) {
            b = LIFE.apply(b, rulePass(at(i * 20L), ops(), fill).build());
        }
        assertEquals(0, only(b, "ISSUE.DISK.FILL-PROJECTED").clearPasses());
    }

    @Test
    void localRuleRowKeepsAuthorPassCount() {
        // Official and local rows keep the author's count and no minute floor, whatever id they use.
        for (String source : List.of("official", "local")) {
            IssuesLiveRecord row = ruleRow("issue.disk.jump", "issue.disk.jump", source, 2);
            List<IssuesLiveRecord> a = LIFE.apply(List.of(row), rulePass(at(0), ops(), row).build());
            assertEquals("open", only(a, "ISSUE.DISK.JUMP").status(), source);
            a = LIFE.apply(a, rulePass(at(0), ops(), row).build());
            assertEquals("resolved", only(a, "ISSUE.DISK.JUMP").status(), source);
            assertEquals("cleared", only(a, "ISSUE.DISK.JUMP").resolvedReason(), source);
        }
    }

    @Test
    void windowlessRowAdoptedNotDuplicated() {
        List<IssuesLiveRecord> legacy = List.of(row("DISK_HIGH").toBuilder().firstSeen(at(-600)).lastSeen(at(-1)).build());
        assertEquals("", legacy.get(0).window());
        List<IssuesLiveRecord> a = LIFE.apply(legacy, live(at(0), ops("disk_jump"), row("DISK_HIGH")).build());
        assertEquals(1, a.size());
        assertEquals("live", a.get(0).window());
        assertEquals(at(-600), a.get(0).firstSeen());
        assertEquals("open", a.get(0).status());
    }

    @Test
    void windowlessReviewedRowKeepsItsReview() {
        List<IssuesLiveRecord> legacy = List.of(row("DISK_HIGH").toBuilder()
                .status(IssuesLiveSchema.STATUS_REVIEWED).firstSeen(at(-600)).build());
        List<IssuesLiveRecord> a = LIFE.apply(legacy, live(at(0), ops("disk_jump"), row("DISK_HIGH")).build());
        assertEquals(1, a.size());
        assertEquals("reviewed", a.get(0).status());
        assertEquals("live", a.get(0).window());
    }

    @Test
    void windowlessRowClosesLikeALiveRow() {
        List<IssuesLiveRecord> legacy = List.of(row("TICK_LAG"));
        List<IssuesLiveRecord> a = LIFE.apply(legacy, live(at(0), ops("lag_issues")).build());
        assertEquals("resolved", only(a, "TICK_LAG").status());
    }

    @Test
    void reportPassClosesOwnRowForEvaluatedKeysOnly() {
        List<IssuesLiveRecord> a = List.of(open("DISK_HIGH", "report").get(0), open("LOG_STALE", "report").get(0));
        for (int i = 0; i < 2; i++) {
            a = LIFE.apply(a, Pass.builder(IssueKeys.REPORT, IssueKeys.REPORT, at(i * 10L))
                    .evaluatedKeys(Set.of("DISK_HIGH")).build());
        }
        IssuesLiveRecord disk = only(a, "DISK_HIGH");
        assertEquals("resolved", disk.status());
        assertEquals("cleared", disk.resolvedReason());
        IssuesLiveRecord log = only(a, "LOG_STALE");
        assertEquals("open", log.status());
        assertEquals(0, log.clearPasses());
    }

    @Test
    void reportWindowNeverSupersedes() {
        // The report raises the lag keys together from different signals, so none of them closes another.
        List<IssuesLiveRecord> a = open("TPS_LOW", "report");
        a = LIFE.apply(a, Pass.builder(IssueKeys.REPORT, IssueKeys.REPORT, at(0))
                .detected(List.of(row("TICK_LAG"), row("MSPT_HIGH"))).build());
        for (String k : List.of("TPS_LOW", "TICK_LAG", "MSPT_HIGH")) {
            IssuesLiveRecord r = only(a, k);
            assertEquals("open", r.status(), k);
            assertBlank(r.resolvedReason(), k);
            assertBlank(r.supersededBy(), k);
        }
    }

    @Test
    void suppressedRowUntouched() {
        List<IssuesLiveRecord> a = List.of(
                row("DISK_HIGH").toBuilder().window("live").status(IssuesLiveSchema.STATUS_SUPPRESSED).build(),
                row("TICK_LAG").toBuilder().window("live").status(IssuesLiveSchema.STATUS_SUPPRESSED).build());
        for (int i = 0; i < 3; i++) {
            a = LIFE.apply(a, live(at(i * 20L), ops("disk_jump", "lag_issues"), row("MSPT_HIGH")).build());
        }
        IssuesLiveRecord disk = only(a, "DISK_HIGH");
        assertEquals("suppressed", disk.status());
        assertEquals(0, disk.clearPasses());
        IssuesLiveRecord lag = only(a, "TICK_LAG");
        assertEquals("suppressed", lag.status());
        assertBlank(lag.supersededBy());
    }

    @Test
    void noticeRowNeverAutoResolved() {
        List<IssuesLiveRecord> a = open("issue.rulebook.held-back", "live");
        for (int i = 0; i < 3; i++) {
            a = LIFE.apply(a, live(at(i * 20L), ops("lag_issues", "disk_jump")).build());
            a = LIFE.apply(a, Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, at(i * 20L + 1))
                    .evaluatedKeys(Set.of("ISSUE.RULEBOOK.HELD-BACK")).build());
        }
        IssuesLiveRecord r = only(a, "ISSUE.RULEBOOK.HELD-BACK");
        assertEquals("open", r.status());
        assertEquals(0, r.clearPasses());
    }

    @Test
    void twoLagKeysOnePassNeitherSuperseded() {
        List<IssuesLiveRecord> a = LIFE.apply(List.of(),
                live(at(0), ops("lag_issues"), row("TICK_LAG"), row("MSPT_HIGH")).build());
        assertEquals("open", only(a, "TICK_LAG").status());
        assertEquals("open", only(a, "MSPT_HIGH").status());
    }

    @Test
    void windowlessReportRowAdoptedByLivePass() {
        // A row written before windows, of a key only the report raises, still closes on the live pass.
        List<IssuesLiveRecord> legacy = List.of(row("MOD_UPDATE_CONFLICT").toBuilder()
                .firstSeen(at(-60)).lastSeen(at(-1)).build());
        List<IssuesLiveRecord> a = LIFE.apply(legacy, live(at(0), ops()).build());
        assertEquals("report", only(a, "MOD_UPDATE_CONFLICT").window());
        assertEquals("open", only(a, "MOD_UPDATE_CONFLICT").status());
        a = LIFE.apply(a, live(at(10), ops()).build());
        assertEquals("resolved", only(a, "MOD_UPDATE_CONFLICT").status());
    }

    @Test
    void windowlessNoticeStaysWindowlessForItsOwnCode() {
        // Notices are opened and closed by their own code, which works on rows with no window.
        List<IssuesLiveRecord> legacy = List.of(row("issue.rulebook.update-failed"));
        List<IssuesLiveRecord> a = LIFE.apply(legacy, live(at(0), ops("lag_issues")).build());
        assertEquals("", only(a, "ISSUE.RULEBOOK.UPDATE-FAILED").window());
        a = IssuesLiveStore.resolve(a, "issue.rulebook.update-failed", at(1));
        assertEquals("resolved", only(a, "ISSUE.RULEBOOK.UPDATE-FAILED").status());
    }

    @Test
    void reportPassEnrichKeepsStatus() {
        // The report merge enriches a row it already has: a closed row stays closed, a reviewed row stays reviewed.
        List<IssuesLiveRecord> a = List.of(
                row("DISK_HIGH").toBuilder().window("report").status(IssuesLiveSchema.STATUS_RESOLVED)
                        .resolvedAt(at(-5)).build(),
                row("OOM").toBuilder().window("report").status(IssuesLiveSchema.STATUS_REVIEWED).build());
        IssuesLiveRecord diskNow = row("DISK_HIGH").toBuilder().message("new words").severity("critical").build();
        IssuesLiveRecord oomNow = row("OOM").toBuilder().severity("critical").build();
        a = LIFE.apply(a, Pass.builder(IssueKeys.REPORT, IssueKeys.REPORT, at(0)).enrich(true)
                .detected(List.of(diskNow, oomNow)).build());
        IssuesLiveRecord disk = only(a, "DISK_HIGH");
        assertEquals("resolved", disk.status());
        assertEquals("new words", disk.message());
        assertEquals("reviewed", only(a, "OOM").status());
        IssuesLiveRecord fresh = only(LIFE.apply(List.of(), Pass.builder(IssueKeys.REPORT, IssueKeys.REPORT, at(0))
                .enrich(true).detected(List.of(row("SERVER_DOWN"))).build()), "SERVER_DOWN");
        assertEquals("open", fresh.status());
        assertEquals("report", fresh.window());
        assertEquals(IssuesLiveSchema.SOURCE_CATCHUP, fresh.source());
    }

    @Test
    void reportPassEnrichesTheRowTheLivePassHolds() {
        // As before windows: the report merge adds words to the one row of a key, and keeps its review.
        List<IssuesLiveRecord> a = List.of(row("BACKUP_STALE").toBuilder().window("live")
                .status(IssuesLiveSchema.STATUS_REVIEWED).build());
        a = LIFE.apply(a, Pass.builder(IssueKeys.REPORT, IssueKeys.REPORT, at(0)).enrich(true)
                .detected(List.of(row("BACKUP_STALE").toBuilder().message("report words").build())).build());
        IssuesLiveRecord r = only(a, "BACKUP_STALE");
        assertEquals("live", r.window());
        assertEquals("reviewed", r.status());
        assertEquals("report words", r.message());
    }

    @Test
    void liveDetectOnReportRowMakesNoSecondRow() {
        // One row per key until R11: the live pass works on the row the report raised first.
        List<IssuesLiveRecord> a = List.of(row("LOG_STALE").toBuilder().window("report")
                .status(IssuesLiveSchema.STATUS_OPEN).firstSeen(at(-60)).lastSeen(at(-30))
                .addEvidenceRef("facts:issues").build());
        a = LIFE.apply(a, live(at(0), ops("log_stale"), row("LOG_STALE")).build());
        IssuesLiveRecord r = only(a, "LOG_STALE");
        assertEquals("live", r.window());
        assertEquals("open", r.status());
        assertEquals(at(-60), r.firstSeen());
        assertEquals(at(0), r.lastSeen());
    }

    @Test
    void reviewedReportRowStaysReviewedOnLivePass() {
        List<IssuesLiveRecord> a = List.of(row("LOG_STALE").toBuilder().window("report")
                .status(IssuesLiveSchema.STATUS_REVIEWED).firstSeen(at(-60)).lastSeen(at(-30)).build());
        a = LIFE.apply(a, live(at(0), ops("log_stale"), row("LOG_STALE")).build());
        IssuesLiveRecord r = only(a, "LOG_STALE");
        assertEquals("reviewed", r.status());
        assertEquals("live", r.window());
        assertEquals(at(-60), r.firstSeen());
        List<IssuesLiveRecord> s2 = LIFE.apply(List.of(row("LOG_STALE").toBuilder().window("report")
                .status(IssuesLiveSchema.STATUS_SUPPRESSED).firstSeen(at(-60)).build()),
                live(at(0), ops("log_stale"), row("LOG_STALE")).build());
        assertEquals("suppressed", only(s2, "LOG_STALE").status());
    }

    /** The four built-in ids only the report raises (spec 5.4, M3). */
    private static final List<String> REPORT_ONLY_IDS = List.of("issue.disk.high", "issue.lag.cant-keep-up",
            "issue.lag.mspt-now", "issue.lag.tps-low");

    /** A report row as the report merge writes it: the id is the key, no rule id, the catch-up source. */
    private static IssuesLiveRecord reportRow(String id) {
        return row(id).toBuilder().status(IssuesLiveSchema.STATUS_OPEN).window(IssueKeys.REPORT)
                .source(IssuesLiveSchema.SOURCE_CATCHUP).firstSeen(at(-60)).lastSeen(at(-1)).build();
    }

    private static Pass report(String nowIso, IssuesLiveRecord... detected) {
        return Pass.builder(IssueKeys.REPORT, IssueKeys.REPORT, nowIso).ops(ops()).detected(List.of(detected))
                .enrich(true).prune(false).build();
    }

    /** Five live passes over 30 minutes, each followed by a rule pass that ran every rule and raised nothing. */
    private static List<IssuesLiveRecord> fiveLivePasses(List<IssuesLiveRecord> rows, Set<String> evaluated) {
        List<IssuesLiveRecord> a = rows;
        for (int i = 1; i <= 5; i++) {
            a = LIFE.apply(a, live(at(i * 6L), ops("lag_issues", "disk_jump", "disk_projection", "log_stale")).build());
            a = LIFE.apply(a, Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, at(i * 6L + 1))
                    .ops(ops("lag_issues", "disk_jump")).evaluatedKeys(evaluated).prune(false).build());
        }
        return a;
    }

    @Test
    void reportOnlyRowClosesAfterLiveHoldDown() {
        // D53: a row of the four that a report raised closes after the hold-down once the live passes no longer see
        // it, as before R15b task 14. A local report rule's row in the same passes stays open.
        List<IssuesLiveRecord> a = new java.util.ArrayList<>(
                REPORT_ONLY_IDS.stream().map(IssueLifecycleTest::reportRow).toList());
        a.add(reportRow("issue.test.local-new"));
        Set<String> upper = new java.util.HashSet<>();
        REPORT_ONLY_IDS.forEach(id -> upper.add(id.toUpperCase(java.util.Locale.ROOT)));
        upper.add("ISSUE.TEST.LOCAL-NEW");
        a = fiveLivePasses(a, upper);
        for (String id : REPORT_ONLY_IDS) {
            IssuesLiveRecord r = only(a, id.toUpperCase(java.util.Locale.ROOT));
            assertEquals("resolved", r.status(), id);
            assertEquals(IssueLifecycle.REASON_CLEARED, r.resolvedReason(), id);
            assertEquals(IssueKeys.REPORT, r.window(), id);
            // Lag hold-down is one pass and no minutes; the disk hold-down is two passes and ten minutes.
            assertEquals(id.equals("issue.disk.high") ? at(18) : at(6), r.resolvedAt(), id);
        }
        IssuesLiveRecord local = only(a, "ISSUE.TEST.LOCAL-NEW");
        assertEquals("open", local.status());
        assertEquals(0, local.clearPasses());
        assertBlank(local.resolvedReason(), "local");
    }

    @Test
    void cleanReportLeavesReportOnlyRowsToTheLivePass() {
        // D53: the report pass looks at no key, so a report that does not raise one of the four leaves it open; the
        // live hold-down closes it. The local report rule's row closes on the first report, which does not raise it.
        List<IssuesLiveRecord> a = new java.util.ArrayList<>(
                REPORT_ONLY_IDS.stream().map(IssueLifecycleTest::reportRow).toList());
        a.add(reportRow("issue.server.down"));
        a.add(reportRow("issue.log.stale"));
        a.add(reportRow("issue.test.local-new"));
        a = LIFE.apply(a, report(at(0), row("issue.lag.cant-keep-up")));
        a = LIFE.apply(a, report(at(24 * 60)));
        for (String id : REPORT_ONLY_IDS) {
            IssuesLiveRecord r = only(a, id.toUpperCase(java.util.Locale.ROOT));
            assertEquals("open", r.status(), id);
            assertEquals(0, r.clearPasses(), id);
        }
        assertEquals("open", only(a, "ISSUE.SERVER.DOWN").status());
        assertEquals("open", only(a, "ISSUE.LOG.STALE").status());
        assertEquals("resolved", only(a, "ISSUE.TEST.LOCAL-NEW").status());
        assertEquals(IssueLifecycle.REASON_CLEARED, only(a, "ISSUE.TEST.LOCAL-NEW").resolvedReason());
    }

    @Test
    void localReportRowHoldsThroughLivePasses() {
        // A row a local or official window: report rule adds (FactsBuilder.addLocalRows): the rule id is the key and
        // the report merge stores no rule id. It is a report-window row: the live passes leave it, a clean report closes it.
        IssuesLiveRecord local = reportRow("issue.test.local-new");
        IssueKeyDef def = IssueKeys.find(local).orElseThrow(() -> new AssertionError("local report row has no def"));
        assertEquals(IssueKeys.REPORT, def.window());
        assertEquals(Set.of(IssueKeys.REPORT), def.writers());
        List<IssuesLiveRecord> a = fiveLivePasses(List.of(local), Set.of("ISSUE.TEST.LOCAL-NEW"));
        IssuesLiveRecord held = only(a, "ISSUE.TEST.LOCAL-NEW");
        assertEquals("open", held.status());
        assertEquals(0, held.clearPasses());
        a = LIFE.apply(a, report(at(60), row("issue.test.local-new")));
        assertEquals("open", only(a, "ISSUE.TEST.LOCAL-NEW").status());
        a = LIFE.apply(a, report(at(24 * 60)));
        IssuesLiveRecord closed = only(a, "ISSUE.TEST.LOCAL-NEW");
        assertEquals("resolved", closed.status());
        assertEquals(IssueLifecycle.REASON_CLEARED, closed.resolvedReason());
        // A live rule row of a local rule still uses the rule-row def and the author's pass count.
        IssuesLiveRecord liveRule = row("issue.test.local-new").toBuilder().ruleId("issue.test.local-new")
                .ruleSource("local").window(IssueKeys.LIVE).build();
        assertEquals(IssueKeys.RULE_ROW_KEY, IssueKeys.find(liveRule).orElseThrow().key());
    }

    @Test
    void isOpenAndIsActive() {
        IssuesLiveRecord open = row("A").toBuilder().status("open").build();
        IssuesLiveRecord reviewed = row("A").toBuilder().status("reviewed").build();
        IssuesLiveRecord suppressed = row("A").toBuilder().status("suppressed").build();
        IssuesLiveRecord resolved = row("A").toBuilder().status("resolved").build();
        assertTrue(IssueLifecycle.isOpen(open));
        assertFalse(IssueLifecycle.isOpen(reviewed));
        assertFalse(IssueLifecycle.isOpen(suppressed));
        assertFalse(IssueLifecycle.isOpen(resolved));
        assertFalse(IssueLifecycle.isOpen(null));
        assertTrue(IssueLifecycle.isActive(open));
        assertTrue(IssueLifecycle.isActive(reviewed));
        assertFalse(IssueLifecycle.isActive(suppressed));
        assertFalse(IssueLifecycle.isActive(resolved));
        // a row counting its hold-down is still open
        assertTrue(IssueLifecycle.isOpen(open.toBuilder().clearPasses(1).build()));
    }

    @Test
    void passNowParsesBothIsoFormats() {
        assertEquals(T0, Pass.builder("live", "live", "2026-11-08T12:00:00Z").build().now());
        assertEquals(T0, Pass.builder("live", "live", "2026-11-08T14:00:00+02:00").build().now());
        assertNotNull(Pass.builder("live", "live", "2026-11-08T12:00:00.123456Z").build().now());
    }

    // ---- R65 task 15: one set of close guards --------------------------------------------------------------

    private static final DetectorSettings MODS_OFF = new DetectorSettings(false, true, true, true, true, true);

    private static JsonObject fill(String verdict, String confidence, double days) {
        JsonObject o = new JsonObject();
        JsonObject p = new JsonObject();
        p.addProperty("verdict", verdict);
        p.addProperty("confidence", confidence);
        p.addProperty("days_until_full", days);
        o.add("disk_projection", p);
        return o;
    }

    private static JsonObject boot(String doneAt) {
        return JsonParser.parseString("{\"status\":\"ok\",\"done_at\":\"" + doneAt + "\",\"errors\":[]}")
                .getAsJsonObject();
    }

    /** status|clearPasses|reason of the row with this key. */
    private static String stateOf(List<IssuesLiveRecord> rows, String key) {
        IssuesLiveRecord r = only(rows, key);
        return r.status() + "|" + r.clearPasses() + "|" + (r.resolvedReason() == null ? "" : r.resolvedReason());
    }

    /** Three live passes (0, 30, 60 min) over one row. */
    private static String livePasses(List<IssuesLiveRecord> start, String key, JsonObject ops, DetectorSettings det,
            boolean tracking, IssuesLiveRecord... detected) {
        List<IssuesLiveRecord> a = start;
        List<String> trail = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Pass.Builder b = live(at(i * 30L), ops, detected).backupTracking(tracking);
            if (det != null) {
                b.detectors(det);
            }
            a = LIFE.apply(a, b.build());
            trail.add(stateOf(a, key));
        }
        return String.join(" > ", trail);
    }

    private static String livePasses(IssuesLiveRecord start, String key, JsonObject ops, IssuesLiveRecord... detected) {
        return livePasses(List.of(start), key, ops, null, true, detected);
    }

    /** Three rule passes (0, 30, 60 min) over one row. */
    private static String rulePasses(IssuesLiveRecord start, JsonObject ops, DetectorSettings det, boolean evaluated,
            JsonObject profile, IssuesLiveRecord... detected) {
        List<IssuesLiveRecord> a = List.of(start);
        List<String> trail = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Pass.Builder b = Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, at(i * 30L)).ops(ops)
                    .detected(List.of(detected));
            if (evaluated) {
                b.evaluatedKeys(Set.of(start.normalizedKey()));
            }
            if (det != null) {
                b.detectors(det);
            }
            if (profile != null) {
                b.startupProfile(profile);
            }
            a = LIFE.apply(a, b.build());
            trail.add(stateOf(a, start.normalizedKey()));
        }
        return String.join(" > ", trail);
    }

    /** Three report-writer passes (0, 30, 60 min) over one report-window row. */
    private static String reportPasses(IssuesLiveRecord start, boolean evaluated) {
        List<IssuesLiveRecord> a = List.of(start);
        List<String> trail = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Pass.Builder b = Pass.builder(IssueKeys.REPORT, IssueKeys.REPORT, at(i * 30L));
            if (evaluated) {
                b.evaluatedKeys(Set.of(start.normalizedKey()));
            }
            a = LIFE.apply(a, b.build());
            trail.add(stateOf(a, start.normalizedKey()));
        }
        return String.join(" > ", trail);
    }

    /** A legacy-shaped row (blank rule id) that carries a rule-style key. */
    private static IssuesLiveRecord legacyBackupRow(String key) {
        return openIn(key, "live");
    }

    private static IssuesLiveRecord openRuleBackup() {
        return builtinRow("issue.backup.not-found");
    }

    /** Rule passes where the starting list has more rows; the state read is the first row's. */
    private static String rulePassesWith(IssuesLiveRecord watch, List<IssuesLiveRecord> start, JsonObject ops) {
        List<IssuesLiveRecord> a = start;
        List<String> trail = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            a = LIFE.apply(a, Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, at(i * 30L)).ops(ops)
                    .evaluatedKeys(Set.of(watch.normalizedKey())).build());
            trail.add(stateOf(a, watch.normalizedKey()));
        }
        return String.join(" > ", trail);
    }

    private static IssuesLiveRecord openIn(String key, String window) {
        return open(key, window).get(0);
    }

    @Test
    void closeGuardParity() {
        IssuesLiveRecord missing = row("BACKUP_NOT_FOUND");
        IssuesLiveRecord missingRule = builtinRow("issue.backup.not-found").toBuilder().status(null).build();
        java.util.LinkedHashMap<String, String> got = new java.util.LinkedHashMap<>();
        // legacy path
        got.put("L1 hold-down, block present", livePasses(openIn("DISK_HIGH", "live"), "DISK_HIGH", ops("disk_jump")));
        got.put("L2 block missing", livePasses(openIn("DISK_HIGH", "live"), "DISK_HIGH", ops()));
        got.put("L3 still detected",
                livePasses(openIn("DISK_HIGH", "live"), "DISK_HIGH", ops("disk_jump"), row("DISK_HIGH")));
        got.put("L4 detector off", livePasses(open("CLIENT_ON_SERVER:foo", "live"), "CLIENT_ON_SERVER:FOO",
                ops("mods_light"), MODS_OFF, true));
        got.put("L5 backup tracking off", livePasses(open("BACKUP_STALE", "live"), "BACKUP_STALE",
                ops("backups_live"), null, false));
        got.put("L6 missing backup holds the rest", livePasses(openIn("BACKUP_STALE", "live"), "BACKUP_STALE",
                ops("backups_live"), missing));
        got.put("L7 disk fill clear", livePasses(openIn("DISK_FILL_PROJECTED", "live"), "DISK_FILL_PROJECTED",
                fill("filling", "ok", 40)));
        got.put("L8 disk fill in band", livePasses(openIn("DISK_FILL_PROJECTED", "live"), "DISK_FILL_PROJECTED",
                fill("filling", "ok", 15)));
        got.put("L9 report-window clean boot, no profile", livePasses(
                List.of(row("MOD_LOAD_FAILED").toBuilder().status("open").window("report").firstSeen(at(0))
                        .lastSeen(at(0)).build()), "MOD_LOAD_FAILED", ops(), null, true));
        got.put("L10 on-review key", livePasses(List.of(openIn("OOM", "report")), "OOM", ops("disk_jump"), null, true));
        got.put("L11 lag family (1 pass, 0 min)", livePasses(openIn("TICK_LAG", "live"), "TICK_LAG", ops("lag_issues")));
        got.put("L12 normal family (2 passes, 10 min)", livePasses(openIn("DISK_HIGH", "live"), "DISK_HIGH", ops("disk_jump")));
        got.put("L13 live-window legacy row with a rule-style key has no def and stays open", livePasses(
                List.of(legacyBackupRow("ISSUE.BACKUP.STALE"), openRuleBackup()), "ISSUE.BACKUP.STALE",
                ops("backups_live"), null, true));
        got.put("L18 report-window backup row held by an open missing-backup row", livePasses(
                List.of(row("ISSUE.BACKUP.STALE").toBuilder().status("open").window("report").firstSeen(at(-60))
                        .lastSeen(at(-1)).build(),
                        row("ISSUE.BACKUP.NOT-FOUND").toBuilder().status("reviewed").window("live").firstSeen(at(-60))
                                .lastSeen(at(-1)).build()), "ISSUE.BACKUP.STALE", ops("backups_live"), null, true));
        got.put("L14 disk fill unusable", livePasses(openIn("DISK_FILL_PROJECTED", "live"), "DISK_FILL_PROJECTED",
                fill("insufficient", "insufficient", 40)));
        got.put("L15 no disk projection block", livePasses(openIn("DISK_FILL_PROJECTED", "live"),
                "DISK_FILL_PROJECTED", ops()));
        got.put("L16 report writer, key evaluated", reportPasses(
                row("MOD_X").toBuilder().status("open").window("report").firstSeen(at(-60)).lastSeen(at(-1)).build(), true));
        got.put("L17 report writer, key not evaluated", reportPasses(
                row("MOD_X").toBuilder().status("open").window("report").firstSeen(at(-60)).lastSeen(at(-1)).build(), false));
        // rule path
        IssuesLiveRecord diskFill = builtinRow("issue.disk.fill-projected");
        got.put("B1 disk fill clear", rulePasses(diskFill, fill("filling", "ok", 40), null, true, null));
        got.put("B2 disk fill unusable",
                rulePasses(diskFill, fill("insufficient", "insufficient", 40), null, true, null));
        got.put("B3 backup stale, missing raised",
                rulePasses(builtinRow("issue.backup.stale"), ops("backups_live"), null, true, null, missingRule));
        got.put("B4 backup stale alone",
                rulePasses(builtinRow("issue.backup.stale"), ops("backups_live"), null, true, null));
        got.put("B5 block missing", rulePasses(builtinRow("issue.mod.client-on-server"), ops(), null, true, null));
        got.put("B6 detector off",
                rulePasses(builtinRow("issue.mod.client-on-server"), ops("mods_light"), MODS_OFF, false, null));
        got.put("B7 not evaluated",
                rulePasses(builtinRow("issue.mod.client-on-server"), ops("mods_light"), null, false, null));
        got.put("B8 clean boot", rulePasses(builtinRow("issue.mod.load-failed").toBuilder().firstSeen(at(0))
                .lastSeen(at(0)).build(), ops(), null, true, boot(at(25))));
        got.put("B9 clean boot, none", rulePasses(builtinRow("issue.mod.load-failed"), ops(), null, true, null));
        got.put("B10 on-review row", rulePasses(builtinRow("issue.panel.down"), ops(), null, true, null));
        got.put("B11 lag family", rulePasses(builtinRow("issue.lag.tps-low"), ops("lag_issues"), null, true, null));
        got.put("B13 open missing-backup row does not hold a rule row", rulePassesWith(
                builtinRow("issue.backup.stale"), List.of(builtinRow("issue.backup.stale"), openRuleBackup()),
                ops("backups_live")));
        got.put("B14 disk fill in band", rulePasses(diskFill, fill("filling", "ok", 15), null, true, null));
        got.put("B15 no disk projection block", rulePasses(diskFill, ops(), null, true, null));
        got.put("B16 normal family (2 passes, 10 min)",
                rulePasses(builtinRow("issue.disk.high"), ops("disk_jump"), null, true, null));
        got.put("B12 official row, author count", rulePasses(
                ruleRow("issue.disk.jump", "issue.disk.jump", "official", 2), ops(), null, true, null));
        java.util.LinkedHashMap<String, String> want = new java.util.LinkedHashMap<>();
        want.put("L1 hold-down, block present", "open|1| > resolved|0|cleared > resolved|0|cleared");
        want.put("L2 block missing", "open|0| > open|0| > open|0|");
        want.put("L3 still detected", "open|0| > open|0| > open|0|");
        want.put("L4 detector off", "resolved|0|detector_off > resolved|0|detector_off > resolved|0|detector_off");
        want.put("L5 backup tracking off", "resolved|0|detector_off > resolved|0|detector_off > resolved|0|detector_off");
        want.put("L6 missing backup holds the rest", "open|0| > open|0| > open|0|");
        want.put("L7 disk fill clear", "open|1| > resolved|0|cleared > resolved|0|cleared");
        want.put("L8 disk fill in band", "open|0| > open|0| > open|0|");
        want.put("L9 report-window clean boot, no profile", "open|0| > open|0| > open|0|");
        want.put("L10 on-review key", "open|0| > open|0| > open|0|");
        want.put("L11 lag family (1 pass, 0 min)", "resolved|0|cleared > resolved|0|cleared > resolved|0|cleared");
        want.put("L12 normal family (2 passes, 10 min)", "open|1| > resolved|0|cleared > resolved|0|cleared");
        want.put("L13 live-window legacy row with a rule-style key has no def and stays open", "open|0| > open|0| > open|0|");
        want.put("L18 report-window backup row held by an open missing-backup row", "open|0| > open|0| > open|0|");
        want.put("L14 disk fill unusable", "open|0| > open|0| > open|0|");
        want.put("L15 no disk projection block", "open|0| > open|0| > open|0|");
        want.put("L16 report writer, key evaluated", "open|1| > resolved|0|cleared > resolved|0|cleared");
        want.put("L17 report writer, key not evaluated", "open|0| > open|0| > open|0|");
        want.put("B1 disk fill clear", "open|1| > resolved|0|cleared > resolved|0|cleared");
        want.put("B2 disk fill unusable", "open|0| > open|0| > open|0|");
        want.put("B3 backup stale, missing raised", "open|0| > open|0| > open|0|");
        want.put("B4 backup stale alone", "open|1| > resolved|0|cleared > resolved|0|cleared");
        want.put("B5 block missing", "open|0| > open|0| > open|0|");
        want.put("B6 detector off", "resolved|0|detector_off > resolved|0|detector_off > resolved|0|detector_off");
        want.put("B7 not evaluated", "open|0| > open|0| > open|0|");
        want.put("B8 clean boot", "resolved|0|clean_boot > resolved|0|clean_boot > resolved|0|clean_boot");
        want.put("B9 clean boot, none", "open|0| > open|0| > open|0|");
        want.put("B10 on-review row", "open|0| > open|0| > open|0|");
        want.put("B11 lag family", "resolved|0|cleared > resolved|0|cleared > resolved|0|cleared");
        want.put("B13 open missing-backup row does not hold a rule row", "open|1| > resolved|0|cleared > resolved|0|cleared");
        want.put("B14 disk fill in band", "open|0| > open|0| > open|0|");
        want.put("B15 no disk projection block", "open|0| > open|0| > open|0|");
        want.put("B16 normal family (2 passes, 10 min)", "open|1| > resolved|0|cleared > resolved|0|cleared");
        want.put("B12 official row, author count", "open|1| > resolved|0|cleared > resolved|0|cleared");
        assertEquals(want, got);
    }

    @Test
    void oneHoldDownRule() throws java.io.IOException {
        String rel = "src/main/java/dev/mcstatus/watchtower/core/ops/issues/IssueLifecycle.java";
        java.nio.file.Path p = java.nio.file.Path.of(rel);
        if (!java.nio.file.Files.exists(p)) {
            p = java.nio.file.Path.of("watchtower-core").resolve(rel);
        }
        String src = java.nio.file.Files.readString(p).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
        assertEquals(1, count(src, "limit.issue.hold_down_passes"), "hold-down pass limit read once");
        assertEquals(1, count(src, "limit.issue.hold_down_minutes"), "hold-down minute limit read once");
        assertEquals(1, count(src, "!diskFillClear(pass)"), "disk-fill hold written once");
    }

    private static int count(String hay, String needle) {
        int n = 0;
        for (int i = hay.indexOf(needle); i >= 0; i = hay.indexOf(needle, i + needle.length())) {
            n++;
        }
        return n;
    }

    // L724: a stale-log row saved by an earlier run closes on the first live check that finds the log fresh.
    // The hold-down still applies to a row this run raised.

    @Test
    void staleLogRowFromEarlierRunClosesOnFirstFreshLiveCheck() {
        List<IssuesLiveRecord> a = LIFE.apply(open("LOG_STALE", "live"),
                live(at(5), ops("log_stale")).runStart(Instant.parse(at(0))).build());
        IssuesLiveRecord r = only(a, "LOG_STALE");
        assertEquals("resolved", r.status());
        assertEquals("cleared", r.resolvedReason());
    }

    @Test
    void staleLogRuleRowFromEarlierRunClosesOnFirstFreshCheck() {
        IssuesLiveRecord row = builtinRow("issue.log.stale");
        List<IssuesLiveRecord> a = LIFE.apply(List.of(row),
                rulePass(at(5), ops("log_stale"), row).runStart(Instant.parse(at(0))).build());
        IssuesLiveRecord r = only(a, "ISSUE.LOG.STALE");
        assertEquals("resolved", r.status());
        assertEquals("cleared", r.resolvedReason());
    }

    @Test
    void staleLogRowRaisedThisRunKeepsTheHoldDown() {
        List<IssuesLiveRecord> a = LIFE.apply(open("LOG_STALE", "live"),
                live(at(5), ops("log_stale")).runStart(Instant.parse(at(-30))).build());
        assertEquals("open", only(a, "LOG_STALE").status());
        IssuesLiveRecord row = builtinRow("issue.log.stale");
        List<IssuesLiveRecord> b = LIFE.apply(List.of(row),
                rulePass(at(5), ops("log_stale"), row).runStart(Instant.parse(at(-30))).build());
        assertEquals("open", only(b, "ISSUE.LOG.STALE").status());
    }

    @Test
    void earlierRunRuleOnlyAppliesToTheStaleLogRow() {
        List<IssuesLiveRecord> a = LIFE.apply(open("DISK_HIGH", "live"),
                live(at(5), ops("disk_jump")).runStart(Instant.parse(at(0))).build());
        assertEquals("open", only(a, "DISK_HIGH").status());
    }

    @Test
    void staleLogRowFromEarlierRunStaysWhenTheLogBlockIsMissing() {
        List<IssuesLiveRecord> a = LIFE.apply(open("LOG_STALE", "live"),
                live(at(5), ops()).runStart(Instant.parse(at(0))).build());
        assertEquals("open", only(a, "LOG_STALE").status());
    }
}
