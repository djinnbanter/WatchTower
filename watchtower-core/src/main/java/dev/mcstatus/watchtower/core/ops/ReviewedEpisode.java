package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.IssueAckState;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Reviewed lasts one episode. An admin's review is a row status ({@code reviewed}) and an entry in
 * {@code acknowledged_issues} in state. The lifecycle closes or reopens the row; this class drops the entry with
 * it, so the Desk, which reads the entry, and the server, which reads the row, agree when the condition returns.
 * A muted row is a different thing (the mute store, status {@code suppressed}) and is never touched here.
 */
public final class ReviewedEpisode {

    private ReviewedEpisode() {
    }

    /**
     * The keys (upper case, no {@code issue:} prefix) that were reviewed in {@code before} and are no longer
     * reviewed in {@code after}, because the row closed or opened again. A key still reviewed in any window, or
     * muted after, stays out.
     */
    public static Set<String> ended(List<IssuesLiveRecord> before, List<IssuesLiveRecord> after) {
        Set<String> wasReviewed = new HashSet<>();
        for (IssuesLiveRecord r : before) {
            if (IssuesLiveSchema.STATUS_REVIEWED.equalsIgnoreCase(r.status())) {
                wasReviewed.add(r.normalizedKey());
            }
        }
        if (wasReviewed.isEmpty()) {
            return Set.of();
        }
        for (IssuesLiveRecord r : after) {
            if (IssuesLiveSchema.STATUS_REVIEWED.equalsIgnoreCase(r.status())
                    || IssuesLiveSchema.STATUS_SUPPRESSED.equalsIgnoreCase(r.status())) {
                wasReviewed.remove(r.normalizedKey());
            }
        }
        return wasReviewed;
    }

    /** Drops the acks of every ended review in one state write. A failed write is left for the next pass. */
    public static void dropAcks(OpsStore store, JsonObject beforeDoc, JsonObject afterDoc) {
        Path statePath = store.statePath();
        if (statePath == null || beforeDoc == null || afterDoc == null) {
            return;
        }
        Set<String> ended = ended(IssuesLiveStore.readAll(beforeDoc), IssuesLiveStore.readAll(afterDoc));
        if (ended.isEmpty()) {
            return;
        }
        try {
            IssueAckState.unacknowledgeEnded(statePath, ended);
        } catch (IOException | RuntimeException e) {
            java.util.logging.Logger.getLogger(ReviewedEpisode.class.getName())
                    .fine("Could not drop ended reviews from state: " + e);
        }
    }
}
