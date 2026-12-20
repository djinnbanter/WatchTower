package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * R11 task 13, fix round 2: a warning rule and its critical twin are one family. Before the split one old key held
 * the row, so one storm was one row whose severity rose and fell. These cases walk the timelines the reviewer's
 * probe ran against the old single-key row (one key, a constant fingerprint, the classifier severity) and hold the
 * twins to the same answers: one active row at a time, the first-seen day kept, and the reviewed state moving the
 * way the old row's did.
 */
class WorldTwinFamilyTest {

    private static final String OVER = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final String WARN_KEY = "issue.world.item-storm.minecraft-overworld";
    private static final String CRIT_KEY = "issue.world.item-storm-critical.minecraft-overworld";

    private final RulebookService book = RulebookService.builtin();

    private static String at(int minute) {
        return String.format("2026-11-09T12:%02d:00Z", minute);
    }

    /** The ops cache after the scan: one Overworld dimension holding {@code items} dropped items at a 40 percent share. */
    private static JsonObject storm(long items) {
        return LiveRuleSupport.cache("{\"world_pressure\":{\"learning\":false,\"correlated_with_mspt\":false,"
                + "\"dimensions\":[{\"id\":\"" + OVER + "\",\"entities\":" + (items * 5 / 2) + ",\"items\":" + items
                + ",\"living\":0,\"players\":1,\"baseline\":{\"entities_p95\":0}}],"
                + "\"streaks\":{\"item_storm:" + OVER + "\":6},\"chunk_write_streaks\":{}}}");
    }

    private static JsonObject calm() {
        return LiveRuleSupport.cache("{\"world_pressure\":{\"learning\":false,\"correlated_with_mspt\":false,"
                + "\"dimensions\":[{\"id\":\"" + OVER + "\",\"entities\":100,\"items\":0,\"living\":0,\"players\":1,"
                + "\"baseline\":{\"entities_p95\":0}}],\"streaks\":{},\"chunk_write_streaks\":{}}}");
    }

    /** A storm in the Overworld and a warning storm in the Nether on the same pass. */
    private static JsonObject twoDimensions(long overworldItems) {
        return LiveRuleSupport.cache("{\"world_pressure\":{\"learning\":false,\"correlated_with_mspt\":false,"
                + "\"dimensions\":[{\"id\":\"" + OVER + "\",\"entities\":" + (overworldItems * 5 / 2) + ",\"items\":"
                + overworldItems + ",\"living\":0,\"players\":1,\"baseline\":{\"entities_p95\":0}},"
                + "{\"id\":\"" + NETHER + "\",\"entities\":5000,\"items\":2000,\"living\":0,\"players\":0,"
                + "\"baseline\":{\"entities_p95\":0}}],"
                + "\"streaks\":{\"item_storm:" + OVER + "\":6,\"item_storm:" + NETHER + "\":6},"
                + "\"chunk_write_streaks\":{}}}");
    }

    private List<IssuesLiveRecord> pass(JsonObject cache, List<IssuesLiveRecord> ledger, int minute) {
        return new ArrayList<>(LiveRuleSupport.raise(cache, ledger, book, at(minute)));
    }

    private static List<IssuesLiveRecord> active(List<IssuesLiveRecord> rows, String dimensionSegment) {
        return rows.stream().filter(r -> r.ruleId().startsWith("issue.world.item-storm")
                && r.key().endsWith("." + dimensionSegment) && IssueLifecycle.isActive(r)).toList();
    }

    private static List<IssuesLiveRecord> active(List<IssuesLiveRecord> rows) {
        return active(rows, "minecraft-overworld");
    }

    private static List<String> activeKeys(List<IssuesLiveRecord> rows) {
        return active(rows).stream().map(IssuesLiveRecord::key).toList();
    }

    private static IssuesLiveRecord row(List<IssuesLiveRecord> rows, String key) {
        return rows.stream().filter(r -> r.key().equals(key)).findFirst()
                .orElseThrow(() -> new AssertionError("no row " + key + " in " + keys(rows)));
    }

    private static List<String> keys(List<IssuesLiveRecord> rows) {
        return rows.stream().map(r -> r.key() + " " + r.status() + " " + r.severity() + " " + r.resolvedReason())
                .toList();
    }

    private static void assertNoCleared(List<IssuesLiveRecord> rows) {
        for (IssuesLiveRecord r : rows) {
            assertNotEquals("cleared", r.resolvedReason(),
                    "a twin must never close as cleared while the storm lasts: " + keys(rows));
        }
    }

