package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.condition.ConditionSuppress;
import dev.mcstatus.watchtower.core.findings.EntityFacts;
import dev.mcstatus.watchtower.core.findings.FactInputs;
import dev.mcstatus.watchtower.core.findings.FactSet;
import dev.mcstatus.watchtower.core.findings.FactSupply;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackSchema;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import java.util.ArrayList;
import java.util.List;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R11 task 13: the world-pressure counts are rule limits. A rule reads the dimension bags (items, living, share,
 * ratio, streaks) and one chunk write bag; the Java scan only counts the streaks. Each case seeds the ops cache
 * the scan writes and reads the rows the built-in rules raise.
 */
class WorldPressureCountTest {

    @TempDir
    Path dir;

    private static final String OVER = "minecraft:overworld";
    private static final String WARN_ITEM = "issue.world.item-storm";
    private static final String CRIT_ITEM = "issue.world.item-storm-critical";
    private static final String MOB = "issue.world.mob-spike";
    private static final String PREGEN = "issue.world.pregen-outrunning-disk";
    private static final String PREGEN_CRIT = "issue.world.pregen-outrunning-disk-critical";
    private static final String SAVE = "issue.world.chunk-save-backlog";
    private static final String SAVE_CRIT = "issue.world.chunk-save-backlog-critical";
    private static final String HEAVY = "issue.world.heavy-chunk-generation";

    /** One census dimension, as the ops cache holds it after the scan: the p95 sits under {@code baseline}. */
    private static String dim(String id, long entities, long items, long living, long players, double p95) {
        return "{\"id\":\"" + id + "\",\"entities\":" + entities + ",\"items\":" + items + ",\"living\":" + living
                + ",\"players\":" + players + ",\"baseline\":{\"entities_p95\":" + p95 + "}}";
    }

    private static JsonObject worldCache(boolean learning, boolean correlated, String dims, String streaks,
            String chunkWrite, String chunkStreaks) {
        return LiveRuleSupport.cache("{\"world_pressure\":{\"learning\":" + learning
                + ",\"correlated_with_mspt\":" + correlated + ",\"dimensions\":[" + dims + "]"
                + ",\"streaks\":{" + streaks + "}"
                + (chunkWrite == null ? "" : ",\"chunk_write\":" + chunkWrite)
                + ",\"chunk_write_streaks\":{" + chunkStreaks + "}}}");
    }

    private static JsonObject itemCache(long items, long entities, int streak, boolean learning, boolean correlated,
            double p95) {
        return worldCache(learning, correlated, dim(OVER, entities, items, 0, 1, p95),
                "\"item_storm:" + OVER + "\":" + streak, null, "");
    }

    private static List<String> ids(List<IssuesLiveRecord> rows) {
        return rows.stream().filter(r -> r.ruleId().startsWith("issue.world.")).map(IssuesLiveRecord::ruleId).toList();
    }

    /** The one row a rule raised: a row's own id is its key, with the dimension on the end. */
    private static IssuesLiveRecord one(List<IssuesLiveRecord> rows, String ruleId) {
        List<IssuesLiveRecord> hit = rows.stream().filter(r -> ruleId.equals(r.ruleId())).toList();
        if (hit.size() != 1) {
            throw new AssertionError("expected one row of " + ruleId + " in " + ids(rows));
        }
        return hit.get(0);
    }

    private static String chunk(String pregen, double await, double warn, long growth, long players) {
        return "{\"dimension\":\"" + OVER + "\",\"players\":" + players + ",\"growth\":" + growth
                + ",\"pregen_active\":" + (pregen != null) + ",\"pregen_label\":\"" + (pregen == null ? "Pregen" : pregen)
                + "\",\"write_await_ms\":" + await + ",\"write_warn_ms\":" + warn + "}";
    }

    @Test
    void fourThousandItemsIsCritical() {
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(itemCache(4000, 10000, 3, false, false, 0));
        assertEquals(List.of(CRIT_ITEM), ids(rows));
        IssuesLiveRecord row = one(rows, CRIT_ITEM);
        assertEquals("critical", row.severity());
        assertEquals(CRIT_ITEM + ".minecraft-overworld", row.key());
        assertEquals("Item storm in Overworld — 4,000 item entities in Overworld — 40% of entities there.",
                row.message());
        assertEquals("WORLD_PRESSURE:item_storm:" + OVER, row.legacyKey(), "the old id, so a conf mute still reaches it");
    }

