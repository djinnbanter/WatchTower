package dev.mcstatus.watchtower.core.ops;

import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.cache;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.has;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.one;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R11 T8: the log, disk and backup checks are built-in rules, and the old Java raisers are gone. */
class LiveRulesBatch1Test {

    @TempDir
    Path temp;

    // ------------------------------------------------------------------ log (A13)

    /** The log_stale block as the live check writes it, for a log last written {@code gapMillis} ago. */
    private JsonObject logBlock(long gapMillis) throws IOException {
        Path log = temp.resolve("latest.log");
        Files.writeString(log, "x");
        Instant now = Instant.parse("2026-11-09T12:00:00Z");
        Files.setLastModifiedTime(log, FileTime.fromMillis(now.toEpochMilli() - gapMillis));
        int limit = (int) RulebookService.builtin().limitResolver().value("limit.log.stale_minutes");
        JsonObject root = new JsonObject();
        root.add("log_stale", LogStaleEvaluator.evaluate(log, true, limit, now));
        return root;
    }

    @Test
    void logGapFifteenStaysClosed() throws IOException {
        assertFalse(has(raise(logBlock(15 * 60_000L)), "issue.log.stale"));
    }

    @Test
    void logGapSixteenOpens() throws IOException {
        IssuesLiveRecord row = one(raise(logBlock(16 * 60_000L)), "issue.log.stale");
        assertEquals("warning", row.severity());
        assertEquals("issue.log.stale", row.key());
        assertEquals("issue.log.stale", row.evidenceFingerprint());
    }

    /** 15.02 minutes rounds to 15.0 for display but is over the limit, so it opens (the old unrounded test). */
    @Test
    void logGapFifteenPointZeroTwoOpens() throws IOException {
        JsonObject root = logBlock(901_200L);
        assertEquals(15.0, root.getAsJsonObject("log_stale").get("gap_minutes").getAsDouble());
        assertTrue(has(raise(root), "issue.log.stale"));
    }

    @Test
    void logStaleKeepsTheCacheMessageOrTheDefault() {
        assertEquals("Log is quiet.", one(raise(cache("{\"log_stale\":{\"active\":true,\"message\":\"Log is quiet.\"}}")),
                "issue.log.stale").message());
        assertEquals("Server log looks stale — the process may have stopped writing.", one(
                raise(cache("{\"log_stale\":{\"active\":true}}")), "issue.log.stale").message());
        assertTrue(has(raise(cache("{\"log_stale\":{\"stale\":true}}")), "issue.log.stale"), "legacy flag name");
        assertFalse(has(raise(cache("{\"log_stale\":{\"active\":false}}")), "issue.log.stale"));
    }

    // ------------------------------------------------------------------ disk

    @Test
    void diskJumpOpensWithoutPercent() {
        IssuesLiveRecord row = one(raise(cache("{\"disk_jump\":{\"active\":true}}")), "issue.disk.jump");
        assertEquals("warning", row.severity());
        assertEquals("issue.disk.jump", row.evidenceFingerprint());
        assertFalse(has(raise(cache("{\"disk_jump\":{\"active\":false,\"disk_use_pct\":97}}")), "issue.disk.jump"));
    }

    private static JsonObject fill(String days) {
        return cache("{\"disk_projection\":{\"verdict\":\"filling\",\"confidence\":\"medium\",\"days_until_full\":"
                + days + "}}");
    }

    @Test
    void fillThreeDaysIsWarning() {
        IssuesLiveRecord row = one(raise(fill("3.0")), "issue.disk.fill-projected");
        assertEquals("warning", row.severity());
        assertEquals("issue.disk.fill-projected", row.evidenceFingerprint());
    }

    @Test
    void fillJustOverThreeDaysIsInfo() {
        assertEquals("info", one(raise(fill("3.1")), "issue.disk.fill-projected").severity());
        assertEquals("info", one(raise(fill("14.0")), "issue.disk.fill-projected").severity());
    }

    @Test
    void fillStaysClosedBeyondTheWindowAndAtZeroDays() {
        assertFalse(has(raise(fill("14.5")), "issue.disk.fill-projected"));
        // The live check never raised at zero days: the full disk is the disk-high check's job (D5 A).
        assertFalse(has(raise(fill("0")), "issue.disk.fill-projected"));
    }

