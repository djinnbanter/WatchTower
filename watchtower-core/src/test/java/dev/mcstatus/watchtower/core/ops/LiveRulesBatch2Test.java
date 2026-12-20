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
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R11 T9: the lag and soft-hang checks are built-in rules, and the old Java raisers are gone. */
class LiveRulesBatch2Test {

    @TempDir
    Path temp;

    private static final String CRIT_TITLED = "{\"lag_issues\":{\"entries\":[{\"id\":\"LAG-1\",\"severity\":\"critical\","
            + "\"title\":\"Lag spike — MSPT 120ms · TPS 8.0\",\"time\":\"2026-11-09T11:00:00Z\"}]}}";
    private static final String CRIT_UNTITLED = "{\"lag_issues\":{\"entries\":[{\"id\":\"LAG-1\","
            + "\"severity\":\"critical\"}]}}";
    private static final String WARN_UNTITLED = "{\"lag_issues\":{\"entries\":[{\"id\":\"LAG-2\","
            + "\"severity\":\"warning\"}]}}";
    private static final String HANG = "{\"soft_hang\":{\"active\":true,\"started_at\":\"2026-11-09T11:58:00Z\","
            + "\"stall_seconds\":42,\"phase\":\"saving\",\"likely_cause\":\"saving\"}}";

    // ------------------------------------------------------------------ lag (F2, D11)

    /** F2: a titled open entry now gives its title as the message. */
    @Test
    void lagMessageIsTheTitleOfTheNewestOpenEntry() {
        IssuesLiveRecord row = one(raise(cache(CRIT_TITLED)), "issue.lag.tick");
        assertEquals("Lag spike — MSPT 120ms · TPS 8.0", row.message());
        assertEquals("critical", row.severity());
        assertEquals("issue.lag.tick", row.evidenceFingerprint());
    }

    /** F2: no title gives the default. */
    @Test
    void lagMessageWithoutATitleIsTheDefault() {
        assertEquals("Tick lag detected", one(raise(cache(CRIT_UNTITLED)), "issue.lag.tick").message());
        IssuesLiveRecord warn = one(raise(cache(WARN_UNTITLED)), "issue.lag.mspt-high");
        assertEquals("Tick lag detected", warn.message());
        assertEquals("warning", warn.severity());
        assertEquals("issue.lag.mspt-high", warn.evidenceFingerprint());
    }

    @Test
    void onlyOneLagRowIsRaisedAtATime() {
        List<IssuesLiveRecord> rows = raise(cache("{\"lag_issues\":{\"entries\":["
                + "{\"id\":\"LAG-1\",\"severity\":\"critical\"},{\"id\":\"LAG-2\",\"severity\":\"warning\"}]}}"));
        assertTrue(has(rows, "issue.lag.tick"));
        assertFalse(has(rows, "issue.lag.mspt-high"));
    }

    @Test
    void noOpenEntryRaisesNoLagRow() {
        assertEquals(List.of(), raise(cache("{\"lag_issues\":{\"entries\":[{\"id\":\"LAG-1\","
                + "\"severity\":\"critical\",\"resolved\":true}]}}")));
    }

    /** The lag row flips from critical to warning: the old row is superseded, through the rules. */
    @Test
    void lagFlipSupersedes() {
        String t0 = "2026-11-09T11:00:00Z";
        List<IssuesLiveRecord> ledger = raise(cache(CRIT_UNTITLED), List.of(), RulebookService.builtin(), t0);
        assertTrue(has(ledger, "issue.lag.tick"));
        List<IssuesLiveRecord> after = raise(cache(WARN_UNTITLED), ledger, RulebookService.builtin(),
                "2026-11-09T11:01:00Z");
        IssuesLiveRecord old = one(after, "issue.lag.tick");
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, old.status());
        assertEquals("superseded", old.resolvedReason());
        assertEquals("issue.lag.mspt-high", old.supersededBy());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, one(after, "issue.lag.mspt-high").status());
    }

    // ------------------------------------------------------------------ soft hang (A22)

    @Test
    void softHangStartsWithItsOwnFingerprintAndWords() {
        IssuesLiveRecord row = one(raise(cache(HANG)), "issue.server.soft-hang");
        assertEquals("critical", row.severity());
        assertEquals("issue.server.soft-hang|2026-11-09T11:58:00Z", row.evidenceFingerprint());
        assertEquals("Server tick frozen for 42s (phase: saving)", row.message());
        assertEquals("Check whether a world save or disk I/O is stuck.", row.fixSteps().getFirst());
        assertTrue(row.fixSteps().contains("WatchTower will not restart the server for you."));
        assertEquals("SOFT_HANG", row.legacyKey());
    }

    @Test
    void softHangRecoversWhenItGoesInactive() {
        String t0 = "2026-11-09T11:58:00Z";
        List<IssuesLiveRecord> ledger = raise(cache(HANG), List.of(), RulebookService.builtin(), t0);
        String over = "{\"soft_hang\":{\"active\":false,\"started_at\":\"2026-11-09T11:58:00Z\"}}";
        ledger = raise(cache(over), ledger, RulebookService.builtin(), "2026-11-09T12:20:00Z");
        ledger = raise(cache(over), ledger, RulebookService.builtin(), "2026-11-09T12:31:00Z");
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, one(ledger, "issue.server.soft-hang").status());
    }

    // ------------------------------------------------------------------ the ledger (A18, A26)

    private static final String[][] CASES = {
        {"issue.lag.tick", CRIT_UNTITLED, "issue.lag.tick", "TICK_LAG", "critical"},
        {"issue.lag.mspt-high", WARN_UNTITLED, "issue.lag.mspt-high", "MSPT_HIGH", "warning"},
        {"issue.server.soft-hang", HANG, "issue.server.soft-hang|2026-11-09T11:58:00Z", "SOFT_HANG", "critical"},
    };

    @Test
    void aCarriedReviewedRowStaysReviewedOnItsFirstLivePass() throws Exception {
        for (String[] c : CASES) {
            InMemoryOpsStore store = new InMemoryOpsStore();
            JsonObject seed = cache(c[1]);
            IssuesLiveRecord carried = IssuesLiveRecord.builder().id(c[0]).key(c[0]).status("reviewed").window("live")
                    .source("ops").severity(c[4]).message("m").evidenceFingerprint(c[2]).ruleId(c[0])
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
            IssueSuppressionStore mutes = IssueSuppressionStore.load(temp.resolve("s.json"), "", "^" + c[3] + "$");
            OpsCacheWriter.refreshIssuesLive(store, true, 14.0, null, 24.0, mutes, RulebookService.builtin());
            IssuesLiveRecord row = one(IssuesLiveStore.readAll(store.readDocument()), c[0]);
            assertEquals("suppressed", row.status(), c[0]);
            assertEquals("conf", row.suppressedBy(), c[0]);
            assertEquals(c[3], row.legacyKey(), c[0]);
        }
    }
}
