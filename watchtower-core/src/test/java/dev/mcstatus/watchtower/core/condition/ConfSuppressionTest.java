package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.DetectorSettings;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R44 task 7: who muted a row (conf or admin) is derived on every pass, and a conf mute lifts. */
class ConfSuppressionTest {

    private static final String KEY = "issue.world.item-storm.minecraft-overworld";

    @TempDir
    Path dir;

    private Path state() {
        return dir.resolve("state.json");
    }

    private Path cache() {
        return dir.resolve("ops-cache.json");
    }

    private void writeCache(boolean detected) throws IOException {
        // The item storm rule reads the census and the streak the scan keeps; a quiet scan has no streak.
        JsonObject root = new JsonObject();
        JsonObject wp = new JsonObject();
        wp.addProperty("learning", true);
        wp.addProperty("correlated_with_mspt", false);
        JsonObject dim = new JsonObject();
        dim.addProperty("id", "minecraft:overworld");
        dim.addProperty("entities", 3000);
        dim.addProperty("items", 1840);
        dim.addProperty("living", 900);
        dim.addProperty("players", 2);
        JsonObject baseline = new JsonObject();
        baseline.addProperty("entities_p95", 0);
        dim.add("baseline", baseline);
        JsonArray dims = new JsonArray();
        dims.add(dim);
        wp.add("dimensions", dims);
        wp.add(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS, new JsonArray());
        JsonObject streaks = new JsonObject();
        if (detected) {
            streaks.addProperty("item_storm:minecraft:overworld", 3);
        }
        wp.add("streaks", streaks);
        root.add(OpsCacheSchema.WORLD_PRESSURE, wp);
        Files.writeString(cache(), root.toString());
    }

    /** Keeps the ledger already in the cache file; only the world pressure block is replaced. */
    private void pass(boolean detected, String confCsv, String confRegex) throws IOException {
        JsonObject root = Files.exists(cache()) ? OpsCacheReader.load(cache()) : new JsonObject();
        List<IssuesLiveRecord> rows = IssuesLiveStore.readAll(root);
        writeCache(detected);
        if (!rows.isEmpty()) {
            OpsCacheWriter.applyIssuesLive(cache(), state(), rows);
        }
        OpsCacheWriter.refreshIssuesLive(dev.mcstatus.watchtower.core.ops.OpsStores.at(cache(), state()), true, 14.0,
                DetectorSettings.allOn(), 24.0, IssueSuppressionStore.load(state(), confCsv, confRegex),
                new dev.mcstatus.watchtower.core.findings.Findings(
                        dev.mcstatus.watchtower.core.rulebook.RulebookService.builtin(), System::nanoTime),
                new dev.mcstatus.watchtower.core.rulebook.ServerScope("1.21.1", "neoforge", "", ""));
    }

    private IssuesLiveRecord row() throws IOException {
        return IssuesLiveStore.readAll(OpsCacheReader.load(cache())).stream()
                .filter(r -> r.normalizedKey().equals(KEY.toUpperCase(java.util.Locale.ROOT)))
                .findFirst().orElseThrow();
    }

    @Test
    void liftsWhenKeyLeavesList() throws Exception {
        pass(true, KEY, "");
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, row().status());
        assertEquals("conf", row().suppressedBy());

        pass(true, "", "");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row().status());
        assertEquals("", row().suppressedBy());
    }

    @Test
    void adminSuppressionUntouchedByConf() throws Exception {
        IssueSuppressionStore.load(state(), "", "").suppress(KEY, "test");
        pass(true, "", "");
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, row().status());
        assertEquals("admin", row().suppressedBy());

        pass(true, "SOME_OTHER_KEY", "");
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, row().status());
        assertEquals("admin", row().suppressedBy());
    }

    @Test
    void regexConfMuteSetsConf() throws Exception {
        pass(true, "", "^WORLD_PRESSURE:");
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, row().status());
        assertEquals("conf", row().suppressedBy());
    }

    @Test
    void bothConfAndAdminStaysAdminAfterConfLift() throws Exception {
        IssueSuppressionStore.load(state(), "", "").suppress(KEY, "test");
        pass(true, KEY, "");
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, row().status());

        pass(true, "", "");
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, row().status());
        assertEquals("admin", row().suppressedBy());
    }

    @Test
    void liftedRowNotDetectedFollowsHoldDown() throws Exception {
        pass(true, KEY, "");
        assertEquals("conf", row().suppressedBy());

        pass(false, "", "");
        IssuesLiveRecord r = row();
        assertEquals(IssuesLiveSchema.STATUS_OPEN, r.status());
        assertEquals("", r.suppressedBy());
        assertEquals(1, r.clearPasses());
        assertTrue(r.clearSince() != null);
    }

    // ---- Task 7 review, folded into Task 8 step 0 ----

    @Test
    void legacyBlankLabelStateMuteNotLifted() throws Exception {
        pass(true, "", "");
        IssuesLiveRecord legacy = row().toBuilder().status(IssuesLiveSchema.STATUS_SUPPRESSED).suppressedBy("").build();
        IssueSuppressionStore.load(state(), "", "").suppress(KEY, "test");
        OpsCacheWriter.applyIssuesLive(cache(), state(), List.of(legacy));

        pass(false, "", "");
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, row().status());
        assertEquals("admin", row().suppressedBy());
        assertEquals(0, row().clearPasses());
    }

    @Test
    void aliasConfMuteSetsConf() {
        IssueSuppressionStore store = IssueSuppressionStore.load(null, "OLD.ID", "")
                .withAliases(java.util.Map.of("new.id", "OLD.ID"));
        IssuesLiveRecord r = IssuesLiveRecord.builder().id("new.id").key("new.id").severity("warning").message("m").build();
        IssuesLiveRecord out = ConditionSuppress.applyToLedger(List.of(r), store, "2026-11-09T10:00:00Z").get(0);
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, out.status());
        assertEquals("conf", out.suppressedBy());
    }

    @Test
    void movedKeyConfMuteSetsConf() {
        IssueSuppressionStore store = IssueSuppressionStore.load(null, "MOD-create-1", "");
        IssuesLiveRecord r = IssuesLiveRecord.builder().id("MOD-create").key("MOD-create").severity("warning")
                .message("m").build();
        IssuesLiveRecord out = ConditionSuppress.applyToLedger(List.of(r), store, "2026-11-09T10:00:00Z").get(0);
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, out.status());
        assertEquals("conf", out.suppressedBy());
    }

    @Test
    void mutedByTriesTheConfRouteBeforeAnAdminMute() throws Exception {
        IssueSuppressionStore.load(state(), "", "").suppress("issue.mod.jar-drift.a-b-jar", "test");
        IssueSuppressionStore store = IssueSuppressionStore.load(state(), "", "^MOD_JAR_DRIFT:a\\.b\\.jar$");
        assertEquals("conf", store.mutedBy("issue.mod.jar-drift.a-b-jar", "MOD_JAR_DRIFT:a.b.jar"));
        assertEquals("admin", store.mutedBy("issue.mod.jar-drift.a-b-jar", ""));
    }

    @Test
    void unsuppressClearsSuppressedBy() {
        IssuesLiveRecord r = IssuesLiveRecord.builder().id("DISK_HIGH").key("DISK_HIGH").severity("warning").message("m")
                .status(IssuesLiveSchema.STATUS_SUPPRESSED).suppressedBy("conf").build();
        IssuesLiveRecord out = IssuesLiveStore.unsuppress(List.of(r), "DISK_HIGH", "2026-11-09T10:00:00Z").get(0);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, out.status());
        assertEquals("", out.suppressedBy());
    }
}