    @Test
    void fillNeedsAFillingVerdictAndEnoughData() {
        assertFalse(has(raise(cache("{\"disk_projection\":{\"verdict\":\"stable\",\"days_until_full\":5}}")),
                "issue.disk.fill-projected"));
        assertFalse(has(raise(cache("{\"disk_projection\":{\"verdict\":\"filling\",\"confidence\":\"insufficient\","
                + "\"days_until_full\":5}}")), "issue.disk.fill-projected"));
        // No confidence field is allowed, as before.
        assertTrue(has(raise(cache("{\"disk_projection\":{\"verdict\":\"filling\",\"days_until_full\":5}}")),
                "issue.disk.fill-projected"));
    }

    @Test
    void fillUsesTheConfWindow() {
        assertFalse(has(raise(fill("10"), true, LiveRuleSupport.withConf("DISK_FILL_WARN_DAYS=5")),
                "issue.disk.fill-projected"));
        assertTrue(has(raise(fill("4"), true, LiveRuleSupport.withConf("DISK_FILL_WARN_DAYS=5")),
                "issue.disk.fill-projected"));
    }

    @Test
    void fillSayingKeepsTheCacheMessageOrTheDefault() {
        JsonObject withMessage = fill("5");
        withMessage.getAsJsonObject("disk_projection").addProperty("message", "Disk full in 5 days.");
        assertEquals("Disk full in 5 days.", one(raise(withMessage), "issue.disk.fill-projected").message());
        assertEquals("Disk may fill at the current growth rate.",
                one(raise(fill("5")), "issue.disk.fill-projected").message());
    }

    // ------------------------------------------------------------------ backups (A14)

    private static JsonObject backups(String lastBackup) {
        return cache("{\"backups_live\":{\"last_backup\":" + lastBackup + "}}");
    }

    @Test
    void backupNotFoundReturnsBeforeStaleAndVerify() {
        JsonObject root = cache("{\"backups_live\":{\"last_backup\":{\"status\":\"not_found\",\"age_hours\":999,"
                + "\"stale\":true},\"inventory\":[{\"verify\":{\"status\":\"broken\"}}]}}");
        List<IssuesLiveRecord> rows = raise(root);
        assertTrue(has(rows, "issue.backup.not-found"));
        assertFalse(has(rows, "issue.backup.stale"));
        assertFalse(has(rows, "issue.backup.verify-failed"));
        assertEquals("issue.backup.not-found", one(rows, "issue.backup.not-found").evidenceFingerprint());
        assertTrue(has(raise(backups("{\"status\":\"not_found\"}")), "issue.backup.not-found"));
    }

    @Test
    void backupStaleByAgeStatusOrFlag() {
        assertTrue(has(raise(backups("{\"status\":\"success\",\"age_hours\":30}")), "issue.backup.stale"));
        assertTrue(has(raise(backups("{\"status\":\"stale\"}")), "issue.backup.stale"));
        assertTrue(has(raise(backups("{\"status\":\"ok\",\"stale\":true}")), "issue.backup.stale"));
        assertTrue(has(raise(backups("{\"age_days\":2}")), "issue.backup.stale"), "age_days times 24");
        assertFalse(has(raise(backups("{\"status\":\"success\",\"age_hours\":24}")), "issue.backup.stale"));
        assertFalse(has(raise(backups("{\"status\":\"success\",\"age_hours\":3}")), "issue.backup.stale"));
        assertEquals("No backup in the last 24 hours.",
                one(raise(backups("{\"age_hours\":30}")), "issue.backup.stale").message());
    }

    @Test
    void backupUnconfiguredRaisesNothing() {
        List<IssuesLiveRecord> rows = raise(cache("{\"backups_live\":{\"last_backup\":{\"status\":\"unconfigured\","
                + "\"age_hours\":999,\"stale\":true},\"inventory\":[{\"verify\":{\"status\":\"broken\"}}]}}"));
        assertEquals(List.of(), rows);
    }

    @Test
    void backupStaleUsesTheConfHoursAndSaysThem() {
        RulebookService hours48 = LiveRuleSupport.withConf("BACKUP_STALE_HOURS=48");
        assertFalse(has(raise(backups("{\"age_hours\":30}"), true, hours48), "issue.backup.stale"));
        IssuesLiveRecord row = one(raise(backups("{\"age_hours\":60}"), true, hours48), "issue.backup.stale");
        assertEquals("No backup in the last 2 days.", row.message());
    }

