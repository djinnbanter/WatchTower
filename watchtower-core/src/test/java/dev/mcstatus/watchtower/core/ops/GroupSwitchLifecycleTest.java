package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R11 T14: a check group switched off in watchtower.conf closes its rows as "check turned off" on the next scan. */
class GroupSwitchLifecycleTest {

    private static final String OVER = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";

    @TempDir
    Path temp;

    private static JsonObject storm(long overworldItems) {
        return LiveRuleSupport.cache("{\"world_pressure\":{\"learning\":false,\"correlated_with_mspt\":false,"
                + "\"dimensions\":[{\"id\":\"" + OVER + "\",\"entities\":" + (overworldItems * 5 / 2) + ",\"items\":"
                + overworldItems + ",\"living\":0,\"players\":1,\"baseline\":{\"entities_p95\":0}},"
                + "{\"id\":\"" + NETHER + "\",\"entities\":5000,\"items\":2000,\"living\":0,\"players\":0,"
                + "\"baseline\":{\"entities_p95\":0}}],"
                + "\"streaks\":{\"item_storm:" + OVER + "\":6,\"item_storm:" + NETHER + "\":6},"
                + "\"chunk_write_streaks\":{}}}");
    }

    private static List<IssuesLiveRecord> stormRows(List<IssuesLiveRecord> rows) {
        return rows.stream().filter(r -> r.ruleId().startsWith("issue.world.item-storm")).toList();
    }

    private static String keys(List<IssuesLiveRecord> rows) {
        return rows.stream().map(r -> r.key() + " " + r.status() + " " + r.resolvedReason()).toList().toString();
    }

    @Test
    void confOffClosesWarningAndCriticalTwinsAsDetectorOffWithNoSupersede() {
        // 2000 items is a warning storm; 3500 in the Overworld is the critical twin. Run both shapes.
        for (long items : new long[] {2000, 3500}) {
            RulebookService on = RulebookService.builtin();
            List<IssuesLiveRecord> rows = new ArrayList<>(LiveRuleSupport.raise(storm(items), new ArrayList<>(), on));
            rows = new ArrayList<>(LiveRuleSupport.raise(storm(items), rows, on));
            assertTrue(stormRows(rows).stream().anyMatch(IssueLifecycle::isActive), "setup: " + keys(rows));
            long openBefore = stormRows(rows).stream().filter(IssueLifecycle::isActive).count();
            assertTrue(openBefore >= 2, "both dimensions have an open storm row: " + keys(rows));

            RulebookService off = LiveRuleSupport.withConf("WORLD_PRESSURE_ENABLED=false\n");
            rows = new ArrayList<>(LiveRuleSupport.raise(storm(items), rows, off));
            List<IssuesLiveRecord> storms = stormRows(rows);
            assertTrue(storms.stream().noneMatch(IssueLifecycle::isActive), keys(rows));
            for (IssuesLiveRecord r : storms) {
                assertEquals(IssueLifecycle.REASON_DETECTOR_OFF, r.resolvedReason(), keys(rows));
                assertEquals("", r.supersededBy(), "no twin supersedes the other when the group is off");
            }
        }
    }

    @Test
    void groupBackOnRaisesTheRowsAgain() {
        RulebookService off = LiveRuleSupport.withConf("WORLD_PRESSURE_ENABLED=false\n");
        assertTrue(stormRows(LiveRuleSupport.raise(storm(2000), new ArrayList<>(), off)).isEmpty(),
                "a switched-off group raises nothing");
        RulebookService back = LiveRuleSupport.withConf("WORLD_PRESSURE_ENABLED=true\n");
        assertFalse(stormRows(LiveRuleSupport.raise(storm(2000), new ArrayList<>(), back)).isEmpty());
    }

