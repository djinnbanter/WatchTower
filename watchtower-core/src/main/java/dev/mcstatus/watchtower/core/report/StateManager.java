package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.BackupTestRestore;
import dev.mcstatus.watchtower.core.analyze.ModRestartNudge;
import dev.mcstatus.watchtower.core.collect.ModChangeDetector;
import dev.mcstatus.watchtower.core.util.TimeParse;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * Persists incremental report state (ported from mc-status-report.sh post-run Python block).
 */
public final class StateManager {

    private static final int MAX_SAMPLES = 288;
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private StateManager() {
    }

    public static void updateAfterReport(Path statePath, String windowStart, JsonObject facts, int lookbackHours)
            throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        double cutoff = now.toEpochSecond() - (long) lookbackHours * 3600L;

        JsonObject state = loadState(statePath);
        JsonObject preservedAcks = state.has("acknowledged_crashes")
                ? state.getAsJsonObject("acknowledged_crashes").deepCopy()
                : null;
        JsonObject preservedIssueAcks = state.has("acknowledged_issues")
                ? state.getAsJsonObject("acknowledged_issues").deepCopy()
                : null;
        JsonObject preservedInboxDismissals = state.has("inbox_dismissals")
                ? state.getAsJsonObject("inbox_dismissals").deepCopy()
                : null;
        JsonObject preservedAckedGroups = state.has("acknowledged_groups")
                ? state.getAsJsonObject("acknowledged_groups").deepCopy()
                : null;
        JsonObject preservedClientIgnores = state.has("ignored_client_mods")
                ? state.getAsJsonObject("ignored_client_mods").deepCopy()
                : null;
        JsonArray preservedSuppressions = state.has("suppressed_issues")
                && state.get("suppressed_issues").isJsonArray()
                ? state.getAsJsonArray("suppressed_issues").deepCopy()
                : null;
        JsonObject preservedCrashIndex = state.has("crash_mtime_index")
                ? state.getAsJsonObject("crash_mtime_index").deepCopy()
                : null;
        JsonObject preservedCrashFp = state.has("crash_fp_index")
                ? state.getAsJsonObject("crash_fp_index").deepCopy()
                : null;
        int preservedOpsSeq = state.has("ops_cache_seq") ? state.get("ops_cache_seq").getAsInt() : 0;
        JsonArray preservedModsSnapshot = state.has("last_mods_snapshot")
                ? state.getAsJsonArray("last_mods_snapshot").deepCopy() : null;
        JsonObject preservedDiskBaseline = state.has("disk_baseline")
                ? state.getAsJsonObject("disk_baseline").deepCopy() : null;
        JsonObject preservedPerfBaseline = state.has("perf_baseline")
                ? state.getAsJsonObject("perf_baseline").deepCopy() : null;
        JsonObject system = facts.getAsJsonObject("system");
        JsonObject minecraft = facts.has("minecraft") ? facts.getAsJsonObject("minecraft") : new JsonObject();
        JsonObject optional = facts.has("optional") ? facts.getAsJsonObject("optional") : new JsonObject();

        Double hostPct = jsonDouble(system, "host_cpu_pct_now");
        Double javaPct = jsonDouble(system, "java_cpu_pct_avg");

        JsonArray samples = state.has("cpu_samples") ? state.getAsJsonArray("cpu_samples") : new JsonArray();
        if (hostPct != null) {
            JsonObject entry = new JsonObject();
            entry.addProperty("time", now.format(ISO));
            entry.addProperty("host_pct", hostPct);
            if (javaPct != null) {
                entry.addProperty("java_pct", javaPct);
            }
            samples.add(entry);
        }
        state.add("cpu_samples", pruneSamples(samples, cutoff));

