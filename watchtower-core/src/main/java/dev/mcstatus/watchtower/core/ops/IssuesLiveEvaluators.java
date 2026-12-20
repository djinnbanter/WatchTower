package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.condition.StorageCondition;
import dev.mcstatus.watchtower.core.storage.StorageNotices;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeys;
import dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle;
import dev.mcstatus.watchtower.core.ops.issues.Pass;

import java.util.ArrayList;
import java.util.List;

/**
 * The live pass's Java side. It raises the storage notice and runs the lifecycle countdown. Every other live
 * check is a rule, raised through the rule findings sink.
 */
public final class IssuesLiveEvaluators {

    private IssuesLiveEvaluators() {
    }

    /**
     * Merge the storage notice into the ledger. Rows this pass looked at and found clear close through
     * {@link IssueLifecycle} after their hold-down. The four report-only ids ({@code issue.disk.high} and the
     * report's three lag rows) also close after the hold-down, since no live check tests them (D53); a clean report
     * does not close them, and a live lag row supersedes the report's lag rows. A local report rule's row is left
     * as it is: only the next report that does not raise it closes it.
     */
    public static List<IssuesLiveRecord> evaluateAndMerge(
            JsonObject cache,
            List<IssuesLiveRecord> existing,
            boolean backupTrackingEnabled,
            String nowIso,
            LimitResolver limits
    ) {
        return evaluateAndMerge(cache, existing, backupTrackingEnabled, nowIso,
                limits.value("limit.disk.fill_warn_days"), DetectorSettings.allOn(),
                limits.value("limit.backup.stale_hours"), limits);
    }

    public static List<IssuesLiveRecord> evaluateAndMerge(
            JsonObject cache,
            List<IssuesLiveRecord> existing,
            boolean backupTrackingEnabled,
            String nowIso,
            double diskFillWarnDays,
            LimitResolver limits
    ) {
        return evaluateAndMerge(cache, existing, backupTrackingEnabled, nowIso, diskFillWarnDays,
                DetectorSettings.allOn(), limits.value("limit.backup.stale_hours"), limits);
    }

    public static List<IssuesLiveRecord> evaluateAndMerge(
            JsonObject cache,
            List<IssuesLiveRecord> existing,
            boolean backupTrackingEnabled,
            String nowIso,
            double diskFillWarnDays,
            DetectorSettings detectors,
            double backupStaleHours,
            LimitResolver limits
    ) {
        if (detectors == null) {
            detectors = DetectorSettings.allOn();
        }
        List<IssuesLiveRecord> detected = new ArrayList<>();
        StorageCondition.detect(StorageNotices.current()).ifPresent(detected::add);

        JsonObject profile = cache != null && cache.has(OpsCacheSchema.STARTUP_PROFILE)
                && cache.get(OpsCacheSchema.STARTUP_PROFILE).isJsonObject()
                ? cache.getAsJsonObject(OpsCacheSchema.STARTUP_PROFILE) : null;
        Pass pass = Pass.builder(IssueKeys.LIVE, IssueKeys.LIVE, nowIso)
                .ops(cache)
                .detected(detected)
                .evaluatedKeys(IssueLifecycle.liveEvaluatedKeys(cache, detectors, backupTrackingEnabled))
                .detectors(detectors)
                .backupTracking(backupTrackingEnabled)
                .startupProfile(profile)
                .runStart(Pass.PROCESS_START)
                .diskFillWarnDays(diskFillWarnDays)
                .build();
        return new IssueLifecycle(limits).apply(existing, pass);
    }

}