    @Test
    void twoThousandItemsIsWarning() {
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(itemCache(2000, 5000, 3, false, false, 0));
        assertEquals(List.of(WARN_ITEM), ids(rows));
        IssuesLiveRecord row = one(rows, WARN_ITEM);
        assertEquals("warning", row.severity());
        assertEquals(WARN_ITEM + ".minecraft-overworld", row.key());
        assertEquals(3, row.fixSteps().size());
        assertEquals("Fly to the busiest chunks in Overworld and check hoppers/void filters on item farms",
                row.fixSteps().get(0));
        assertEquals("WORLD_PRESSURE:item_storm:" + OVER, row.legacyKey());
    }

    @Test
    void correlationAloneIsCritical() {
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(itemCache(2000, 5000, 3, false, true, 0));
        assertEquals(List.of(CRIT_ITEM), ids(rows));
        assertEquals("critical", one(rows, CRIT_ITEM).severity());
    }

    @Test
    void mobSpikeStaysWarning() {
        // 900 living of 3000 entities against a usual high of 1500: ratio 2, not learning, streak 3, correlated
        // (the correlation moves item storms to critical and leaves the mob spike alone).
        JsonObject cache = worldCache(false, true, dim(OVER, 3000, 0, 900, 1, 1500),
                "\"mob_spike:" + OVER + "\":3", null, "");
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(cache);
        assertEquals(List.of(MOB), ids(rows));
        assertEquals("warning", one(rows, MOB).severity());
        assertEquals("Mob spike in Overworld — 900 living entities in Overworld — total load is 2.0x the "
                + "quiet-hours normal.", one(rows, MOB).message());
    }

    @Test
    void learningHidesMobSpike() {
        // Learning: no mob spike (no usual high yet), but a 40 percent item share still opens an item storm.
        JsonObject cache = worldCache(true, false, dim(OVER, 5000, 2000, 900, 1, 1500),
                "\"mob_spike:" + OVER + "\":3,\"item_storm:" + OVER + "\":3", null, "");
        assertEquals(List.of(WARN_ITEM), ids(LiveRuleSupport.raise(cache)));
    }

    @Test
    void belowTwelveHundredOpensNothing() {
        assertEquals(List.of(), ids(LiveRuleSupport.raise(itemCache(1199, 1332, 3, false, false, 0))));
        // The boundary on the other side: 1200 items at a 40 percent share opens the warning.
        assertEquals(List.of(WARN_ITEM), ids(LiveRuleSupport.raise(itemCache(1200, 3000, 3, false, false, 0))));
    }

    @Test
    void streakTwoOpensNothing() {
        assertEquals(List.of(), ids(LiveRuleSupport.raise(itemCache(4000, 10000, 2, false, false, 0))));
        // Streak three on the same counts opens, and at 4000 items it is the critical twin.
        assertEquals(List.of(CRIT_ITEM), ids(LiveRuleSupport.raise(itemCache(4000, 10000, 3, false, false, 0))));
    }

    @Test
    void pregenThreeTimesWarnIsCritical() {
        JsonObject cache = worldCache(false, false, dim(OVER, 100, 0, 0, 1, 0), "",
                chunk("Chunky", 90, 30, 0, 1), "\"pregen_outrunning_disk:" + OVER + "\":3");
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(cache);
        assertEquals(List.of(PREGEN_CRIT), ids(rows));
        assertEquals("critical", one(rows, PREGEN_CRIT).severity());
        assertEquals("Pregen is outrunning the disk (writes slow) — Chunky pregen is active while disk write latency is 90 ms "
                + "— the disk cannot keep up.", one(rows, PREGEN_CRIT).message());
    }

    @Test
    void pregenJustOverWarnIsWarning() {
        JsonObject cache = worldCache(false, false, dim(OVER, 100, 0, 0, 1, 0), "",
                chunk("Chunky", 31, 30, 0, 1), "\"pregen_outrunning_disk:" + OVER + "\":3");
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(cache);
        assertEquals(List.of(PREGEN), ids(rows));
        assertEquals("warning", one(rows, PREGEN).severity());
        assertEquals(PREGEN + ".minecraft-overworld", one(rows, PREGEN).key());
    }

    @Test
    void saveBacklogHiddenWhilePregenActive() {
        String streaks = "\"chunk_save_backlog:" + OVER + "\":3";
        JsonObject quiet = worldCache(false, false, dim(OVER, 100, 0, 0, 1, 0), "",
                chunk(null, 60, 30, 0, 1), streaks);
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(quiet);
        assertEquals(List.of(SAVE), ids(rows));
        assertEquals("warning", one(rows, SAVE).severity());
        // The same latency with a pregen running belongs to the pregen row, never to the save backlog.
        JsonObject busy = worldCache(false, false, dim(OVER, 100, 0, 0, 1, 0), "",
                chunk("Chunky", 60, 30, 0, 1), streaks);
        assertEquals(List.of(), ids(LiveRuleSupport.raise(busy)));
        JsonObject critical = worldCache(false, false, dim(OVER, 100, 0, 0, 1, 0), "",
                chunk(null, 120, 30, 0, 1), streaks);
        assertEquals(List.of(SAVE_CRIT), ids(LiveRuleSupport.raise(critical)));
    }

