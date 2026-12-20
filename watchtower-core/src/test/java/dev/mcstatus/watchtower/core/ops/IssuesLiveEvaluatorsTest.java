package dev.mcstatus.watchtower.core.ops;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IssuesLiveEvaluatorsTest {

    @Test
    void lagAndLogStaleAndDiskProduceKeys() {
        JsonObject cache = new JsonObject();

        JsonObject lag = new JsonObject();
        JsonArray lagEntries = new JsonArray();
        JsonObject le = new JsonObject();
        le.addProperty("severity", "critical");
        le.addProperty("message", "MSPT spike");
        le.addProperty("incident_id", "2026-01-01");
        lagEntries.add(le);
        lag.add(OpsCacheSchema.LAG_ISSUES_ENTRIES, lagEntries);
        cache.add(OpsCacheSchema.LAG_ISSUES, lag);

        JsonObject stale = new JsonObject();
        stale.addProperty("active", true);
        stale.addProperty("message", "log quiet");
        cache.add(OpsCacheSchema.LOG_STALE, stale);

        JsonObject proj = new JsonObject();
        proj.addProperty("verdict", "filling");
        proj.addProperty("confidence", "ok");
        proj.addProperty("days_until_full", 12.0);
        proj.addProperty("message", "≈12 days until full at current growth");
        cache.add(OpsCacheSchema.DISK_PROJECTION, proj);

        List<IssuesLiveRecord> merged = IssuesLiveEvaluators.evaluateAndMerge(
                cache, List.of(), true, "2026-07-21T12:00:00Z", 14.0, limits());
        assertTrue(merged.stream().noneMatch(r -> "TICK_LAG".equals(r.normalizedKey())));
        List<IssuesLiveRecord> rules = LiveRuleSupport.raise(cache);
        assertTrue(LiveRuleSupport.has(rules, "issue.lag.tick"));
        assertTrue(LiveRuleSupport.has(rules, "issue.log.stale"));
        assertTrue(LiveRuleSupport.has(rules, "issue.disk.fill-projected"));
    }

    @Test
    void lagResolvedOnlyClearsTickLag() {
        String t0 = "2026-07-21T12:00:00Z";
        JsonObject cache = new JsonObject();
        JsonObject lag = new JsonObject();
        JsonArray lagEntries = new JsonArray();
        JsonObject resolved = new JsonObject();
        resolved.addProperty("severity", "critical");
        resolved.addProperty("message", "old spike");
        resolved.addProperty("resolved", true);
        lagEntries.add(resolved);
        lag.add(OpsCacheSchema.LAG_ISSUES_ENTRIES, lagEntries);
        cache.add(OpsCacheSchema.LAG_ISSUES, lag);

        List<IssuesLiveRecord> open = IssuesLiveStore.upsert(List.of(),
                IssuesLiveRecord.builder().id("TICK_LAG").message("lag").build(), t0);
        List<IssuesLiveRecord> after = IssuesLiveEvaluators.evaluateAndMerge(cache, open, true, t0, limits());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED,
                after.stream().filter(r -> "TICK_LAG".equals(r.normalizedKey())).findFirst().orElseThrow().status());
        assertTrue(LiveRuleSupport.raise(cache).isEmpty());
    }

    @Test
    void clearingLagResolvesOpenTickLag() {
        String t0 = "2026-07-21T12:00:00Z";
        List<IssuesLiveRecord> open = IssuesLiveStore.upsert(List.of(),
                IssuesLiveRecord.builder().id("TICK_LAG").message("lag").build(), t0);
        // R44: the lag block must be there for lag to count as checked; lag closes after one clear pass.
        JsonObject empty = withEmptyBlock(OpsCacheSchema.LAG_ISSUES);
        List<IssuesLiveRecord> after = IssuesLiveEvaluators.evaluateAndMerge(empty, open, true, t0, limits());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED,
                after.stream().filter(r -> "TICK_LAG".equals(r.normalizedKey())).findFirst().orElseThrow().status());
    }

    @Test
    void clearingModIssuesResolvesModLogKeys() {
        String t0 = "2026-07-21T12:00:00Z";
        List<IssuesLiveRecord> open = IssuesLiveStore.upsert(List.of(),
                IssuesLiveRecord.builder().id("MOD_LOG:create").message("Create error").build(), t0);
        // R44: the input block must be there for the key to count as checked, and the row closes after
        // the hold-down: two clear passes ten minutes apart.
        JsonObject empty = withEmptyBlock(OpsCacheSchema.MOD_ISSUES);
        List<IssuesLiveRecord> first = IssuesLiveEvaluators.evaluateAndMerge(empty, open, true, t0, limits());
        assertEquals(IssuesLiveSchema.STATUS_OPEN,
                first.stream().filter(r -> "MOD_LOG:CREATE".equals(r.normalizedKey())).findFirst().orElseThrow().status());
        List<IssuesLiveRecord> after = IssuesLiveEvaluators.evaluateAndMerge(
                empty, first, true, tenMinutesAfter(t0), limits());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED,
                after.stream().filter(r -> "MOD_LOG:CREATE".equals(r.normalizedKey())
                        || "MOD_LOG:create".equalsIgnoreCase(r.normalizedKey()))
                        .findFirst().orElseThrow().status());
    }

    @Test
    void fromBackupsNotFoundUnderLastBackup() {
        JsonObject cache = new JsonObject();
        JsonObject backups = new JsonObject();
        JsonObject last = new JsonObject();
        last.addProperty("status", "not_found");
        backups.add("last_backup", last);
        cache.add(OpsCacheSchema.BACKUPS_LIVE, backups);

        List<IssuesLiveRecord> out = LiveRuleSupport.raise(cache);
        assertEquals(1, out.size());
        assertEquals("issue.backup.not-found", out.getFirst().id());
        assertEquals("issue.backup.not-found", out.getFirst().evidenceFingerprint());
        assertEquals("No backup archive found.", out.getFirst().message());
    }

    @Test
    void fromBackupsAgeOver24HoursIsStaleEvenWhenStatusSuccess() {
        JsonObject cache = new JsonObject();
        JsonObject backups = new JsonObject();
        JsonObject last = new JsonObject();
        last.addProperty("status", "success");
        last.addProperty("stale", false);
        last.addProperty("age_hours", 48.0);
        last.addProperty("warn_days", 7);
        backups.add("last_backup", last);
        cache.add(OpsCacheSchema.BACKUPS_LIVE, backups);

        List<IssuesLiveRecord> out = LiveRuleSupport.raise(cache);
        assertEquals(1, out.size());
        assertEquals("issue.backup.stale", out.getFirst().id());
        assertEquals("issue.backup.stale", out.getFirst().evidenceFingerprint());
        assertEquals("No backup in the last 24 hours.", out.getFirst().message());
    }

    @Test
    void fromBackupsVerifyFailedOnNewestBroken() {
        JsonObject cache = new JsonObject();
        JsonObject backups = new JsonObject();
        JsonObject last = new JsonObject();
        last.addProperty("status", "success");
        last.addProperty("age_hours", 1.0);
        backups.add("last_backup", last);
        JsonArray inv = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("path", "/b/newest.zip");
        row.addProperty("filename", "newest.zip");
        JsonObject verify = new JsonObject();
        verify.addProperty("status", "broken");
        row.add("verify", verify);
        inv.add(row);
        backups.add("inventory", inv);
        cache.add(OpsCacheSchema.BACKUPS_LIVE, backups);

        List<IssuesLiveRecord> out = LiveRuleSupport.raise(cache);
        assertTrue(out.stream().anyMatch(r -> "issue.backup.verify-failed".equals(r.id())));
    }

    @Test
    void backupFingerprintStableAcrossAgeHours() {
        JsonObject cacheA = backupCacheWithAge(48.0);
        JsonObject cacheB = backupCacheWithAge(49.5);
        List<IssuesLiveRecord> first = LiveRuleSupport.raise(cacheA);
        String fpA = first.getFirst().evidenceFingerprint();
        String fpB = LiveRuleSupport.raise(cacheB).getFirst().evidenceFingerprint();
        assertEquals("issue.backup.stale", fpA);
        assertEquals(fpA, fpB);

        String t0 = "2026-07-21T12:00:00Z";
        List<IssuesLiveRecord> reviewed = IssuesLiveStore.markReviewed(first, "issue.backup.stale", t0);
        assertEquals(IssuesLiveSchema.STATUS_REVIEWED, reviewed.getFirst().status());

        List<IssuesLiveRecord> after = LiveRuleSupport.raise(cacheB, reviewed);
        assertEquals(IssuesLiveSchema.STATUS_REVIEWED,
                after.stream().filter(r -> "issue.backup.stale".equals(r.id())).findFirst().orElseThrow().status());
    }

    @Test
    void fromLogStaleUsesActiveField() {
        JsonObject cache = new JsonObject();
        JsonObject stale = new JsonObject();
        stale.addProperty("active", true);
        stale.addProperty("message", "quiet");
        cache.add(OpsCacheSchema.LOG_STALE, stale);
        assertEquals(1, LiveRuleSupport.raise(cache).size());

        JsonObject inactive = new JsonObject();
        inactive.addProperty("active", false);
        cache.add(OpsCacheSchema.LOG_STALE, inactive);
        assertTrue(LiveRuleSupport.raise(cache).isEmpty());
    }

    @Test
    void fromSoftHangActiveEmitsSoftHang() {
        JsonObject cache = new JsonObject();
        JsonObject soft = new JsonObject();
        soft.addProperty(OpsCacheSchema.SOFT_HANG_ACTIVE, true);
        soft.addProperty(OpsCacheSchema.SOFT_HANG_PHASE, "ticking");
        soft.addProperty(OpsCacheSchema.SOFT_HANG_STALL_SECONDS, 48);
        soft.addProperty(OpsCacheSchema.SOFT_HANG_STARTED_AT, "2026-08-02T00:00:00Z");
        cache.add(OpsCacheSchema.SOFT_HANG, soft);
        List<IssuesLiveRecord> out = LiveRuleSupport.raise(cache);
        assertEquals(1, out.size());
        assertEquals("issue.server.soft-hang", out.getFirst().id());
        assertEquals("critical", out.getFirst().severity());
        assertTrue(out.getFirst().message().contains("Server tick frozen"));
    }

    @Test
    void fromSoftHangIncludesLikelyCauseInMessageAndSteps() {
        JsonObject cache = new JsonObject();
        JsonObject soft = new JsonObject();
        soft.addProperty(OpsCacheSchema.SOFT_HANG_ACTIVE, true);
        soft.addProperty(OpsCacheSchema.SOFT_HANG_PHASE, "ticking");
        soft.addProperty(OpsCacheSchema.SOFT_HANG_STALL_SECONDS, 48);
        soft.addProperty(OpsCacheSchema.SOFT_HANG_STARTED_AT, "2026-08-02T00:00:00Z");
        soft.addProperty(OpsCacheSchema.SOFT_HANG_LIKELY_CAUSE, "entity_tick");
        soft.addProperty(OpsCacheSchema.SOFT_HANG_LIKELY_CAUSE_SUMMARY, "Looks stuck while ticking entities");
        soft.addProperty(OpsCacheSchema.SOFT_HANG_LIKELY_CAUSE_CONFIDENCE, "medium");
        soft.addProperty(OpsCacheSchema.SOFT_HANG_SUSPECT_MOD, "example");
        soft.addProperty(OpsCacheSchema.SOFT_HANG_DUMP_PATH, "watchtower/hangs/hang-x.txt");
        cache.add(OpsCacheSchema.SOFT_HANG, soft);
        IssuesLiveRecord r = LiveRuleSupport.one(LiveRuleSupport.raise(cache), "issue.server.soft-hang");
        assertTrue(r.message().contains("Looks stuck while ticking entities"));
        assertFalse(r.message().contains("example"));
        assertTrue(r.fixSteps().stream().anyMatch(s ->
                s.contains("entity") || s.contains("farm") || s.contains("mob")));
        assertTrue(r.fixSteps().stream().anyMatch(s -> s.contains("example") && s.contains("lead")));
    }

    @Test
    void evaluateAndMergeResolvesSoftHangWhenInactive() {
        String t0 = "2026-08-02T00:00:00Z";
        IssuesLiveRecord open = IssuesLiveRecord.builder()
                .id("SOFT_HANG")
                .key("SOFT_HANG")
                .severity("critical")
                .message("Server tick frozen")
                .source(IssuesLiveSchema.SOURCE_OPS)
                .build();
        JsonObject cache = new JsonObject();
        JsonObject soft = new JsonObject();
        soft.addProperty(OpsCacheSchema.SOFT_HANG_ACTIVE, false);
        soft.addProperty(OpsCacheSchema.SOFT_HANG_RECOVERED_AT, t0);
        cache.add(OpsCacheSchema.SOFT_HANG, soft);
        // R44 hold-down: still open after the first clear pass, closed after the second ten minutes later.
        List<IssuesLiveRecord> first = IssuesLiveEvaluators.evaluateAndMerge(cache, List.of(open), true, t0, limits());
        assertTrue(first.stream().anyMatch(r ->
                "SOFT_HANG".equals(r.normalizedKey())
                        && IssuesLiveSchema.STATUS_OPEN.equals(r.status())));
        List<IssuesLiveRecord> after = IssuesLiveEvaluators.evaluateAndMerge(
                cache, first, true, tenMinutesAfter(t0), limits());
        assertTrue(after.stream().noneMatch(r ->
                "SOFT_HANG".equals(r.normalizedKey())
                        && IssuesLiveSchema.STATUS_OPEN.equals(r.status())));
    }

    @Test
    void fromDiskUsesProjectionAnalyzerShape() {
        JsonObject cache = new JsonObject();
        JsonObject proj = new JsonObject();
        proj.addProperty("verdict", "filling");
        proj.addProperty("confidence", "ok");
        proj.addProperty("days_until_full", 10.0);
        proj.addProperty("message", "≈10 days until full at current growth");
        cache.add(OpsCacheSchema.DISK_PROJECTION, proj);

        List<IssuesLiveRecord> out = LiveRuleSupport.raise(cache);
        assertEquals(1, out.size());
        assertEquals("issue.disk.fill-projected", out.getFirst().id());
        assertEquals("issue.disk.fill-projected", out.getFirst().evidenceFingerprint());

        assertTrue(LiveRuleSupport.raise(cache, true, LiveRuleSupport.withConf("DISK_FILL_WARN_DAYS=5")).isEmpty());
    }

    @Test
    void diskFillFingerprintStableAcrossDaysUntilFull() {
        JsonObject cacheA = diskProjCache(12.0);
        JsonObject cacheB = diskProjCache(11.0);
        List<IssuesLiveRecord> first = LiveRuleSupport.raise(cacheA);
        String fpA = first.getFirst().evidenceFingerprint();
        String fpB = LiveRuleSupport.raise(cacheB).getFirst().evidenceFingerprint();
        assertEquals("issue.disk.fill-projected", fpA);
        assertEquals(fpA, fpB);

        String t0 = "2026-07-21T12:00:00Z";
        List<IssuesLiveRecord> reviewed = IssuesLiveStore.markReviewed(first, "issue.disk.fill-projected", t0);
        assertEquals(IssuesLiveSchema.STATUS_REVIEWED, reviewed.getFirst().status());

        List<IssuesLiveRecord> after = LiveRuleSupport.raise(cacheB, reviewed);
        assertEquals(IssuesLiveSchema.STATUS_REVIEWED,
                after.stream().filter(r -> "issue.disk.fill-projected".equals(r.id()))
                        .findFirst().orElseThrow().status());
    }

    @Test
    void lagFingerprintStableAcrossOpenCount() {
        JsonObject cacheA = lagCache(2, "critical");
        JsonObject cacheB = lagCache(1, "critical");
        String fpA = LiveRuleSupport.raise(cacheA).getFirst().evidenceFingerprint();
        String fpB = LiveRuleSupport.raise(cacheB).getFirst().evidenceFingerprint();
        assertEquals("issue.lag.tick", fpA);
        assertEquals(fpA, fpB);

        String t0 = "2026-07-21T12:00:00Z";
        List<IssuesLiveRecord> reviewed = IssuesLiveStore.markReviewed(
                LiveRuleSupport.raise(cacheA), "issue.lag.tick", t0);
        List<IssuesLiveRecord> after = LiveRuleSupport.raise(cacheB, reviewed);
        assertEquals(IssuesLiveSchema.STATUS_REVIEWED,
                after.stream().filter(r -> "issue.lag.tick".equals(r.id()))
                        .findFirst().orElseThrow().status());
    }

    @Test
    void fromBackupsAgeWithin24HoursNoIssue() {
        JsonObject cache = new JsonObject();
        JsonObject backups = new JsonObject();
        JsonObject last = new JsonObject();
        last.addProperty("status", "success");
        last.addProperty("stale", false);
        last.addProperty("age_hours", 6.0);
        backups.add("last_backup", last);
        cache.add(OpsCacheSchema.BACKUPS_LIVE, backups);

        assertTrue(LiveRuleSupport.raise(cache).isEmpty());
    }

    @Test
    void fromBackupsCustomStaleHoursGate() {
        JsonObject cache = new JsonObject();
        JsonObject backups = new JsonObject();
        JsonObject last = new JsonObject();
        last.addProperty("status", "success");
        last.addProperty("stale", false);
        last.addProperty("age_hours", 30.0);
        backups.add("last_backup", last);
        cache.add(OpsCacheSchema.BACKUPS_LIVE, backups);

        assertTrue(LiveRuleSupport.raise(cache, true, LiveRuleSupport.withConf("BACKUP_STALE_HOURS=48")).isEmpty());
        List<IssuesLiveRecord> stale = LiveRuleSupport.raise(cache, true, LiveRuleSupport.withConf("BACKUP_STALE_HOURS=24"));
        assertEquals(1, stale.size());
        assertEquals("issue.backup.stale", stale.getFirst().key());
        assertEquals("No backup in the last 24 hours.", stale.getFirst().message());
    }

    @Test
    void fromBackupsMissingLastBackupObjectYieldsNoIssue() {
        JsonObject cache = new JsonObject();
        cache.add(OpsCacheSchema.BACKUPS_LIVE, new JsonObject());
        assertTrue(LiveRuleSupport.raise(cache).isEmpty());
    }

    @Test
    void fromBackupsTrackingDisabledYieldsNoIssue() {
        JsonObject cache = new JsonObject();
        JsonObject backups = new JsonObject();
        JsonObject last = new JsonObject();
        last.addProperty("status", "not_found");
        backups.add("last_backup", last);
        cache.add(OpsCacheSchema.BACKUPS_LIVE, backups);
        assertTrue(LiveRuleSupport.raise(cache, false, dev.mcstatus.watchtower.core.rulebook.RulebookService.builtin()).isEmpty());
    }

    @Test
    void fromModJarDriftProducesWarningKey() throws Exception {
        JsonObject cache = loadFixture("samples/fixtures/issues-live/mod-jar-drift.json");
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(cache);
        assertEquals(1, rows.size());
        assertEquals("issue.mod.jar-drift.swap-jar", rows.get(0).key());
        assertEquals("MOD_JAR_DRIFT:SWAP.JAR", rows.get(0).legacyKey().toUpperCase(java.util.Locale.ROOT));
        assertEquals("warning", rows.get(0).severity());
        assertTrue(rows.get(0).message().contains("verify this was intentional"));
    }

    @Test
    void fromClientOnServerOnlyHighConfidenceLikelyRemovable() throws Exception {
        JsonObject cache = loadFixture("samples/fixtures/issues-live/client-on-server-band.json");
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(cache);
        assertEquals(1, rows.size());
        assertEquals("issue.mod.client-on-server.iris", rows.get(0).key());
        assertEquals("CLIENT_ON_SERVER:IRIS", rows.get(0).legacyKey().toUpperCase(java.util.Locale.ROOT));
        assertEquals("info", rows.get(0).severity());
        assertTrue(LiveRuleSupport.raise(cache, List.of(), dev.mcstatus.watchtower.core.rulebook.RulebookService.builtin(),
                LiveRuleSupport.NOW, false).isEmpty());
    }

    @Test
    void fromSilentFailsProducesKeyWithPath() throws Exception {
        JsonObject cache = loadFixture("samples/fixtures/issues-live/silent-fail.json");
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(cache).stream()
                .filter(r -> r.ruleId().startsWith("issue.script.")).toList();
        assertEquals(2, rows.size());
        IssuesLiveRecord kube = rows.stream()
                .filter(r -> r.normalizedKey().startsWith("ISSUE.SCRIPT.KUBEJS"))
                .findFirst()
                .orElseThrow();
        assertEquals("warning", kube.severity());
        assertTrue(kube.message().contains("kubejs/server_scripts/machines.js:42"));
        assertTrue(LiveRuleSupport.raise(cache, List.of(), new DetectorSettings(true, true, false, true, true, true)).isEmpty());

        IssuesLiveRecord reload = rows.stream()
                .filter(r -> r.normalizedKey().startsWith("ISSUE.SCRIPT.RELOAD-FAILED"))
                .findFirst()
                .orElseThrow();
        assertEquals("info", reload.severity());
        assertEquals("/reload command failed", reload.message());
    }

    /** R11 T13: an item storm the rule reads, seeded as the scan writes it (dimension, census, three scans in a row). */
    private static JsonObject itemStormCache() {
        return LiveRuleSupport.cache("{\"world_pressure\":{\"learning\":true,\"correlated_with_mspt\":false,"
                + "\"dimensions\":[{\"id\":\"minecraft:overworld\",\"entities\":3000,\"items\":1840,\"living\":900,"
                + "\"players\":2,\"baseline\":{\"entities_p95\":0}}],"
                + "\"classifiers\":[],\"streaks\":{\"item_storm:minecraft:overworld\":3}}}");
    }

    @Test
    void worldRuleProducesKeyWithDimension() {
        JsonObject cache = itemStormCache();
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(cache);
        assertEquals(1, rows.size());
        assertEquals("ISSUE.WORLD.ITEM-STORM.MINECRAFT-OVERWORLD", rows.get(0).normalizedKey());
        assertEquals("warning", rows.get(0).severity());
        assertTrue(rows.get(0).message().contains("Item storm"));
        assertTrue(LiveRuleSupport.raise(cache, List.of(), DetectorSettings.allOn().withWorldPressure(false)).isEmpty());
    }

    @Test
    void worldPressureOffSilencesTheFamily() {
        JsonObject cache = itemStormCache();
        List<IssuesLiveRecord> off = LiveRuleSupport.raise(
                cache, List.of(), DetectorSettings.allOn().withWorldPressure(false));
        assertTrue(off.stream().noneMatch(r -> r.normalizedKey().startsWith("ISSUE.WORLD")));

        List<IssuesLiveRecord> on = LiveRuleSupport.raise(cache, List.of(), DetectorSettings.allOn());
        assertEquals("ISSUE.WORLD.ITEM-STORM.MINECRAFT-OVERWORLD", on.get(0).normalizedKey());
    }

    @Test
    void worldRuleMapsPregenOutrunningDisk() {
        JsonObject cache = LiveRuleSupport.cache("{\"world_pressure\":{\"dimensions\":[],\"classifiers\":[],"
                + "\"chunk_write\":{\"dimension\":\"minecraft:overworld\",\"players\":1,\"growth\":0,"
                + "\"pregen_active\":true,\"pregen_label\":\"Chunky\",\"write_await_ms\":80,\"write_warn_ms\":50},"
                + "\"chunk_write_streaks\":{\"pregen_outrunning_disk:minecraft:overworld\":3}}}");
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(cache);
        assertEquals(1, rows.size());
        assertEquals("ISSUE.WORLD.PREGEN-OUTRUNNING-DISK.MINECRAFT-OVERWORLD", rows.get(0).normalizedKey());
        assertTrue(rows.get(0).fixSteps().get(0).toLowerCase().contains("pregen"));
    }

    @Test
    void fromJoinClinicProducesJoinSyncKey() throws Exception {
        JsonObject cache = loadFixture("samples/fixtures/issues-live/join-sync-positive.json");
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(cache);
        assertFalse(rows.isEmpty());
        assertTrue(rows.get(0).normalizedKey().startsWith("ISSUE.JOIN."));
        assertEquals("warning", rows.get(0).severity());
    }

    @Test
    void fromJoinClinicDisabledReturnsEmpty() throws Exception {
        JsonObject cache = loadFixture("samples/fixtures/issues-live/join-sync-positive.json");
        assertTrue(LiveRuleSupport.raise(cache, List.of(), new DetectorSettings(true, true, true, true, false, true)).isEmpty());
    }

    @Test
    void clearingJoinClinicResolvesKeys() {
        String t0 = "2026-07-28T12:00:00Z";
        List<IssuesLiveRecord> open = IssuesLiveStore.upsert(List.of(),
                IssuesLiveRecord.builder().id("JOIN_SYNC:mismatched_channel|Friend|create")
                        .message("join").build(), t0);
        // R44: the input block must be there for the key to count as checked, and the row closes after
        // the hold-down: two clear passes ten minutes apart.
        JsonObject empty = withEmptyBlock(OpsCacheSchema.JOIN_CLINIC);
        List<IssuesLiveRecord> first = IssuesLiveEvaluators.evaluateAndMerge(empty, open, true, t0, limits());
        assertEquals(IssuesLiveSchema.STATUS_OPEN,
                first.stream().filter(r -> r.normalizedKey().startsWith("JOIN_SYNC")).findFirst().orElseThrow().status());
        List<IssuesLiveRecord> after = IssuesLiveEvaluators.evaluateAndMerge(
                empty, first, true, tenMinutesAfter(t0), limits());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED,
                after.stream().filter(r -> r.normalizedKey().startsWith("JOIN_SYNC"))
                        .findFirst().orElseThrow().status());
    }

    @Test
    void clearingWorldPressureResolvesKeys() {
        String t0 = "2026-07-28T12:00:00Z";
        List<IssuesLiveRecord> open = IssuesLiveStore.upsert(List.of(),
                IssuesLiveRecord.builder().id("WORLD_PRESSURE:item_storm:minecraft:overworld")
                        .message("storm").build(), t0);
        // R44: the input block must be there for the key to count as checked, and the row closes after
        // the hold-down: two clear passes ten minutes apart.
        JsonObject empty = withEmptyBlock(OpsCacheSchema.WORLD_PRESSURE);
        List<IssuesLiveRecord> first = IssuesLiveEvaluators.evaluateAndMerge(empty, open, true, t0, limits());
        assertEquals(IssuesLiveSchema.STATUS_OPEN,
                first.stream().filter(r -> r.normalizedKey().startsWith("WORLD_PRESSURE")).findFirst().orElseThrow().status());
        List<IssuesLiveRecord> after = IssuesLiveEvaluators.evaluateAndMerge(
                empty, first, true, tenMinutesAfter(t0), limits());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED,
                after.stream().filter(r -> r.normalizedKey().startsWith("WORLD_PRESSURE"))
                        .findFirst().orElseThrow().status());
    }

    @Test
    void evaluateAndMergeUpsertsDriftFromOpsCacheFixture() throws Exception {
        JsonObject cache = loadFixture("samples/fixtures/ops-cache/mod-jar-drift-positive.json");
        List<IssuesLiveRecord> merged = LiveRuleSupport.raise(cache);
        assertTrue(merged.stream().anyMatch(r -> "issue.mod.jar-drift.create-6-0-0-jar".equals(r.key())));
        assertTrue(merged.stream().anyMatch(r -> "MOD_JAR_DRIFT:create-6.0.0.jar".equals(r.legacyKey())));
    }

    @Test
    void clearingDriftResolvesModJarDriftKeys() {
        String t0 = "2026-07-28T12:00:00Z";
        List<IssuesLiveRecord> open = IssuesLiveStore.upsert(List.of(),
                IssuesLiveRecord.builder().id("MOD_JAR_DRIFT:swap.jar").message("drift").build(), t0);
        // R44: the input block must be there for the key to count as checked, and the row closes after
        // the hold-down: two clear passes ten minutes apart.
        JsonObject empty = withEmptyBlock(OpsCacheSchema.MODS_INVENTORY);
        List<IssuesLiveRecord> first = IssuesLiveEvaluators.evaluateAndMerge(empty, open, true, t0, limits());
        assertEquals(IssuesLiveSchema.STATUS_OPEN,
                first.stream().filter(r -> r.normalizedKey().startsWith("MOD_JAR_DRIFT")).findFirst().orElseThrow().status());
        List<IssuesLiveRecord> after = IssuesLiveEvaluators.evaluateAndMerge(
                empty, first, true, tenMinutesAfter(t0), limits());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED,
                after.stream().filter(r -> r.normalizedKey().startsWith("MOD_JAR_DRIFT"))
                        .findFirst().orElseThrow().status());
    }

    @Test
    void clearingClientOnlyResolvesClientOnServerKeys() {
        String t0 = "2026-07-28T12:00:00Z";
        List<IssuesLiveRecord> open = IssuesLiveStore.upsert(List.of(),
                IssuesLiveRecord.builder().id("CLIENT_ON_SERVER:iris").message("client").build(), t0);
        // R44: the input block must be there for the key to count as checked, and the row closes after
        // the hold-down: two clear passes ten minutes apart.
        JsonObject empty = withEmptyBlock("mods_light");
        List<IssuesLiveRecord> first = IssuesLiveEvaluators.evaluateAndMerge(empty, open, true, t0, limits());
        assertEquals(IssuesLiveSchema.STATUS_OPEN,
                first.stream().filter(r -> r.normalizedKey().startsWith("CLIENT_ON_SERVER")).findFirst().orElseThrow().status());
        List<IssuesLiveRecord> after = IssuesLiveEvaluators.evaluateAndMerge(
                empty, first, true, tenMinutesAfter(t0), limits());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED,
                after.stream().filter(r -> r.normalizedKey().startsWith("CLIENT_ON_SERVER"))
                        .findFirst().orElseThrow().status());
    }

    /** An ops doc with one input block present and empty: the detector looks and finds nothing. */
    private static JsonObject withEmptyBlock(String block) {
        JsonObject o = new JsonObject();
        o.add(block, new JsonObject());
        return o;
    }

    private static String tenMinutesAfter(String iso) {
        return java.time.Instant.parse(iso).plusSeconds(600).toString();
    }

    private static JsonObject loadFixture(String relative) throws Exception {
        java.nio.file.Path path = java.nio.file.Path.of(relative);
        if (!java.nio.file.Files.isRegularFile(path)) {
            path = java.nio.file.Path.of("..").resolve(relative);
        }
        if (!java.nio.file.Files.isRegularFile(path)) {
            path = java.nio.file.Path.of("../..").resolve(relative);
        }
        String text = java.nio.file.Files.readString(path.toAbsolutePath().normalize());
        return com.google.gson.JsonParser.parseString(text).getAsJsonObject();
    }

    private static JsonObject backupCacheWithAge(double ageHours) {
        JsonObject cache = new JsonObject();
        JsonObject backups = new JsonObject();
        JsonObject last = new JsonObject();
        last.addProperty("status", "success");
        last.addProperty("age_hours", ageHours);
        backups.add("last_backup", last);
        cache.add(OpsCacheSchema.BACKUPS_LIVE, backups);
        return cache;
    }

    @Test
    void worldRiskDisabledProducesIssue() {
        JsonObject cache = new JsonObject();
        JsonObject light = new JsonObject();
        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "dimmod");
        mod.addProperty("jar_file", "dimmod-1.0.jar.disabled");
        mod.addProperty("disabled", true);
        JsonObject risk = new JsonObject();
        risk.addProperty("level", "high");
        JsonArray reasons = new JsonArray();
        reasons.add("world_dimension_folders:dimmod");
        risk.add("reasons", reasons);
        mod.add("world_risk", risk);
        mods.add(mod);
        light.add("mods", mods);
        cache.add("mods_light", light);

        List<IssuesLiveRecord> found = LiveRuleSupport.raise(cache);
        assertEquals(1, found.size());
        assertEquals("issue.world.risk-disabled.dimmod", found.get(0).key());
        assertTrue(LiveRuleSupport.raise(cache, List.of(), new DetectorSettings(true, true, true, true, true, false)).isEmpty());
    }

    private static JsonObject diskProjCache(double daysUntilFull) {
        JsonObject cache = new JsonObject();
        JsonObject proj = new JsonObject();
        proj.addProperty("verdict", "filling");
        proj.addProperty("confidence", "ok");
        proj.addProperty("days_until_full", daysUntilFull);
        proj.addProperty("message", "≈" + daysUntilFull + " days until full at current growth");
        cache.add(OpsCacheSchema.DISK_PROJECTION, proj);
        return cache;
    }

    private static JsonObject lagCache(int openCount, String severity) {
        JsonObject cache = new JsonObject();
        JsonObject lag = new JsonObject();
        JsonArray lagEntries = new JsonArray();
        for (int i = 0; i < openCount; i++) {
            JsonObject le = new JsonObject();
            le.addProperty("severity", severity);
            le.addProperty("message", "MSPT spike " + i);
            lagEntries.add(le);
        }
        lag.add(OpsCacheSchema.LAG_ISSUES_ENTRIES, lagEntries);
        cache.add(OpsCacheSchema.LAG_ISSUES, lag);
        return cache;
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    // --- R8 task 9: pins for the sentences that moved to rulebook/text/issue.yaml ---

    @Test
    void pinLagDefaultMessage() {
        JsonObject cache = new JsonObject();
        JsonObject lag = new JsonObject();
        JsonArray entries = new JsonArray();
        JsonObject e = new JsonObject();
        e.addProperty("severity", "critical");
        entries.add(e);
        lag.add(OpsCacheSchema.LAG_ISSUES_ENTRIES, entries);
        cache.add(OpsCacheSchema.LAG_ISSUES, lag);
        assertEquals("Tick lag detected", LiveRuleSupport.raise(cache).getFirst().message());
    }

    @Test
    void pinLogStaleDefaultMessage() {
        JsonObject cache = new JsonObject();
        JsonObject stale = new JsonObject();
        stale.addProperty("active", true);
        cache.add(OpsCacheSchema.LOG_STALE, stale);
        assertEquals("Server log looks stale — the process may have stopped writing.",
                LiveRuleSupport.raise(cache).getFirst().message());
    }

    @Test
    void pinDiskDefaultMessages() {
        JsonObject cache = new JsonObject();
        JsonObject proj = new JsonObject();
        proj.addProperty("verdict", "filling");
        proj.addProperty("confidence", "ok");
        proj.addProperty("days_until_full", 3.0);
        cache.add(OpsCacheSchema.DISK_PROJECTION, proj);
        JsonObject jump = new JsonObject();
        jump.addProperty("active", true);
        cache.add(OpsCacheSchema.DISK_JUMP, jump);
        List<IssuesLiveRecord> out = LiveRuleSupport.raise(cache);
        assertEquals("Disk may fill at the current growth rate.",
                out.stream().filter(r -> "issue.disk.fill-projected".equals(r.id())).findFirst().orElseThrow().message());
        assertEquals("Sudden disk free-space drop detected.",
                out.stream().filter(r -> "issue.disk.jump".equals(r.id())).findFirst().orElseThrow().message());
    }

    @Test
    void pinBackupStaleMessages() {
        assertEquals("No backup in the last 3 days.", dev.mcstatus.watchtower.core.findings.IssueFactsProducer.backupStaleSaying(72.0));
        assertEquals("No backup in the last 2 days.", dev.mcstatus.watchtower.core.findings.IssueFactsProducer.backupStaleSaying(48.0));
        assertEquals("No backup in the last 24 hours.", dev.mcstatus.watchtower.core.findings.IssueFactsProducer.backupStaleSaying(24.0));
        assertEquals("No backup in the last 1 hour.", dev.mcstatus.watchtower.core.findings.IssueFactsProducer.backupStaleSaying(1.0));
        assertEquals("No backup in the last 36.5 hours.", dev.mcstatus.watchtower.core.findings.IssueFactsProducer.backupStaleSaying(36.5));
        assertEquals("No backup in the last 0.3 hours.", dev.mcstatus.watchtower.core.findings.IssueFactsProducer.backupStaleSaying(0.26));
        assertEquals("No backup in the last 0 hours.", dev.mcstatus.watchtower.core.findings.IssueFactsProducer.backupStaleSaying(0.0));
        assertEquals("No backup in the last 49 hours.", dev.mcstatus.watchtower.core.findings.IssueFactsProducer.backupStaleSaying(49.0));
    }

    @Test
    void pinBackupVerifyMessages() {
        assertEquals("Newest backup failed integrity check (broken): newest.zip",
                verifyMessage(verifyBackups("broken", "newest.zip", "/b/newest.zip")));
        assertEquals("Newest backup failed integrity check (suspicious): /b/x.zip",
                verifyMessage(verifyBackups("suspicious", "", "/b/x.zip")));
        assertEquals("Newest backup failed integrity check (broken).",
                verifyMessage(verifyBackups("broken", "", "")));
    }

    private static String verifyMessage(JsonObject backups) {
        JsonObject cache = new JsonObject();
        cache.add(OpsCacheSchema.BACKUPS_LIVE, backups);
        return LiveRuleSupport.one(LiveRuleSupport.raise(cache), "issue.backup.verify-failed").message();
    }

    private static JsonObject verifyBackups(String status, String filename, String path) {
        JsonObject backups = new JsonObject();
        JsonArray inv = new JsonArray();
        JsonObject row = new JsonObject();
        if (!filename.isEmpty()) {
            row.addProperty("filename", filename);
        }
        if (!path.isEmpty()) {
            row.addProperty("path", path);
        }
        JsonObject verify = new JsonObject();
        verify.addProperty("status", status);
        row.add("verify", verify);
        inv.add(row);
        backups.add("inventory", inv);
        return backups;
    }

    @Test
    void pinModIssueDefaultMessage() {
        JsonObject cache = new JsonObject();
        JsonObject block = new JsonObject();
        JsonArray entries = new JsonArray();
        JsonObject e = new JsonObject();
        e.addProperty("id", "MOD-foo");
        e.addProperty("mod_id", "foo");
        entries.add(e);
        block.add(OpsCacheSchema.MOD_ISSUES_ENTRIES, entries);
        cache.add(OpsCacheSchema.MOD_ISSUES, block);
        assertEquals("The log has an error line that names this mod. WatchTower cannot tell from this line what caused it.", LiveRuleSupport.raise(cache).getFirst().message());
    }

    @Test
    void pinExternalKillMessagesAndFixStep() {
        assertEquals("Killed by the OS out-of-memory killer", externalKill("oom", null).message());
        assertEquals("Force-killed from outside the server", externalKill("panel_watchdog", null).message());
        IssuesLiveRecord other = externalKill("sigkill", null);
        assertEquals("External kill (sigkill)", other.message());
        assertEquals(List.of("Open Crashes for the full external-kill fix plan."), other.fixSteps());
        // A pass that was given no setup adds no host lines; the unknown line comes only from a report config that names none.
        assertEquals(List.of("Do X"), externalKill("oom", "Do X").fixSteps());
        assertEquals(List.of("Do X"), externalKill("panel_watchdog", "Do X").fixSteps());
    }

    @Test
    void externalKillOomShowsTheStepsOfThisPassNotABakedCopy() {
        JsonObject cache = new JsonObject();
        JsonObject ek = new JsonObject();
        ek.addProperty(OpsCacheSchema.EXTERNAL_KILL_SUBTYPE, "oom");
        // A copy baked into an older verdict is ignored.
        ek.addProperty("host_memory_steps", "Old baked step.");
        cache.add(OpsCacheSchema.EXTERNAL_KILL, ek);
        DetectorSettings now = DetectorSettings.allOn().withHostMemorySteps("Raise the plan.\nAsk support.");
        List<String> steps = LiveRuleSupport.raise(cache, new java.util.ArrayList<>(), now).getFirst().fixSteps();
        assertTrue(steps.contains("Raise the plan.") && steps.contains("Ask support."), steps.toString());
        assertTrue(!steps.contains("Old baked step."), steps.toString());
        assertEquals(steps.size(), steps.stream().filter(x -> !x.isBlank() && !x.contains("{")).count());
        // The next pass with another choice shows the other steps: nothing is stored in the verdict.
        DetectorSettings later = DetectorSettings.allOn().withHostMemorySteps("Use the other steps.");
        List<String> again = LiveRuleSupport.raise(cache, new java.util.ArrayList<>(), later).getFirst().fixSteps();
        assertTrue(again.contains("Use the other steps.") && !again.contains("Raise the plan."), again.toString());
    }

    private static List<String> killSteps(String hint, DetectorSettings settings) {
        JsonObject cache = new JsonObject();
        JsonObject ek = new JsonObject();
        ek.addProperty(OpsCacheSchema.EXTERNAL_KILL_SUBTYPE, "oom");
        JsonArray hints = new JsonArray();
        hints.add(hint);
        ek.add("fix_hints", hints);
        cache.add(OpsCacheSchema.EXTERNAL_KILL, ek);
        return LiveRuleSupport.raise(cache, new java.util.ArrayList<>(), settings).getFirst().fixSteps();
    }

    @Test
    void externalKillOomOnAnOwnMachineGetsNoHostLines() {
        assertEquals(List.of("Do X"), killSteps("Do X", DetectorSettings.allOn().withHostMemorySteps("")));
    }

    @Test
    void externalKillOomHostLinesSitAfterTheVerdictStepsWithoutRepeatsAndStopAtThree() {
        DetectorSettings s = DetectorSettings.allOn().withHostMemorySteps("DO x.\nOne.\none\nTwo.\nThree.\nFour.");
        assertEquals(List.of("Do X", "One.", "Two.", "Three."), killSteps("Do X", s));
    }

    private static IssuesLiveRecord externalKill(String subtype, String hint) {
        JsonObject cache = new JsonObject();
        JsonObject ek = new JsonObject();
        ek.addProperty(OpsCacheSchema.EXTERNAL_KILL_SUBTYPE, subtype);
        if (hint != null) {
            JsonArray hints = new JsonArray();
            hints.add(hint);
            ek.add("fix_hints", hints);
        }
        cache.add(OpsCacheSchema.EXTERNAL_KILL, ek);
        return LiveRuleSupport.raise(cache).getFirst();
    }

    @Test
    void pinWorldRiskDisabledSentences() {
        JsonObject cache = new JsonObject();
        JsonObject light = new JsonObject();
        JsonArray mods = new JsonArray();
        mods.add(riskMod("dimmod", "dimmod-1.0.jar.disabled"));
        mods.add(riskMod("nojar", ""));
        light.add("mods", mods);
        cache.add("mods_light", light);
        List<IssuesLiveRecord> found = LiveRuleSupport.raise(cache);
        assertEquals("Disabled mod dimmod still looks tied to the world (dimmod-1.0.jar.disabled)", found.get(0).message());
        assertEquals("Disabled mod nojar still looks tied to the world", found.get(1).message());
        assertEquals(List.of(
                "Put the mod's jar back and start the server. If you must remove the mod, stop the server and copy the whole world folder first. Then follow the mod's own removal guide. Do not delete region or data files by hand. Do not start the server without the mod until you have that copy.",
                "Evidence: world_dimension_folders:dimmod"), found.get(0).fixSteps());
    }

    private static JsonObject riskMod(String id, String jar) {
        JsonObject mod = new JsonObject();
        mod.addProperty("id", id);
        if (!jar.isEmpty()) {
            mod.addProperty("jar_file", jar);
        }
        mod.addProperty("disabled", true);
        JsonObject risk = new JsonObject();
        risk.addProperty("level", "high");
        JsonArray reasons = new JsonArray();
        reasons.add("world_dimension_folders:" + id);
        risk.add("reasons", reasons);
        mod.add("world_risk", risk);
        return mod;
    }
    // ---------------------------------------------------------------- R44: the live pass runs through IssueLifecycle

    private static IssuesLiveRecord one(List<IssuesLiveRecord> rows, String key) {
        List<IssuesLiveRecord> hit = rows.stream().filter(r -> key.equals(r.normalizedKey())).toList();
        assertEquals(1, hit.size(), key);
        return hit.get(0);
    }

    private static IssuesLiveRecord openRow(String key, String window, String lastSeen) {
        return IssuesLiveRecord.builder().id(key).key(key).message(key).window(window)
                .status(IssuesLiveSchema.STATUS_OPEN).firstSeen(lastSeen).lastSeen(lastSeen).build();
    }

    @Test
    void lagFlipSupersedesTheOldLagRow() {
        String t0 = "2026-11-08T12:00:00Z";
        JsonObject cache = new JsonObject();
        JsonObject lag = new JsonObject();
        JsonArray entries = new JsonArray();
        JsonObject warn = new JsonObject();
        warn.addProperty("severity", "warning");
        warn.addProperty("message", "MSPT high");
        entries.add(warn);
        lag.add(OpsCacheSchema.LAG_ISSUES_ENTRIES, entries);
        cache.add(OpsCacheSchema.LAG_ISSUES, lag);
        IssuesLiveRecord tick = openRow("issue.lag.tick", "live", t0).toBuilder().ruleId("issue.lag.tick").ruleSource("builtin").build();
        List<IssuesLiveRecord> after = LiveRuleSupport.raise(cache, List.of(tick));
        IssuesLiveRecord old = LiveRuleSupport.one(after, "issue.lag.tick");
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, old.status());
        assertEquals("superseded", old.resolvedReason());
        assertEquals("issue.lag.mspt-high", old.supersededBy());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, LiveRuleSupport.one(after, "issue.lag.mspt-high").status());
    }

    @Test
    void backupKeyResolvesOnItsOwn() {
        String t0 = "2026-11-08T12:00:00Z";
        JsonObject cache = new JsonObject();
        cache.add(OpsCacheSchema.BACKUPS_LIVE, verifyBackups("broken", "newest.zip", ""));
        IssuesLiveRecord staleRow = openRow("issue.backup.stale", "live", t0).toBuilder()
                .ruleId("issue.backup.stale").build();
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(cache, List.of(staleRow));
        rows = LiveRuleSupport.raise(cache, rows);
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, LiveRuleSupport.one(rows, "issue.backup.stale").status());
        assertEquals("cleared", LiveRuleSupport.one(rows, "issue.backup.stale").resolvedReason());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, LiveRuleSupport.one(rows, "issue.backup.verify-failed").status());
    }

    @Test
    void detectorTurnedOffResolvesAsDetectorOff() {
        String t0 = "2026-11-08T12:00:00Z";
        DetectorSettings off = new DetectorSettings(false, true, true, true, true, true);
        List<IssuesLiveRecord> after = IssuesLiveEvaluators.evaluateAndMerge(withEmptyBlock("mods_light"),
                List.of(openRow("CLIENT_ON_SERVER:iris", "live", t0)), true, t0, 14.0, off, 24.0, limits());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, one(after, "CLIENT_ON_SERVER:IRIS").status());
        assertEquals("detector_off", one(after, "CLIENT_ON_SERVER:IRIS").resolvedReason());
    }

    @Test
    void missingInputBlockLeavesTheRowAlone() {
        String t0 = "2026-11-08T12:00:00Z";
        List<IssuesLiveRecord> rows = List.of(openRow("JOIN_SYNC:k|p|m", "live", t0));
        for (int i = 0; i < 3; i++) {
            rows = IssuesLiveEvaluators.evaluateAndMerge(new JsonObject(), rows, true,
                    java.time.Instant.parse(t0).plusSeconds(600L * i).toString(), limits());
        }
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(rows, "JOIN_SYNC:K|P|M").status());
        assertEquals(0, one(rows, "JOIN_SYNC:K|P|M").clearPasses());
    }

    @Test
    void modLoadFailedClosesOnTheStartupProfileOfACleanBoot() {
        String t0 = "2026-11-08T12:00:00Z";
        List<IssuesLiveRecord> rows = List.of(openRow("MOD_LOAD_FAILED", "report", t0));
        // no boot since the row was raised: open
        rows = IssuesLiveEvaluators.evaluateAndMerge(new JsonObject(), rows, true, "2026-11-08T12:30:00Z", limits());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(rows, "MOD_LOAD_FAILED").status());
        JsonObject cache = new JsonObject();
        JsonObject profile = new JsonObject();
        profile.addProperty("status", "ok");
        profile.addProperty("done_at", "2026-11-08T12:20:00Z");
        profile.add("errors", new JsonArray());
        cache.add(OpsCacheSchema.STARTUP_PROFILE, profile);
        rows = IssuesLiveEvaluators.evaluateAndMerge(cache, rows, true, "2026-11-08T12:31:00Z", limits());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, one(rows, "MOD_LOAD_FAILED").status());
        assertEquals("clean_boot", one(rows, "MOD_LOAD_FAILED").resolvedReason());
    }

    @Test
    void liveEvaluatedKeysFollowDetectorsAndBlocks() {
        JsonObject cache = withEmptyBlock(OpsCacheSchema.LAG_ISSUES);
        cache.add("mods_light", new JsonObject());
        DetectorSettings noClient = new DetectorSettings(false, true, true, true, true, true);
        java.util.Set<String> keys =
                dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle.liveEvaluatedKeys(cache, noClient, false);
        assertTrue(keys.contains("TICK_LAG"), keys.toString());
        assertTrue(keys.contains("WORLD_RISK_DISABLED:*"), keys.toString());
        assertTrue(keys.contains("SOFT_HANG"), keys.toString());
        assertTrue(keys.contains("STORAGE_FALLBACK"), keys.toString());
        assertFalse(keys.contains("CLIENT_ON_SERVER:*"), keys.toString());
        assertFalse(keys.contains("LOG_STALE"), keys.toString());
        assertFalse(keys.contains("BACKUP_STALE"), keys.toString());
    }
    @Test
    void modrinthOnlyClientRowClosesAfterHoldDown() {
        // No mods_light: the client-only check reads the Modrinth scan, so that block makes it checked.
        String t0 = "2026-11-08T12:00:00Z";
        JsonObject cache = withEmptyBlock(OpsCacheSchema.MODRINTH_SCAN);
        List<IssuesLiveRecord> rows = List.of(openRow("CLIENT_ON_SERVER:iris", "live", t0));
        rows = IssuesLiveEvaluators.evaluateAndMerge(cache, rows, true, t0, limits());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(rows, "CLIENT_ON_SERVER:IRIS").status());
        assertEquals(1, one(rows, "CLIENT_ON_SERVER:IRIS").clearPasses());
        rows = IssuesLiveEvaluators.evaluateAndMerge(cache, rows, true, tenMinutesAfter(t0), limits());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, one(rows, "CLIENT_ON_SERVER:IRIS").status());
    }

    /** Two passes ten minutes apart over a present, clear block: open after the first, closed after the second. */
    private static void closesAfterHoldDown(String key, JsonObject cache) {
        closesAfterHoldDown(key, cache, "2026-11-08T12:00:00Z");
    }

    private static void closesAfterHoldDown(String key, JsonObject cache, String t0) {
        String nk = key.toUpperCase(java.util.Locale.ROOT);
        List<IssuesLiveRecord> rows = List.of(openRow(key, "live", t0));
        rows = IssuesLiveEvaluators.evaluateAndMerge(cache, rows, true, t0, limits());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(rows, nk).status(), key + " first pass");
        rows = IssuesLiveEvaluators.evaluateAndMerge(cache, rows, true, tenMinutesAfter(t0), limits());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, one(rows, nk).status(), key + " second pass");
        assertEquals("cleared", one(rows, nk).resolvedReason(), key);
    }

    private static JsonObject block(String name, String json) {
        JsonObject o = new JsonObject();
        o.add(name, com.google.gson.JsonParser.parseString(json));
        return o;
    }

    @Test
    void logStaleClosesAfterHoldDown() {
        // Raised in this run (seen after the JVM started), so the hold-down applies.
        closesAfterHoldDown("LOG_STALE", block(OpsCacheSchema.LOG_STALE, "{\"active\":false}"),
                java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
    }

    @Test
    void logStaleRowFromEarlierRunClosesOnFirstFreshPass() {
        String t0 = "2026-11-08T12:00:00Z";
        List<IssuesLiveRecord> rows = IssuesLiveEvaluators.evaluateAndMerge(
                block(OpsCacheSchema.LOG_STALE, "{\"active\":false}"),
                List.of(openRow("LOG_STALE", "live", t0)), true, t0, limits());
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, one(rows, "LOG_STALE").status());
        assertEquals("cleared", one(rows, "LOG_STALE").resolvedReason());
    }

    @Test
    void externalKillClosesAfterHoldDown() {
        closesAfterHoldDown("EXTERNAL_KILL:oom", block(OpsCacheSchema.EXTERNAL_KILL, "{}"));
    }

    @Test
    void silentFailClosesAfterHoldDown() {
        closesAfterHoldDown("SILENT_FAIL:kubejs|a.js:1", block(OpsCacheSchema.SILENT_FAILS, "{\"entries\":[]}"));
    }

    @Test
    void worldRiskDisabledClosesAfterHoldDown() {
        closesAfterHoldDown("WORLD_RISK_DISABLED:create", block("mods_light", "{\"mods\":[]}"));
    }

    @Test
    void diskHighClosesAfterHoldDown() {
        closesAfterHoldDown("DISK_HIGH", block(OpsCacheSchema.DISK_JUMP, "{\"active\":false}"));
    }

    @Test
    void diskFillProjectedClosesAfterHoldDown() {
        closesAfterHoldDown("DISK_FILL_PROJECTED", block(OpsCacheSchema.DISK_PROJECTION,
                "{\"verdict\":\"filling\",\"confidence\":\"ok\",\"days_until_full\":60}"));
    }
}
