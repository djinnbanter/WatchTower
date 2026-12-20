package dev.mcstatus.watchtower.core.ops.write;

import java.util.Locale;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.status.CrashReviewProjection;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import dev.mcstatus.watchtower.core.ops.*;
import static dev.mcstatus.watchtower.core.ops.write.ScanWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ModWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.IssueWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.DiskWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.BackupWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.LagWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReconcileWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.CacheBlocks.*;
import static dev.mcstatus.watchtower.core.ops.write.OpsCacheSave.*;

/** Writers for crash acknowledgements, issue review and incident stories. Moved from OpsCacheWriter without changes (R65 task 18). */
public final class ReviewWriters {

    private ReviewWriters() {
    }


    /**
     * Re-stamp crash {@code acknowledged} flags and {@code unreviewed} from StateManager.
     * Called after dashboard ack/unack so Overview scorecard stays fresh without a rescan.
     */
    public static JsonObject applyCrashAcks(OpsStore store, Path statePath) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            if (!cache.has(OpsCacheSchema.CRASHES) || !cache.get(OpsCacheSchema.CRASHES).isJsonObject()) {
                save.skipWrite();
                return;
            }
            JsonObject crashes = cache.getAsJsonObject(OpsCacheSchema.CRASHES).deepCopy();
            if (!crashes.has(OpsCacheSchema.CRASHES_ENTRIES)
                    || !crashes.get(OpsCacheSchema.CRASHES_ENTRIES).isJsonArray()) {
                save.skipWrite();
                return;
            }
            CrashAckStamp.stamp(crashes, StateManager.getAcknowledgedCrashes(statePath));
            cache.add(OpsCacheSchema.CRASHES, crashes);
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyCrashAcks(Path opsCachePath, Path statePath) throws IOException {
        if (opsCachePath == null || statePath == null) {
            return null;
        }
        return applyCrashAcks(new JsonOpsStore(opsCachePath, statePath), statePath);
    }

    public static void applyIssueReview(
            OpsStore store,
            String issueId,
            boolean reviewed) throws IOException {
        applyIssueReview(store, issueId, reviewed, null, null, null);
    }

    public static void applyIssueReview(
            OpsStore store,
            String issueId,
            boolean reviewed,
            String title,
            String severity,
            String evidenceQuote) throws IOException {
        String ledgerId = IssuesLiveStore.canonicalIssueKey(issueId);
        if (ledgerId.isBlank()) {
            return;
        }
        OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            List<IssuesLiveRecord> existing = IssuesLiveStore.readAll(cache);
            String now = Instant.now().toString();
            List<IssuesLiveRecord> next;
            if (reviewed) {
                next = IssuesLiveStore.markReviewed(existing, ledgerId, now, title, severity, evidenceQuote);
            } else {
                next = new ArrayList<>();
                String nk = ledgerId.trim().toUpperCase(java.util.Locale.ROOT);
                boolean found = false;
                for (IssuesLiveRecord r : existing) {
                    if (r.normalizedKey().equals(nk) || r.id().equalsIgnoreCase(ledgerId)) {
                        found = true;
                        next.add(r.toBuilder()
                                .status(IssuesLiveSchema.STATUS_OPEN)
                                .resolvedReason(null)
                                .supersededBy(null)
                                .lastSeen(now)
                                .build());
                    } else {
                        next.add(r);
                    }
                }
                if (!found) {
                    IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                            .id(ledgerId)
                            .key(ledgerId)
                            .status(IssuesLiveSchema.STATUS_OPEN)
                            .firstSeen(now)
                            .lastSeen(now);
                    if (title != null && !title.isBlank()) {
                        b.message(title.trim());
                    }
                    if (severity != null && !severity.isBlank()) {
                        b.severity(severity.trim());
                    }
                    if (evidenceQuote != null && !evidenceQuote.isBlank()) {
                        b.addEvidenceRef(evidenceQuote.trim());
                    }
                    next.add(b.build());
                }
            }
            IssuesLiveStore.writeAll(cache, next, now);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now);
            cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static void applyIssueReview(
            Path opsCachePath,
            Path statePath,
            String issueId,
            boolean reviewed) throws IOException {
        if (opsCachePath == null || statePath == null) {
            return;
        }
        applyIssueReview(new JsonOpsStore(opsCachePath, statePath), issueId, reviewed);
    }

    /**
     * Rebuild and persist {@code incident_stories} from the current ops-cache contents.
     */
    public static JsonObject applyIncidentStories(
            OpsStore store,
            IncidentStoryBuilder.Settings settings,
            JsonArray factsEvents
    ) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            JsonArray stories = IncidentStoryBuilder.build(cache, factsEvents, settings);
            cache.add(OpsCacheSchema.INCIDENT_STORIES, stories);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyIncidentStories(
            Path opsCachePath,
            Path statePath,
            IncidentStoryBuilder.Settings settings,
            JsonArray factsEvents
    ) throws IOException {
        return applyIncidentStories(new JsonOpsStore(opsCachePath, statePath), settings, factsEvents);
    }
}