        JsonArray tpsSamples = state.has("tps_samples") ? state.getAsJsonArray("tps_samples") : new JsonArray();
        JsonObject tpsData = minecraft.has("tps") ? minecraft.getAsJsonObject("tps") : null;
        if (tpsData != null && tpsData.has("overworld")) {
            JsonObject ow = tpsData.getAsJsonObject("overworld");
            if (ow.has("mspt")) {
                JsonObject entry = new JsonObject();
                entry.addProperty("time", now.format(ISO));
                entry.addProperty("mspt", ow.get("mspt").getAsDouble());
                entry.addProperty("source", tpsData.has("source") ? tpsData.get("source").getAsString() : "unknown");
                tpsSamples.add(entry);
            }
        }
        state.add("tps_samples", pruneSamples(tpsSamples, cutoff));

        JsonArray worldHistory = state.has("world_size_history")
                ? state.getAsJsonArray("world_size_history")
                : new JsonArray();
        JsonObject storage = optional.has("storage") ? optional.getAsJsonObject("storage") : null;
        Long wb = storage != null && storage.has("world_bytes") ? storage.get("world_bytes").getAsLong() : null;
        if (wb != null) {
            JsonObject wh = new JsonObject();
            wh.addProperty("ts", now.toEpochSecond());
            wh.addProperty("world_bytes", wb);
            worldHistory.add(wh);
        }
        state.add("world_size_history", pruneWorldHistory(worldHistory, cutoff));
        if (wb != null) {
            state.addProperty("world_size_bytes", wb);
        }

        if (optional.has("bandwidth")) {
            state.add("bandwidth_sample", optional.getAsJsonObject("bandwidth").deepCopy());
        }
        if (minecraft.has("mod_count")) {
            state.addProperty("mod_count", minecraft.get("mod_count").getAsInt());
        }
        JsonObject nativeBlob = optional.has("watchtower_native")
                ? optional.getAsJsonObject("watchtower_native") : null;
        if (nativeBlob != null && nativeBlob.has("mods")) {
            state.add("mod_ids", ModChangeDetector.modIdsArray(nativeBlob));
            state.addProperty("mod_ids_full", true);
        }

        state.addProperty("last_run", now.format(ISO));
        state.addProperty("window_start", windowStart);
        if (preservedAcks != null) {
            state.add("acknowledged_crashes", preservedAcks);
        }
        if (preservedIssueAcks != null) {
            state.add("acknowledged_issues", preservedIssueAcks);
        }
        if (preservedInboxDismissals != null) {
            state.add("inbox_dismissals", preservedInboxDismissals);
        }
        if (preservedAckedGroups != null) {
            state.add("acknowledged_groups", preservedAckedGroups);
        }
        if (preservedClientIgnores != null) {
            state.add("ignored_client_mods", preservedClientIgnores);
        }
        if (preservedSuppressions != null) {
            state.add("suppressed_issues", preservedSuppressions);
        }
        if (preservedCrashIndex != null) {
            state.add("crash_mtime_index", preservedCrashIndex);
        }
        if (preservedCrashFp != null) {
            state.add("crash_fp_index", preservedCrashFp);
        }
        if (preservedOpsSeq > 0) {
            state.addProperty("ops_cache_seq", preservedOpsSeq);
        }
        if (optional.has("mods_inventory_snapshot")) {
            state.add("last_mods_snapshot", optional.getAsJsonArray("mods_inventory_snapshot").deepCopy());
        } else if (preservedModsSnapshot != null) {
            state.add("last_mods_snapshot", preservedModsSnapshot);
        }
        if (optional.has("disk_baseline")) {
            state.add("disk_baseline", optional.getAsJsonObject("disk_baseline").deepCopy());
        } else if (preservedDiskBaseline != null) {
            state.add("disk_baseline", preservedDiskBaseline);
        } else if (system != null && system.has("disk_use_pct")) {
            state.add("disk_baseline", dev.mcstatus.watchtower.core.analyze.DiskJumpEvaluator.baselineFromSystem(system));
        }
        if (preservedPerfBaseline != null) {
            state.add("perf_baseline", preservedPerfBaseline);
        }

