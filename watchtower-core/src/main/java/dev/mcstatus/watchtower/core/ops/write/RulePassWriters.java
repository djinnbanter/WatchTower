package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.FactInputs;
import dev.mcstatus.watchtower.core.findings.FactSet;
import dev.mcstatus.watchtower.core.findings.FactSupply;
import dev.mcstatus.watchtower.core.findings.FindingSet;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.findings.IssueFactsProducer;
import dev.mcstatus.watchtower.core.findings.SkippedRule;
import dev.mcstatus.watchtower.core.ops.DetectorSettings;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import java.util.List;

/** The rule pass of the issue ledger and its held-back log. Moved out of IssueWriters without changes (MN1 B1 fix round 1). */
public final class RulePassWriters {

    private RulePassWriters() {
    }

    private static final java.util.concurrent.atomic.AtomicBoolean RULE_PASS_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean();

    private static final java.util.Set<String> HELD_BACK_LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** One WARNING line per episode of a cause (not per scan; a full pass ends the episode) saying why open rule rows were left as they were. */
    public static void logRulesHeldBack(String cause) {
        if (HELD_BACK_LOGGED.add(cause)) {
            java.util.logging.Logger.getLogger(OpsCacheWriter.class.getName()).warning(
                    "Open rule issues were left as they were this scan because " + cause + ".");
        }
    }

    /** A full pass ends the episode of a cause, so the next one logs again. */
    static void endHeldBackEpisode(String cause) {
        HELD_BACK_LOGGED.remove(cause);
    }

    /** Lets a test see the held-back line again. */
    public static void clearHeldBackLogForTest() {
        HELD_BACK_LOGGED.clear();
        RULE_PASS_LOGGED.set(false);
    }

    static void logRulePassFailure(RuntimeException e) {
        if (RULE_PASS_LOGGED.compareAndSet(false, true)) {
            java.util.logging.Logger.getLogger(OpsCacheWriter.class.getName()).log(
                    java.util.logging.Level.WARNING,
                    "Rule-made issues were skipped this scan because the rules could not run. "
                            + "The built-in checks were saved as usual.", e);
        }
    }

    /**
     * Runs the rulebook on the issue facts and merges the rule rows into {@code merged}. The facts come from the
     * ledger as it stands after the Java evaluators, without rule-made rows and rulebook notices, so a rule on
     * {@code issues.open_count} never counts its own row.
     */
    public static List<IssuesLiveRecord> applyRulePass(JsonObject cache, List<IssuesLiveRecord> merged,
            Findings findings, ServerScope scope, String now, RuleFindingsSink.PassInputs inputs) {
        return applyRulePass(cache, merged, findings, scope, now, inputs, null);
    }

    /** The facts one rule pass reads. Entity bags are built only when a rule reads an entity fact. */
    public static FactSet suppliedFacts(JsonObject cache, List<IssuesLiveRecord> merged, Findings findings,
            ServerScope scope, RuleFindingsSink.PassInputs inputs,
            List<dev.mcstatus.watchtower.core.findings.FactProducer> entities) {
        JsonObject factRoot = RuleFindingsSink.javaOnlyFactRoot(cache, merged);
        if (!inputs.backupTracking()) {
            // With backup tracking off neither backup block is read, so no backup row is raised.
            factRoot.remove(OpsCacheSchema.BACKUPS_LIVE);
            factRoot.remove(OpsCacheSchema.BACKUP_EXTERNAL);
        }
        factRoot.addProperty(IssueFactsProducer.SUPPRESS_LOCAL_MISSING_KEY, inputs.detectors().backupSuppressLocalMissing());
        factRoot.addProperty(IssueFactsProducer.CLOUD_OK_KEY,
                dev.mcstatus.watchtower.core.backup.source.BackupCloudCover.isOk(java.time.Instant.now()));
        return FactSupply.build(new FactInputs(scope, factRoot, null, null, List.of(),
                entities != null ? entities
                        : findings.readsEntityFacts() ? dev.mcstatus.watchtower.core.findings.EntityFacts.forOpsCache(factRoot,
                                inputs.detectors())
                        : List.of(),
                inputs.limits()));
    }

