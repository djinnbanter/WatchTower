package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.SqliteStateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reviewed lasts one episode (spec section 2). When the lifecycle closes a reviewed row, the admin's ack is
 * dropped from state too, so a returning condition opens as new on every reader, the Desk included.
 * Backups are checked with backup tracking off: that closes a row at once, as a switched-off check.
 */
class ReviewedEpisodeAckTest {

    private static final String NOW = "2026-11-22T10:00:00Z";

    @TempDir
    Path temp;

    @Test
    void jsonEngineClosingAReviewedRowDropsItsAck() throws Exception {
        Path state = temp.resolve("state.json");
        OpsStore store = new JsonOpsStore(temp.resolve("ops-cache.json"), state);
        closesReviewedRowAndDropsAck(store, state);
    }

    @Test
    void sqliteEngineClosingAReviewedRowDropsItsAck() throws Exception {
        SqliteStoreFixture fixture = SqliteStoreFixture.open(temp);
        Path state = temp.resolve(".watchtower-state.json");
        try {
            StateStores.bind(state, SqliteStateStore.open(fixture.writer()));
            OpsStore store = SqliteOpsStore.open(fixture.writer(), state);
            closesReviewedRowAndDropsAck(store, state);
        } finally {
            StateStores.unbind(state);
            fixture.close();
        }
    }

    @Test
    void aRowThatStaysReviewedKeepsItsAck() throws Exception {
        Path state = temp.resolve("state.json");
        OpsStore store = new JsonOpsStore(temp.resolve("ops-cache.json"), state);
        seed(store, row("BACKUP_NOT_FOUND", IssuesLiveSchema.STATUS_REVIEWED));
        StateManager.acknowledgeIssue(state, "issue:BACKUP_NOT_FOUND", Instant.now(), "dashboard");

        // Backup tracking on and no backup block: the row is not looked at, so it is left as it was.
        OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, none(), null);

        assertEquals(IssuesLiveSchema.STATUS_REVIEWED, statusOf(store, "BACKUP_NOT_FOUND"));
        assertTrue(StateManager.getAcknowledgedIssues(state).has("issue:BACKUP_NOT_FOUND"));
    }

    @Test
    void anOpenRowClosingLeavesAcksOfOtherKeysAlone() throws Exception {
        Path state = temp.resolve("state.json");
        OpsStore store = new JsonOpsStore(temp.resolve("ops-cache.json"), state);
        seed(store, row("BACKUP_NOT_FOUND", IssuesLiveSchema.STATUS_OPEN));
        StateManager.acknowledgeIssue(state, "lag:abc", Instant.now(), "dashboard");
        StateManager.acknowledgeIssue(state, "mod:create", Instant.now(), "dashboard");

        OpsCacheWriter.refreshIssuesLive(store, false, 7.0, null, 48.0, none(), null);

        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, statusOf(store, "BACKUP_NOT_FOUND"));
        JsonObject acks = StateManager.getAcknowledgedIssues(state);
        assertTrue(acks.has("lag:abc"));
        assertTrue(acks.has("mod:create"));
    }

    @Test
    void endedNamesOnlyReviewsThatStoppedBeingReviewed() {
        List<IssuesLiveRecord> before = List.of(
                row("A", IssuesLiveSchema.STATUS_REVIEWED), row("B", IssuesLiveSchema.STATUS_REVIEWED),
                row("C", IssuesLiveSchema.STATUS_REVIEWED), row("D", IssuesLiveSchema.STATUS_REVIEWED),
                row("E", IssuesLiveSchema.STATUS_OPEN), row("F", IssuesLiveSchema.STATUS_SUPPRESSED));
        List<IssuesLiveRecord> after = List.of(
                row("A", IssuesLiveSchema.STATUS_RESOLVED), row("B", IssuesLiveSchema.STATUS_OPEN),
                row("C", IssuesLiveSchema.STATUS_REVIEWED), row("D", IssuesLiveSchema.STATUS_SUPPRESSED),
                row("E", IssuesLiveSchema.STATUS_RESOLVED), row("F", IssuesLiveSchema.STATUS_RESOLVED));
        assertEquals(java.util.Set.of("A", "B"), ReviewedEpisode.ended(before, after));
    }

    private void closesReviewedRowAndDropsAck(OpsStore store, Path state) throws Exception {
        seed(store, row("BACKUP_NOT_FOUND", IssuesLiveSchema.STATUS_REVIEWED));
        // Both key forms the Desk and the routes use, and an ack for something else.
        StateManager.acknowledgeIssue(state, "issue:BACKUP_NOT_FOUND", Instant.now(), "dashboard");
        StateManager.acknowledgeIssue(state, "BACKUP_NOT_FOUND", Instant.now(), "dashboard");
        StateManager.acknowledgeIssue(state, "mod:create", Instant.now(), "dashboard");

        OpsCacheWriter.refreshIssuesLive(store, false, 7.0, null, 48.0, none(), null);

        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, statusOf(store, "BACKUP_NOT_FOUND"));
        JsonObject acks = StateManager.getAcknowledgedIssues(state);
        assertFalse(acks.has("issue:BACKUP_NOT_FOUND"), acks.toString());
        assertFalse(acks.has("BACKUP_NOT_FOUND"), acks.toString());
        assertTrue(acks.has("mod:create"), acks.toString());
    }

    private IssueSuppressionStore none() {
        return IssueSuppressionStore.load(temp.resolve("s.json"), "", "");
    }

    private static IssuesLiveRecord row(String key, String status) {
        return IssuesLiveRecord.builder().id(key).key(key).window("live").status(status)
                .firstSeen("2026-11-22T08:00:00Z").lastSeen("2026-11-22T09:00:00Z").build();
    }

    private static void seed(OpsStore store, IssuesLiveRecord... rows) throws Exception {
        store.save(s -> IssuesLiveStore.writeAll(s.document(), List.of(rows), NOW));
    }

    private static String statusOf(OpsStore store, String key) throws Exception {
        for (IssuesLiveRecord r : IssuesLiveStore.readAll(store.readDocument())) {
            if (key.equals(r.key())) {
                return r.status();
            }
        }
        return "";
    }
}
