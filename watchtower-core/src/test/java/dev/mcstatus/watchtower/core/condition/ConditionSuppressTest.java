package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConditionSuppressTest {

    @TempDir
    Path dir;

    @Test
    void suppressMarksAnExistingLedgerRowAndWritesState() throws Exception {
        Path state = dir.resolve("state.json");
        Path cache = dir.resolve("ops-cache.json");
        IssuesLiveRecord open = IssuesLiveRecord.builder()
                .id("WORLD_PRESSURE:item_storm:minecraft:overworld")
                .key("WORLD_PRESSURE:item_storm:minecraft:overworld")
                .severity("warning")
                .message("Item storm")
                .build();
        OpsCacheWriter.applyIssuesLive(cache, state, List.of(open));

        ConditionSuppress.suppress(state, cache, "", "", open.key(), "test");

        IssueSuppressionStore store = IssueSuppressionStore.load(state, "", "");
        assertTrue(store.isSuppressed("WORLD_PRESSURE:item_storm:minecraft:overworld"));
        List<IssuesLiveRecord> rows = IssuesLiveStore.readAll(
                dev.mcstatus.watchtower.core.ops.OpsCacheReader.load(cache));
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, rows.get(0).status());
    }

    @Test
    void fixedNowOverloadStampsTheLedgerRowWithGivenInstant() throws Exception {
        Path state = dir.resolve("state.json");
        Path cache = dir.resolve("ops-cache.json");
        IssuesLiveRecord open = IssuesLiveRecord.builder()
                .id("WORLD_PRESSURE:item_storm:minecraft:overworld")
                .key("WORLD_PRESSURE:item_storm:minecraft:overworld")
                .severity("warning")
                .message("Item storm")
                .build();
        OpsCacheWriter.applyIssuesLive(cache, state, List.of(open));
        java.time.Instant fixed = java.time.Instant.parse("2026-07-21T12:00:00Z");

        ConditionSuppress.suppress(
                dev.mcstatus.watchtower.core.ops.OpsStores.at(cache, state),
                state, "", "", open.key(), "test", fixed);

        List<IssuesLiveRecord> rows = IssuesLiveStore.readAll(
                dev.mcstatus.watchtower.core.ops.OpsCacheReader.load(cache));
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, rows.get(0).status());
        assertEquals("2026-07-21T12:00:00Z", rows.get(0).lastSeen());

        java.time.Instant later = java.time.Instant.parse("2026-07-21T13:00:00Z");
        assertTrue(ConditionSuppress.unsuppress(
                dev.mcstatus.watchtower.core.ops.OpsStores.at(cache, state),
                state, "", "", open.key(), later));
        List<IssuesLiveRecord> after = IssuesLiveStore.readAll(
                dev.mcstatus.watchtower.core.ops.OpsCacheReader.load(cache));
        assertEquals("2026-07-21T13:00:00Z", after.get(0).lastSeen());
    }

    @Test
    void suppressOfAFactsOnlyIdDoesNotInventALedgerRow() throws Exception {
        Path state = dir.resolve("state.json");
        Path cache = dir.resolve("ops-cache.json");
        OpsCacheWriter.applyIssuesLive(cache, state, List.of());

        ConditionSuppress.suppress(state, cache, "", "", "SERVER_DOWN", "test");

        assertTrue(IssueSuppressionStore.load(state, "", "").isSuppressed("SERVER_DOWN"));
        assertTrue(IssuesLiveStore.readAll(
                dev.mcstatus.watchtower.core.ops.OpsCacheReader.load(cache)).isEmpty());
    }

    @Test
    void factsSuppressStillRewindsTheGrade() throws Exception {
        Path state = dir.resolve("state.json");
        ConditionSuppress.suppress(state, null, "", "", "SERVER_DOWN", "test");
        JsonArray issues = new JsonArray();
        JsonObject issue = new JsonObject();
        issue.addProperty("id", "SERVER_DOWN");
        issue.addProperty("severity", "critical");
        issues.add(issue);
        IssueSuppressionStore store = IssueSuppressionStore.load(state, "", "");
        // R64 12a: an issue no longer sets the status; suppressing it rewinds the worst open severity.
        assertEquals("critical", dev.mcstatus.watchtower.core.status.StatusRows.of(issues, 0, false).worstOpenSeverity());
        // The word is ok with or without the issue, so the proof is the open count and the worst severity.
        assertEquals(1, dev.mcstatus.watchtower.core.status.StatusRows.of(issues, 0, false).openIssueCount());
        assertEquals(0, dev.mcstatus.watchtower.core.status.StatusRows.of(store.filterActive(issues), 0, false).openIssueCount());
        org.junit.jupiter.api.Assertions.assertNull(dev.mcstatus.watchtower.core.status.StatusRows.of(store.filterActive(issues), 0, false).worstOpenSeverity());
    }

    @Test
    void unsuppressReportsWhetherStateHeldTheId() throws Exception {
        Path state = dir.resolve("state.json");
        ConditionSuppress.suppress(state, null, "", "", "SERVER_DOWN", "test");
        assertTrue(ConditionSuppress.unsuppress(state, null, "", "", "SERVER_DOWN"));
        assertFalse(ConditionSuppress.unsuppress(state, null, "SERVER_DOWN", "", "SERVER_DOWN"));
        assertTrue(IssueSuppressionStore.load(state, "SERVER_DOWN", "").isSuppressed("SERVER_DOWN"));
    }

    @Test
    void refreshSuppressesAnOpenRowThatIsStillDetected() throws Exception {
        Path state = dir.resolve("state.json");
        Path cache = dir.resolve("ops-cache.json");
        String key = "issue.world.item-storm.minecraft-overworld";
        IssuesLiveRecord open = IssuesLiveRecord.builder()
                .id(key)
                .key(key)
                .ruleId("issue.world.item-storm")
                .severity("warning")
                .message("Item storm")
                .status(IssuesLiveSchema.STATUS_OPEN)
                .build();
        OpsCacheWriter.applyIssuesLive(cache, state, List.of(open));
        com.google.gson.JsonObject root = dev.mcstatus.watchtower.core.ops.OpsCacheReader.load(cache);
        // The item storm rule reads the census and the streak the scan keeps.
        root.add(dev.mcstatus.watchtower.core.ops.OpsCacheSchema.WORLD_PRESSURE, com.google.gson.JsonParser.parseString(
                "{\"learning\":true,\"correlated_with_mspt\":false,\"dimensions\":[{\"id\":\"minecraft:overworld\","
                        + "\"entities\":3000,\"items\":1840,\"living\":900,\"players\":2,\"baseline\":{\"entities_p95\":0}}],"
                        + "\"classifiers\":[],\"streaks\":{\"item_storm:minecraft:overworld\":3}}").getAsJsonObject());
        java.nio.file.Files.writeString(cache, root.toString());
        IssueSuppressionStore.load(state, "", "").suppress(key, "test");

        OpsCacheWriter.refreshIssuesLive(dev.mcstatus.watchtower.core.ops.OpsStores.at(cache, state), true, 14.0,
                dev.mcstatus.watchtower.core.ops.DetectorSettings.allOn(), 24.0,
                IssueSuppressionStore.load(state, "", ""),
                new dev.mcstatus.watchtower.core.findings.Findings(
                        dev.mcstatus.watchtower.core.rulebook.RulebookService.builtin(), System::nanoTime),
                new dev.mcstatus.watchtower.core.rulebook.ServerScope("1.21.1", "neoforge", "", ""));

        List<IssuesLiveRecord> rows = IssuesLiveStore.readAll(
                dev.mcstatus.watchtower.core.ops.OpsCacheReader.load(cache));
        assertTrue(rows.stream().anyMatch(r ->
                "ISSUE.WORLD.ITEM-STORM.MINECRAFT-OVERWORLD".equals(r.normalizedKey())
                        && IssuesLiveSchema.STATUS_SUPPRESSED.equals(r.status())));
        assertFalse(rows.stream().anyMatch(r ->
                "ISSUE.WORLD.ITEM-STORM.MINECRAFT-OVERWORLD".equals(r.normalizedKey())
                        && IssuesLiveSchema.STATUS_OPEN.equals(r.status())));
    }

    /** R44 final fix round: a state file that cannot be read must not lift the admin's unlabelled mutes. */
    @Test
    void failedStateReadKeepsUnlabelledAdminMutes() throws Exception {
        Path state = dir.resolve("broken-state.json");
        dev.mcstatus.watchtower.core.report.StateStores.bind(state, new dev.mcstatus.watchtower.core.report.StateStore() {
            @Override public JsonObject read() throws java.io.IOException { throw new java.io.IOException("locked (test)"); }
            @Override public void write(JsonObject s) throws java.io.IOException { throw new java.io.IOException("locked (test)"); }
            @Override public void flush() { }
            @Override public void close() { }
        });
        try {
            // Muted by the admin before R44 labelled mutes: suppressed, no suppressed_by yet.
            IssuesLiveRecord muted = IssuesLiveRecord.builder().id("DISK_HIGH").key("DISK_HIGH").severity("warning")
                    .message("Disk high").status(IssuesLiveSchema.STATUS_SUPPRESSED).build();
            IssueSuppressionStore unreadable = IssueSuppressionStore.load(state, "", "");
            assertTrue(unreadable.stateReadFailed());
            List<IssuesLiveRecord> out = ConditionSuppress.liftStaleMutes(List.of(muted), unreadable, "2026-11-09T12:00:00Z");
            assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, out.get(0).status(),
                    "a failed state read must not open a row the admin muted");

            // A good read that names nobody still lifts the stale mute, as before.
            IssueSuppressionStore readable = IssueSuppressionStore.load(dir.resolve("state.json"), "", "");
            assertFalse(readable.stateReadFailed());
            assertEquals(IssuesLiveSchema.STATUS_OPEN,
                    ConditionSuppress.liftStaleMutes(List.of(muted), readable, "2026-11-09T12:00:00Z").get(0).status());
            assertTrue(IssueSuppressionStore.load(state, "", "").withAliases(java.util.Map.of()).stateReadFailed(),
                    "the alias copy keeps the read failure");
        } finally {
            dev.mcstatus.watchtower.core.report.StateStores.unbind(state);
        }
    }
}