    @Test
    void backupVerifyFailedCarriesTheStatusInItsFingerprint() {
        JsonObject root = cache("{\"backups_live\":{\"last_backup\":{\"status\":\"success\",\"age_hours\":1},"
                + "\"inventory\":[{\"filename\":\"newest.zip\",\"verify\":{\"status\":\"Broken\"}},"
                + "{\"verify\":{\"status\":\"ok\"}}]}}");
        IssuesLiveRecord row = one(raise(root), "issue.backup.verify-failed");
        assertEquals("issue.backup.verify-failed|broken", row.evidenceFingerprint());
        assertEquals("issue.backup.verify-failed", row.key());
        assertEquals("warning", row.severity());
        assertTrue(row.message().contains("newest.zip"), row.message());
        assertFalse(has(raise(cache("{\"backups_live\":{\"last_backup\":{\"status\":\"success\"},\"inventory\":["
                + "{\"verify\":{\"status\":\"ok\"}},{\"verify\":{\"status\":\"broken\"}}]}}")),
                "issue.backup.verify-failed"), "only the newest row counts");
    }

    @Test
    void backupTrackingOffRaisesNoBackupRows() {
        JsonObject root = backups("{\"status\":\"not_found\"}");
        assertEquals(List.of(), raise(root, false, RulebookService.builtin()));
        assertTrue(has(raise(root, true, RulebookService.builtin()), "issue.backup.not-found"));
    }

    // ------------------------------------------------------------------ the ledger (A16, A18, A26)

    /** Rule id, a cache that raises it, its fingerprint, the old key it moved from. */
    private static final String[][] CASES = {
        {"issue.log.stale", "{\"log_stale\":{\"active\":true}}", "issue.log.stale", "LOG_STALE"},
        {"issue.disk.jump", "{\"disk_jump\":{\"active\":true}}", "issue.disk.jump", "DISK_HIGH"},
        {"issue.disk.fill-projected",
            "{\"disk_projection\":{\"verdict\":\"filling\",\"days_until_full\":5}}", "issue.disk.fill-projected",
            "DISK_FILL_PROJECTED"},
        {"issue.backup.not-found", "{\"backups_live\":{\"last_backup\":{\"status\":\"not_found\"}}}",
            "issue.backup.not-found", "BACKUP_NOT_FOUND"},
        {"issue.backup.stale", "{\"backups_live\":{\"last_backup\":{\"age_hours\":30}}}", "issue.backup.stale",
            "BACKUP_STALE"},
        {"issue.backup.verify-failed", "{\"backups_live\":{\"last_backup\":{\"status\":\"success\"},"
            + "\"inventory\":[{\"verify\":{\"status\":\"broken\"}}]}}", "issue.backup.verify-failed|broken",
            "BACKUP_VERIFY_FAILED"},
    };

    private IssueSuppressionStore noMutes() {
        return IssueSuppressionStore.load(temp.resolve("state.json"), "", "");
    }

    @Test
    void aCarriedReviewedRowStaysReviewedOnItsFirstLivePass() throws Exception {
        for (String[] c : CASES) {
            InMemoryOpsStore store = new InMemoryOpsStore();
            JsonObject seed = cache(c[1]);
            IssuesLiveRecord carried = IssuesLiveRecord.builder().id(c[0]).key(c[0]).status("reviewed").window("live")
                    .source("ops").severity("warning").message("m").evidenceFingerprint(c[2]).ruleId(c[0])
                    .ruleSource("builtin").legacyKey(c[3]).build();
            store.save(save -> {
                seed.entrySet().forEach(e -> save.document().add(e.getKey(), e.getValue()));
                IssuesLiveStore.writeAll(save.document(), List.of(carried), "2026-10-01T00:00:00Z");
            });
            OpsCacheWriter.refreshIssuesLive(store, true, 14.0, null, 24.0, noMutes(), RulebookService.builtin());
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
            IssueSuppressionStore mutes = IssueSuppressionStore.load(temp.resolve("s.json"), "", "^" + c[3] + "$");
            OpsCacheWriter.refreshIssuesLive(store, true, 14.0, null, 24.0, mutes, RulebookService.builtin());
            IssuesLiveRecord row = one(IssuesLiveStore.readAll(store.readDocument()), c[0]);
            assertEquals("suppressed", row.status(), c[0]);
            assertEquals("conf", row.suppressedBy(), c[0]);
            assertEquals(c[3], row.legacyKey(), c[0]);
        }
    }