    /** The same pass with entity fact producers: each one makes one more bag, and its findings read that bag. Null means the ops-cache entities, built only when a rule reads one. */
    public static List<IssuesLiveRecord> applyRulePass(JsonObject cache, List<IssuesLiveRecord> merged,
            Findings findings, ServerScope scope, String now, RuleFindingsSink.PassInputs inputs,
            List<dev.mcstatus.watchtower.core.findings.FactProducer> entities) {
        FactSet supplied = suppliedFacts(cache, merged, findings, scope, inputs, entities);
        FindingSet set = findings.evaluate(supplied);
        if (isPartial(set)) {
            logRulesHeldBack("the rule run ran out of time");
        } else {
            HELD_BACK_LOGGED.remove("the rule run ran out of time");
        }
        // A finding reads the facts of the bag that raised it (the server bag, or one entity).
        java.util.Map<dev.mcstatus.watchtower.core.rulebook.Finding, Facts> bagOf = new java.util.IdentityHashMap<>();
        for (dev.mcstatus.watchtower.core.findings.BagFindings bag : set.issueBags()) {
            for (dev.mcstatus.watchtower.core.rulebook.Finding f : bag.findings()) {
                bagOf.put(f, bag.facts());
            }
        }
        Facts serverBag = supplied.issues();
        java.util.Set<String> unchecked = new java.util.HashSet<>();
        inputs = withGroupSwitches(inputs, set, findings);
        for (SkippedRule s : set.skipped()) {
            // A rule outside this server's version range is not "unchecked": it was never meant to run here.
            if (!SkippedRule.SCOPE.equals(s.reason()) && s.ruleId() != null && !s.ruleId().isBlank()) {
                unchecked.add(s.ruleId());
            }
        }
        return new RuleFindingsSink().toIssues(heldBack(set.issues(), findings), f -> bagOf.getOrDefault(f, serverBag), cache, merged,
                now, unchecked, isPartial(set), inputs);
    }

    /**
     * Drops each finding whose rule lists a rule id that raised something in this round (any bag). The check runs
     * after every bag is done, so the order of the bags does not matter, and a held-back rule gets no row.
     */
    static java.util.List<dev.mcstatus.watchtower.core.rulebook.Finding> heldBack(
            java.util.List<dev.mcstatus.watchtower.core.rulebook.Finding> found, Findings findings) {
        java.util.Map<String, java.util.List<String>> lists = new java.util.HashMap<>();
        for (dev.mcstatus.watchtower.core.rulebook.Rule r : findings.service().snapshot().sortedRules()) {
            if (!r.suppressIfRaised().isEmpty()) {
                lists.put(r.id(), r.suppressIfRaised());
            }
        }
        if (lists.isEmpty()) {
            return found;
        }
        java.util.Set<String> raised = new java.util.HashSet<>();
        for (dev.mcstatus.watchtower.core.rulebook.Finding f : found) {
            raised.add(f.ruleId());
        }
        return found.stream().filter(f -> {
            java.util.List<String> held = lists.get(f.ruleId());
            return held == null || held.stream().noneMatch(raised::contains);
        }).toList();
    }

    /**
     * A group switched off in the conf the rule service holds is a check turned off, so its rows close as
     * "check turned off" even when the live settings still read it as on (the conf was edited a moment ago).
     */
    static RuleFindingsSink.PassInputs withGroupSwitches(RuleFindingsSink.PassInputs inputs, FindingSet set,
            Findings findings) {
        DetectorSettings detectors = inputs.detectors();
        for (dev.mcstatus.watchtower.core.rulebook.Rule r : findings.service().snapshot().sortedRules()) {
            if (findings.service().groupOff(r)) {
                detectors = detectors.withGroupOff(r.group());
            }
        }
        return detectors == inputs.detectors() ? inputs : new RuleFindingsSink.PassInputs(detectors,
                inputs.backupTracking(), inputs.diskFillWarnDays(), inputs.limits());
    }

    /** True when the pass left rules out for time. Going just over the budget on the last rule is not partial. */
    public static boolean isPartial(FindingSet set) {
        return set.skipped().stream().anyMatch(r -> SkippedRule.BUDGET.equals(r.reason()));
    }
}
