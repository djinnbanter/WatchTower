package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.BackupVerifyAttacher;
import dev.mcstatus.watchtower.core.analyze.JoinClinicAnalyzer;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.collect.RunningModsCollector;
import dev.mcstatus.watchtower.core.incident.IncidentReader;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.report.StateManager;
import dev.mcstatus.watchtower.core.status.CrashReviewProjection;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.condition.ConditionSuppress;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

/**
 * Writes and reconciles {@code watchtower/ops-cache.json}. Each method that takes an {@link OpsStore} does its
 * work as one save on that store, so saves on the same store never interleave. The overloads that take a path
 * are deprecated wrappers kept for existing tests.
 */
public final class OpsCacheWriter {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private OpsCacheWriter() {
    }

    public static JsonObject applyScanResult(
            OpsStore store,
            Path statePath,
            Path rollupsPath,
            CrashMtimeScanner.ScanResult scan,
            String source
    ) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            int seq = save.bumpSeq();
            StateManager.updateCrashMtimeIndex(statePath, scan.updatedIndex());
            if (scan.updatedFingerprints() != null && !scan.updatedFingerprints().isEmpty()) {
                StateManager.updateCrashFingerprintIndex(statePath, scan.updatedFingerprints());
            }

            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, seq);
            cache.add(OpsCacheSchema.CRASHES, buildCrashesBlock(scan, source, cache));
            if (!cache.has(OpsCacheSchema.SCORECARD)) {
                cache.add(OpsCacheSchema.SCORECARD, buildScorecardBlock(rollupsPath));
            } else {
                cache.add(OpsCacheSchema.SCORECARD, buildScorecardBlock(rollupsPath));
            }
        });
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
            ActivityLedgerScanner.ScanResult scan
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
        return applyOpsLogScanResult(store, rollupsPath, unified, null, null, null);
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyActivityScanResult(
            Path opsCachePath,
            Path statePath,
            Path rollupsPath,
            ActivityLedgerScanner.ScanResult scan
    ) throws IOException {
        return applyActivityScanResult(new JsonOpsStore(opsCachePath, statePath), rollupsPath, scan);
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
        return store.save(save -> {
            JsonObject cache = save.document();
            int seq = save.sequenced() ? save.bumpSeq() : 0;
            int ledgerSeq = cache.has(OpsCacheSchema.LEDGER_SEQ) ? cache.get(OpsCacheSchema.LEDGER_SEQ).getAsInt() : 0;
            ledgerSeq++;

            JsonArray mergedEvents = mergeActivityEvents(cache, events, false);
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());

            JsonObject activity = cache.has(OpsCacheSchema.ACTIVITY)
                    ? cache.getAsJsonObject(OpsCacheSchema.ACTIVITY).deepCopy()
                    : new JsonObject();
            activity.addProperty(OpsCacheSchema.ACTIVITY_SCANNED_AT, now.format(ISO));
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
            JsonObject logStale
    ) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            if (!scan.hadNewData() && cache.has(OpsCacheSchema.MOD_LOG_ERRORS)) {
                ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
                JsonObject activity = cache.has(OpsCacheSchema.ACTIVITY)
                        ? cache.getAsJsonObject(OpsCacheSchema.ACTIVITY).deepCopy()
                        : new JsonObject();
                activity.addProperty(OpsCacheSchema.ACTIVITY_SCANNED_AT, now.format(ISO));
                cache.add(OpsCacheSchema.ACTIVITY, activity);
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
            JsonArray mergedModErrors = mergeModLogErrors(cache, scan.modLogErrors());
            JsonArray modPeek = ModIssuePeekBuilder.buildPeekEntries(mergedModErrors);

            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, seq);
            cache.addProperty(OpsCacheSchema.LEDGER_SEQ, ledgerSeq);

            JsonObject activity = new JsonObject();
            activity.addProperty(OpsCacheSchema.ACTIVITY_SCANNED_AT, now.format(ISO));
            activity.addProperty(OpsCacheSchema.ACTIVITY_NEW_COUNT, scan.newActivityCount());
            activity.add(OpsCacheSchema.ACTIVITY_EVENTS, mergedEvents);
            cache.add(OpsCacheSchema.ACTIVITY, activity);

            JsonObject modBlock = new JsonObject();
            modBlock.addProperty(OpsCacheSchema.MOD_LOG_SCANNED_AT, now.format(ISO));
            modBlock.addProperty(OpsCacheSchema.MOD_LOG_NEW_COUNT, countNewModErrors(scan.modLogErrors()));
            modBlock.add(OpsCacheSchema.MOD_LOG_ENTRIES, mergedModErrors);
            cache.add(OpsCacheSchema.MOD_LOG_ERRORS, modBlock);

            JsonObject modIssues = new JsonObject();
            modIssues.addProperty(OpsCacheSchema.MOD_ISSUES_UPDATED_AT, now.format(ISO));
            modIssues.addProperty(OpsCacheSchema.MOD_ISSUES_ACTIVE_COUNT, modPeek.size());
            modIssues.add(OpsCacheSchema.MOD_ISSUES_ENTRIES, modPeek);
            cache.add(OpsCacheSchema.MOD_ISSUES, modIssues);

            JsonArray mergedSilentFails = mergeSilentFails(cache, scan.silentFails());
            JsonObject silentFailBlock = new JsonObject();
            silentFailBlock.addProperty(OpsCacheSchema.SILENT_FAILS_SCANNED_AT, now.format(ISO));
            silentFailBlock.addProperty(OpsCacheSchema.SILENT_FAILS_NEW_COUNT, scan.silentFails().size());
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

            if (!cache.has(OpsCacheSchema.SCORECARD)) {
                cache.add(OpsCacheSchema.SCORECARD, buildScorecardBlock(rollupsPath));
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
            JsonObject logStale
    ) throws IOException {
        return applyOpsLogScanResult(new JsonOpsStore(opsCachePath, statePath), rollupsPath, scan,
                pregenHint, lagHint, logStale);
    }

    public static JsonObject applyRunningMods(OpsStore store, JsonArray mods) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            JsonObject block = new JsonObject();
            block.addProperty(OpsCacheSchema.RUNNING_MODS_SCANNED_AT, now.format(ISO));
            block.addProperty(OpsCacheSchema.RUNNING_MODS_COUNT, RunningModsCollector.topLevelCount(mods));
            block.add(OpsCacheSchema.RUNNING_MODS_MODS, mods.deepCopy());
            cache.add(OpsCacheSchema.RUNNING_MODS, block);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyRunningMods(Path opsCachePath, Path statePath, JsonArray mods) throws IOException {
        return applyRunningMods(new JsonOpsStore(opsCachePath, statePath), mods);
    }

    /**
     * Load → mutate → write as one save on the store (prevents clobber from concurrent schedulers).
     */
    public static JsonObject mutate(OpsStore store, Consumer<JsonObject> mutator) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            if (mutator != null) {
                mutator.accept(cache);
            }
            String now = ZonedDateTime.now(ZoneId.systemDefault()).format(ISO);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject mutate(Path opsCachePath, Consumer<JsonObject> mutator) throws IOException {
        if (opsCachePath == null) {
            return OpsCacheReader.empty();
        }
        return mutate(new JsonOpsStore(opsCachePath, null), mutator);
    }

    /**
     * Replace or merge continuous issue ledger rows into ops-cache.
     */
    public static JsonObject applyIssuesLive(
            OpsStore store,
            List<IssuesLiveRecord> records
    ) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            String now = ZonedDateTime.now(ZoneId.systemDefault()).format(ISO);
            IssuesLiveStore.writeAll(cache, records != null ? records : List.of(), now);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now);
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyIssuesLive(
            Path opsCachePath,
            Path statePath,
            List<IssuesLiveRecord> records
    ) throws IOException {
        return applyIssuesLive(new JsonOpsStore(opsCachePath, statePath), records);
    }

    /**
     * Evaluate peeks → merge ledger → write under one lock (avoids wiping concurrent acks).
     */
    public static JsonObject refreshIssuesLive(
            OpsStore store,
            boolean backupTrackingEnabled,
            double diskFillWarnDays,
            DetectorSettings detectors,
            double backupStaleHours,
            IssueSuppressionStore suppressions) throws IOException {
        DetectorSettings settings = detectors == null ? DetectorSettings.allOn() : detectors;
        return store.save(save -> {
            JsonObject cache = save.document();
            String now = ZonedDateTime.now(ZoneId.systemDefault()).format(ISO);
            List<IssuesLiveRecord> existing = IssuesLiveStore.readAll(cache);
            List<IssuesLiveRecord> merged = IssuesLiveEvaluators.evaluateAndMerge(
                    cache, existing, backupTrackingEnabled, now, diskFillWarnDays,
                    settings, backupStaleHours);
            merged = ConditionSuppress.applyToLedger(merged, suppressions, now);
            IssuesLiveStore.writeAll(cache, merged, now);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now);
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject refreshIssuesLive(
            Path opsCachePath,
            Path statePath,
            boolean backupTrackingEnabled,
            double diskFillWarnDays,
            DetectorSettings detectors,
            double backupStaleHours,
            IssueSuppressionStore suppressions) throws IOException {
        return refreshIssuesLive(new JsonOpsStore(opsCachePath, statePath), backupTrackingEnabled,
                diskFillWarnDays, detectors, backupStaleHours, suppressions);
    }

    public static JsonObject applyModsInventory(
            OpsStore store,
            JsonObject block
    ) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            cache.add(OpsCacheSchema.MODS_INVENTORY, block);
            touchCacheMeta(save, true);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyModsInventory(
            Path opsCachePath,
            Path statePath,
            JsonObject block
    ) throws IOException {
        return applyModsInventory(new JsonOpsStore(opsCachePath, statePath), block);
    }

    /** Merge {@code mods_deep} as one save on the store (async delta jobs). */
    public static JsonObject applyModsDeep(OpsStore store, JsonObject deep) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            cache.add(OpsCacheSchema.MODS_DEEP, deep.deepCopy());
            touchCacheMeta(save, false);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyModsDeep(Path opsCachePath, JsonObject deep) throws IOException {
        return applyModsDeep(new JsonOpsStore(opsCachePath, null), deep);
    }

    /** Merge {@code mods_light} as one save on the store (jar-change snapshot). */
    public static JsonObject applyModsLight(OpsStore store, JsonObject light) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            cache.add("mods_light", light.deepCopy());
            touchCacheMeta(save, false);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyModsLight(Path opsCachePath, JsonObject light) throws IOException {
        return applyModsLight(new JsonOpsStore(opsCachePath, null), light);
    }

    /** Persist Modrinth scan output for BAU when no legacy facts file exists. */
    public static JsonObject applyModrinthScan(
            OpsStore store,
            JsonObject optionalSnapshot
    ) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            JsonObject block = new JsonObject();
            block.addProperty("updated_at", ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            if (optionalSnapshot != null) {
                if (optionalSnapshot.has("modrinth_updates")) {
                    block.add("updates", optionalSnapshot.get("modrinth_updates").deepCopy());
                }
                if (optionalSnapshot.has("mods")) {
                    block.add("mods", optionalSnapshot.get("mods").deepCopy());
                }
                if (optionalSnapshot.has("client_only_mods_summary")) {
                    block.add("client_only_mods_summary",
                            optionalSnapshot.get("client_only_mods_summary").deepCopy());
                }
            }
            cache.add(OpsCacheSchema.MODRINTH_SCAN, block);
            touchCacheMeta(save, false);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyModrinthScan(
            Path opsCachePath,
            JsonObject optionalSnapshot
    ) throws IOException {
        return applyModrinthScan(new JsonOpsStore(opsCachePath, null), optionalSnapshot);
    }

    /** Record Support compose timestamp for Sources tab freshness. */
    public static JsonObject applySupportComposeAt(OpsStore store) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            cache.addProperty(OpsCacheSchema.LAST_SUPPORT_COMPOSE_AT,
                    ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            touchCacheMeta(save, false);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applySupportComposeAt(Path opsCachePath) throws IOException {
        return applySupportComposeAt(new JsonOpsStore(opsCachePath, null));
    }

    private static void touchCacheMeta(OpsSave save, boolean bump) throws IOException {
        JsonObject cache = save.document();
        cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
        cache.addProperty(OpsCacheSchema.UPDATED_AT, ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
        if (bump && save.sequenced()) {
            cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
        }
    }

    public static JsonObject applyDiskJump(
            OpsStore store,
            JsonObject block
    ) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            cache.add(OpsCacheSchema.DISK_JUMP, block);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyDiskJump(
            Path opsCachePath,
            Path statePath,
            JsonObject block
    ) throws IOException {
        return applyDiskJump(new JsonOpsStore(opsCachePath, statePath), block);
    }

    public static JsonObject applyDiskProjection(
            OpsStore store,
            JsonObject block
    ) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            cache.add(OpsCacheSchema.DISK_PROJECTION, block);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyDiskProjection(
            Path opsCachePath,
            Path statePath,
            JsonObject block
    ) throws IOException {
        return applyDiskProjection(new JsonOpsStore(opsCachePath, statePath), block);
    }

    /**
     * Persist world-pressure analysis, carrying forward streaks and classifier first_seen.
     */
    public static JsonObject applyWorldPressure(
            OpsStore store,
            JsonObject block
    ) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            String now = ZonedDateTime.now(ZoneId.systemDefault()).format(ISO);
            JsonObject prev = cache.has(OpsCacheSchema.WORLD_PRESSURE)
                    && cache.get(OpsCacheSchema.WORLD_PRESSURE).isJsonObject()
                    ? cache.getAsJsonObject(OpsCacheSchema.WORLD_PRESSURE) : null;

            JsonObject next = block != null ? block.deepCopy() : new JsonObject();
            if (!next.has(OpsCacheSchema.WORLD_PRESSURE_SCANNED_AT)) {
                next.addProperty(OpsCacheSchema.WORLD_PRESSURE_SCANNED_AT, now);
            }

            // Carry first_seen from previous classifiers of the same kind:dimension
            Map<String, String> prevFirstSeen = new LinkedHashMap<>();
            if (prev != null && prev.has(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS)
                    && prev.get(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS).isJsonArray()) {
                for (JsonElement el : prev.getAsJsonArray(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject c = el.getAsJsonObject();
                    String kind = c.has("kind") ? c.get("kind").getAsString() : "";
                    String dim = c.has("dimension") ? c.get("dimension").getAsString() : "";
                    if (kind.isBlank() || dim.isBlank()) {
                        continue;
                    }
                    if (c.has("first_seen") && !c.get("first_seen").isJsonNull()) {
                        prevFirstSeen.put(kind + ":" + dim, c.get("first_seen").getAsString());
                    }
                }
            }
            if (next.has(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS)
                    && next.get(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS).isJsonArray()) {
                for (JsonElement el : next.getAsJsonArray(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject c = el.getAsJsonObject();
                    String kind = c.has("kind") ? c.get("kind").getAsString() : "";
                    String dim = c.has("dimension") ? c.get("dimension").getAsString() : "";
                    String key = kind + ":" + dim;
                    String first = prevFirstSeen.getOrDefault(key, now);
                    c.addProperty("first_seen", first);
                    c.addProperty("last_seen", now);
                }
            }

            // Prefer analyzer streaks; fall back to previous if missing
            if (!next.has(OpsCacheSchema.WORLD_PRESSURE_STREAKS)
                    || !next.get(OpsCacheSchema.WORLD_PRESSURE_STREAKS).isJsonObject()) {
                if (prev != null && prev.has(OpsCacheSchema.WORLD_PRESSURE_STREAKS)
                        && prev.get(OpsCacheSchema.WORLD_PRESSURE_STREAKS).isJsonObject()) {
                    next.add(OpsCacheSchema.WORLD_PRESSURE_STREAKS,
                            prev.getAsJsonObject(OpsCacheSchema.WORLD_PRESSURE_STREAKS).deepCopy());
                } else {
                    next.add(OpsCacheSchema.WORLD_PRESSURE_STREAKS, new JsonObject());
                }
            }

            cache.add(OpsCacheSchema.WORLD_PRESSURE, next);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now);
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyWorldPressure(
            Path opsCachePath,
            Path statePath,
            JsonObject block
    ) throws IOException {
        return applyWorldPressure(new JsonOpsStore(opsCachePath, statePath), block);
    }

    /**
     * Persist soft-hang / freeze peek for Issues live.
     */
    public static JsonObject applySoftHang(OpsStore store, JsonObject softHang) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            String now = ZonedDateTime.now(ZoneId.systemDefault()).format(ISO);
            if (softHang != null) {
                cache.add(OpsCacheSchema.SOFT_HANG, softHang.deepCopy());
            } else {
                cache.remove(OpsCacheSchema.SOFT_HANG);
            }
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now);
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applySoftHang(Path opsCachePath, JsonObject softHang) throws IOException {
        return applySoftHang(new JsonOpsStore(opsCachePath, null), softHang);
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applySoftHang(Path opsCachePath, Path statePath, JsonObject softHang) throws IOException {
        return applySoftHang(new JsonOpsStore(opsCachePath, statePath), softHang);
    }

    /**
     * Prepend a weekly digest entry and cap history to {@code historyMax} (newest-first).
     */
    public static JsonObject applyWeeklyDigest(
            OpsStore store,
            JsonObject entry,
            int historyMax
    ) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            JsonObject block = cache.has(OpsCacheSchema.WEEKLY_DIGEST)
                    && cache.get(OpsCacheSchema.WEEKLY_DIGEST).isJsonObject()
                    ? cache.getAsJsonObject(OpsCacheSchema.WEEKLY_DIGEST)
                    : new JsonObject();
            JsonArray history = block.has(OpsCacheSchema.WEEKLY_DIGEST_HISTORY)
                    && block.get(OpsCacheSchema.WEEKLY_DIGEST_HISTORY).isJsonArray()
                    ? block.getAsJsonArray(OpsCacheSchema.WEEKLY_DIGEST_HISTORY)
                    : new JsonArray();
            JsonArray next = new JsonArray();
            if (entry != null) {
                next.add(entry);
            }
            for (JsonElement el : history) {
                next.add(el);
            }
            int cap = Math.max(1, historyMax);
            while (next.size() > cap) {
                next.remove(next.size() - 1);
            }
            block.add(OpsCacheSchema.WEEKLY_DIGEST_HISTORY, next);
            block.addProperty(OpsCacheSchema.UPDATED_AT, ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            cache.add(OpsCacheSchema.WEEKLY_DIGEST, block);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyWeeklyDigest(
            Path opsCachePath,
            Path statePath,
            JsonObject entry,
            int historyMax
    ) throws IOException {
        return applyWeeklyDigest(new JsonOpsStore(opsCachePath, statePath), entry, historyMax);
    }

    public static JsonObject applyBackupsLive(
            OpsStore store,
            JsonObject lastBackup,
            JsonElement backupInventory
    ) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            JsonObject block = new JsonObject();
            block.addProperty("scanned_at", now.format(ISO));
            if (lastBackup != null) {
                JsonObject lb = lastBackup.deepCopy();
                // Ensure live consumers always have age_hours
                if (!lb.has("age_hours") || lb.get("age_hours").isJsonNull()) {
                    if (lb.has("age_days") && !lb.get("age_days").isJsonNull()) {
                        lb.addProperty("age_hours",
                                Math.round(lb.get("age_days").getAsDouble() * 24.0 * 10.0) / 10.0);
                    }
                }
                block.add("last_backup", lb);
                // Mirror status for older consumers that read backups_live.status
                if (lb.has("status") && lb.get("status").isJsonPrimitive()) {
                    block.addProperty("status", lb.get("status").getAsString());
                }
            }
            if (backupInventory != null && backupInventory.isJsonArray()) {
                JsonObject previous = cache.has(OpsCacheSchema.BACKUPS_LIVE)
                        && cache.get(OpsCacheSchema.BACKUPS_LIVE).isJsonObject()
                        ? cache.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE)
                        : null;
                JsonArray inv = BackupVerifyAttacher.mergePreserving(
                        backupInventory.getAsJsonArray(), previous);
                block.add("inventory", inv);
                double totalGb = 0;
                for (JsonElement el : inv) {
                    if (el.isJsonObject() && el.getAsJsonObject().has("size_gb")
                            && !el.getAsJsonObject().get("size_gb").isJsonNull()) {
                        totalGb += el.getAsJsonObject().get("size_gb").getAsDouble();
                    }
                }
                JsonObject summary = new JsonObject();
                summary.addProperty("file_count", inv.size());
                summary.addProperty("total_gb", Math.round(totalGb * 10.0) / 10.0);
                block.add("inventory_summary", summary);
            } else if (backupInventory != null) {
                block.add("inventory_summary", backupInventory.deepCopy());
            }
            cache.add(OpsCacheSchema.BACKUPS_LIVE, block);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyBackupsLive(
            Path opsCachePath,
            Path statePath,
            JsonObject lastBackup,
            JsonElement backupInventory
    ) throws IOException {
        return applyBackupsLive(new JsonOpsStore(opsCachePath, statePath), lastBackup, backupInventory);
    }

    /** Update {@code verify} on a single inventory row by absolute path. */
    public static JsonObject applyBackupVerify(
            OpsStore store,
            String backupPath,
            JsonObject verify
    ) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            if (!cache.has(OpsCacheSchema.BACKUPS_LIVE) || !cache.get(OpsCacheSchema.BACKUPS_LIVE).isJsonObject()) {
                save.skipWrite();
                return;
            }
            JsonObject block = cache.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE).deepCopy();
            if (block.has("inventory") && block.get("inventory").isJsonArray() && verify != null) {
                String key = BackupVerifyAttacher.normalizePath(backupPath);
                for (JsonElement el : block.getAsJsonArray("inventory")) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject item = el.getAsJsonObject();
                    if (key.equals(BackupVerifyAttacher.pathKey(item))) {
                        item.add("verify", verify.deepCopy());
                    }
                }
            }
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            cache.add(OpsCacheSchema.BACKUPS_LIVE, block);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyBackupVerify(
            Path opsCachePath,
            Path statePath,
            String backupPath,
            JsonObject verify
    ) throws IOException {
        return applyBackupVerify(new JsonOpsStore(opsCachePath, statePath), backupPath, verify);
    }

    /**
     * Re-stamp crash {@code acknowledged} flags and {@code unreviewed} from StateManager.
     * Called after dashboard ack/unack so Overview scorecard stays fresh without a rescan.
     */
    public static JsonObject applyCrashAcks(OpsStore store, Path statePath) throws IOException {
        return store.save(save -> {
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
            JsonObject acks = StateManager.getAcknowledgedCrashes(statePath);
            JsonArray entries = crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES);
            List<String> entryFiles = new ArrayList<>();
            JsonObject latestUnreviewed = null;
            for (JsonElement el : entries) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject();
                String file = row.has(OpsCacheSchema.ENTRY_FILE)
                        ? row.get(OpsCacheSchema.ENTRY_FILE).getAsString() : "";
                boolean acked = CrashReviewProjection.reviewed(acks, file);
                row.addProperty("acknowledged", acked);
                if (!file.isBlank()) {
                    entryFiles.add(file);
                }
                if (!acked && !file.isBlank()) {
                    if (latestUnreviewed == null) {
                        latestUnreviewed = row;
                    }
                }
            }
            crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED,
                    CrashReviewProjection.unreviewedFiles(entryFiles, acks));
            if (latestUnreviewed != null) {
                crashes.add("latest_unreviewed", latestUnreviewed.deepCopy());
            } else {
                crashes.remove("latest_unreviewed");
            }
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
        String ledgerId = IssuesLiveStore.canonicalIssueKey(issueId);
        if (ledgerId.isBlank()) {
            return;
        }
        store.save(save -> {
            JsonObject cache = save.document();
            List<IssuesLiveRecord> existing = IssuesLiveStore.readAll(cache);
            String now = Instant.now().toString();
            List<IssuesLiveRecord> next;
            if (reviewed) {
                next = IssuesLiveStore.markReviewed(existing, ledgerId, now);
            } else {
                next = new ArrayList<>();
                String nk = ledgerId.trim().toUpperCase(java.util.Locale.ROOT);
                boolean found = false;
                for (IssuesLiveRecord r : existing) {
                    if (r.normalizedKey().equals(nk) || r.id().equalsIgnoreCase(ledgerId)) {
                        found = true;
                        next.add(r.toBuilder()
                                .status(IssuesLiveSchema.STATUS_OPEN)
                                .lastSeen(now)
                                .build());
                    } else {
                        next.add(r);
                    }
                }
                if (!found) {
                    next.add(IssuesLiveRecord.builder()
                            .id(ledgerId)
                            .key(ledgerId)
                            .status(IssuesLiveSchema.STATUS_OPEN)
                            .firstSeen(now)
                            .lastSeen(now)
                            .build());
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

    public static JsonObject applyBackupExternal(
            OpsStore store,
            JsonObject backupExternal
    ) throws IOException {
        return store.save(save -> {
            JsonObject cache = save.document();
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            if (backupExternal != null) {
                cache.add(OpsCacheSchema.BACKUP_EXTERNAL, backupExternal.deepCopy());
            }
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyBackupExternal(
            Path opsCachePath,
            Path statePath,
            JsonObject backupExternal
    ) throws IOException {
        return applyBackupExternal(new JsonOpsStore(opsCachePath, statePath), backupExternal);
    }

    /**
     * Rebuild and persist {@code incident_stories} from the current ops-cache contents.
     */
    public static JsonObject applyIncidentStories(
            OpsStore store,
            IncidentStoryBuilder.Settings settings,
            JsonArray factsEvents
    ) throws IOException {
        return store.save(save -> {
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

    private static int countNewModErrors(JsonArray incoming) {
        if (incoming == null) {
            return 0;
        }
        int n = 0;
        for (JsonElement el : incoming) {
            if (el.isJsonObject() && el.getAsJsonObject().has("total")) {
                n += el.getAsJsonObject().get("total").getAsInt();
            } else if (el.isJsonObject()) {
                n++;
            }
        }
        return n;
    }

    private static JsonArray mergeModLogErrors(JsonObject cache, JsonArray incoming) {
        Map<String, JsonObject> merged = new LinkedHashMap<>();
        long cutoff = Instant.now().getEpochSecond()
                - (long) OpsCacheSchema.MOD_ERROR_RETENTION_DAYS * 86400L;

        if (cache.has(OpsCacheSchema.MOD_LOG_ERRORS)) {
            JsonObject block = cache.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS);
            if (block.has(OpsCacheSchema.MOD_LOG_ENTRIES)) {
                for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.MOD_LOG_ENTRIES)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject row = el.getAsJsonObject();
                    String key = modErrorKey(row);
                    if (row.has("last_seen_epoch") && row.get("last_seen_epoch").getAsLong() < cutoff) {
                        continue;
                    }
                    merged.put(key, row.deepCopy());
                }
            }
        }

        long nowEpoch = Instant.now().getEpochSecond();
        if (incoming != null) {
            for (JsonElement el : incoming) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject().deepCopy();
                row.addProperty("last_seen_epoch", nowEpoch);
                String key = modErrorKey(row);
                if (merged.containsKey(key)) {
                    JsonObject existing = merged.get(key);
                    int total = (existing.has("total") ? existing.get("total").getAsInt() : 0)
                            + (row.has("total") ? row.get("total").getAsInt() : 1);
                    existing.addProperty("total", total);
                    if (row.has("sample_line")) {
                        existing.addProperty("sample_line", row.get("sample_line").getAsString());
                    }
                } else {
                    if (!row.has("total")) {
                        row.addProperty("total", 1);
                    }
                    merged.put(key, row);
                }
            }
        }

        JsonArray arr = new JsonArray();
        merged.values().stream()
                .sorted((a, b) -> Integer.compare(
                        b.has("total") ? b.get("total").getAsInt() : 0,
                        a.has("total") ? a.get("total").getAsInt() : 0))
                .forEach(arr::add);
        return arr;
    }

    private static String modErrorKey(JsonObject row) {
        String modId = row.has("mod_id") ? row.get("mod_id").getAsString() : "unknown";
        String cat = row.has("top_category") ? row.get("top_category").getAsString()
                : (row.has("by_category") ? firstCategory(row) : "logger_error");
        return modId + "|" + cat;
    }

    private static JsonArray mergeSilentFails(JsonObject cache, List<JsonObject> incoming) {
        Map<String, JsonObject> merged = new LinkedHashMap<>();
        long cutoff = Instant.now().getEpochSecond()
                - (long) OpsCacheSchema.SILENT_FAIL_RETENTION_DAYS * 86400L;
        String nowIso = ZonedDateTime.now(ZoneId.systemDefault()).format(ISO);
        long nowEpoch = Instant.now().getEpochSecond();

        if (cache.has(OpsCacheSchema.SILENT_FAILS)
                && cache.get(OpsCacheSchema.SILENT_FAILS).isJsonObject()) {
            JsonObject block = cache.getAsJsonObject(OpsCacheSchema.SILENT_FAILS);
            if (block.has(OpsCacheSchema.SILENT_FAILS_ENTRIES)
                    && block.get(OpsCacheSchema.SILENT_FAILS_ENTRIES).isJsonArray()) {
                for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.SILENT_FAILS_ENTRIES)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject row = el.getAsJsonObject();
                    if (row.has("last_seen_epoch") && row.get("last_seen_epoch").getAsLong() < cutoff) {
                        continue;
                    }
                    String key = silentFailKey(row);
                    JsonObject copy = row.deepCopy();
                    if (!copy.has("key") || copy.get("key").getAsString().isBlank()) {
                        copy.addProperty("key", key);
                    }
                    merged.put(key, copy);
                }
            }
        }

        if (incoming != null) {
            for (JsonObject in : incoming) {
                if (in == null) {
                    continue;
                }
                JsonObject row = in.deepCopy();
                String key = silentFailKey(row);
                row.addProperty("key", key);
                row.addProperty("last_seen", nowIso);
                row.addProperty("last_seen_epoch", nowEpoch);
                if (merged.containsKey(key)) {
                    JsonObject existing = merged.get(key);
                    if (existing.has("first_seen")) {
                        row.addProperty("first_seen", existing.get("first_seen").getAsString());
                    }
                    if (existing.has("first_seen_epoch")) {
                        row.addProperty("first_seen_epoch", existing.get("first_seen_epoch").getAsLong());
                    }
                } else {
                    row.addProperty("first_seen", nowIso);
                    row.addProperty("first_seen_epoch", nowEpoch);
                }
                merged.put(key, row);
            }
        }

        JsonArray arr = new JsonArray();
        merged.values().stream()
                .sorted((a, b) -> Long.compare(
                        b.has("last_seen_epoch") ? b.get("last_seen_epoch").getAsLong() : 0L,
                        a.has("last_seen_epoch") ? a.get("last_seen_epoch").getAsLong() : 0L))
                .limit(100)
                .forEach(arr::add);
        return arr;
    }

    private static String silentFailKey(JsonObject row) {
        if (row.has("key") && !row.get("key").isJsonNull()) {
            String existing = row.get("key").getAsString();
            if (existing != null && !existing.isBlank()) {
                return existing;
            }
        }
        String kind = row.has("kind") && !row.get("kind").isJsonNull()
                ? row.get("kind").getAsString() : "unknown";
        String path = row.has("path") && !row.get("path").isJsonNull()
                ? row.get("path").getAsString() : "";
        if (path != null && !path.isBlank()) {
            String line = "";
            if (row.has("line") && !row.get("line").isJsonNull()) {
                try {
                    line = String.valueOf(row.get("line").getAsInt());
                } catch (Exception ignored) {
                    line = "";
                }
            }
            return kind + "|" + path + (line.isBlank() ? "" : ":" + line);
        }
        String sample = row.has("sample_line") && !row.get("sample_line").isJsonNull()
                ? row.get("sample_line").getAsString() : "";
        return kind + "|" + Integer.toHexString(sample != null ? sample.hashCode() : 0);
    }

    private static String firstCategory(JsonObject row) {
        if (!row.has("by_category") || !row.get("by_category").isJsonObject()) {
            return "logger_error";
        }
        JsonObject cats = row.getAsJsonObject("by_category");
        String best = "logger_error";
        int bestN = 0;
        for (String k : cats.keySet()) {
            int n = cats.get(k).getAsInt();
            if (n > bestN) {
                bestN = n;
                best = k;
            }
        }
        return best;
    }

    private static JsonObject buildRightNowBlock(
            JsonObject cache,
            OpsLogTailScanner.ScanResult scan,
            JsonObject pregenHint,
            JsonObject lagHint,
            ZonedDateTime now
    ) {
        JsonObject block = new JsonObject();
        block.addProperty(OpsCacheSchema.RIGHT_NOW_UPDATED_AT, now.format(ISO));
        JsonArray signals = new JsonArray();

        if (pregenHint != null) {
            if (pregenHint.has("chunky_active") && pregenHint.get("chunky_active").getAsBoolean()) {
                signals.add(signal("chunky_pregen", "Chunky pregen active",
                        "info", pregenHint.has("chunky_detail") ? pregenHint.get("chunky_detail").getAsString() : null, "overview"));
            }
            if (pregenHint.has("dh_active") && pregenHint.get("dh_active").getAsBoolean()) {
                signals.add(signal("dh_pregen", "DH pregen active",
                        "info", pregenHint.has("dh_detail") ? pregenHint.get("dh_detail").getAsString() : null, "overview"));
            }
        }

        for (JsonObject kube : scan.kubejsFailures()) {
            signals.add(signal("kubejs", "KubeJS script error",
                    "warning", kube.has("sample_line") ? kube.get("sample_line").getAsString() : null, "mods"));
        }

        int modCount = 0;
        if (cache.has(OpsCacheSchema.MOD_ISSUES)) {
            JsonObject mi = cache.getAsJsonObject(OpsCacheSchema.MOD_ISSUES);
            if (mi.has(OpsCacheSchema.MOD_ISSUES_ACTIVE_COUNT)) {
                modCount = mi.get(OpsCacheSchema.MOD_ISSUES_ACTIVE_COUNT).getAsInt();
            }
        }
        if (modCount == 0 && scan.modLogErrors() != null) {
            for (JsonElement el : scan.modLogErrors()) {
                if (el.isJsonObject() && !"client_noise".equals(el.getAsJsonObject().get("mod_id").getAsString())) {
                    modCount++;
                }
            }
        }
        if (modCount > 0) {
            signals.add(signal("mod_errors", modCount + " mod log error" + (modCount == 1 ? "" : "s"),
                    "warning", null, "mods"));
        }

        int lagActive = 0;
        if (cache.has(OpsCacheSchema.LAG_ISSUES)) {
            JsonObject li = cache.getAsJsonObject(OpsCacheSchema.LAG_ISSUES);
            if (li.has(OpsCacheSchema.LAG_ISSUES_ACTIVE_COUNT)) {
                lagActive = li.get(OpsCacheSchema.LAG_ISSUES_ACTIVE_COUNT).getAsInt();
            }
        }
        if (lagActive > 0) {
            signals.add(signal("lag", lagActive + " active lag incident" + (lagActive == 1 ? "" : "s"),
                    "warning", null, "issues"));
        }

        for (JsonObject job : scan.backgroundJobs()) {
            String type = job.has("type") ? job.get("type").getAsString() : "job";
            String detail = job.has("detail") ? job.get("detail").getAsString() : "";
            switch (type) {
                case "backup_job" -> signals.add(signal("backup_job", "Backup in progress",
                        "warning", detail.isEmpty() ? null : detail, "backups"));
                case "restart_scheduled" -> signals.add(signal("restart_scheduled", "Restart scheduled",
                        "warning", detail.isEmpty() ? null : detail, "activity"));
                case "chunky_pregen", "dh_pregen" -> { /* covered by pregen hint when live */ }
                default -> signals.add(signal(type, type.replace('_', ' '), "info",
                        detail.isEmpty() ? null : detail, "overview"));
            }
        }

        if (cache.has(OpsCacheSchema.LOG_STALE)) {
            JsonObject ls = cache.getAsJsonObject(OpsCacheSchema.LOG_STALE);
            if (ls.has("active") && ls.get("active").getAsBoolean()) {
                String detail = ls.has("gap_minutes")
                        ? String.format("%.0f min since last log write", ls.get("gap_minutes").getAsDouble())
                        : null;
                signals.add(signal("log_stale", "Log output stale", "warning", detail, "issues"));
            }
        }

        block.add(OpsCacheSchema.RIGHT_NOW_SIGNALS, signals);
        return block;
    }

    private static JsonObject signal(String type, String label, String severity, String detail, String tab) {
        JsonObject s = new JsonObject();
        s.addProperty("type", type);
        s.addProperty("label", label);
        s.addProperty("severity", severity);
        if (detail != null) {
            s.addProperty("detail", detail);
        }
        if (tab != null) {
            s.addProperty("tab", tab);
        }
        return s;
    }

    public static JsonObject applyLagIncident(
            OpsStore store,
            JsonObject incident,
            JsonObject lagIssueEntry,
            JsonObject lagIncidentEvent
    ) throws IOException {
        return store.save(save -> {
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
            activity.addProperty(OpsCacheSchema.ACTIVITY_SCANNED_AT, now.format(ISO));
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
                    ep.has("narrative") ? ep.get("narrative").getAsString() : "Sticky lag after players left");
            ev.addProperty(OpsCacheSchema.EVENT_SOURCE, OpsCacheSchema.SOURCE_SCAN);
            incoming.add(ev);
        }
        if (incoming.isEmpty()) {
            return store.readDocument();
        }
        return store.save(save -> {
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
            activity.addProperty(OpsCacheSchema.ACTIVITY_SCANNED_AT, now.format(ISO));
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
        return store.save(save -> {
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

    public static JsonObject reconcileFromFacts(
            OpsStore store,
            Path statePath,
            Path rollupsPath,
            JsonObject facts,
            int lookbackHours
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
        List<String> entryFiles = new ArrayList<>();
        JsonObject latestUnreviewed = null;
        for (JsonElement el : entriesArr) {
            JsonObject row = el.getAsJsonObject();
            String file = row.get(OpsCacheSchema.ENTRY_FILE).getAsString();
            boolean acked = CrashReviewProjection.reviewed(acks, file);
            row.addProperty("acknowledged", acked);
            entryFiles.add(file);
            if (!acked) {
                if (latestUnreviewed == null) {
                    latestUnreviewed = row;
                }
            }
        }
        int unreviewed = CrashReviewProjection.unreviewedFiles(entryFiles, acks);

        final JsonObject latestUnreviewedFinal = latestUnreviewed;
        return store.save(save -> {
            JsonObject cache = save.document();
            int seq = save.bumpSeq();
            StateManager.updateCrashMtimeIndex(statePath, scan.updatedIndex());

            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            cache.addProperty(OpsCacheSchema.REPORT_RECONCILE_AT, now.format(ISO));
            cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, seq);

            JsonObject crashes = new JsonObject();
            crashes.addProperty(OpsCacheSchema.CRASHES_SCANNED_AT, now.format(ISO));
            crashes.addProperty(OpsCacheSchema.CRASHES_COUNT, entriesArr.size());
            crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, unreviewed);
            if (!entriesArr.isEmpty()) {
                crashes.add(OpsCacheSchema.CRASHES_LATEST, entriesArr.get(0).deepCopy());
            }
            if (latestUnreviewedFinal != null) {
                crashes.add("latest_unreviewed", latestUnreviewedFinal.deepCopy());
            }
            crashes.add(OpsCacheSchema.CRASHES_ENTRIES, entriesArr);
            cache.add(OpsCacheSchema.CRASHES, crashes);
            cache.add(OpsCacheSchema.SCORECARD, buildScorecardBlock(rollupsPath));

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
                activity.addProperty(OpsCacheSchema.ACTIVITY_SCANNED_AT, now.format(ISO));
                activity.add(OpsCacheSchema.ACTIVITY_EVENTS, mergedEvents);
                cache.add(OpsCacheSchema.ACTIVITY, activity);
            }

            reconcileLagIssues(Path.of(serverDir), (long) cutoff, cache, now);
            reconcileModLogErrorsFromFacts(facts, cache, now);
            enrichIssuesLiveFromFacts(facts, cache, now);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject reconcileFromFacts(
            Path opsCachePath,
            Path statePath,
            Path rollupsPath,
            JsonObject facts,
            int lookbackHours
    ) throws IOException {
        return reconcileFromFacts(new JsonOpsStore(opsCachePath, statePath), statePath, rollupsPath, facts,
                lookbackHours);
    }

    /** Merge facts.issues into continuous ledger without wiping opens or resetting reviewed. */
    static void enrichIssuesLiveFromFacts(JsonObject facts, JsonObject cache, ZonedDateTime now) {
        if (facts == null || !facts.has("issues") || !facts.get("issues").isJsonArray()) {
            return;
        }
        List<IssuesLiveRecord> existing = IssuesLiveStore.readAll(cache);
        String nowIso = now.format(ISO);
        for (JsonElement el : facts.getAsJsonArray("issues")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject issue = el.getAsJsonObject();
            String id = issue.has("id") ? issue.get("id").getAsString() : null;
            if (id == null || id.isBlank()) {
                continue;
            }
            IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                    .id(id)
                    .key(id)
                    .severity(issue.has("severity") ? issue.get("severity").getAsString() : "warning")
                    .message(issue.has("message") ? issue.get("message").getAsString() : "")
                    .source(IssuesLiveSchema.SOURCE_CATCHUP)
                    .addEvidenceRef("facts:issues");
            if (issue.has("fix_steps") && issue.get("fix_steps").isJsonArray()) {
                for (JsonElement step : issue.getAsJsonArray("fix_steps")) {
                    if (step.isJsonPrimitive()) {
                        b.addFixStep(step.getAsString());
                    }
                }
            }
            existing = IssuesLiveStore.enrich(existing, b.build(), nowIso);
        }
        IssuesLiveStore.writeAll(cache, existing, nowIso);
    }

    private static void reconcileModLogErrorsFromFacts(JsonObject facts, JsonObject cache, ZonedDateTime now) {
        if (!facts.has("optional") || !facts.getAsJsonObject("optional").has("mod_log_errors")) {
            return;
        }
        JsonArray reportErrors = facts.getAsJsonObject("optional").getAsJsonArray("mod_log_errors");
        JsonArray merged = mergeModLogErrors(cache, reportErrors);
        for (JsonElement el : merged) {
            if (el.isJsonObject()) {
                el.getAsJsonObject().addProperty(OpsCacheSchema.ENTRY_SOURCE, OpsCacheSchema.SOURCE_REPORT);
            }
        }
        JsonArray modPeek = ModIssuePeekBuilder.buildPeekEntries(merged);

        JsonObject modBlock = new JsonObject();
        modBlock.addProperty(OpsCacheSchema.MOD_LOG_SCANNED_AT, now.format(ISO));
        modBlock.addProperty(OpsCacheSchema.MOD_LOG_NEW_COUNT, 0);
        modBlock.add(OpsCacheSchema.MOD_LOG_ENTRIES, merged);
        cache.add(OpsCacheSchema.MOD_LOG_ERRORS, modBlock);

        JsonObject modIssues = new JsonObject();
        modIssues.addProperty(OpsCacheSchema.MOD_ISSUES_UPDATED_AT, now.format(ISO));
        modIssues.addProperty(OpsCacheSchema.MOD_ISSUES_ACTIVE_COUNT, modPeek.size());
        modIssues.add(OpsCacheSchema.MOD_ISSUES_ENTRIES, modPeek);
        cache.add(OpsCacheSchema.MOD_ISSUES, modIssues);
    }

    static void reconcileLagIssues(Path serverDir, long cutoffEpoch, JsonObject cache, ZonedDateTime now)
            throws IOException {
        Path incidentsDir = WatchtowerFiles.incidentsDir(serverDir);
        List<JsonObject> summaries = IncidentReader.listSummaries(incidentsDir, 100);

        Map<String, JsonObject> merged = new LinkedHashMap<>();
        if (cache.has(OpsCacheSchema.LAG_ISSUES)) {
            JsonObject existing = cache.getAsJsonObject(OpsCacheSchema.LAG_ISSUES);
            if (existing.has(OpsCacheSchema.LAG_ISSUES_ENTRIES)) {
                for (JsonElement el : existing.getAsJsonArray(OpsCacheSchema.LAG_ISSUES_ENTRIES)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject entry = el.getAsJsonObject();
                    if (entryEpoch(entry) < cutoffEpoch) {
                        continue;
                    }
                    String key = lagIssueKey(entry);
                    if (key != null) {
                        merged.put(key, entry.deepCopy());
                    }
                }
            }
        }

        List<JsonObject> incidentEvents = new ArrayList<>();
        for (JsonObject summary : summaries) {
            if (!summary.has("id")) {
                continue;
            }
            String id = summary.get("id").getAsString();
            Instant pinned = summary.has("pinned_at")
                    ? dev.mcstatus.watchtower.core.util.TimeParse.parseTime(summary.get("pinned_at").getAsString())
                    : null;
            if (pinned != null && pinned.getEpochSecond() < cutoffEpoch) {
                continue;
            }
            JsonObject full = IncidentReader.loadById(incidentsDir, id);
            if (full == null) {
                continue;
            }
            JsonObject rebuilt = LagIssueBuilder.buildPeekEntry(full);
            JsonObject previous = merged.get(id);
            if (previous != null) {
                // The entry is rebuilt from the incident file. Its resolution state is not in that file.
                if (previous.has("resolved")) {
                    rebuilt.add("resolved", previous.get("resolved"));
                }
                if (previous.has("resolved_at_epoch")) {
                    rebuilt.add("resolved_at_epoch", previous.get("resolved_at_epoch"));
                }
            }
            merged.put(id, rebuilt);
            if (pinned != null) {
                JsonObject ev = ActivityLedgerScanner.lagIncidentEvent(id, pinned);
                ev.addProperty(OpsCacheSchema.EVENT_SOURCE, OpsCacheSchema.SOURCE_REPORT);
                incidentEvents.add(ev);
            }
        }

        List<JsonObject> sorted = new ArrayList<>(merged.values());
        sorted.sort((a, b) -> Long.compare(entryEpoch(b), entryEpoch(a)));
        JsonArray entriesArr = new JsonArray();
        sorted.stream().limit(50).forEach(entriesArr::add);

        int active = 0;
        for (JsonElement el : entriesArr) {
            JsonObject row = el.getAsJsonObject();
            if (!row.has("resolved") || !row.get("resolved").getAsBoolean()) {
                active++;
            }
        }

        JsonObject lagIssues = new JsonObject();
        lagIssues.addProperty(OpsCacheSchema.LAG_ISSUES_UPDATED_AT, now.format(ISO));
        lagIssues.addProperty(OpsCacheSchema.LAG_ISSUES_ACTIVE_COUNT, active);
        lagIssues.add(OpsCacheSchema.LAG_ISSUES_ENTRIES, entriesArr);
        cache.add(OpsCacheSchema.LAG_ISSUES, lagIssues);

        if (!incidentEvents.isEmpty()) {
            JsonArray mergedEvents = mergeActivityEvents(cache, incidentEvents, false);
            JsonObject activity = cache.has(OpsCacheSchema.ACTIVITY)
                    ? cache.getAsJsonObject(OpsCacheSchema.ACTIVITY).deepCopy()
                    : new JsonObject();
            activity.addProperty(OpsCacheSchema.ACTIVITY_SCANNED_AT, now.format(ISO));
            activity.add(OpsCacheSchema.ACTIVITY_EVENTS, mergedEvents);
            cache.add(OpsCacheSchema.ACTIVITY, activity);
        }
    }

    private static String lagIssueKey(JsonObject entry) {
        if (entry.has("incident_id")) {
            return entry.get("incident_id").getAsString();
        }
        if (entry.has("id")) {
            return entry.get("id").getAsString();
        }
        return null;
    }

    private static long entryEpoch(JsonObject entry) {
        if (!entry.has("time")) {
            return 0;
        }
        Instant t = dev.mcstatus.watchtower.core.util.TimeParse.parseTime(entry.get("time").getAsString());
        return t != null ? t.getEpochSecond() : 0;
    }

    private static JsonArray mergeActivityEvents(JsonObject cache, List<JsonObject> incoming, boolean replaceWithReport) {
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

    private static String activityKey(JsonObject ev) {
        String time = ev.has(OpsCacheSchema.EVENT_TIME) ? ev.get(OpsCacheSchema.EVENT_TIME).getAsString() : "";
        String type = ev.has(OpsCacheSchema.EVENT_TYPE) ? ev.get(OpsCacheSchema.EVENT_TYPE).getAsString() : "";
        String detail = ev.has(OpsCacheSchema.EVENT_DETAIL) ? ev.get(OpsCacheSchema.EVENT_DETAIL).getAsString() : "";
        return time + "|" + type + "|" + detail;
    }

    private static long eventEpoch(JsonObject ev) {
        if (!ev.has(OpsCacheSchema.EVENT_TIME)) {
            return 0;
        }
        Instant t = dev.mcstatus.watchtower.core.util.TimeParse.parseTime(ev.get(OpsCacheSchema.EVENT_TIME).getAsString());
        return t != null ? t.getEpochSecond() : 0;
    }

    private static JsonObject buildCrashesBlock(CrashMtimeScanner.ScanResult scan, String source) {
        return buildCrashesBlock(scan, source, null);
    }

    private static JsonObject buildCrashesBlock(
            CrashMtimeScanner.ScanResult scan, String source, JsonObject priorCache) {
        Map<String, JsonObject> priorByFile = new HashMap<>();
        if (priorCache != null
                && priorCache.has(OpsCacheSchema.CRASHES)
                && priorCache.get(OpsCacheSchema.CRASHES).isJsonObject()) {
            JsonObject prior = priorCache.getAsJsonObject(OpsCacheSchema.CRASHES);
            if (prior.has(OpsCacheSchema.CRASHES_ENTRIES)
                    && prior.get(OpsCacheSchema.CRASHES_ENTRIES).isJsonArray()) {
                for (JsonElement el : prior.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject row = el.getAsJsonObject();
                    if (row.has(OpsCacheSchema.ENTRY_FILE)) {
                        priorByFile.put(bareFile(row.get(OpsCacheSchema.ENTRY_FILE).getAsString()), row);
                    }
                }
            }
        }

        JsonObject crashes = new JsonObject();
        ZonedDateTime scanned = scan.scannedAt().atZone(ZoneId.systemDefault());
        crashes.addProperty(OpsCacheSchema.CRASHES_SCANNED_AT, scanned.format(ISO));
        crashes.addProperty(OpsCacheSchema.CRASHES_COUNT, scan.entries().size());
        crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, scan.unreviewed());

        JsonArray entries = new JsonArray();
        for (CrashMtimeScanner.CrashEntry entry : scan.entries()) {
            JsonObject row = entryToJson(entry, source);
            JsonObject prior = priorByFile.get(bareFile(entry.file()));
            if (prior != null) {
                for (String key : List.of(
                        OpsCacheSchema.ENTRY_DISPLAY_LABEL,
                        "failure_kind", "primary_mod_id", "stall_mod_id", "exception",
                        "summary", "plain_english", "category", "suspect_mod_id",
                        "likely_cause", "confidence", "manual_review", "fix_hints", "fingerprint")) {
                    boolean blank = !row.has(key) || row.get(key).isJsonNull()
                            || (row.get(key).isJsonPrimitive() && row.get(key).getAsString().isBlank());
                    if (key.equals("fix_hints")) {
                        blank = !row.has(key) || row.get(key).isJsonNull()
                                || (row.get(key).isJsonArray() && row.getAsJsonArray(key).size() == 0);
                    }
                    // "unknown" is a weak classify result — keep a stronger prior label when present.
                    if (key.equals("failure_kind") && !blank
                            && "unknown".equalsIgnoreCase(row.get(key).getAsString())
                            && prior.has(key) && !prior.get(key).isJsonNull()
                            && !"unknown".equalsIgnoreCase(prior.get(key).getAsString())) {
                        blank = true;
                    }
                    if (blank && prior.has(key) && !prior.get(key).isJsonNull()) {
                        row.add(key, prior.get(key));
                    }
                }
            }
            entries.add(row);
        }
        crashes.add(OpsCacheSchema.CRASHES_ENTRIES, entries);
        if (!entries.isEmpty()) {
            crashes.add(OpsCacheSchema.CRASHES_LATEST, entries.get(0).deepCopy());
        }
        return crashes;
    }

    private static JsonObject entryToJson(CrashMtimeScanner.CrashEntry entry, String source) {
        JsonObject row = new JsonObject();
        row.addProperty(OpsCacheSchema.ENTRY_FILE, entry.file());
        row.addProperty(OpsCacheSchema.ENTRY_MTIME, entry.mtime());
        row.addProperty(OpsCacheSchema.ENTRY_SIZE, entry.size());
        row.addProperty(OpsCacheSchema.ENTRY_SOURCE, source);
        if (entry.fingerprint() != null && !entry.fingerprint().isBlank()) {
            row.addProperty("fingerprint", entry.fingerprint());
        }
        if (entry.displayLabel() != null && !entry.displayLabel().isBlank()) {
            row.addProperty(OpsCacheSchema.ENTRY_DISPLAY_LABEL, entry.displayLabel());
        }
        if (entry.failureKind() != null && !entry.failureKind().isBlank()) {
            row.addProperty("failure_kind", entry.failureKind());
        }
        if (entry.primaryModId() != null && !entry.primaryModId().isBlank()) {
            row.addProperty("primary_mod_id", entry.primaryModId());
        }
        if (entry.stallModId() != null && !entry.stallModId().isBlank()) {
            row.addProperty("stall_mod_id", entry.stallModId());
        }
        if (entry.exception() != null && !entry.exception().isBlank()) {
            row.addProperty("exception", entry.exception());
        }
        if (entry.plainEnglish() != null && !entry.plainEnglish().isBlank()) {
            row.addProperty("plain_english", entry.plainEnglish());
        }
        if (entry.likelyCause() != null && !entry.likelyCause().isBlank()) {
            row.addProperty("likely_cause", entry.likelyCause());
        }
        if (entry.confidence() != null && !entry.confidence().isBlank()) {
            row.addProperty("confidence", entry.confidence());
        }
        if (entry.manualReview() != null) {
            row.addProperty("manual_review", entry.manualReview());
        }
        if (entry.fixHints() != null && entry.fixHints().size() > 0) {
            row.add("fix_hints", entry.fixHints().deepCopy());
        }
        return row;
    }

    private static JsonObject buildScorecardBlock(Path rollupsPath) {
        JsonObject scorecard = new JsonObject();
        JsonObject s24 = MetricsStores.rollupsAt(rollupsPath).rollupSummary(24);
        JsonObject s7d = MetricsStores.rollupsAt(rollupsPath).rollupSummary(24 * 7);
        if (s24.has("low_tps_minutes")) {
            scorecard.addProperty("low_tps_minutes_24h", s24.get("low_tps_minutes").getAsInt());
        }
        if (s7d.has("low_tps_minutes")) {
            scorecard.addProperty("low_tps_minutes_7d", s7d.get("low_tps_minutes").getAsInt());
        }
        if (s24.has("mspt_p95")) {
            scorecard.addProperty("mspt_p95_24h", s24.get("mspt_p95").getAsDouble());
        }
        if (s24.has("mspt_jitter_max_24h")) {
            scorecard.addProperty("mspt_jitter_max_24h", s24.get("mspt_jitter_max_24h").getAsDouble());
        }
        return scorecard;
    }

    private static void copyIfPresent(JsonObject from, JsonObject to, String key) {
        if (from.has(key) && !from.get(key).isJsonNull()) {
            to.add(key, from.get(key));
        }
    }

    private static String bareFile(String file) {
        if (file.startsWith("crash-reports/")) {
            return file.substring("crash-reports/".length());
        }
        return file;
    }

    public static void writeAtomic(Path opsCachePath, JsonObject cache) throws IOException {
        if (opsCachePath == null) {
            return;
        }
        synchronized (WatchtowerPathLocks.lockFor(opsCachePath)) {
            writeAtomicUnlocked(opsCachePath, cache);
        }
    }

    static void writeAtomicUnlocked(Path opsCachePath, JsonObject cache) throws IOException {
        JsonOpsStore.writeUnlocked(opsCachePath, cache);
    }
}