    /** Two scans of a warning storm, as the probe's A and B timelines start. */
    private List<IssuesLiveRecord> warningStorm() {
        List<IssuesLiveRecord> rows = pass(storm(2000), new ArrayList<>(), 0);
        return pass(storm(2000), rows, 5);
    }

    @Test
    void escalationKeepsOneOpenRow() {
        List<IssuesLiveRecord> rows = warningStorm();
        IssuesLiveRecord warning = row(rows, WARN_KEY);
        rows = pass(storm(3500), rows, 10);
        assertEquals(List.of(CRIT_KEY), activeKeys(rows), keys(rows).toString());
        IssuesLiveRecord old = row(rows, WARN_KEY);
        assertEquals("resolved", old.status());
        assertEquals("superseded", old.resolvedReason());
        assertEquals(CRIT_KEY, old.supersededBy());
        IssuesLiveRecord crit = row(rows, CRIT_KEY);
        assertEquals("critical", crit.severity());
        assertEquals(warning.firstSeen(), crit.firstSeen(), "the storm keeps the day it began");
        assertEquals(at(5), warning.enrichedAt());
        assertEquals(at(10), crit.enrichedAt(), "the words are refreshed on this pass, as the one old row's were");
        assertEquals("", crit.supersededBy());
    }

    @Test
    void escalationNeverHoldsTwoOpenRows() {
        List<IssuesLiveRecord> rows = warningStorm();
        for (int i = 0; i < 4; i++) {
            rows = pass(storm(3500), rows, 10 + 5 * i);
            assertEquals(1, active(rows).size(), "pass " + i + ": " + keys(rows));
        }
        assertNoCleared(rows);
    }

    @Test
    void deEscalationKeepsOneOpenRow() {
        List<IssuesLiveRecord> rows = warningStorm();
        rows = pass(storm(3500), rows, 10);
        IssuesLiveRecord crit = row(rows, CRIT_KEY);
        rows = pass(storm(2000), rows, 15);
        assertEquals(List.of(WARN_KEY), activeKeys(rows), keys(rows).toString());
        IssuesLiveRecord closed = row(rows, CRIT_KEY);
        assertEquals("superseded", closed.resolvedReason());
        assertEquals(WARN_KEY, closed.supersededBy());
        IssuesLiveRecord warning = row(rows, WARN_KEY);
        assertEquals("warning", warning.severity());
        assertEquals(crit.firstSeen(), warning.firstSeen());
        assertEquals("open", warning.status());
    }

    @Test
    void dropBackToWarningAfterTenMinutesIsNotAReopenOfAClearedRow() {
        // The probe's timeline A: two warning scans, five critical scans, then warning again.
        List<IssuesLiveRecord> rows = warningStorm();
        int minute = 10;
        for (int i = 0; i < 5; i++, minute += 5) {
            rows = pass(storm(3500), rows, minute);
            assertEquals(List.of(CRIT_KEY), activeKeys(rows), keys(rows).toString());
            assertNoCleared(rows);
        }
        for (int i = 0; i < 3; i++, minute += 5) {
            rows = pass(storm(2000), rows, minute);
            assertEquals(List.of(WARN_KEY), activeKeys(rows), keys(rows).toString());
            assertNoCleared(rows);
        }
        assertEquals(row(rows, CRIT_KEY).firstSeen(), row(rows, WARN_KEY).firstSeen());
        assertEquals(at(0), row(rows, WARN_KEY).firstSeen());
    }

    @Test
    void flapAtThresholdKeepsOneRow() {
        // The probe's timeline C: 2990 and 3010 alternate, so the severity flips on every scan.
        List<IssuesLiveRecord> rows = new ArrayList<>();
        String firstSeen = null;
        for (int i = 0; i < 8; i++) {
            long items = i % 2 == 0 ? 2990 : 3010;
            rows = pass(storm(items), rows, 5 * i);
            assertEquals(1, active(rows).size(), "pass " + i + ": " + keys(rows));
            assertEquals(i % 2 == 0 ? WARN_KEY : CRIT_KEY, active(rows).get(0).key());
            assertNoCleared(rows);
            if (firstSeen == null) {
                firstSeen = active(rows).get(0).firstSeen();
            }
            assertEquals(firstSeen, active(rows).get(0).firstSeen(), "pass " + i);
        }
    }

