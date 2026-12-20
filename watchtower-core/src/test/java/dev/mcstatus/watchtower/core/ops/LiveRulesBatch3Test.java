package dev.mcstatus.watchtower.core.ops;

import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.cache;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.has;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.one;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R11 T10: the mod log, jar drift and client-on-server checks are built-in rules, and the old Java raisers are gone. */
class LiveRulesBatch3Test {

    @TempDir
    Path temp;

    private static final String PEEK_LOG = "{\"mod_issues\":{\"entries\":[{\"id\":\"MOD-create\",\"mod_id\":\"create\","
            + "\"severity\":\"warning\",\"message\":\"Create failed to load a recipe\"}]}}";
    private static final String JAR = "{\"mods_inventory\":{\"diff\":{\"drift\":[{\"jar\":\"create-1.21.jar\"}]}}}";
    private static final String CLIENT = "{\"mods_light\":{\"client_only_mods\":[{\"mod_id\":\"xaeros\","
            + "\"bucket\":\"likely_removable\",\"confidence\":\"high\",\"display_name\":\"Xaero\","
            + "\"reason\":\"Draws a map on the client only\"}]}}";

    private static long epoch(String iso) {
        return Instant.parse(iso).getEpochSecond();
    }

    /** A peek entry for mod create, the error line that made it, and an optional finished boot. */
    private static JsonObject modCache(String seenIso, String bootDoneIso, String bootStatus) {
        return modCache(seenIso, bootDoneIso, bootStatus, "2026-11-09T23:00:00Z");
    }

    /** Same, with the time the mod log scan last ran (scanned_at). */
    private static JsonObject modCache(String seenIso, String bootDoneIso, String bootStatus, String scannedIso) {
        JsonObject c = cache(PEEK_LOG);
        c.add("mod_log_errors", cache("{\"scanned_at\":\"" + scannedIso + "\",\"live_scanned_at\":\"" + scannedIso
                + "\",\"entries\":[{\"mod_id\":\"create\","
                + "\"total\":3,\"last_seen_epoch\":" + epoch(seenIso) + "}]}"));
        if (bootDoneIso != null) {
            c.add("startup_profile", cache("{\"status\":\"" + bootStatus + "\",\"done_at\":\"" + bootDoneIso
                    + "\",\"errors\":[]}"));
        }
        return c;
    }

    // ------------------------------------------------------------------ the mod log row (T7)

    /** T7: the cache entry's issue_id is not a row key. The row key comes from the rule and the mod id. */
    @Test
    void issueIdIsNotARowKey() throws Exception {
        InMemoryOpsStore store = new InMemoryOpsStore();
        JsonObject seed = cache("{\"mod_issues\":{\"entries\":[{\"issue_id\":\"MOD_RUNTIME_CREATE\","
                + "\"mod_id\":\"create\",\"severity\":\"warning\"}]}}");
        store.save(save -> seed.entrySet().forEach(e -> save.document().add(e.getKey(), e.getValue())));
        OpsCacheWriter.refreshIssuesLive(store, true, 14.0, null, 24.0,
                IssueSuppressionStore.load(temp.resolve("state.json"), "", ""), RulebookService.builtin());
        List<IssuesLiveRecord> rows = IssuesLiveStore.readAll(store.readDocument());
        assertTrue(has(rows, "issue.mod.log.create"), rows.stream().map(IssuesLiveRecord::id).toList().toString());
        assertFalse(has(rows, "MOD_RUNTIME_CREATE"));
    }

    @Test
    void modLogRowWordsAndSeverity() {
        IssuesLiveRecord row = one(raise(cache(PEEK_LOG)), "issue.mod.log.create");
        assertEquals("Create failed to load a recipe", row.message());
        assertEquals("warning", row.severity());
        assertEquals("issue.mod.log", row.evidenceFingerprint());
        assertEquals("MOD-create", row.legacyKey());
        IssuesLiveRecord crit = one(raise(cache("{\"mod_issues\":{\"entries\":[{\"id\":\"MOD-x\",\"severity\":"
                + "\"critical\",\"summary\":\"X crashed\"}]}}")), "issue.mod.log.x");
        assertEquals("critical", crit.severity());
        assertEquals("X crashed", crit.message());
    }

