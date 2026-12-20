package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.JoinClinicAnalyzer;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import dev.mcstatus.watchtower.core.ops.*;
import static dev.mcstatus.watchtower.core.ops.write.ModWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.IssueWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.DiskWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.BackupWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReviewWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.LagWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReconcileWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.CacheBlocks.*;
import static dev.mcstatus.watchtower.core.ops.write.OpsCacheSave.*;

/** Writers for the log and crash scans and the activity ledger. Moved from OpsCacheWriter without changes (R65 task 18). */
public final class ScanWriters {

    private ScanWriters() {
    }


    public static JsonObject applyScanResult(
            OpsStore store,
            Path statePath,
            Path rollupsPath,
            CrashMtimeScanner.ScanResult scan,
            String source
    ) throws IOException {
        // R51 M-C: the state write may wait on the storage writer, so it runs before the ops lock is taken.
        StateManager.batch(statePath, edit -> {
            edit.updateCrashMtimeIndex(scan.updatedIndex());
            if (scan.updatedFingerprints() != null && !scan.updatedFingerprints().isEmpty()) {
                edit.updateCrashFingerprintIndex(scan.updatedFingerprints());
            }
        });
        JsonObject acks = StateManager.getAcknowledgedCrashes(statePath); // the one source of "reviewed", read before the lock
        CrashAckSync.afterAckRead();
        return CrashAckSync.recheck(store, statePath, acks, OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            int seq = save.bumpSeq();

            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, seq);
            JsonObject crashesBlock = buildCrashesBlock(scan, source, cache);
            CrashAckStamp.stamp(crashesBlock, acks);
            cache.add(OpsCacheSchema.CRASHES, crashesBlock);
            cache.add(OpsCacheSchema.SCORECARD, buildScorecardBlock(rollupsPath, priorScorecard(cache)));
        }));
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyScanResult(
            Path opsCachePath,
            Path statePath,
            Path rollupsPath,
            CrashMtimeScanner.ScanResult scan,
            String source
    ) throws IOException {
        return applyScanResult(new JsonOpsStore(opsCachePath, statePath), statePath, rollupsPath, scan, source);
    }

    public static JsonObject applyActivityScanResult(
            OpsStore store,
            Path rollupsPath,
            ActivityLedgerScanner.ScanResult scan,
            LimitResolver limits
    ) throws IOException {
        OpsLogTailScanner.ScanResult unified = new OpsLogTailScanner.ScanResult(
                scan.scannedAt(),
                scan.newCount(),
                scan.events(),
                new JsonArray(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                scan.updatedOffset(),
                scan.context(),
                scan.newCount() > 0
        );
        return applyOpsLogScanResult(store, rollupsPath, unified, null, null, null, limits);
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyActivityScanResult(
            Path opsCachePath,
            Path statePath,
            Path rollupsPath,
            ActivityLedgerScanner.ScanResult scan,
            LimitResolver limits
    ) throws IOException {
        return applyActivityScanResult(new JsonOpsStore(opsCachePath, statePath), rollupsPath, scan, limits);
    }

    /** Merge activity-only events from async gap backfill (no mod-log / right-now refresh). */
    public static JsonObject applyActivityBackfillChunk(
            OpsStore store,
            List<JsonObject> events,
            int newCount
    ) throws IOException {
        if (events == null || events.isEmpty()) {
            return store.readDocument();
        }
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            int seq = save.sequenced() ? save.bumpSeq() : 0;
            int ledgerSeq = cache.has(OpsCacheSchema.LEDGER_SEQ) ? cache.get(OpsCacheSchema.LEDGER_SEQ).getAsInt() : 0;
            ledgerSeq++;

            JsonArray mergedEvents = mergeActivityEvents(cache, events, false);
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());

            JsonObject activity = cache.has(OpsCacheSchema.ACTIVITY)
                    ? cache.getAsJsonObject(OpsCacheSchema.ACTIVITY).deepCopy()
                    : new JsonObject();
            activity.remove(OpsCacheSchema.OLD_SCANNED_AT);
            activity.addProperty(OpsCacheSchema.ACTIVITY_UPDATED_AT, now.format(ISO));
            activity.addProperty(OpsCacheSchema.ACTIVITY_NEW_COUNT, newCount);
            activity.addProperty("backfill_active", true);
            activity.add(OpsCacheSchema.ACTIVITY_EVENTS, mergedEvents);
            cache.add(OpsCacheSchema.ACTIVITY, activity);

            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, seq);
            cache.addProperty(OpsCacheSchema.LEDGER_SEQ, ledgerSeq);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyActivityBackfillChunk(
            Path opsCachePath,
            Path statePath,
            List<JsonObject> events,
            int newCount
    ) throws IOException {
        return applyActivityBackfillChunk(new JsonOpsStore(opsCachePath, statePath), events, newCount);
    }

    public static JsonObject applyOpsLogScanResult(
            OpsStore store,
            Path rollupsPath,
            OpsLogTailScanner.ScanResult scan,
            JsonObject pregenHint,
            JsonObject lagHint,
            JsonObject logStale,
            LimitResolver limits
    ) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            if (!scan.hadNewData() && !ModErrorRestart.isNewRun(cache, scan) && cache.has(OpsCacheSchema.MOD_LOG_ERRORS)) {
                ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
                JsonObject activity = cache.has(OpsCacheSchema.ACTIVITY)
                        ? cache.getAsJsonObject(OpsCacheSchema.ACTIVITY).deepCopy()
                        : new JsonObject();
                activity.remove(OpsCacheSchema.OLD_SCANNED_AT);
                activity.addProperty(OpsCacheSchema.ACTIVITY_UPDATED_AT, now.format(ISO));
                cache.add(OpsCacheSchema.ACTIVITY, activity);
                // A quiet pass still read the log, so the clean-boot check may count it (RC A3 L459).
                if (cache.get(OpsCacheSchema.MOD_LOG_ERRORS).isJsonObject()) {
                    JsonObject modBlock = cache.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS).deepCopy();
                    modBlock.addProperty(OpsCacheSchema.MOD_LOG_LIVE_SCANNED_AT, now.format(ISO));
                    cache.add(OpsCacheSchema.MOD_LOG_ERRORS, modBlock);
                    StoredWords.remake(cache, modBlock, scan, limits, now);
                }
                if (logStale != null) {
                    cache.add(OpsCacheSchema.LOG_STALE, logStale.deepCopy());
                }
                if (pregenHint != null || lagHint != null || logStale != null || !scan.backgroundJobs().isEmpty()) {
                    cache.add(OpsCacheSchema.RIGHT_NOW, buildRightNowBlock(cache, scan, pregenHint, lagHint, now));
                }
                return;
            }

            int seq = save.bumpSeq();
            int ledgerSeq = cache.has(OpsCacheSchema.LEDGER_SEQ) ? cache.get(OpsCacheSchema.LEDGER_SEQ).getAsInt() : 0;
            ledgerSeq++;

            JsonArray mergedEvents = mergeActivityEvents(cache, scan.activityEvents(), false);
            JsonArray mergedModErrors = mergeModLogErrors(ModErrorRestart.base(cache, scan), scan.modLogErrors());
            JsonArray modPeek = ModIssuePeekBuilder.buildPeekEntries(
                    mergedModErrors, 0, limits, scan.installed(), runningModsArray(cache));

            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, seq);
            cache.addProperty(OpsCacheSchema.LEDGER_SEQ, ledgerSeq);

            JsonObject activity = new JsonObject();
            activity.addProperty(OpsCacheSchema.ACTIVITY_UPDATED_AT, now.format(ISO));
            activity.addProperty(OpsCacheSchema.ACTIVITY_NEW_COUNT, scan.newActivityCount());
            activity.add(OpsCacheSchema.ACTIVITY_EVENTS, mergedEvents);
            cache.add(OpsCacheSchema.ACTIVITY, activity);

            JsonObject modBlock = new JsonObject();
            modBlock.addProperty(OpsCacheSchema.MOD_LOG_SCANNED_AT, now.format(ISO));
            modBlock.addProperty(OpsCacheSchema.MOD_LOG_LIVE_SCANNED_AT, now.format(ISO));
            modBlock.addProperty(OpsCacheSchema.MOD_LOG_NEW_COUNT, countNewModErrors(scan.modLogErrors()));
            modBlock.add(OpsCacheSchema.MOD_LOG_ENTRIES, mergedModErrors);
            modBlock.add("summary", dev.mcstatus.watchtower.core.analyze.ModLogExplainer.summarize(mergedModErrors));
            StoredWords.stamp(modBlock);
            cache.add(OpsCacheSchema.MOD_LOG_ERRORS, modBlock);

            JsonObject modIssues = new JsonObject();
            modIssues.addProperty(OpsCacheSchema.MOD_ISSUES_UPDATED_AT, now.format(ISO));
            modIssues.addProperty(OpsCacheSchema.MOD_ISSUES_ACTIVE_COUNT, modPeek.size());
            modIssues.add(OpsCacheSchema.MOD_ISSUES_ENTRIES, modPeek);
            cache.add(OpsCacheSchema.MOD_ISSUES, modIssues);

            JsonArray mergedSilentFails = mergeSilentFails(cache, scan.silentFails());
            JsonObject silentFailBlock = new JsonObject();
            silentFailBlock.addProperty(OpsCacheSchema.SILENT_FAILS_SCANNED_AT, now.format(ISO));
            silentFailBlock.addProperty(OpsCacheSchema.SILENT_FAILS_NEW_COUNT,
                    scan.silentFails().stream().filter(r -> !dev.mcstatus.watchtower.core.collect.ToldErrors.isMarker(r)).count());
            silentFailBlock.add(OpsCacheSchema.SILENT_FAILS_ENTRIES, mergedSilentFails);
            cache.add(OpsCacheSchema.SILENT_FAILS, silentFailBlock);

            JsonObject prevClinic = cache.has(OpsCacheSchema.JOIN_CLINIC)
                    && cache.get(OpsCacheSchema.JOIN_CLINIC).isJsonObject()
                    ? cache.getAsJsonObject(OpsCacheSchema.JOIN_CLINIC) : null;
            JsonObject clinic = JoinClinicAnalyzer.analyze(scan.joinRejections(), cache, prevClinic);
            cache.add(OpsCacheSchema.JOIN_CLINIC, clinic);

            if (logStale != null) {
                cache.add(OpsCacheSchema.LOG_STALE, logStale.deepCopy());
            }

            cache.add(OpsCacheSchema.RIGHT_NOW, buildRightNowBlock(cache, scan, pregenHint, lagHint, now));

            JsonObject priorBlock = priorScorecard(cache);
            if (priorBlock == null || priorBlock.has(OpsCacheSchema.ROLLUPS_PENDING)) {
                cache.add(OpsCacheSchema.SCORECARD, buildScorecardBlock(rollupsPath, null));
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyOpsLogScanResult(
            Path opsCachePath,
            Path statePath,
            Path rollupsPath,
            OpsLogTailScanner.ScanResult scan,
            JsonObject pregenHint,
            JsonObject lagHint,
            JsonObject logStale,
            LimitResolver limits
    ) throws IOException {
        return applyOpsLogScanResult(new JsonOpsStore(opsCachePath, statePath), rollupsPath, scan,
                pregenHint, lagHint, logStale, limits);
    }

    static JsonArray mergeActivityEvents(JsonObject cache, List<JsonObject> incoming, boolean replaceWithReport) {
        Map<String, JsonObject> merged = new LinkedHashMap<>();
        if (!replaceWithReport && cache.has(OpsCacheSchema.ACTIVITY)) {
            JsonObject activity = cache.getAsJsonObject(OpsCacheSchema.ACTIVITY);
            if (activity.has(OpsCacheSchema.ACTIVITY_EVENTS)) {
                for (JsonElement el : activity.getAsJsonArray(OpsCacheSchema.ACTIVITY_EVENTS)) {
                    if (el.isJsonObject()) {
                        JsonObject ev = el.getAsJsonObject();
                        merged.put(activityKey(ev), ev);
                    }
                }
            }
        }
        for (JsonObject ev : incoming) {
            merged.put(activityKey(ev), ev);
        }
        JsonArray arr = new JsonArray();
        merged.values().stream()
                .sorted((a, b) -> {
                    long tb = eventEpoch(b);
                    long ta = eventEpoch(a);
                    return Long.compare(tb, ta);
                })
                .limit(OpsLogTailScanner.MAX_LEDGER_EVENTS)
                .forEach(arr::add);
        return arr;
    }

    static String activityKey(JsonObject ev) {
        String time = ev.has(OpsCacheSchema.EVENT_TIME) ? ev.get(OpsCacheSchema.EVENT_TIME).getAsString() : "";
        String type = ev.has(OpsCacheSchema.EVENT_TYPE) ? ev.get(OpsCacheSchema.EVENT_TYPE).getAsString() : "";
        String detail = ev.has(OpsCacheSchema.EVENT_DETAIL) ? ev.get(OpsCacheSchema.EVENT_DETAIL).getAsString() : "";
        return time + "|" + type + "|" + detail;
    }

    static long eventEpoch(JsonObject ev) {
        if (!ev.has(OpsCacheSchema.EVENT_TIME)) {
            return 0;
        }
        Instant t = dev.mcstatus.watchtower.core.util.TimeParse.parseTime(ev.get(OpsCacheSchema.EVENT_TIME).getAsString());
        return t != null ? t.getEpochSecond() : 0;
    }
}