        writeState(statePath, state);
        }
    }

    public static void acknowledgeCrash(Path statePath, String crashFile, Instant when) throws IOException {
        acknowledgeCrash(statePath, crashFile, when, null, null, null);
    }

    public static void acknowledgeCrash(
            Path statePath, String crashFile, Instant when,
            String by, String category, String plainEnglish) throws IOException {
        CrashReviewState.acknowledgeCrash(statePath, crashFile, when, by, category, plainEnglish);
    }

    public static void unacknowledgeCrash(Path statePath, String crashFile) throws IOException {
        CrashReviewState.unacknowledgeCrash(statePath, crashFile);
    }

    public static JsonObject getAcknowledgedCrashes(Path statePath) throws IOException {
        return CrashReviewState.getAcknowledgedCrashes(statePath);
    }

    public static int acknowledgeAllCrashes(
            Path statePath, Collection<String> crashFiles, Instant when, String by) throws IOException {
        return CrashReviewState.acknowledgeAllCrashes(statePath, crashFiles, when, by);
    }

    public static void recordAcknowledgedGroup(
            Path statePath, String fingerprint, Instant when, String by, int memberCount) throws IOException {
        CrashReviewState.recordAcknowledgedGroup(statePath, fingerprint, when, by, memberCount);
    }

    public static JsonObject getInboxDismissals(Path statePath) throws IOException {
        return CrashReviewState.getInboxDismissals(statePath);
    }

    public static JsonObject getAcknowledgedIssues(Path statePath) throws IOException {
        return IssueAckState.getAcknowledgedIssues(statePath);
    }

    public static void acknowledgeIssue(Path statePath, String issueId, Instant when, String by) throws IOException {
        IssueAckState.acknowledgeIssue(statePath, issueId, when, by);
    }

    public static void unacknowledgeIssue(Path statePath, String issueId) throws IOException {
        IssueAckState.unacknowledgeIssue(statePath, issueId);
    }

    public static int acknowledgeAllIssues(
            Path statePath, Collection<String> issueIds, Instant when, String by) throws IOException {
        return IssueAckState.acknowledgeAllIssues(statePath, issueIds, when, by);
    }

    public static void dismissInboxItem(Path statePath, String itemId, Instant when, String by) throws IOException {
        CrashReviewState.dismissInboxItem(statePath, itemId, when, by);
    }

    public static void ignoreClientMod(Path statePath, String modId, Instant when) throws IOException {
        ignoreClientMod(statePath, modId, when, null, null);
    }

    public static void ignoreClientMod(
            Path statePath,
            String modId,
            Instant when,
            String by,
            String note) throws IOException {
        ClientModIgnoreState.ignoreClientMod(statePath, modId, when, by, note);
    }

    public static void unignoreClientMod(Path statePath, String modId) throws IOException {
        ClientModIgnoreState.unignoreClientMod(statePath, modId);
    }

    public static JsonObject getIgnoredClientMods(Path statePath) throws IOException {
        return ClientModIgnoreState.getIgnoredClientMods(statePath);
    }

    public static Map<String, Long> getCrashMtimeIndex(Path statePath) throws IOException {
        return CrashReviewState.getCrashMtimeIndex(statePath);
    }

    public static Map<String, String> getCrashFingerprintIndex(Path statePath) throws IOException {
        return CrashReviewState.getCrashFingerprintIndex(statePath);
    }

    public static void updateCrashMtimeIndex(Path statePath, Map<String, Long> index) throws IOException {
        CrashReviewState.updateCrashMtimeIndex(statePath, index);
    }

    public static void updateCrashFingerprintIndex(Path statePath, Map<String, String> index) throws IOException {
        CrashReviewState.updateCrashFingerprintIndex(statePath, index);
    }

    public static int incrementOpsCacheSeq(Path statePath) throws IOException {
        return SequenceState.incrementOpsCacheSeq(statePath);
    }

    public static void saveLastModsOpsSnapshot(Path statePath, JsonArray snapshot) throws IOException {
        PackSnapshotState.saveLastModsOpsSnapshot(statePath, snapshot);
    }

    public static long getLastLagIncidentAt(Path statePath) throws IOException {
        return OffsetState.getLastLagIncidentAt(statePath);
    }

    public static void setLastLagIncidentAt(Path statePath, long epochSec) throws IOException {
        OffsetState.setLastLagIncidentAt(statePath, epochSec);
    }

    public static long getLastSparkAutoCaptureAt(Path statePath) throws IOException {
        return OffsetState.getLastSparkAutoCaptureAt(statePath);
    }

    public static void setLastSparkAutoCaptureAt(Path statePath, long epochSec) throws IOException {
        OffsetState.setLastSparkAutoCaptureAt(statePath, epochSec);
    }

    public static int getLagBreachStreak(Path statePath) throws IOException {
        return OffsetState.getLagBreachStreak(statePath);
    }

    public static void setLagBreachStreak(Path statePath, int streak) throws IOException {
        OffsetState.setLagBreachStreak(statePath, streak);
    }

    public static int getLagHealthyStreak(Path statePath) throws IOException {
        return OffsetState.getLagHealthyStreak(statePath);
    }

    public static void setLagHealthyStreak(Path statePath, int streak) throws IOException {
        OffsetState.setLagHealthyStreak(statePath, streak);
    }

    public static JsonObject getActivityLogOffset(Path statePath) throws IOException {
        return getOpsLogOffset(statePath);
    }

    public static void updateActivityLogOffset(Path statePath, JsonObject offset) throws IOException {
        updateOpsLogOffset(statePath, offset);
    }

    public static JsonObject getOpsLogOffset(Path statePath) throws IOException {
        return OffsetState.getOpsLogOffset(statePath);
    }

    public static void updateOpsLogOffset(Path statePath, JsonObject offset) throws IOException {
        OffsetState.updateOpsLogOffset(statePath, offset);
    }

    public static JsonObject getExternalKillSession(Path statePath) throws IOException {
        return OffsetState.getExternalKillSession(statePath);
    }

    public static void updateExternalKillSession(Path statePath, JsonObject patch) throws IOException {
        OffsetState.updateExternalKillSession(statePath, patch);
    }

    public static JsonObject getActivityBackfillState(Path statePath) throws IOException {
        return OffsetState.getActivityBackfillState(statePath);
    }

    public static void setActivityBackfillState(Path statePath, JsonObject backfill) throws IOException {
        OffsetState.setActivityBackfillState(statePath, backfill);
    }

    public static void clearActivityBackfillState(Path statePath) throws IOException {
        OffsetState.clearActivityBackfillState(statePath);
    }

    public static JsonObject getPackChangeSnapshot(Path statePath) throws IOException {
        return PackSnapshotState.getPackChangeSnapshot(statePath);
    }

    public static void setPackChangeSnapshot(Path statePath, JsonObject snapshot) throws IOException {
        PackSnapshotState.setPackChangeSnapshot(statePath, snapshot);
    }

    public record PlayerStatsCursor(long mtime, long ticks) {
    }

    public static Map<String, PlayerStatsCursor> getPlayerStatsIndex(Path statePath) throws IOException {
        return OffsetState.getPlayerStatsIndex(statePath);
    }

    public static void updatePlayerStatsIndex(Path statePath, Map<String, PlayerStatsCursor> index) throws IOException {
        OffsetState.updatePlayerStatsIndex(statePath, index);
    }

    public static long getLastTickLagEventAt(Path statePath) throws IOException {
        return OffsetState.getLastTickLagEventAt(statePath);
    }

    public static void setLastTickLagEventAt(Path statePath, long epochSec) throws IOException {
        OffsetState.setLastTickLagEventAt(statePath, epochSec);
    }

    public static String getLastScheduledSlot(Path statePath) throws IOException {
        return SequenceState.getLastScheduledSlot(statePath);
    }

    public static String getLastScheduledReportAt(Path statePath) throws IOException {
        return SequenceState.getLastScheduledReportAt(statePath);
    }

    public static void updateScheduleState(Path statePath, String slotKey, String reportAtIso) throws IOException {
        SequenceState.updateScheduleState(statePath, slotKey, reportAtIso);
    }

    public static boolean isCrashAcked(JsonObject acks, String crashFile) {
        return CrashReviewState.isCrashAcked(acks, crashFile);
    }

    private static void writeState(Path statePath, JsonObject state) throws IOException {
        StateFile.writeUnlocked(statePath, state);
    }

    public static JsonObject loadStateObject(Path statePath) throws IOException {
        return loadState(statePath);
    }

    public static void writeStateObject(Path statePath, JsonObject state) throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            writeState(statePath, state);
        }
    }

    public static JsonArray getSuppressedIssues(Path statePath) throws IOException {
        return SuppressionState.getSuppressedIssues(statePath);
    }

    public static void setSuppressedIssues(Path statePath, JsonArray suppressed) throws IOException {
        SuppressionState.setSuppressedIssues(statePath, suppressed);
    }

    public static JsonObject getModRestartPending(Path statePath) throws IOException {
        JsonObject state = loadState(statePath);
        if (!state.has(ModRestartNudge.STATE_KEY) || !state.get(ModRestartNudge.STATE_KEY).isJsonObject()) {
            return new JsonObject();
        }
        return state.getAsJsonObject(ModRestartNudge.STATE_KEY).deepCopy();
    }

    public static void setModRestartPending(Path statePath, JsonObject pending) throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = loadState(statePath);
            if (pending == null || pending.entrySet().isEmpty()
                    || (pending.has("jars") && pending.getAsJsonArray("jars").isEmpty())) {
                state.remove(ModRestartNudge.STATE_KEY);
            } else {
                state.add(ModRestartNudge.STATE_KEY, pending.deepCopy());
            }
            writeState(statePath, state);
        }
    }

    public static JsonObject getBackupTestRestore(Path statePath) throws IOException {
        JsonObject state = loadState(statePath);
        if (!state.has(BackupTestRestore.STATE_KEY) || !state.get(BackupTestRestore.STATE_KEY).isJsonObject()) {
            return new JsonObject();
        }
        return state.getAsJsonObject(BackupTestRestore.STATE_KEY).deepCopy();
    }

    public static void setBackupTestRestore(Path statePath, JsonObject job) throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = loadState(statePath);
            if (job == null || job.entrySet().isEmpty()) {
                state.remove(BackupTestRestore.STATE_KEY);
            } else {
                state.add(BackupTestRestore.STATE_KEY, job.deepCopy());
            }
            writeState(statePath, state);
        }
    }

    private static JsonObject loadState(Path path) throws IOException {
        return StateFile.load(path);
    }

    private static JsonArray pruneSamples(JsonArray samples, double cutoff) {
        JsonArray out = new JsonArray();
        for (JsonElement el : samples) {
            JsonObject s = el.getAsJsonObject();
            String t = s.has("time") ? s.get("time").getAsString() : "";
            Instant inst = TimeParse.parseTime(t);
            if (inst != null && inst.getEpochSecond() >= cutoff) {
                out.add(s);
            }
        }
        return trimTail(out, MAX_SAMPLES);
    }

    private static JsonArray pruneWorldHistory(JsonArray history, double cutoff) {
        JsonArray out = new JsonArray();
        for (JsonElement el : history) {
            JsonObject e = el.getAsJsonObject();
            double ts = e.has("ts") ? e.get("ts").getAsDouble() : 0;
            if (ts >= cutoff) {
                out.add(e);
            }
        }
        return trimTail(out, MAX_SAMPLES);
    }

    private static JsonArray trimTail(JsonArray arr, int max) {
        if (arr.size() <= max) {
            return arr;
        }
        JsonArray out = new JsonArray();
        for (int i = arr.size() - max; i < arr.size(); i++) {
            out.add(arr.get(i));
        }
        return out;
    }

    private static Double jsonDouble(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        return obj.get(key).getAsDouble();
    }
}