    @Test
    void modLogRowWithoutAMessageGetsTheDefault() {
        IssuesLiveRecord row = one(raise(cache("{\"mod_issues\":{\"entries\":[{\"mod_id\":\"create\"}]}}")),
                "issue.mod.log.create");
        assertEquals("The log has an error line that names this mod. WatchTower cannot tell from this line what caused it.", row.message());
        assertEquals("warning", row.severity());
    }

    /** A17: two entries for one mod give one row. */
    @Test
    void twoEntriesForOneModGiveOneRow() {
        List<IssuesLiveRecord> rows = raise(cache("{\"mod_issues\":{\"entries\":["
                + "{\"id\":\"MOD-create\",\"message\":\"first\"},{\"id\":\"MOD-create\",\"message\":\"second\"}]}}"));
        assertEquals(1, rows.stream().filter(r -> "issue.mod.log.create".equals(r.id())).count());
        assertEquals("first", one(rows, "issue.mod.log.create").message());
    }

    // ------------------------------------------------------------------ jar drift

    @Test
    void jarDriftRowKeepsItsOldWords() {
        IssuesLiveRecord row = one(raise(cache(JAR)), "issue.mod.jar-drift.create-1-21-jar");
        assertEquals("`create-1.21.jar` changed without a version bump — verify this was intentional.", row.message());
        assertEquals("warning", row.severity());
        assertEquals(List.of("Open Mods → Changes and confirm the jar swap was intentional.",
                "If unexpected, restore the jar from a known-good backup and re-check."), row.fixSteps());
        assertEquals("MOD_JAR_DRIFT:create-1.21.jar", row.legacyKey());
    }

    // ------------------------------------------------------------------ client on server

    @Test
    void clientRowIsInfoWithAnOptionalTip() {
        IssuesLiveRecord row = one(raise(cache(CLIENT)), "issue.mod.client-on-server.xaeros");
        assertEquals("Xaero looks like a mod for the game client. WatchTower found no failure of it on this server. "
                + "About the mod: Draws a map on the client only", row.message());
        assertEquals("info", row.severity());
        assertEquals("No fix is needed. Mods → Overview (Client filter) shows this mod.",
                row.fixSteps().getFirst());
        assertEquals("Optional: if no other mod needs it, you can take it off the server. Back up the server first. "
                + "Then remove its jar from the server `mods/` folder and restart. Players can keep it in their own game.",
                row.fixSteps().get(1));
        assertEquals("CLIENT_ON_SERVER:xaeros", row.legacyKey());
    }

    @Test
    void clientRowWithoutReasonOrAdvice() {
        IssuesLiveRecord row = one(raise(cache("{\"mods_light\":{\"client_only_mods\":[{\"mod_id\":\"xaeros\","
                + "\"bucket\":\"likely_removable\",\"confidence\":\"high\"}]}}")), "issue.mod.client-on-server.xaeros");
        assertEquals("xaeros looks like a mod for the game client. WatchTower found no failure of it on this server.", row.message());
    }

    @Test
    void savedAdviceIsNotAStep() {
        IssuesLiveRecord row = one(raise(cache("{\"mods_light\":{\"client_only_mods\":[{\"mod_id\":\"xaeros\","
                + "\"bucket\":\"likely_removable\",\"confidence\":\"high\",\"removal_advice\":\"Delete it.\"}]}}")),
                "issue.mod.client-on-server.xaeros");
        assertEquals("Optional: if no other mod needs it, you can take it off the server. Back up the server first. "
                + "Then remove its jar from the server `mods/` folder and restart. Players can keep it in their own game.", row.fixSteps().get(1));
    }

    @Test
    void onlyHighConfidenceLikelyRemovableRaises() {
        assertEquals(List.of(), raise(cache("{\"mods_light\":{\"client_only_mods\":["
                + "{\"mod_id\":\"a\",\"bucket\":\"likely_removable\",\"confidence\":\"low\"},"
                + "{\"mod_id\":\"b\",\"bucket\":\"unknown\",\"confidence\":\"high\"}]}}")));
    }