    @Test
    void heldBackPassNamesItsCauseInOneLogLine() throws Exception {
        List<String> lines = new ArrayList<>();
        Handler h = new Handler() {
            @Override public void publish(LogRecord r) { lines.add(r.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Logger log = Logger.getLogger(OpsCacheWriter.class.getName());
        log.addHandler(h);
        try {
            OpsCacheWriter.clearHeldBackLogForTest();
            InMemoryOpsStore store = new InMemoryOpsStore();
            IssueSuppressionStore none = IssueSuppressionStore.load(temp.resolve("s.json"), "", "");
            OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, none, null);
            OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, none, null);
            assertEquals(1, lines.size(), lines.toString());
            assertTrue(lines.get(0).contains("no rulebook is loaded"), lines.get(0));

            AtomicLong now = new AtomicLong();
            Findings cut = new Findings(RulebookService.builtin(), () -> now.getAndAdd(3_000_000_000L));
            JsonObject cache = storm(2000);
            OpsCacheWriter.applyRulePass(cache, new ArrayList<>(), cut, new ServerScope("1.21.1", "neoforge"),
                    LiveRuleSupport.NOW, dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink.PassInputs.DEFAULT);
            assertEquals(2, lines.size(), lines.toString());
            assertTrue(lines.get(1).contains("ran out of time"), lines.get(1));
        } finally {
            log.removeHandler(h);
            OpsCacheWriter.clearHeldBackLogForTest();
        }
    }

    @Test
    void groupOffFromTheConfClosesRowsEvenWhenNoRuleReachedABag() {
        RulebookService on = RulebookService.builtin();
        List<IssuesLiveRecord> rows = new ArrayList<>(LiveRuleSupport.raise(storm(2000), new ArrayList<>(), on));
        rows = new ArrayList<>(LiveRuleSupport.raise(storm(2000), rows, on));
        assertTrue(stormRows(rows).stream().anyMatch(IssueLifecycle::isActive), "setup: " + keys(rows));

        // The scan has no dimensions, so no world rule reaches a bag and none is recorded as skipped.
        JsonObject empty = LiveRuleSupport.cache("{\"world_pressure\":{\"learning\":false,"
                + "\"correlated_with_mspt\":false,\"dimensions\":[],\"streaks\":{},\"chunk_write_streaks\":{}}}");
        RulebookService off = LiveRuleSupport.withConf("WORLD_PRESSURE_ENABLED=false\n");
        rows = new ArrayList<>(LiveRuleSupport.raise(empty, rows, off));
        for (IssuesLiveRecord r : stormRows(rows)) {
            assertEquals(IssueLifecycle.REASON_DETECTOR_OFF, r.resolvedReason(), keys(rows));
        }
    }

    @Test
    void budgetCutPassLeavesWorldRowsWhoseRulesNeverRanAsTheyWere() {
        RulebookService on = RulebookService.builtin();
        List<IssuesLiveRecord> rows = new ArrayList<>(LiveRuleSupport.raise(storm(2000), new ArrayList<>(), on));
        rows = new ArrayList<>(LiveRuleSupport.raise(storm(2000), rows, on));
        List<IssuesLiveRecord> before = stormRows(rows).stream().filter(IssueLifecycle::isActive).toList();
        assertFalse(before.isEmpty(), "setup: " + keys(rows));

        // The budget is gone at the first rule: the world rules never run and nothing raised them, so a naive
        // pass would count every storm row clean. A partial pass must not.
        AtomicLong clock = new AtomicLong();
        Findings cut = new Findings(on, () -> clock.getAndAdd(3_000_000_000L));
        List<IssuesLiveRecord> after = OpsCacheWriter.applyRulePass(storm(2000), rows, cut,
                new ServerScope("1.21.1", "neoforge"), LiveRuleSupport.NOW,
                dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink.PassInputs.DEFAULT);
        for (IssuesLiveRecord b : before) {
            IssuesLiveRecord a = after.stream().filter(x -> x.key().equals(b.key())).findFirst().orElseThrow();
            assertEquals(b.status(), a.status(), keys(after));
            assertEquals(b.clearPasses(), a.clearPasses(), "clear_passes not moved for " + b.key());
        }
    }

    @Test
    void heldBackLineLogsAgainForALaterEpisode() throws Exception {
        List<String> lines = new ArrayList<>();
        Handler h = new Handler() {
            @Override public void publish(LogRecord r) { lines.add(r.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Logger log = Logger.getLogger(OpsCacheWriter.class.getName());
        log.addHandler(h);
        try {
            OpsCacheWriter.clearHeldBackLogForTest();
            InMemoryOpsStore store = new InMemoryOpsStore();
            IssueSuppressionStore none = IssueSuppressionStore.load(temp.resolve("e.json"), "", "");
            RulebookService svc = RulebookService.builtin();
            ServerScope scope = new ServerScope("1.21.1", "neoforge");
            OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, none, null);
            OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, none, new Findings(svc, System::nanoTime),
                    scope);
            OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, none, null);
            assertEquals(2, lines.size(), "a second episode of the same cause logs again: " + lines);
        } finally {
            log.removeHandler(h);
            OpsCacheWriter.clearHeldBackLogForTest();
        }
    }
}
