package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.findings.FactSet;
import dev.mcstatus.watchtower.core.findings.FindingSet;
import dev.mcstatus.watchtower.core.findings.Findings;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;
import dev.mcstatus.watchtower.core.ops.write.*;

/**
 * Writes and reconciles {@code watchtower/ops-cache.json}. Each method that takes an {@link OpsStore} does its
 * work as one save on that store, so saves on the same store never interleave. The overloads that take a path
 * are deprecated wrappers kept for existing tests.
 *
 * <p>The work lives in the classes of {@code ops.write}, one per section; every method here is a one-line
 * delegate, so no caller changes (R65 task 18). {@link OpsCacheSave} is the only class that saves.
 */
public final class OpsCacheWriter {

    /** Test seam: runs at the start of every issue evaluation, so a test can check what the store's lock is doing then. */
    public static volatile Runnable duringEvalForTest;

    private OpsCacheWriter() {
    }

    public static JsonObject applyScanResult(OpsStore store, Path statePath, Path rollupsPath, CrashMtimeScanner.ScanResult scan, String source) throws IOException { return ScanWriters.applyScanResult(store, statePath, rollupsPath, scan, source); }
    @Deprecated public static JsonObject applyScanResult(Path opsCachePath, Path statePath, Path rollupsPath, CrashMtimeScanner.ScanResult scan, String source) throws IOException { return ScanWriters.applyScanResult(opsCachePath, statePath, rollupsPath, scan, source); }
    public static JsonObject applyActivityScanResult(OpsStore store, Path rollupsPath, ActivityLedgerScanner.ScanResult scan, LimitResolver limits) throws IOException { return ScanWriters.applyActivityScanResult(store, rollupsPath, scan, limits); }
    @Deprecated public static JsonObject applyActivityScanResult(Path opsCachePath, Path statePath, Path rollupsPath, ActivityLedgerScanner.ScanResult scan, LimitResolver limits) throws IOException { return ScanWriters.applyActivityScanResult(opsCachePath, statePath, rollupsPath, scan, limits); }
    public static JsonObject applyActivityBackfillChunk(OpsStore store, List<JsonObject> events, int newCount) throws IOException { return ScanWriters.applyActivityBackfillChunk(store, events, newCount); }
    @Deprecated public static JsonObject applyActivityBackfillChunk(Path opsCachePath, Path statePath, List<JsonObject> events, int newCount) throws IOException { return ScanWriters.applyActivityBackfillChunk(opsCachePath, statePath, events, newCount); }
    public static JsonObject applyOpsLogScanResult(OpsStore store, Path rollupsPath, OpsLogTailScanner.ScanResult scan, JsonObject pregenHint, JsonObject lagHint, JsonObject logStale, LimitResolver limits) throws IOException { return ScanWriters.applyOpsLogScanResult(store, rollupsPath, scan, pregenHint, lagHint, logStale, limits); }
    @Deprecated public static JsonObject applyOpsLogScanResult(Path opsCachePath, Path statePath, Path rollupsPath, OpsLogTailScanner.ScanResult scan, JsonObject pregenHint, JsonObject lagHint, JsonObject logStale, LimitResolver limits) throws IOException { return ScanWriters.applyOpsLogScanResult(opsCachePath, statePath, rollupsPath, scan, pregenHint, lagHint, logStale, limits); }
    public static JsonObject applyRunningMods(OpsStore store, JsonArray mods) throws IOException { return ModWriters.applyRunningMods(store, mods); }
    public static JsonObject applyRunningMods(OpsStore store, JsonArray mods, LimitResolver limits) throws IOException { return ModWriters.applyRunningMods(store, mods, limits); }
    @Deprecated public static JsonObject applyRunningMods(Path opsCachePath, Path statePath, JsonArray mods) throws IOException { return ModWriters.applyRunningMods(opsCachePath, statePath, mods); }
    public static JsonObject mutate(OpsStore store, Consumer<JsonObject> mutator) throws IOException { return OpsCacheSave.mutate(store, mutator); }
    @Deprecated public static JsonObject mutate(Path opsCachePath, Consumer<JsonObject> mutator) throws IOException { return OpsCacheSave.mutate(opsCachePath, mutator); }
    public static JsonObject applyIssuesLive(OpsStore store, List<IssuesLiveRecord> records) throws IOException { return IssueWriters.applyIssuesLive(store, records); }
    @Deprecated public static JsonObject applyIssuesLive(Path opsCachePath, Path statePath, List<IssuesLiveRecord> records) throws IOException { return IssueWriters.applyIssuesLive(opsCachePath, statePath, records); }
    static LimitResolver limitsFor(RulebookService rulebook) { return IssueWriters.limitsFor(rulebook); }
    public static JsonObject refreshIssuesLive(OpsStore store, boolean backupTrackingEnabled, double diskFillWarnDays, DetectorSettings detectors, double backupStaleHours, IssueSuppressionStore suppressions) throws IOException { return IssueWriters.refreshIssuesLive(store, backupTrackingEnabled, diskFillWarnDays, detectors, backupStaleHours, suppressions); }
    static void logRulesHeldBack(String cause) { RulePassWriters.logRulesHeldBack(cause); }
    static void clearHeldBackLogForTest() { RulePassWriters.clearHeldBackLogForTest(); }
    static List<IssuesLiveRecord> applyRulePass(JsonObject cache, List<IssuesLiveRecord> merged, Findings findings, ServerScope scope, String now, RuleFindingsSink.PassInputs inputs) { return RulePassWriters.applyRulePass(cache, merged, findings, scope, now, inputs); }
    static FactSet suppliedFacts(JsonObject cache, List<IssuesLiveRecord> merged, Findings findings, ServerScope scope, RuleFindingsSink.PassInputs inputs, List<dev.mcstatus.watchtower.core.findings.FactProducer> entities) { return RulePassWriters.suppliedFacts(cache, merged, findings, scope, inputs, entities); }
    static List<IssuesLiveRecord> applyRulePass(JsonObject cache, List<IssuesLiveRecord> merged, Findings findings, ServerScope scope, String now, RuleFindingsSink.PassInputs inputs, List<dev.mcstatus.watchtower.core.findings.FactProducer> entities) { return RulePassWriters.applyRulePass(cache, merged, findings, scope, now, inputs, entities); }
    static boolean isPartial(FindingSet set) { return RulePassWriters.isPartial(set); }
    public static JsonObject refreshIssuesLive(OpsStore store, boolean backupTrackingEnabled, double diskFillWarnDays, DetectorSettings detectors, double backupStaleHours, IssueSuppressionStore suppressions, RulebookService rulebook) throws IOException { return IssueWriters.refreshIssuesLive(store, backupTrackingEnabled, diskFillWarnDays, detectors, backupStaleHours, suppressions, rulebook); }
    public static JsonObject refreshIssuesLive(OpsStore store, boolean backupTrackingEnabled, double diskFillWarnDays, DetectorSettings detectors, double backupStaleHours, IssueSuppressionStore suppressions, Findings findings, ServerScope scope) throws IOException { return IssueWriters.refreshIssuesLive(store, backupTrackingEnabled, diskFillWarnDays, detectors, backupStaleHours, suppressions, findings, scope); }
    @Deprecated public static JsonObject refreshIssuesLive(Path opsCachePath, Path statePath, boolean backupTrackingEnabled, double diskFillWarnDays, DetectorSettings detectors, double backupStaleHours, IssueSuppressionStore suppressions) throws IOException { return IssueWriters.refreshIssuesLive(opsCachePath, statePath, backupTrackingEnabled, diskFillWarnDays, detectors, backupStaleHours, suppressions); }
    public static JsonObject applyModsInventory(OpsStore store, JsonObject block) throws IOException { return ModWriters.applyModsInventory(store, block); }
    @Deprecated public static JsonObject applyModsInventory(Path opsCachePath, Path statePath, JsonObject block) throws IOException { return ModWriters.applyModsInventory(opsCachePath, statePath, block); }
    public static JsonObject applyModsDeep(OpsStore store, JsonObject deep) throws IOException { return ModWriters.applyModsDeep(store, deep); }
    @Deprecated public static JsonObject applyModsDeep(Path opsCachePath, JsonObject deep) throws IOException { return ModWriters.applyModsDeep(opsCachePath, deep); }
    public static JsonObject applyModsLight(OpsStore store, JsonObject light) throws IOException { return ModWriters.applyModsLight(store, light); }
    @Deprecated public static JsonObject applyModsLight(Path opsCachePath, JsonObject light) throws IOException { return ModWriters.applyModsLight(opsCachePath, light); }
    public static JsonObject applyModrinthScan(OpsStore store, JsonObject optionalSnapshot) throws IOException { return ModWriters.applyModrinthScan(store, optionalSnapshot); }
    @Deprecated public static JsonObject applyModrinthScan(Path opsCachePath, JsonObject optionalSnapshot) throws IOException { return ModWriters.applyModrinthScan(opsCachePath, optionalSnapshot); }
    public static JsonObject applySupportComposeAt(OpsStore store) throws IOException { return ModWriters.applySupportComposeAt(store); }
    @Deprecated public static JsonObject applySupportComposeAt(Path opsCachePath) throws IOException { return ModWriters.applySupportComposeAt(opsCachePath); }
    public static JsonObject applyDiskJump(OpsStore store, JsonObject block) throws IOException { return DiskWriters.applyDiskJump(store, block); }
    @Deprecated public static JsonObject applyDiskJump(Path opsCachePath, Path statePath, JsonObject block) throws IOException { return DiskWriters.applyDiskJump(opsCachePath, statePath, block); }
    public static JsonObject applyLagStreak(OpsStore store, int seconds) throws IOException { return DiskWriters.applyLagStreak(store, seconds); }
    public static JsonObject applyDiskProjection(OpsStore store, JsonObject block) throws IOException { return DiskWriters.applyDiskProjection(store, block); }
    @Deprecated public static JsonObject applyDiskProjection(Path opsCachePath, Path statePath, JsonObject block) throws IOException { return DiskWriters.applyDiskProjection(opsCachePath, statePath, block); }
    public static JsonObject applyWorldPressure(OpsStore store, JsonObject block) throws IOException { return DiskWriters.applyWorldPressure(store, block); }
    @Deprecated public static JsonObject applyWorldPressure(Path opsCachePath, Path statePath, JsonObject block) throws IOException { return DiskWriters.applyWorldPressure(opsCachePath, statePath, block); }
    public static JsonObject applySoftHang(OpsStore store, JsonObject softHang) throws IOException { return DiskWriters.applySoftHang(store, softHang); }
    @Deprecated public static JsonObject applySoftHang(Path opsCachePath, JsonObject softHang) throws IOException { return DiskWriters.applySoftHang(opsCachePath, softHang); }
    @Deprecated public static JsonObject applySoftHang(Path opsCachePath, Path statePath, JsonObject softHang) throws IOException { return DiskWriters.applySoftHang(opsCachePath, statePath, softHang); }
    public static JsonObject applyWeeklyDigest(OpsStore store, JsonObject entry, int historyMax) throws IOException { return DigestWriters.applyWeeklyDigest(store, entry, historyMax); }
    public static JsonObject applyWeeklyDigest(OpsStore store, JsonObject entry, int historyMax, boolean replaceNewest) throws IOException { return DigestWriters.applyWeeklyDigest(store, entry, historyMax, replaceNewest); }
    @Deprecated public static JsonObject applyWeeklyDigest(Path opsCachePath, Path statePath, JsonObject entry, int historyMax) throws IOException { return DiskWriters.applyWeeklyDigest(opsCachePath, statePath, entry, historyMax); }
    public static JsonObject applyBackupsLive(OpsStore store, JsonObject lastBackup, JsonElement backupInventory) throws IOException { return BackupWriters.applyBackupsLive(store, lastBackup, backupInventory); }
    public static JsonObject applyBackupsLive(OpsStore store, JsonObject lastBackup, JsonElement backupInventory, double staleHours) throws IOException { return BackupWriters.applyBackupsLive(store, lastBackup, backupInventory, staleHours); }
    @Deprecated public static JsonObject applyBackupsLive(Path opsCachePath, Path statePath, JsonObject lastBackup, JsonElement backupInventory) throws IOException { return BackupWriters.applyBackupsLive(opsCachePath, statePath, lastBackup, backupInventory); }
    public static JsonObject applyBackupVerify(OpsStore store, String backupPath, JsonObject verify) throws IOException { return BackupWriters.applyBackupVerify(store, backupPath, verify); }
    @Deprecated public static JsonObject applyBackupVerify(Path opsCachePath, Path statePath, String backupPath, JsonObject verify) throws IOException { return BackupWriters.applyBackupVerify(opsCachePath, statePath, backupPath, verify); }
    public static JsonObject applyCrashAcks(OpsStore store, Path statePath) throws IOException { return ReviewWriters.applyCrashAcks(store, statePath); }
    @Deprecated public static JsonObject applyCrashAcks(Path opsCachePath, Path statePath) throws IOException { return ReviewWriters.applyCrashAcks(opsCachePath, statePath); }
    public static void applyIssueReview(OpsStore store, String issueId, boolean reviewed) throws IOException { ReviewWriters.applyIssueReview(store, issueId, reviewed); }
    public static void applyIssueReview(OpsStore store, String issueId, boolean reviewed, String title, String severity, String evidence) throws IOException { ReviewWriters.applyIssueReview(store, issueId, reviewed, title, severity, evidence); }
    @Deprecated public static void applyIssueReview(Path opsCachePath, Path statePath, String issueId, boolean reviewed) throws IOException { ReviewWriters.applyIssueReview(opsCachePath, statePath, issueId, reviewed); }
    public static JsonObject applyBackupExternal(OpsStore store, JsonObject backupExternal) throws IOException { return BackupWriters.applyBackupExternal(store, backupExternal); }
    @Deprecated public static JsonObject applyBackupExternal(Path opsCachePath, Path statePath, JsonObject backupExternal) throws IOException { return BackupWriters.applyBackupExternal(opsCachePath, statePath, backupExternal); }
    public static JsonObject applyIncidentStories(OpsStore store, IncidentStoryBuilder.Settings settings, JsonArray factsEvents) throws IOException { return ReviewWriters.applyIncidentStories(store, settings, factsEvents); }
    @Deprecated public static JsonObject applyIncidentStories(Path opsCachePath, Path statePath, IncidentStoryBuilder.Settings settings, JsonArray factsEvents) throws IOException { return ReviewWriters.applyIncidentStories(opsCachePath, statePath, settings, factsEvents); }
    static JsonArray mergeModLogErrors(JsonObject cache, JsonArray incoming) { return ModWriters.mergeModLogErrors(cache, incoming); }
    public static JsonObject applyLagIncident(OpsStore store, JsonObject incident, JsonObject lagIssueEntry, JsonObject lagIncidentEvent) throws IOException { return LagWriters.applyLagIncident(store, incident, lagIssueEntry, lagIncidentEvent); }
    @Deprecated public static JsonObject applyLagIncident(Path opsCachePath, Path statePath, JsonObject incident, JsonObject lagIssueEntry, JsonObject lagIncidentEvent) throws IOException { return LagWriters.applyLagIncident(opsCachePath, statePath, incident, lagIssueEntry, lagIncidentEvent); }
    public static JsonObject applyPerformanceSpikeEvents(OpsStore store, JsonArray stickyEpisodes) throws IOException { return LagWriters.applyPerformanceSpikeEvents(store, stickyEpisodes); }
    @Deprecated public static JsonObject applyPerformanceSpikeEvents(Path opsCachePath, Path statePath, JsonArray stickyEpisodes) throws IOException { return LagWriters.applyPerformanceSpikeEvents(opsCachePath, statePath, stickyEpisodes); }
    public static JsonObject updateLagIssueResolution(OpsStore store, double tps, double mspt, double tpsWarn, double msptWarn) throws IOException { return LagWriters.updateLagIssueResolution(store, tps, mspt, tpsWarn, msptWarn); }
    @Deprecated public static JsonObject updateLagIssueResolution(Path opsCachePath, double tps, double mspt, double tpsWarn, double msptWarn) throws IOException { return LagWriters.updateLagIssueResolution(opsCachePath, tps, mspt, tpsWarn, msptWarn); }
    public static JsonObject reconcileFromFacts(OpsStore store, Path statePath, Path rollupsPath, JsonObject facts, int lookbackHours, LimitResolver limits) throws IOException { return ReconcileWriters.reconcileFromFacts(store, statePath, rollupsPath, facts, lookbackHours, limits); }
    @Deprecated public static JsonObject reconcileFromFacts(Path opsCachePath, Path statePath, Path rollupsPath, JsonObject facts, int lookbackHours, LimitResolver limits) throws IOException { return ReconcileWriters.reconcileFromFacts(opsCachePath, statePath, rollupsPath, facts, lookbackHours, limits); }
    public static JsonObject reconcileFromFacts(OpsStore store, Path statePath, Path rollupsPath, JsonObject facts, int lookbackHours) throws IOException { return ReconcileWriters.reconcileFromFacts(store, statePath, rollupsPath, facts, lookbackHours); }
    public static void applyFullScanSilentFails(OpsStore store, List<JsonObject> rows) throws IOException { KnownIssueWriters.applyFullScanSilentFails(store, rows); }
    public static void applyRotatedModErrors(OpsStore store, JsonArray rows, LimitResolver limits, boolean dropReportRows) throws IOException { ModWriters.applyRotatedModErrors(store, rows, limits, dropReportRows); }
    public static void applyRotatedModErrors(OpsStore store, JsonArray rows, LimitResolver limits, boolean dropReportRows, java.util.Set<String> installed) throws IOException { ModWriters.applyRotatedModErrors(store, rows, limits, dropReportRows, installed); }
    static JsonObject buildCrashesBlock(CrashMtimeScanner.ScanResult scan, String source, JsonObject priorCache) { return CacheBlocks.buildCrashesBlock(scan, source, priorCache); }



    private static final java.time.Duration WRITE_LOCK_WAIT = java.time.Duration.ofSeconds(10);

    public static void writeAtomic(Path opsCachePath, JsonObject cache) throws IOException {
        if (opsCachePath == null) {
            return;
        }
        synchronized (WatchtowerPathLocks.lockFor(opsCachePath)) {
            // The CLI and the server both write the ops cache (D15). This entry owns the lock for this path;
            // JsonOpsStore.save owns it for the store path. They never nest, and the lock is not reentrant.
            try (SafeFiles.Lock ignored = SafeFiles.lock(opsCachePath, WRITE_LOCK_WAIT)) {
                writeAtomicUnlocked(opsCachePath, cache);
            }
        }
    }

    /** The caller holds the path lock and {@link SafeFiles#lock} for {@code opsCachePath}. */
    static void writeAtomicUnlocked(Path opsCachePath, JsonObject cache) throws IOException {
        JsonOpsStore.writeUnlocked(opsCachePath, cache);
    }
}