    // ------------------------------------------------------------------ Q5(b): a clean boot closes a MOD row

    @Test
    void modRowClosesAfterCleanBoot() {
        List<IssuesLiveRecord> ledger = raise(modCache("2026-11-09T10:59:00Z", null, null), List.of(),
                RulebookService.builtin(), "2026-11-09T11:00:00Z");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(ledger, "issue.mod.log.create").status());
        ledger = raise(modCache("2026-11-09T10:59:00Z", "2026-11-09T11:30:00Z", "ok"), ledger,
                RulebookService.builtin(), "2026-11-09T12:00:00Z");
        IssuesLiveRecord row = one(ledger, "issue.mod.log.create");
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row.status());
        assertEquals("clean_boot", row.resolvedReason());
    }

    /** R11 final M2: a row carried from the old MOD_LOG: key closes on a clean boot like a native mod row. */
    @Test
    void carriedModLogRowClosesAfterCleanBoot() {
        List<IssuesLiveRecord> ledger = raise(modCache("2026-11-09T10:59:00Z", null, null), List.of(),
                RulebookService.builtin(), "2026-11-09T11:00:00Z");
        IssuesLiveRecord native1 = one(ledger, "issue.mod.log.create");
        ledger = List.of(native1.toBuilder().legacyKey("MOD_LOG:create").build());
        ledger = raise(modCache("2026-11-09T10:59:00Z", "2026-11-09T11:30:00Z", "ok"), ledger,
                RulebookService.builtin(), "2026-11-09T12:00:00Z");
        IssuesLiveRecord row = one(ledger, "issue.mod.log.create");
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row.status());
        assertEquals("clean_boot", row.resolvedReason());
    }

    @Test
    void modRowStaysOpenWithNewErrorAfterBoot() {
        List<IssuesLiveRecord> ledger = raise(modCache("2026-11-09T10:59:00Z", null, null), List.of(),
                RulebookService.builtin(), "2026-11-09T11:00:00Z");
        ledger = raise(modCache("2026-11-09T11:45:00Z", "2026-11-09T11:30:00Z", "ok"), ledger,
                RulebookService.builtin(), "2026-11-09T12:00:00Z");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(ledger, "issue.mod.log.create").status());
    }

    @Test
    void modRowStaysOpenAfterAFailedBoot() {
        List<IssuesLiveRecord> ledger = raise(modCache("2026-11-09T10:59:00Z", null, null), List.of(),
                RulebookService.builtin(), "2026-11-09T11:00:00Z");
        ledger = raise(modCache("2026-11-09T10:59:00Z", "2026-11-09T11:30:00Z", "failed"), ledger,
                RulebookService.builtin(), "2026-11-09T12:00:00Z");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(ledger, "issue.mod.log.create").status());
    }

    /** Fix 1, I3: a clean boot closes nothing until the mod log scan has run after that boot. */
    @Test
    void noCloseBeforeFirstScanAfterBoot() {
        List<IssuesLiveRecord> ledger = raise(modCache("2026-11-09T10:59:00Z", null, null), List.of(),
                RulebookService.builtin(), "2026-11-09T11:00:00Z");
        // Boot done 11:30, but the last scan was 11:10: it has not looked at the new log yet.
        ledger = raise(modCache("2026-11-09T10:59:00Z", "2026-11-09T11:30:00Z", "ok", "2026-11-09T11:10:00Z"),
                ledger, RulebookService.builtin(), "2026-11-09T11:35:00Z");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(ledger, "issue.mod.log.create").status());
        // The scan runs at 11:40 and still sees nothing newer, so now the row closes.
        ledger = raise(modCache("2026-11-09T10:59:00Z", "2026-11-09T11:30:00Z", "ok", "2026-11-09T11:40:00Z"),
                ledger, RulebookService.builtin(), "2026-11-09T11:45:00Z");
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, one(ledger, "issue.mod.log.create").status());
    }

    /** Fix 1, I3: a mod that errors at startup is never closed and then reopened by the scan that follows. */
    @Test
    void startupErrorModNeverCloseThenReopen() {
        List<IssuesLiveRecord> ledger = raise(modCache("2026-11-09T10:59:00Z", null, null), List.of(),
                RulebookService.builtin(), "2026-11-09T11:00:00Z");
        // Boot profile lands (11:30) before the first scan; the old error is still the newest one on record.
        ledger = raise(modCache("2026-11-09T10:59:00Z", "2026-11-09T11:30:00Z", "ok", "2026-11-09T11:00:00Z"),
                ledger, RulebookService.builtin(), "2026-11-09T11:31:00Z");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(ledger, "issue.mod.log.create").status());
        // The scan after the boot sees the startup error again (11:32), so the row stays open.
        ledger = raise(modCache("2026-11-09T11:32:00Z", "2026-11-09T11:30:00Z", "ok", "2026-11-09T11:33:00Z"),
                ledger, RulebookService.builtin(), "2026-11-09T11:34:00Z");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(ledger, "issue.mod.log.create").status());
        assertTrue(one(ledger, "issue.mod.log.create").resolvedReason() == null
                || one(ledger, "issue.mod.log.create").resolvedReason().isBlank());
    }

    /** Fix 1, I1: two entries for one mod give one row at the first entry's severity, and a reviewed row stays reviewed. */
    @Test
    void twoEntriesForOneModFirstWinsAndStaysReviewed() {
        String two = "{\"mod_issues\":{\"entries\":["
                + "{\"id\":\"MOD-create\",\"mod_id\":\"create\",\"severity\":\"critical\",\"message\":\"Create crashed\"},"
                + "{\"id\":\"MOD-create-2\",\"mod_id\":\"create\",\"severity\":\"warning\",\"message\":\"Create warned\"}]}}";
        List<IssuesLiveRecord> ledger = raise(cache(two), List.of(), RulebookService.builtin(), "2026-11-09T11:00:00Z");
        IssuesLiveRecord row = one(ledger, "issue.mod.log.create");
        assertEquals("critical", row.severity());
        IssuesLiveRecord reviewed = IssuesLiveRecord.builder().id(row.id()).key(row.key()).status("reviewed")
                .window("live").source("ops").severity("critical").message("m")
                .evidenceFingerprint(row.evidenceFingerprint()).ruleId(row.ruleId()).ruleSource("builtin")
                .legacyKey(row.legacyKey()).build();
        for (int i = 0; i < 3; i++) {
            ledger = raise(cache(two), List.of(reviewed), RulebookService.builtin(), "2026-11-09T11:0" + (i + 1) + ":00Z");
            assertEquals("reviewed", one(ledger, "issue.mod.log.create").status());
            assertEquals("critical", one(ledger, "issue.mod.log.create").severity());
        }
    }

    /** Fix 2, R1: a report merge-back sets scanned_at but not live_scanned_at, so it does not open the close gate. */
    @Test
    void reportAfterBootDoesNotSatisfyTheScanGate() {
        List<IssuesLiveRecord> ledger = raise(modCache("2026-11-09T10:59:00Z", null, null), List.of(),
                RulebookService.builtin(), "2026-11-09T11:00:00Z");
        JsonObject afterReport = modCache("2026-11-09T10:59:00Z", "2026-11-09T11:30:00Z", "ok", "2026-11-09T11:10:00Z");
        afterReport.getAsJsonObject("mod_log_errors").addProperty("scanned_at", "2026-11-09T11:40:00Z");
        ledger = raise(afterReport, ledger, RulebookService.builtin(), "2026-11-09T11:45:00Z");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(ledger, "issue.mod.log.create").status());
        JsonObject noLive = modCache("2026-11-09T10:59:00Z", "2026-11-09T11:30:00Z", "ok");
        noLive.getAsJsonObject("mod_log_errors").remove("live_scanned_at");
        ledger = raise(noLive, ledger, RulebookService.builtin(), "2026-11-09T11:50:00Z");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(ledger, "issue.mod.log.create").status());
    }

    /** Fix 2, R2: a mod pushed out of the 5-entry peek that errored after the boot keeps its row. */
    @Test
    void newerErrorOutsideThePeekKeepsTheRow() {
        List<IssuesLiveRecord> ledger = raise(modCache("2026-11-09T10:59:00Z", null, null), List.of(),
                RulebookService.builtin(), "2026-11-09T11:00:00Z");
        // The peek no longer lists create, but the full block says it errored at 11:40, after the 11:30 boot.
        JsonObject c = cache("{\"mod_issues\":{\"entries\":[]},\"startup_profile\":{\"status\":\"ok\","
                + "\"done_at\":\"2026-11-09T11:30:00Z\",\"errors\":[]},\"mod_log_errors\":{"
                + "\"scanned_at\":\"2026-11-09T11:45:00Z\",\"live_scanned_at\":\"2026-11-09T11:45:00Z\","
                + "\"entries\":[{\"mod_id\":\"create\",\"total\":3,\"last_seen_epoch\":"
                + epoch("2026-11-09T11:40:00Z") + "}]}}");
        ledger = raise(c, ledger, RulebookService.builtin(), "2026-11-09T11:46:00Z");
        IssuesLiveRecord row = one(ledger, "issue.mod.log.create");
        assertFalse("clean_boot".equals(row.resolvedReason()));
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row.status());
    }

    /** Fix 2, R2: a row with no legacy_key has no mod to look up, so it uses the hold-down, not the clean-boot close. */
    @Test
    void aRowWithNoLegacyKeyFallsBackToTheHoldDown() {
        IssuesLiveRecord carried = IssuesLiveRecord.builder().id("issue.mod.log.create").key("issue.mod.log.create")
                .status("open").window("live").source("ops").severity("warning").message("m")
                .evidenceFingerprint("issue.mod.log|create").ruleId("issue.mod.log").ruleSource("builtin")
                .firstSeen("2026-11-09T11:00:00Z").lastSeen("2026-11-09T11:00:00Z").build();
        JsonObject c = cache("{\"mod_issues\":{\"entries\":[]},\"startup_profile\":{\"status\":\"ok\","
                + "\"done_at\":\"2026-11-09T11:30:00Z\",\"errors\":[]},\"mod_log_errors\":{"
                + "\"scanned_at\":\"2026-11-09T11:45:00Z\",\"live_scanned_at\":\"2026-11-09T11:45:00Z\","
                + "\"entries\":[{\"mod_id\":\"create\",\"total\":3,\"last_seen_epoch\":"
                + epoch("2026-11-09T10:59:00Z") + "}]}}");
        List<IssuesLiveRecord> ledger = raise(c, List.of(carried), RulebookService.builtin(), "2026-11-09T11:46:00Z");
        IssuesLiveRecord row = one(ledger, "issue.mod.log.create");
        assertFalse("clean_boot".equals(row.resolvedReason()));
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row.status());
    }

    /** No error row for the mod: nothing says the boot was newer than the error, so the row stays. */
    @Test
    void modRowWithNoErrorRowStaysOpenAfterABoot() {
        List<IssuesLiveRecord> ledger = raise(cache(PEEK_LOG), List.of(), RulebookService.builtin(),
                "2026-11-09T11:00:00Z");
        JsonObject later = cache(PEEK_LOG);
        later.add("startup_profile", cache("{\"status\":\"ok\",\"done_at\":\"2026-11-09T11:30:00Z\"}"));
        ledger = raise(later, ledger, RulebookService.builtin(), "2026-11-09T12:00:00Z");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(ledger, "issue.mod.log.create").status());
    }

    // ------------------------------------------------------------------ the ledger (A18, A26)

    private static final String[][] CASES = {
        {"issue.mod.log.create", PEEK_LOG, "issue.mod.log", "MOD-create", "warning"},
        {"issue.mod.jar-drift.create-1-21-jar", JAR, "issue.mod.jar-drift", "MOD_JAR_DRIFT:create-1.21.jar", "warning"},
        {"issue.mod.client-on-server.xaeros", CLIENT, "issue.mod.client-on-server", "CLIENT_ON_SERVER:xaeros", "info"},
    };

    @Test
    void aCarriedReviewedRowStaysReviewedOnItsFirstLivePass() throws Exception {
        for (String[] c : CASES) {
            InMemoryOpsStore store = new InMemoryOpsStore();
            JsonObject seed = cache(c[1]);
            IssuesLiveRecord carried = IssuesLiveRecord.builder().id(c[0]).key(c[0]).status("reviewed").window("live")
                    .source("ops").severity(c[4]).message("m").evidenceFingerprint(c[2]).ruleId(c[2])
                    .ruleSource("builtin").legacyKey(c[3]).build();
            store.save(save -> {
                seed.entrySet().forEach(e -> save.document().add(e.getKey(), e.getValue()));
                IssuesLiveStore.writeAll(save.document(), List.of(carried), "2026-10-01T00:00:00Z");
            });
            OpsCacheWriter.refreshIssuesLive(store, true, 14.0, null, 24.0,
                    IssueSuppressionStore.load(temp.resolve("state.json"), "", ""), RulebookService.builtin());
            IssuesLiveRecord after = one(IssuesLiveStore.readAll(store.readDocument()), c[0]);
            assertEquals("reviewed", after.status(), c[0]);
        }
    }

    @Test
    void aConfRegexOnTheOldIdMutesANewlyRaisedRow() throws Exception {
        for (String[] c : CASES) {
            InMemoryOpsStore store = new InMemoryOpsStore();
            JsonObject seed = cache(c[1]);
            store.save(save -> seed.entrySet().forEach(e -> save.document().add(e.getKey(), e.getValue())));
            IssueSuppressionStore mutes = IssueSuppressionStore.load(temp.resolve("s.json"), "",
                    "^" + Pattern.quote(c[3]) + "$");
            OpsCacheWriter.refreshIssuesLive(store, true, 14.0, null, 24.0, mutes, RulebookService.builtin());
            IssuesLiveRecord row = one(IssuesLiveStore.readAll(store.readDocument()), c[0]);
            assertEquals("suppressed", row.status(), c[0]);
            assertEquals("conf", row.suppressedBy(), c[0]);
            assertEquals(c[3], row.legacyKey(), c[0]);
        }
    }

    // ------------------------------------------------------------------ A34: a hang with no start time

    @Test
    void aHangWithNoStartTimeHasTheDashFingerprint() {
        IssuesLiveRecord row = one(raise(cache("{\"soft_hang\":{\"active\":true,\"stall_seconds\":42}}")),
                "issue.server.soft-hang");
        assertEquals("issue.server.soft-hang|-", row.evidenceFingerprint());
    }

    @Test
    void aCarriedReviewedHangWithNoStartTimeStaysReviewed() throws Exception {
        InMemoryOpsStore store = new InMemoryOpsStore();
        JsonObject seed = cache("{\"soft_hang\":{\"active\":true,\"stall_seconds\":42}}");
        IssuesLiveRecord carried = IssuesLiveRecord.builder().id("issue.server.soft-hang").key("issue.server.soft-hang")
                .status("reviewed").window("live").source("ops").severity("critical").message("m")
                .evidenceFingerprint("issue.server.soft-hang|-").ruleId("issue.server.soft-hang")
                .ruleSource("builtin").legacyKey("SOFT_HANG").build();
        store.save(save -> {
            seed.entrySet().forEach(e -> save.document().add(e.getKey(), e.getValue()));
            IssuesLiveStore.writeAll(save.document(), List.of(carried), "2026-10-01T00:00:00Z");
        });
        OpsCacheWriter.refreshIssuesLive(store, true, 14.0, null, 24.0,
                IssueSuppressionStore.load(temp.resolve("state.json"), "", ""), RulebookService.builtin());
        assertEquals("reviewed", one(IssuesLiveStore.readAll(store.readDocument()), "issue.server.soft-hang").status());
    }
}
