package dev.mcstatus.watchtower.core.ops;

import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.cache;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.has;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.one;
import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * issue.backup.not-found from live inputs only: the local check and the external heartbeat in the ops cache. It has the
 * id, severity and wording the report row has, and it closes when a backup shows up.
 */
class LiveBackupNotFoundTest {

    private static final String ID = "issue.backup.not-found";

    private static boolean open(List<IssuesLiveRecord> rows) {
        return rows.stream().anyMatch(r -> ID.equals(r.id()) && "open".equals(r.status()));
    }

    /** Runs live passes over the cleared cache until the hold-down is spent, the way a real server keeps polling. */
    private static List<IssuesLiveRecord> clearPasses(JsonObject cleared, List<IssuesLiveRecord> ledger) {
        RulebookService service = RulebookService.builtin();
        int passes = (int) service.limitResolver().value("limit.issue.hold_down_passes") + 2;
        long minutes = (long) service.limitResolver().value("limit.issue.hold_down_minutes") + 1;
        java.time.Instant at = java.time.Instant.parse(LiveRuleSupport.NOW);
        List<IssuesLiveRecord> rows = ledger;
        for (int i = 0; i < passes; i++) {
            at = at.plusSeconds(minutes * 60);
            rows = raise(cleared, rows, service, at.toString());
        }
        return rows;
    }

    @Test
    void localNotFoundRaisesAndClosesWhenABackupAppears() {
        JsonObject none = cache("{\"backups_live\":{\"last_backup\":{\"status\":\"not_found\"}}}");
        List<IssuesLiveRecord> rows = raise(none);
        IssuesLiveRecord row = one(rows, ID);
        assertEquals("warning", row.severity());
        assertEquals("open", row.status());
        assertEquals("No backup archive found.", row.message(), "the report's standard text");

        JsonObject found = cache("{\"backups_live\":{\"last_backup\":{\"status\":\"success\",\"age_hours\":2}}}");
        assertFalse(open(clearPasses(found, rows)), "the row stayed open after a backup appeared");
    }

    @Test
    void externalHeartbeatMissingRaisesWithTheReportsWording() {
        JsonObject none = cache("{\"backup_external\":{\"configured\":true,\"status\":\"missing\"}}");
        List<IssuesLiveRecord> rows = raise(none);
        IssuesLiveRecord row = one(rows, ID);
        assertEquals("warning", row.severity());
        assertEquals("No external backup heartbeat received yet.", row.message());

        JsonObject beat = cache("{\"backup_external\":{\"configured\":true,\"status\":\"success\"}}");
        assertFalse(open(clearPasses(beat, rows)), "the row stayed open after a heartbeat arrived");
    }

    @Test
    void externalFailedWithNoFreshLocalBackupRaisesAndUsesTheDetail() {
        JsonObject failed = cache("{\"backup_external\":{\"configured\":true,\"status\":\"failed\",\"detail\":\"disk full\"}}");
        assertEquals("disk full", one(raise(failed), ID).message());
        JsonObject plain = cache("{\"backup_external\":{\"configured\":true,\"status\":\"failed\"}}");
        assertEquals("External backup reported failure.", one(raise(plain), ID).message());
        JsonObject withLocal = cache("{\"backups_live\":{\"last_backup\":{\"status\":\"success\",\"age_hours\":1}},"
                + "\"backup_external\":{\"configured\":true,\"status\":\"failed\"}}");
        assertFalse(has(raise(withLocal), ID), "a fresh local backup hides a failed external one");
    }

    @Test
    void aFreshExternalBackupHidesALocalNotFoundAsTheReportDoes() {
        JsonObject root = cache("{\"backups_live\":{\"last_backup\":{\"status\":\"not_found\"}},"
                + "\"backup_external\":{\"configured\":true,\"status\":\"success\"}}");
        assertFalse(has(raise(root), ID));
    }

    @Test
    void nothingTrackedRaisesNothing() {
        assertFalse(has(raise(cache("{}")), ID));
        assertFalse(has(raise(cache("{\"backup_external\":{\"configured\":false,\"status\":\"missing\"}}")), ID));
    }

    @Test
    void hybridWithAMissingHeartbeatRaisesNothing() {
        JsonObject root = cache("{\"backups_live\":{\"last_backup\":{\"status\":\"success\",\"age_hours\":1}},"
                + "\"backup_external\":{\"configured\":true,\"status\":\"missing\"}}");
        assertFalse(has(raise(root), ID), "a missing heartbeat counts only when no local backup is tracked");
    }

    @Test
    void theSuppressSwitchOffLetsALocalNotFoundThroughAFreshExternalBackup() {
        JsonObject root = cache("{\"backups_live\":{\"last_backup\":{\"status\":\"not_found\"}},"
                + "\"backup_external\":{\"configured\":true,\"status\":\"success\"}}");
        assertFalse(has(raise(root, List.of(), DetectorSettings.allOn()), ID), "switch on: hidden");
        List<IssuesLiveRecord> rows = raise(root, List.of(),
                DetectorSettings.allOn().withBackupSuppressLocalMissing(false));
        assertEquals("No backup archive found.", one(rows, ID).message(), "switch off: the local row shows");
    }

    @Test
    void aLocalStatusOfMissingIsNotANotFound() {
        assertFalse(has(raise(cache("{\"backups_live\":{\"last_backup\":{\"status\":\"missing\"}}}")), ID));
    }

    @Test
    void backupsWithoutALastBackupRaiseNothing() {
        assertFalse(has(raise(cache("{\"backups_live\":{}}")), ID));
    }

    @Test
    void trackingOffRaisesNothingEvenWithAnExternalFailure() {
        RulebookService service = RulebookService.builtin();
        JsonObject root = cache("{\"backups_live\":{\"last_backup\":{\"status\":\"not_found\"}},"
                + "\"backup_external\":{\"configured\":true,\"status\":\"failed\"}}");
        assertFalse(has(raise(root, false, service), ID));
        assertEquals(true, has(raise(root, true, service), ID), "and it raises with tracking on");
    }
}
