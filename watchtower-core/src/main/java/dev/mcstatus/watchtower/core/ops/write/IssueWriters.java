package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.findings.FactInputs;
import dev.mcstatus.watchtower.core.findings.FactSet;
import dev.mcstatus.watchtower.core.findings.FactSupply;
import dev.mcstatus.watchtower.core.findings.IssueFactsProducer;
import dev.mcstatus.watchtower.core.findings.FindingSet;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.findings.SkippedRule;
import java.io.IOException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import dev.mcstatus.watchtower.core.condition.ConditionSuppress;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.ops.*;
import static dev.mcstatus.watchtower.core.ops.write.ScanWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ModWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.DiskWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.BackupWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReviewWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.LagWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReconcileWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.CacheBlocks.*;
import static dev.mcstatus.watchtower.core.ops.write.OpsCacheSave.*;

/** Writers for the issue ledger: the refresh, the rule pass and its held-back log. Moved from OpsCacheWriter without changes (R65 task 18). */
public final class IssueWriters {

    private IssueWriters() {
    }


    /**
     * Replace or merge continuous issue ledger rows into ops-cache.
     */
    public static JsonObject applyIssuesLive(
            OpsStore store,
            List<IssuesLiveRecord> records
    ) throws IOException {
        return OpsCacheSave.save(store, save -> {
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
    /** Live limits from the service when there is one; the built-in book alone otherwise. */
    public static LimitResolver limitsFor(RulebookService rulebook) {
        return rulebook != null
                ? rulebook.limitResolver()
                : LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    public static JsonObject refreshIssuesLive(
            OpsStore store,
            boolean backupTrackingEnabled,
            double diskFillWarnDays,
            DetectorSettings detectors,
            double backupStaleHours,
            IssueSuppressionStore suppressions) throws IOException {
        return refreshIssuesLive(store, backupTrackingEnabled, diskFillWarnDays, detectors,
                backupStaleHours, suppressions, null);
    }

    /**
     * Same as the six-parameter form, plus rule-made issues. A null {@code rulebook} means today's
     * behaviour. Rule rows join the ledger before suppression, so they never skip it.
     */
    public static JsonObject refreshIssuesLive(
            OpsStore store,
            boolean backupTrackingEnabled,
            double diskFillWarnDays,
            DetectorSettings detectors,
            double backupStaleHours,
            IssueSuppressionStore suppressions,
            RulebookService rulebook) throws IOException {
        return refreshIssuesLive(store, backupTrackingEnabled, diskFillWarnDays, detectors, backupStaleHours,
                suppressions, rulebook == null ? null : Findings.live(rulebook),
                ServerScope.empty());
    }

    /**
     * Same, with the {@link Findings} entry that runs the rules and the scope of this server. A null
     * {@code findings} means no rule pass.
     */
    public static JsonObject refreshIssuesLive(
            OpsStore store,
            boolean backupTrackingEnabled,
            double diskFillWarnDays,
            DetectorSettings detectors,
            double backupStaleHours,
            IssueSuppressionStore suppressions,
            Findings findings,
            ServerScope scope) throws IOException {
        DetectorSettings settings = detectors == null ? DetectorSettings.allOn() : detectors;
        return OpsCacheSave.evaluateThenSwap(store, doc -> evaluateIssuesLive(doc, backupTrackingEnabled,
                diskFillWarnDays, settings, backupStaleHours, suppressions, findings, scope));
    }

    /** The ledger refresh itself: Java evaluators, the rule pass, suppressions. Changes {@code cache} in place. */
    static void evaluateIssuesLive(
            JsonObject cache,
            boolean backupTrackingEnabled,
            double diskFillWarnDays,
            DetectorSettings settings,
            double backupStaleHours,
            IssueSuppressionStore suppressions,
            Findings findings,
            ServerScope scope) {
        Runnable hook = OpsCacheWriter.duringEvalForTest;
        if (hook != null) {
            hook.run();
        }
        String now = ZonedDateTime.now(ZoneId.systemDefault()).format(ISO);
        List<IssuesLiveRecord> existing =
                ConditionSuppress.liftStaleMutes(IssuesLiveStore.readAll(cache), suppressions, now);
        List<IssuesLiveRecord> merged = IssuesLiveEvaluators.evaluateAndMerge(
                cache, existing, backupTrackingEnabled, now, diskFillWarnDays,
                settings, backupStaleHours,
                findings == null ? limitsFor(null) : findings.limitResolver());
        if (findings == null) {
            RulePassWriters.logRulesHeldBack("no rulebook is loaded");
        } else {
            RulePassWriters.endHeldBackEpisode("no rulebook is loaded");
            try {
                merged = RulePassWriters.applyRulePass(cache, merged, findings, scope, now,
                        new RuleFindingsSink.PassInputs(settings, backupTrackingEnabled, diskFillWarnDays,
                                findings.limitResolver()));
            } catch (RuntimeException e) {
                // A rule-side fault must never stop the Java rows from refreshing. The ledger stays as the
                // Java evaluators left it and the rule rows keep their clear-pass counts.
                RulePassWriters.logRulePassFailure(e);
            }
        }
        merged = ConditionSuppress.applyToLedger(merged, suppressions, now);
        IssuesLiveStore.writeAll(cache, merged, now);
        cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
        cache.addProperty(OpsCacheSchema.UPDATED_AT, now);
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
}
