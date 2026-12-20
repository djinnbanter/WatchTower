package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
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
import static dev.mcstatus.watchtower.core.ops.write.ReviewWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReconcileWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.CacheBlocks.*;
import static dev.mcstatus.watchtower.core.ops.write.OpsCacheSave.*;

/** Writers for lag incidents, performance spike events and lag issue resolution. Moved from OpsCacheWriter without changes (R65 task 18). */
public final class LagWriters {

    private LagWriters() {
    }


    public static JsonObject applyLagIncident(
            OpsStore store,
            JsonObject incident,
            JsonObject lagIssueEntry,
            JsonObject lagIncidentEvent
    ) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            int seq = save.bumpSeq();
            int ledgerSeq = cache.has(OpsCacheSchema.LEDGER_SEQ) ? cache.get(OpsCacheSchema.LEDGER_SEQ).getAsInt() : 0;
            ledgerSeq++;

            List<JsonObject> newEvents = new java.util.ArrayList<>();
            if (lagIncidentEvent != null) {
                newEvents.add(lagIncidentEvent);
            }
            JsonArray merged = mergeActivityEvents(cache, newEvents, false);

            JsonObject lagIssues = cache.has(OpsCacheSchema.LAG_ISSUES)
                    ? cache.getAsJsonObject(OpsCacheSchema.LAG_ISSUES).deepCopy()
                    : new JsonObject();
            JsonArray entries = lagIssues.has(OpsCacheSchema.LAG_ISSUES_ENTRIES)
                    ? lagIssues.getAsJsonArray(OpsCacheSchema.LAG_ISSUES_ENTRIES)
                    : new JsonArray();
            String replaceKey = lagIssueKey(lagIssueEntry);
            JsonObject previous = null;
            JsonArray updatedEntries = new JsonArray();
            for (JsonElement el : entries) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject existing = el.getAsJsonObject();
                String existingKey = lagIssueKey(existing);
                if (replaceKey != null && replaceKey.equals(existingKey)) {
                    previous = existing;
                    continue; // replace in-place (e.g. Spark auto-capture patch)
                }
                updatedEntries.add(existing.deepCopy());
            }
            JsonObject mergedEntry = lagIssueEntry.deepCopy();
            if (previous != null) {
                // Preserve resolution state when refreshing the same incident (auto-Spark patch).
                if (previous.has("resolved")) {
                    mergedEntry.add("resolved", previous.get("resolved"));
                }
                if (previous.has("resolved_at_epoch")) {
                    mergedEntry.add("resolved_at_epoch", previous.get("resolved_at_epoch"));
                }
            }
            JsonArray withHead = new JsonArray();
            withHead.add(mergedEntry);
            for (JsonElement el : updatedEntries) {
                withHead.add(el);
            }
            updatedEntries = withHead;
            while (updatedEntries.size() > 50) {
                updatedEntries.remove(updatedEntries.size() - 1);
            }
            int active = 0;
            for (JsonElement el : updatedEntries) {
                if (!el.getAsJsonObject().has("resolved")
                        || !el.getAsJsonObject().get("resolved").getAsBoolean()) {
                    active++;
                }
            }
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            lagIssues.addProperty(OpsCacheSchema.LAG_ISSUES_UPDATED_AT, now.format(ISO));
            lagIssues.addProperty(OpsCacheSchema.LAG_ISSUES_ACTIVE_COUNT, active);
            lagIssues.add(OpsCacheSchema.LAG_ISSUES_ENTRIES, updatedEntries);

            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, seq);
            cache.addProperty(OpsCacheSchema.LEDGER_SEQ, ledgerSeq);
            cache.add(OpsCacheSchema.LAG_ISSUES, lagIssues);

            JsonObject activity = new JsonObject();
            activity.addProperty(OpsCacheSchema.ACTIVITY_UPDATED_AT, now.format(ISO));
            activity.addProperty(OpsCacheSchema.ACTIVITY_NEW_COUNT, lagIncidentEvent != null ? 1 : 0);
            activity.add(OpsCacheSchema.ACTIVITY_EVENTS, merged);
            cache.add(OpsCacheSchema.ACTIVITY, activity);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyLagIncident(
            Path opsCachePath,
            Path statePath,
            JsonObject incident,
            JsonObject lagIssueEntry,
            JsonObject lagIncidentEvent
    ) throws IOException {
        return applyLagIncident(new JsonOpsStore(opsCachePath, statePath), incident, lagIssueEntry, lagIncidentEvent);
    }

    public static JsonObject applyPerformanceSpikeEvents(
            OpsStore store,
            JsonArray stickyEpisodes
    ) throws IOException {
        if (stickyEpisodes == null || stickyEpisodes.isEmpty()) {
            return store.readDocument();
        }
        List<JsonObject> incoming = new ArrayList<>();
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        long nowEpoch = Instant.now().getEpochSecond();
        for (JsonElement el : stickyEpisodes) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject ep = el.getAsJsonObject();
            if (!ep.has("ended_at")) {
                continue;
            }
            Instant ended = dev.mcstatus.watchtower.core.util.TimeParse.parseTime(ep.get("ended_at").getAsString());
            if (ended == null || nowEpoch - ended.getEpochSecond() > 600) {
                continue;
            }
            JsonObject ev = new JsonObject();
            ev.addProperty(OpsCacheSchema.EVENT_TIME, ep.get("ended_at").getAsString());
            ev.addProperty(OpsCacheSchema.EVENT_TYPE, "performance_spike");
            ev.addProperty(OpsCacheSchema.EVENT_DETAIL,
                    ep.has("narrative") ? ep.get("narrative").getAsString()
                            : RulebookText.say("text.insight.sticky_title", RulebookText.values()));
            ev.addProperty(OpsCacheSchema.EVENT_SOURCE, OpsCacheSchema.SOURCE_SCAN);
            incoming.add(ev);
        }
        if (incoming.isEmpty()) {
            return store.readDocument();
        }
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            int seq = save.bumpSeq();
            int ledgerSeq = cache.has(OpsCacheSchema.LEDGER_SEQ) ? cache.get(OpsCacheSchema.LEDGER_SEQ).getAsInt() : 0;
            ledgerSeq++;
            JsonArray merged = mergeActivityEvents(cache, incoming, false);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, seq);
            cache.addProperty(OpsCacheSchema.LEDGER_SEQ, ledgerSeq);
            JsonObject activity = cache.has(OpsCacheSchema.ACTIVITY)
                    ? cache.getAsJsonObject(OpsCacheSchema.ACTIVITY).deepCopy()
                    : new JsonObject();
            activity.remove(OpsCacheSchema.OLD_SCANNED_AT);
            activity.addProperty(OpsCacheSchema.ACTIVITY_UPDATED_AT, now.format(ISO));
            activity.addProperty(OpsCacheSchema.ACTIVITY_NEW_COUNT, incoming.size());
            activity.add(OpsCacheSchema.ACTIVITY_EVENTS, merged);
            cache.add(OpsCacheSchema.ACTIVITY, activity);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyPerformanceSpikeEvents(
            Path opsCachePath,
            Path statePath,
            JsonArray stickyEpisodes
    ) throws IOException {
        return applyPerformanceSpikeEvents(new JsonOpsStore(opsCachePath, statePath), stickyEpisodes);
    }

    public static JsonObject updateLagIssueResolution(
            OpsStore store,
            double tps,
            double mspt,
            double tpsWarn,
            double msptWarn
    ) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            if (!cache.has(OpsCacheSchema.LAG_ISSUES)) {
                save.skipWrite();
                return;
            }
            JsonObject lagIssues = cache.getAsJsonObject(OpsCacheSchema.LAG_ISSUES).deepCopy();
            LagIssueBuilder.updateResolvedFlags(lagIssues, tps, mspt, tpsWarn, msptWarn,
                    Instant.now().getEpochSecond());
            cache.add(OpsCacheSchema.LAG_ISSUES, lagIssues);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject updateLagIssueResolution(
            Path opsCachePath,
            double tps,
            double mspt,
            double tpsWarn,
            double msptWarn
    ) throws IOException {
        return updateLagIssueResolution(new JsonOpsStore(opsCachePath, null), tps, mspt, tpsWarn, msptWarn);
    }

    static String lagIssueKey(JsonObject entry) {
        if (entry.has("incident_id")) {
            return entry.get("incident_id").getAsString();
        }
        if (entry.has("id")) {
            return entry.get("id").getAsString();
        }
        return null;
    }
}