    @Test
    void heavyGenStaysWarning() {
        JsonObject cache = worldCache(false, false, dim(OVER, 100, 0, 0, 2, 0), "",
                chunk(null, 0, 30, 48, 2), "\"heavy_chunk_generation:" + OVER + "\":3");
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(cache);
        assertEquals(List.of(HEAVY), ids(rows));
        assertEquals("warning", one(rows, HEAVY).severity());
        assertEquals("Heavy chunk generation while players are online — Loaded chunks grew by 48 in Overworld "
                + "while players are online.", one(rows, HEAVY).message());
        // No players online: nothing opens.
        JsonObject empty = worldCache(false, false, dim(OVER, 100, 0, 0, 0, 0), "",
                chunk(null, 0, 30, 48, 0), "\"heavy_chunk_generation:" + OVER + "\":3");
        assertEquals(List.of(), ids(LiveRuleSupport.raise(empty)));
    }

    /** The entity bags only: the server bag (first) is dropped. */
    private static List<Facts> entityBags(JsonObject cache) {
        FactSet set = FactSupply.build(new FactInputs(new ServerScope("1.21.1", "neoforge"), cache, null, null,
                List.of(), EntityFacts.forOpsCache(cache)));
        return set.issueBags().subList(1, set.issueBags().size());
    }

    @Test
    void dimensionBagHasItems() {
        JsonObject cache = worldCache(false, false,
                dim(OVER, 5000, 2000, 100, 1, 0) + "," + dim("minecraft:the_nether", 300, 10, 50, 0, 0), "", null, "");
        List<Facts> bags = entityBags(cache);
        assertEquals(2, bags.size(), "one fact bag per census dimension");
        assertEquals(OVER, bags.get(0).get("world_pressure.dimension").orElseThrow());
        assertEquals(2000, ((Number) bags.get(0).get("world_pressure.items").orElseThrow()).intValue());
        assertEquals("minecraft:the_nether", bags.get(1).get("world_pressure.dimension").orElseThrow());
        assertEquals(10, ((Number) bags.get(1).get("world_pressure.items").orElseThrow()).intValue());
    }

    @Test
    void p95ZeroOmitsRatio() {
        // A usual high of zero is "not learned yet": the ratio fact is absent and no mob spike opens.
        JsonObject cache = worldCache(false, false, dim(OVER, 5000, 0, 2000, 1, 0),
                "\"mob_spike:" + OVER + "\":3", null, "");
        assertEquals(List.of(), ids(LiveRuleSupport.raise(cache)));
        assertTrue(entityBags(cache).get(0).get("world.entities_over_p95_ratio").isEmpty(),
                "no ratio fact when the p95 is zero");
        JsonObject learned = worldCache(false, false, dim(OVER, 5000, 0, 2000, 1, 1500), "", null, "");
        assertTrue(entityBags(learned).get(0).get("world.entities_over_p95_ratio").isPresent());
    }

    @Test
    void itemStormMuteCoversCritical() throws Exception {
        String warn = WARN_ITEM + ".minecraft-overworld";
        String crit = CRIT_ITEM + ".minecraft-overworld";
        String nether = WARN_ITEM + ".minecraft-the-nether";
        // The mute an admin saved against the old id: both severities of that dimension, no other dimension.
        IssueSuppressionStore conf = IssueSuppressionStore.load(null, "WORLD_PRESSURE:item_storm:" + OVER, "");
        assertEquals("conf", conf.mutedBy(warn));
        assertEquals("conf", conf.mutedBy(crit));
        assertEquals("", conf.mutedBy(nether));
        // The same mute after the carry: the state holds the warning key, the critical row is still muted.
        Path state = dir.resolve("state.json");
        Path cachePath = dir.resolve("ops-cache.json");
        IssuesLiveRecord open = IssuesLiveRecord.builder().id(WARN_ITEM).key(warn).severity("warning")
                .message("Item storm").build();
        OpsCacheWriter.applyIssuesLive(cachePath, state, List.of(open));
        ConditionSuppress.suppress(state, cachePath, "", "", warn, "test");
        IssueSuppressionStore carried = IssueSuppressionStore.load(state, "", "");
        assertEquals("admin", carried.mutedBy(warn));
        assertEquals("admin", carried.mutedBy(crit));
        assertEquals("", carried.mutedBy(nether));
        assertEquals("WORLD_PRESSURE:item_storm:" + OVER,
                IssueIdMoves.legacyKeyFor(CRIT_ITEM, OVER).orElseThrow(), "the critical id has the same old id");
    }

