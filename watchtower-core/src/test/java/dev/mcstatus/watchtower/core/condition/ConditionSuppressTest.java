package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.status.StatusProjection;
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
        assertEquals("critical", StatusProjection.project(issues, 0, false).status());
        assertEquals("ok", StatusProjection.project(store.filterActive(issues), 0, false).status());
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
        String key = "WORLD_PRESSURE:item_storm:minecraft:overworld";
        IssuesLiveRecord open = IssuesLiveRecord.builder()
                .id(key)
                .key(key)
                .severity("warning")
                .message("Item storm")
                .status(IssuesLiveSchema.STATUS_OPEN)
                .build();
        OpsCacheWriter.applyIssuesLive(cache, state, List.of(open));
        com.google.gson.JsonObject root = dev.mcstatus.watchtower.core.ops.OpsCacheReader.load(cache);
        com.google.gson.JsonObject wp = new com.google.gson.JsonObject();
        com.google.gson.JsonArray classifiers = new com.google.gson.JsonArray();
        com.google.gson.JsonObject c = new com.google.gson.JsonObject();
        c.addProperty("kind", "item_storm");
        c.addProperty("dimension", "minecraft:overworld");
        c.addProperty("severity", "warning");
        c.addProperty("headline", "Item storm in Overworld");
        c.addProperty("detail", "1,840 item entities in Overworld.");
        classifiers.add(c);
        wp.add(dev.mcstatus.watchtower.core.ops.OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS, classifiers);
        root.add(dev.mcstatus.watchtower.core.ops.OpsCacheSchema.WORLD_PRESSURE, wp);
        java.nio.file.Files.writeString(cache, root.toString());
        IssueSuppressionStore.load(state, "", "").suppress(key, "test");

        OpsCacheWriter.refreshIssuesLive(cache, state, true, 14.0,
                dev.mcstatus.watchtower.core.ops.DetectorSettings.allOn(), 24.0,
                IssueSuppressionStore.load(state, "", ""));

        List<IssuesLiveRecord> rows = IssuesLiveStore.readAll(
                dev.mcstatus.watchtower.core.ops.OpsCacheReader.load(cache));
        assertTrue(rows.stream().anyMatch(r ->
                "WORLD_PRESSURE:ITEM_STORM:MINECRAFT:OVERWORLD".equals(r.normalizedKey())
                        && IssuesLiveSchema.STATUS_SUPPRESSED.equals(r.status())));
        assertFalse(rows.stream().anyMatch(r ->
                "WORLD_PRESSURE:ITEM_STORM:MINECRAFT:OVERWORLD".equals(r.normalizedKey())
                        && IssuesLiveSchema.STATUS_OPEN.equals(r.status())));
    }
}
