package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.status.CrashReviewProjection;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import dev.mcstatus.watchtower.core.ops.*;
import static dev.mcstatus.watchtower.core.ops.write.ScanWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ModWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.IssueWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.DiskWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.BackupWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReviewWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.LagWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.CacheBlocks.*;
import static dev.mcstatus.watchtower.core.ops.write.OpsCacheSave.*;

/** The reconcile of the cache against the facts of one report. Moved from OpsCacheWriter without changes (R65 task 18). */
public final class ReconcileWriters {

    private ReconcileWriters() {
    }


    public static JsonObject reconcileFromFacts(
            OpsStore store,
            Path statePath,
            Path rollupsPath,
            JsonObject facts,
            int lookbackHours,
            LimitResolver limits
    ) throws IOException {
        String serverDir = facts.has("meta") && facts.getAsJsonObject("meta").has("server_dir")
                ? facts.getAsJsonObject("meta").get("server_dir").getAsString()
                : null;
        if (serverDir == null || serverDir.isBlank()) {
            return store.readDocument();
        }

        double cutoff = Instant.now().getEpochSecond() - (long) lookbackHours * 3600L;
        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scanForReconcile(serverDir, statePath, cutoff);

        Map<String, JsonObject> merged = new LinkedHashMap<>();
        for (CrashMtimeScanner.CrashEntry entry : scan.entries()) {
            JsonObject row = entryToJson(entry, OpsCacheSchema.SOURCE_SCAN);
            merged.put(entry.file(), row);
        }

        if (facts.has("optional") && facts.getAsJsonObject("optional").has("crash_summaries")) {
            for (JsonElement el : facts.getAsJsonObject("optional").getAsJsonArray("crash_summaries")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject summary = el.getAsJsonObject();
                String file = summary.has("file") ? summary.get("file").getAsString() : null;
                if (file == null || file.isBlank()) {
                    continue;
                }
                String bare = bareFile(file);
                JsonObject row = merged.getOrDefault(bare, new JsonObject());
                row.addProperty(OpsCacheSchema.ENTRY_FILE, bare);
                row.addProperty(OpsCacheSchema.ENTRY_SOURCE, OpsCacheSchema.SOURCE_REPORT);
                // The report read the whole file: where it names no mod, a name from the head of the file goes.
                dev.mcstatus.watchtower.core.ops.CrashRowCarry.MOD_KEYS.forEach(row::remove);
                copyIfPresent(summary, row, "time");
                copyIfPresent(summary, row, "summary");
                copyIfPresent(summary, row, "display_label");
                copyIfPresent(summary, row, "exception");
                copyIfPresent(summary, row, "mod_file");
                copyIfPresent(summary, row, "category");
                copyIfPresent(summary, row, "suspect_mod_id");
                copyIfPresent(summary, row, "plain_english");
                copyIfPresent(summary, row, "historical");
                copyIfPresent(summary, row, "failure_kind");
                copyIfPresent(summary, row, "primary_mod_id");
                copyIfPresent(summary, row, "stall_mod_id");
                copyIfPresent(summary, row, "rule_id");
                if (!row.has(OpsCacheSchema.ENTRY_MTIME) && summary.has("time")) {
                    Instant ct = dev.mcstatus.watchtower.core.util.TimeParse.parseTime(summary.get("time").getAsString());
                    if (ct != null) {
                        row.addProperty(OpsCacheSchema.ENTRY_MTIME, ct.getEpochSecond());
                    }
                }
                if (summary.has("acknowledged")) {
                    row.add("acknowledged", summary.get("acknowledged"));
                }
                if (summary.has("pre_crash")) {
                    row.add("pre_crash", summary.get("pre_crash").deepCopy());
                }
                merged.put(bare, row);
            }
        }

        JsonArray entriesArr = new JsonArray();
        merged.values().stream()
                .sorted((a, b) -> Long.compare(
                        b.has(OpsCacheSchema.ENTRY_MTIME) ? b.get(OpsCacheSchema.ENTRY_MTIME).getAsLong() : 0,
                        a.has(OpsCacheSchema.ENTRY_MTIME) ? a.get(OpsCacheSchema.ENTRY_MTIME).getAsLong() : 0))
                .forEach(entriesArr::add);

        JsonObject acks = StateManager.getAcknowledgedCrashes(statePath);
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            int seq = save.bumpSeq();
            StateManager.updateCrashMtimeIndex(statePath, scan.updatedIndex());

            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, seq);

            JsonObject crashes = new JsonObject();
            crashes.addProperty(OpsCacheSchema.CRASHES_UPDATED_AT, now.format(ISO));
            crashes.addProperty(OpsCacheSchema.CRASHES_COUNT, entriesArr.size());
            crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, 0); // keeps its place; the stamp sets the real count
            if (!entriesArr.isEmpty()) {
                crashes.add(OpsCacheSchema.CRASHES_LATEST, entriesArr.get(0).deepCopy());
            }
            crashes.add(OpsCacheSchema.CRASHES_ENTRIES, entriesArr);
            CrashAckStamp.stamp(crashes, acks);
            crashes.remove(OpsCacheSchema.CRASHES_ENTRIES); // entries stay the last key, as before
            crashes.add(OpsCacheSchema.CRASHES_ENTRIES, entriesArr);
            cache.add(OpsCacheSchema.CRASHES, crashes);
            cache.add(OpsCacheSchema.SCORECARD, buildScorecardBlock(rollupsPath, priorScorecard(cache)));

            if (facts.has("events")) {
                JsonArray reportEvents = facts.getAsJsonArray("events");
                List<JsonObject> parsed = new java.util.ArrayList<>();
                for (JsonElement el : reportEvents) {
                    if (el.isJsonObject()) {
                        JsonObject ev = el.getAsJsonObject().deepCopy();
                        ev.addProperty(OpsCacheSchema.EVENT_SOURCE, OpsCacheSchema.SOURCE_REPORT);
                        parsed.add(ev);
                    }
                }
                JsonArray mergedEvents = mergeActivityEvents(cache, parsed, false);
                JsonObject activity = cache.has(OpsCacheSchema.ACTIVITY)
                        ? cache.getAsJsonObject(OpsCacheSchema.ACTIVITY).deepCopy()
                        : new JsonObject();
                activity.remove(OpsCacheSchema.OLD_SCANNED_AT);
                activity.addProperty(OpsCacheSchema.ACTIVITY_UPDATED_AT, now.format(ISO));
                activity.add(OpsCacheSchema.ACTIVITY_EVENTS, mergedEvents);
                cache.add(OpsCacheSchema.ACTIVITY, activity);
            }

            // A report never writes issues_live, lag_issues, the report health or the mod error rows. Live inputs only.
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject reconcileFromFacts(
            Path opsCachePath,
            Path statePath,
            Path rollupsPath,
            JsonObject facts,
            int lookbackHours,
            LimitResolver limits
    ) throws IOException {
        return reconcileFromFacts(new JsonOpsStore(opsCachePath, statePath), statePath, rollupsPath, facts,
                lookbackHours, limits);
    }

    /**
     * Reads the built-in book alone, so no conf limit reaches it. Tests use it. The DR command line and the mod
     * pass their live {@link LimitResolver} (RC A6 L343).
     */
    public static JsonObject reconcileFromFacts(
            OpsStore store,
            Path statePath,
            Path rollupsPath,
            JsonObject facts,
            int lookbackHours
    ) throws IOException {
        return reconcileFromFacts(store, statePath, rollupsPath, facts, lookbackHours,
                LimitResolver.bookOnly(RulebookService.builtinBook()));
    }
}