    @Test
    void riseReopensAReviewedRow() {
        // Old single key: a reviewed row whose severity rises reopens, on the same row.
        List<IssuesLiveRecord> rows = warningStorm();
        rows = IssuesLiveStore.markReviewed(rows, WARN_KEY, at(6));
        IssuesLiveRecord before = row(rows, WARN_KEY);
        assertEquals("reviewed", before.status());
        rows = pass(storm(3500), rows, 10);
        assertEquals(List.of(CRIT_KEY), activeKeys(rows), keys(rows).toString());
        IssuesLiveRecord crit = row(rows, CRIT_KEY);
        assertEquals("open", crit.status(), "the storm got worse, so the admin is asked again");
        assertEquals(before.firstSeen(), crit.firstSeen());
        assertEquals("superseded", row(rows, WARN_KEY).resolvedReason());
    }

    @Test
    void fallKeepsAReviewedRowReviewed() {
        // Old single key: a reviewed row whose severity falls stays reviewed.
        List<IssuesLiveRecord> rows = warningStorm();
        rows = pass(storm(3500), rows, 10);
        rows = IssuesLiveStore.markReviewed(rows, CRIT_KEY, at(11));
        IssuesLiveRecord crit = row(rows, CRIT_KEY);
        assertEquals("reviewed", crit.status());
        rows = pass(storm(2000), rows, 15);
        assertEquals(List.of(WARN_KEY), activeKeys(rows), keys(rows).toString());
        IssuesLiveRecord warning = row(rows, WARN_KEY);
        assertEquals("reviewed", warning.status());
        assertEquals(crit.firstSeen(), warning.firstSeen());
        assertEquals(crit.enrichedAt(), warning.enrichedAt(), "a reviewed row is not rewritten, so its words carry over");
        assertEquals("superseded", row(rows, CRIT_KEY).resolvedReason());
        assertEquals(WARN_KEY, row(rows, CRIT_KEY).supersededBy());
    }

    @Test
    void reviewedRowStaysReviewedWhileTheStormHoldsAtOneSeverity() {
        List<IssuesLiveRecord> rows = warningStorm();
        rows = IssuesLiveStore.markReviewed(rows, WARN_KEY, at(6));
        rows = pass(storm(2000), rows, 10);
        assertEquals("reviewed", row(rows, WARN_KEY).status());
        assertEquals(1, active(rows).size());
    }

    @Test
    void clearedStormClosesTheOneRowAsCleared() {
        List<IssuesLiveRecord> rows = warningStorm();
        rows = pass(storm(3500), rows, 10);
        int minute = 15;
        for (int i = 0; i < 6; i++, minute += 5) {
            rows = pass(calm(), rows, minute);
        }
        assertEquals(List.of(), activeKeys(rows), keys(rows).toString());
        assertEquals("cleared", row(rows, CRIT_KEY).resolvedReason());
        assertEquals("superseded", row(rows, WARN_KEY).resolvedReason());
    }

    @Test
    void anotherDimensionIsAnotherFamily() {
        List<IssuesLiveRecord> rows = pass(twoDimensions(2000), new ArrayList<>(), 0);
        rows = pass(twoDimensions(2000), rows, 5);
        rows = pass(twoDimensions(3500), rows, 10);
        assertEquals(1, active(rows, "minecraft-overworld").size(), keys(rows).toString());
        assertEquals(CRIT_KEY, active(rows, "minecraft-overworld").get(0).key());
        assertEquals(1, active(rows, "minecraft-the-nether").size(), keys(rows).toString());
        assertEquals("issue.world.item-storm.minecraft-the-nether", active(rows, "minecraft-the-nether").get(0).key(),
                "the Nether storm is not closed by the Overworld's");
        assertFalse(rows.stream().anyMatch(r -> r.key().endsWith("the-nether") && r.status().equals("resolved")),
                keys(rows).toString());
    }

    @Test
    void handOverLeavesAMutedTwinRowAlone() {
        // A critical row the admin muted earlier, and an open warning row beside it: the storm rises.
        List<IssuesLiveRecord> rows = pass(storm(3500), new ArrayList<>(), 0);
        rows = IssuesLiveStore.markSuppressed(rows, CRIT_KEY, at(1));
        rows = pass(storm(2000), rows, 5);
        assertEquals("open", row(rows, WARN_KEY).status());
        assertEquals("suppressed", row(rows, CRIT_KEY).status());
        rows = pass(storm(3500), rows, 10);
        assertEquals("suppressed", row(rows, CRIT_KEY).status(), "a muted row is not reopened by the hand-over");
        assertEquals(at(0), row(rows, CRIT_KEY).firstSeen());
        assertEquals(List.of(), activeKeys(rows), keys(rows).toString());
        assertEquals("superseded", row(rows, WARN_KEY).resolvedReason());
    }
}