    @Test
    void detectorOffClosesWorldRows() {
        JsonObject cache = itemCache(4000, 10000, 3, false, false, 0);
        List<IssuesLiveRecord> open = LiveRuleSupport.raise(cache);
        assertEquals(List.of(CRIT_ITEM), ids(open), "on: the row opens");
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(open, CRIT_ITEM).status());
        DetectorSettings off = DetectorSettings.allOn().withWorldPressure(false);
        List<IssuesLiveRecord> closed = LiveRuleSupport.raise(cache, open, off);
        IssuesLiveRecord row = one(closed, CRIT_ITEM);
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, row.status());
        assertEquals("detector_off", row.resolvedReason());
    }

    @Test
    void confRegexOnOldIdMutesNewRow() {
        // A conf regex written against the old id mutes the row a rule raises now: the row holds the old key.
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(itemCache(2000, 5000, 3, false, false, 0));
        IssuesLiveRecord row = one(rows, WARN_ITEM);
        IssueSuppressionStore regex = IssueSuppressionStore.load(null, "", "^WORLD_PRESSURE:item_storm:");
        assertEquals("conf", regex.mutedBy(row.id(), row.legacyKey()));
        assertEquals("conf", regex.mutedBy(row.key(), row.legacyKey()));
        IssueSuppressionStore other = IssueSuppressionStore.load(null, "", "^WORLD_PRESSURE:mob_spike:");
        assertEquals("", other.mutedBy(row.key(), row.legacyKey()));
    }

    @Test
    void carriedReviewedRowStaysReviewed() {
        // A row the old raiser left reviewed is carried to the rule id and stays reviewed on its first live pass.
        IssuesLiveRecord old = IssuesLiveRecord.builder()
                .id("WORLD_PRESSURE:item_storm:" + OVER).key("WORLD_PRESSURE:item_storm:" + OVER)
                .severity("warning").status(IssuesLiveSchema.STATUS_REVIEWED).source("ops")
                .firstSeen("2026-11-08T10:00:00Z").lastSeen("2026-11-09T11:00:00Z").message("old").build();
        var move = IssueIdMoves.live(old.key()).orElseThrow();
        assertEquals(WARN_ITEM, move.ruleId());
        assertEquals(WARN_ITEM + ".minecraft-overworld", move.key());
        IssuesLiveRecord carried = old.toBuilder().id(move.key()).key(move.key()).ruleId(move.ruleId())
                .evidenceFingerprint(IssueIdMoves.fingerprint(move, "")).build();
        List<IssuesLiveRecord> after = LiveRuleSupport.raise(itemCache(2000, 5000, 3, false, false, 0),
                List.of(carried));
        IssuesLiveRecord row = one(after, WARN_ITEM);
        assertEquals(IssuesLiveSchema.STATUS_REVIEWED, row.status());
        assertEquals(carried.firstSeen(), row.firstSeen());
        assertEquals(LiveRuleSupport.NOW, row.lastSeen(), "the rule touched it on this pass");
        assertEquals("Item storm in Overworld — 2,000 item entities in Overworld — 40% of entities there.",
                row.message());
    }

    @Test
    void packDoesNotRewordWorldRow() {
        IntelligencePackSchema.LoadResult pack = new IntelligencePackSchema.LoadResult("published", "2",
                List.of(new IntelligencePackSchema.Rule("world-pressure-items", "issue", "WORLD_PRESSURE_ENABLED",
                        "item_storm", "Too many dropped items.", List.of("Look at the busiest chunks."))),
                List.of());
        IntelligencePackCatalog.install(pack);
        try {
            IssuesLiveRecord row = one(
                    LiveRuleSupport.raise(itemCache(2000, 5000, 3, false, false, 0)), WARN_ITEM);
            assertEquals("Item storm in Overworld — 2,000 item entities in Overworld — 40% of entities there.",
                    row.message());
            assertEquals(3, row.fixSteps().size());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void confLimitMovesTheChunkGrowthGate() {
        RulebookService service = LiveRuleSupport.withConf("CHUNK_WRITE_GROWTH_CHUNKS=100");
        JsonObject cache = worldCache(false, false, dim(OVER, 100, 0, 0, 2, 0), "",
                chunk(null, 0, 30, 60, 2), "\"heavy_chunk_generation:" + OVER + "\":3");
        assertEquals(List.of(), ids(LiveRuleSupport.raise(cache, new ArrayList<>(), service)),
                "growth 60 is under the raised limit of 100");
        assertEquals(List.of(HEAVY), ids(LiveRuleSupport.raise(cache)), "and over the built-in 48");
    }
}