    @Test
    void noEntityRuleMeansNoEntityBagsAreBuilt() throws Exception {
        // A book with no rule that reads an entity fact makes no row for an external-kill block.
        InMemoryOpsStore store = new InMemoryOpsStore();
        store.save(save -> {
            save.document().add("disk_jump", cache("{\"active\":true}"));
            save.document().add("external_kill", cache("{\"subtype\":\"oom\",\"active\":true}"));
        });
        OpsCacheWriter.refreshIssuesLive(store, true, 14.0, null, 24.0, noMutes(),
                LiveRuleSupport.builtinWithoutEntityRules());
        List<String> ruleRows = IssuesLiveStore.readAll(store.readDocument()).stream()
                .filter(r -> !r.ruleId().isBlank()).map(IssuesLiveRecord::id).toList();
        assertEquals(List.of("issue.disk.jump"), ruleRows);
        assertFalse(new Findings(LiveRuleSupport.builtinWithoutEntityRules(), System::nanoTime).readsEntityFacts());
    }

    @Test
    void anEntityRuleMeansEntityBagsAreBuilt() throws Exception {
        Path p = temp.resolve("rules/issue/example/demo.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, "id: issue.example.demo\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: external_kill.subtype, present: true }\n"
                + "result: { severity: warning, key_suffix: [external_kill.subtype] }\n"
                + "text: { title: T, summary: S }\n", java.nio.charset.StandardCharsets.UTF_8);
        var loaded = dev.mcstatus.watchtower.core.rulebook.RulebookLoader.loadFolder(temp,
                dev.mcstatus.watchtower.core.rulebook.Source.OFFICIAL);
        assertEquals(List.of(), loaded.diagnostics());
        var book = new dev.mcstatus.watchtower.core.rulebook.Rulebook("b", "1", loaded.book().rules(),
                java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), loaded.book().factsRead());
        RulebookService service = new RulebookService(book);
        assertTrue(new Findings(service, System::nanoTime).readsEntityFacts());

        InMemoryOpsStore store = new InMemoryOpsStore();
        store.save(save -> {
            save.document().add("disk_jump", cache("{\"active\":true}"));
            save.document().add("external_kill", cache("{\"subtype\":\"oom\"}"));
        });
        OpsCacheWriter.refreshIssuesLive(store, true, 14.0, null, 24.0, noMutes(), service);
        List<String> ruleRows = IssuesLiveStore.readAll(store.readDocument()).stream()
                .filter(r -> !r.ruleId().isBlank()).map(IssuesLiveRecord::id).toList();
        assertEquals(List.of("issue.example.demo.oom"), ruleRows);
    }

    // ------------------------------------------------------------------ fix round 1

    /** M1: the old raiser matched the status word without regard to case. */
    @Test
    void backupStatusStaleMatchesInAnyCase() {
        JsonObject c = cache("{\"backups_live\":{\"last_backup\":{\"status\":\"STALE\"}}}");
        assertTrue(has(raise(c), "issue.backup.stale"));
    }

    /** I4: with no entity rule the writer path builds one bag; an entity rule adds the entity bags. */
    @Test
    void noEntityRuleBuildsNoEntityBags() {
        JsonObject c = cache("{\"external_kill\":{\"subtype\":\"oom\"},\"disk_jump\":{\"active\":true}}");
        assertEquals(1, LiveRuleSupport.bagCount(c, LiveRuleSupport.builtinWithoutEntityRules()));
    }

    /** M4: the hold band of a fill row follows the conf: with a 5 day window a row at 6 days is held open, not cleared. */
    @Test
    void diskFillHoldBandFollowsTheConf() {
        RulebookService five = LiveRuleSupport.withConf("DISK_FILL_WARN_DAYS=5");
        JsonObject near = cache("{\"disk_projection\":{\"verdict\":\"filling\",\"days_until_full\":3.0}}");
        List<IssuesLiveRecord> rows = raise(near, List.of(), five, "2026-11-09T12:00:00Z");
        assertEquals("open", one(rows, "issue.disk.fill-projected").status());
        JsonObject band = cache("{\"disk_projection\":{\"verdict\":\"filling\",\"days_until_full\":6.0}}");
        for (String at : List.of("2026-11-09T12:10:00Z", "2026-11-09T12:20:00Z", "2026-11-09T12:30:00Z")) {
            rows = raise(band, rows, five, at);
        }
        assertEquals("open", one(rows, "issue.disk.fill-projected").status());
    }
}
