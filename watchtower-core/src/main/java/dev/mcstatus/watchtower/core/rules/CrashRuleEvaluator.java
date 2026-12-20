package dev.mcstatus.watchtower.core.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.analyze.FactsBuilder;
import dev.mcstatus.watchtower.core.analyze.ModListGate;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.findings.FactSet;
import dev.mcstatus.watchtower.core.findings.FindingSet;
import dev.mcstatus.watchtower.core.findings.SkippedRule;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.util.Json;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Evaluates YAML crash rules after Java {@link CrashClassifier}. Classifier-first merge policy.
 */
public final class CrashRuleEvaluator {

    private static final Logger LOG = Logger.getLogger(CrashRuleEvaluator.class.getName());

    private CrashRuleEvaluator() {
    }

    public record Hit(
            String ruleId,
            String packId,
            int priority,
            String matchedAt,
            CrashRuleModels.EmitSpec emit
    ) {
        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("rule_id", ruleId);
            o.addProperty("pack_id", packId);
            o.addProperty("priority", priority);
            o.addProperty("matched_at", matchedAt);
            JsonObject emitObj = new JsonObject();
            if (emit.failureKind() != null) {
                emitObj.addProperty("failure_kind", emit.failureKind());
            }
            if (emit.primaryModId() != null) {
                emitObj.addProperty("primary_mod_id", emit.primaryModId());
            }
            if (emit.confidence() != null) {
                emitObj.addProperty("confidence", emit.confidence());
            }
            if (emit.issueId() != null) {
                emitObj.addProperty("issue_id", emit.issueId());
            }
            if (!emit.fixHints().isEmpty()) {
                JsonArray hints = new JsonArray();
                for (String h : emit.fixHints()) {
                    hints.add(h);
                }
                emitObj.add("fix_hints", hints);
            }
            if (emit.override()) {
                emitObj.addProperty("override", true);
            }
            o.add("emit", emitObj);
            return o;
        }
    }

    public record EvalResult(
            List<Hit> hits,
            CrashClassifier.Classification merged,
            boolean kindChanged,
            List<Finding> findings
    ) {
        public EvalResult {
            hits = hits == null ? List.of() : List.copyOf(hits);
            findings = findings == null ? List.of() : List.copyOf(findings);
        }

        public EvalResult(List<Hit> hits, CrashClassifier.Classification merged, boolean kindChanged) {
            this(hits, merged, kindChanged, List.of());
        }
    }

    public record EvalContext(
            JsonObject crash,
            JsonObject summaryRow,
            JsonArray mods,
            JsonArray fmlIssues,
            String logLatest,
            String logStderr,
            String logPreCrash,
            ModListGate gate,
            CrashClassifier.Sensed sensed
    ) {
        public static EvalContext of(
                JsonObject crash,
                JsonObject summaryRow,
                JsonArray mods,
                JsonArray fmlIssues,
                String logLatest,
                String logStderr,
                String logPreCrash
        ) {
            return of(crash, summaryRow, mods, fmlIssues, logLatest, logStderr, logPreCrash, null);
        }

        /** Same as above, with what the Java checks already read off this crash. Null means "work it out here". */
        public static EvalContext of(
                JsonObject crash,
                JsonObject summaryRow,
                JsonArray mods,
                JsonArray fmlIssues,
                String logLatest,
                String logStderr,
                String logPreCrash,
                CrashClassifier.Sensed sensed
        ) {
            return new EvalContext(
                    crash,
                    summaryRow,
                    mods != null ? mods : new JsonArray(),
                    fmlIssues != null ? fmlIssues : new JsonArray(),
                    logLatest != null ? logLatest : "",
                    logStderr != null ? logStderr : "",
                    logPreCrash != null ? logPreCrash : "",
                    ModListGate.fromMods(mods),
                    sensed
            );
        }

        /** What the Java checks read off this crash; worked out from the crash and the mod list when not handed in. */
        public CrashClassifier.Sensed sensedOrCompute() {
            if (sensed != null) {
                return sensed;
            }
            return CrashClassifier.sense(crash == null ? new JsonObject() : crash,
                    new CrashClassifier.ClassifyContext(mods, dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex.empty(), false));
        }
    }

    public static EvalResult evaluate(
            CrashRuleRegistry registry,
            EvalContext ctx,
            CrashClassifier.Classification javaClass
    ) {
        return evaluate(registry, ctx, javaClass, new ServerScope("", ""));
    }

    /** Runs every rule in the rulebook engine, then merges the matches in the old rule order. On an unknown crash the highest-ranked pack picks the kind. */
    public static EvalResult evaluate(
            CrashRuleRegistry registry,
            EvalContext ctx,
            CrashClassifier.Classification javaClass,
            ServerScope scope
    ) {
        if (registry == null || javaClass == null) {
            return new EvalResult(List.of(), javaClass, false);
        }
        return evaluate(registry, javaClass, runEngine(registry, ctx, scope));
    }

    /**
     * One engine run of a registry on one crash: the ids that matched, their findings, and whether a rule was
     * found switched off by regex time-outs. A run that throws counts as nothing matched ({@code failed}); it is
     * logged once.
     */
    public record EngineRun(Set<String> matched, List<Finding> findings, boolean ruleSwitchedOff, boolean failed) {
        public EngineRun {
            matched = matched == null ? Set.of() : Set.copyOf(new LinkedHashSet<>(matched));
            findings = findings == null ? List.of() : List.copyOf(findings);
        }
    }

    /** Runs the registry's rules once on one crash. The crash path decides the kind and the hits from this one run. */
    public static EngineRun runEngine(CrashRuleRegistry registry, EvalContext ctx, ServerScope scope) {
        List<Finding> findings = new ArrayList<>();
        boolean[] flags = {false, false};
        Set<String> matched = matchedRuleIds(registry, ctx, scope, findings, flags);
        return new EngineRun(matched, findings, flags[0], flags[1]);
    }

    /** Merges an engine run that already happened into the classification, in the old rule order. */
    public static EvalResult evaluate(CrashRuleRegistry registry, CrashClassifier.Classification javaClass,
                                      EngineRun run) {
        if (registry == null || javaClass == null || run == null) {
            return new EvalResult(List.of(), javaClass, false);
        }
        String matchedAt = Instant.now().toString();
        List<Hit> hits = new ArrayList<>();
        CrashClassifier.Classification current = javaClass;
        int assignedPriority = Integer.MIN_VALUE;
        boolean kindChanged = false;

        List<Finding> runFindings = new ArrayList<>(run.findings());
        Set<String> matched = run.matched();
        // Walk the matches in the old listing order, so hints, override wipes and hit order stay as they were.
        CrashRuleEvaluator.Hit bestHit = null;
        CrashRuleModels.EmitSpec bestEmit = null;
        for (CrashRuleRegistry.ResolvedRule rr : registry.resolvedRules()) {
            if (!matched.contains(CrashRuleRegistry.engineId(rr))) {
                continue;
            }
            CrashRuleModels.EmitSpec emit = rr.rule().emit();
            int pri = rr.pack().priority() * 1000 + rr.rule().priority();
            Hit hit = new Hit(rr.rule().id(), rr.pack().id(), pri, matchedAt, emit);
            hits.add(hit);
            // The highest pack rank picks the kind; at equal rank the first in the old order stays.
            if (emit.failureKind() != null && !emit.failureKind().isBlank()
                    && (bestHit == null || pri > bestHit.priority())) {
                bestHit = hit;
                bestEmit = emit;
            }

            boolean canApplyKind = CrashClassifier.FK_UNKNOWN.equals(current.failureKind())
                    || (emit.override() && pri >= assignedPriority);
            if (canApplyKind && emit.failureKind() != null && !emit.failureKind().isBlank()) {
                current = mergeClassification(current, emit, emit.override());
                assignedPriority = pri;
                kindChanged = true;
            } else if (!emit.fixHints().isEmpty()) {
                current = appendHints(current, emit.fixHints(), false);
            }
        }
        // F14: on an unknown crash the higher-priority pack's kind wins. Only the kind changes; the hints
        // the walk gathered stay as they were.
        if (bestEmit != null && CrashClassifier.FK_UNKNOWN.equals(javaClass.failureKind())
                && !bestEmit.failureKind().equals(current.failureKind())) {
            current = mergeClassification(current, bestEmit, false);
            kindChanged = true;
        }
        return new EvalResult(hits, current, kindChanged, runFindings);
    }

    private static Set<String> matchedRuleIds(CrashRuleRegistry registry, EvalContext ctx, ServerScope scope,
            List<Finding> findingsOut, boolean[] flags) {
        Set<String> ids = new LinkedHashSet<>();
        try {
            Facts facts = FactsBuilder.crashFacts(ctx, scope == null ? new ServerScope("", "") : scope);
            // One call, one budget: the same entry every other rule kind runs through.
            FindingSet run = registry.findings().evaluate(FactSet.crashes(scope, List.of(facts)));
            for (Finding f : run.crash()) {
                ids.add(f.ruleId());
            }
            findingsOut.addAll(run.crash());
            logSkipped(registry, run);
            for (SkippedRule s : run.skipped()) {
                if (SkippedRule.SWITCHED_OFF.equals(s.reason())) {
                    flags[0] = true;
                }
            }
        } catch (RuntimeException e) {
            // A failing engine run means no rule matched; the crash keeps no rule hits from this run.
            logRepeated(registry, "run.failed", "Crash rules could not run (" + e.getClass().getName()
                    + "); the crash keeps no rule hits from this run.", e);
            flags[1] = true;
            ids.clear();
            findingsOut.clear();
        }
        return ids;
    }

    /** Logs the skips that mean a rule could not answer. A rule outside its scope or paused is normal. */
    static void logSkipped(CrashRuleRegistry registry, FindingSet run) {
        if (run.stats() != null && run.stats().budgetHit()) {
            logRepeated(registry, "run.partial", "Crash rules ran only in part (partial=true, skipped="
                    + run.skipped().size() + ").", null);
        }
        for (SkippedRule s : run.skipped()) {
            if (!(SkippedRule.UNKNOWN_FACT.equals(s.reason()) || SkippedRule.BUDGET.equals(s.reason())
                    || SkippedRule.ERROR.equals(s.reason()) || SkippedRule.TIMEOUT.equals(s.reason())
                    || SkippedRule.STALLED.equals(s.reason()))) {
                continue;
            }
            // RuleRunner already warned when the rule went on pause; the same sentence is not logged a second time.
            if (SkippedRule.TIMEOUT.equals(s.reason()) && s.message() != null && s.message().contains(" is paused for ")) {
                continue;
            }
            String key = s.ruleId() == null || s.ruleId().isEmpty() ? "run.skipped" : s.ruleId();
            logRepeated(registry, key, "A crash rule was skipped: " + s.message(), null);
        }
    }

    /**
     * Logs a failure the first time with its stack (when there is one), then one plain line for every 100th
     * repeat. Each key counts on its own, so one noisy rule does not hide another.
     */
    static void logRepeated(CrashRuleRegistry registry, String key, String message, Throwable cause) {
        long n = registry.noteFailure(key);
        if (n == 1) {
            if (cause != null) {
                LOG.log(java.util.logging.Level.WARNING, message, cause);
            } else {
                LOG.warning(message);
            }
        } else if ((n - 1) % 100 == 0) {
            LOG.warning(message + " (" + key + " has failed " + n + " times so far.)");
        }
    }

    private static CrashClassifier.Classification mergeClassification(
            CrashClassifier.Classification base,
            CrashRuleModels.EmitSpec emit,
            boolean wipeHints
    ) {
        String kind = emit.failureKind() != null ? emit.failureKind() : base.failureKind();
        String primary = emit.primaryModId() != null ? emit.primaryModId() : base.primaryModId();
        String suspect = primary != null ? primary : base.suspectModId();
        String category = categoryForKind(kind, base.category());
        JsonArray hints = wipeHints ? new JsonArray() : copyHints(base.fixHints());
        appendHintStrings(hints, emit.fixHints());
        JsonObject details = base.details() != null ? base.details().deepCopy() : new JsonObject();
        details.addProperty("crash_rule_emit", true);
        return new CrashClassifier.Classification(
                category, kind, suspect, primary, base.stallModId(), hints, details);
    }

    private static CrashClassifier.Classification appendHints(
            CrashClassifier.Classification base,
            List<String> extra,
            boolean wipe
    ) {
        JsonArray hints = wipe ? new JsonArray() : copyHints(base.fixHints());
        appendHintStrings(hints, extra);
        return new CrashClassifier.Classification(
                base.category(),
                base.failureKind(),
                base.suspectModId(),
                base.primaryModId(),
                base.stallModId(),
                hints,
                base.details() != null ? base.details().deepCopy() : new JsonObject());
    }

    private static JsonArray copyHints(JsonArray src) {
        JsonArray out = new JsonArray();
        if (src == null) {
            return out;
        }
        for (JsonElement el : src) {
            out.add(el.deepCopy());
        }
        return out;
    }

    private static void appendHintStrings(JsonArray hints, List<String> extra) {
        Set<String> seen = new LinkedHashSet<>();
        for (JsonElement el : hints) {
            if (el.isJsonPrimitive()) {
                seen.add(el.getAsString());
            }
        }
        for (String h : extra) {
            if (h != null && !h.isBlank() && seen.add(h)) {
                hints.add(h);
            }
        }
    }

    private static String categoryForKind(String kind, String fallback) {
        if (kind == null) {
            return fallback;
        }
        if (kind.startsWith("mod_")) {
            return "mod";
        }
        if (kind.startsWith("loader") || kind.contains("loader")) {
            return "loader";
        }
        if (kind.contains("host") || kind.contains("oom") || kind.contains("disk")) {
            return "host_resource";
        }
        return fallback != null ? fallback : "unknown";
    }

    public static String crashReportText(EvalContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append(Json.str(ctx.crash(), "summary", "")).append('\n');
        sb.append(Json.str(ctx.crash(), "description", "")).append('\n');
        sb.append(Json.str(ctx.crash(), "exception", "")).append('\n');
        sb.append(Json.str(ctx.crash(), "raw", "")).append('\n');
        sb.append(Json.str(ctx.crash(), "text", "")).append('\n');
        sb.append(stackText(ctx));
        if (ctx.summaryRow() != null) {
            sb.append(Json.str(ctx.summaryRow(), "summary", "")).append('\n');
            sb.append(Json.str(ctx.summaryRow(), "description", "")).append('\n');
        }
        return sb.toString();
    }

    public static String stackText(EvalContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append(Json.str(ctx.crash(), "stack", "")).append('\n');
        sb.append(Json.str(ctx.crash(), "stack_trace", "")).append('\n');
        if (ctx.crash() != null && ctx.crash().has("stack_frames") && ctx.crash().get("stack_frames").isJsonArray()) {
            for (JsonElement el : ctx.crash().getAsJsonArray("stack_frames")) {
                sb.append(el.isJsonPrimitive() ? el.getAsString() : el.toString()).append('\n');
            }
        }
        return sb.toString();
    }

}
