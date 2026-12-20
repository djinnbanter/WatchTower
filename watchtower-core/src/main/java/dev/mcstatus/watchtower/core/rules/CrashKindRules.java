package dev.mcstatus.watchtower.core.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The built-in rules that decide a crash's {@code failure_kind}. The rules own the kind. The classifier only
 * senses facts and keeps the extraction (suspect, hints, details) for the rule that wins.
 *
 * <p>When several kind rules match, the one with the highest priority wins, and its id is the row's
 * {@code rule_id}. The table also names the category each kind belongs to.
 */
public final class CrashKindRules {

    /** Rules whose bare answer carries its id in the details, so the narrator can say what only they prove. */
    public static final java.util.Set<String> NARRATED_BY_RULE =
            java.util.Set.of("crash.mod.duplicate-registry-key", "crash.mod.intdyn-unbound");

    /** The rules whose answer names a mixin. The classifier drops them together when the text is about another mod. */
    public static final List<String> MIXIN_RULES =
            List.of("crash.mod.load-mixin", "crash.mod.load-mixin-conflict", "crash.mod.mixin-injection-failed");

    /** The rules of an error of the machine itself, and the short name of their texts. Such a row names no mod. */
    public static final Map<String, String> HOST_FILE_RULES = Map.of(
            "crash.host.disk-full", "disk_full",
            "crash.host.open-files", "open_files",
            "crash.host.file-access", "file_access");

    /** Rule id to the category its kind has always had. A rule listed here owns the kind when it matches. */
    private static final Map<String, String> CATEGORY = new HashMap<>();

    static {
        CATEGORY.put("crash.world.nbt-corrupt", "host_resource");
        CATEGORY.put("crash.world.data-file-corrupt", "host_resource");
        CATEGORY.put("crash.watchdog.pregen", "host_resource");
        CATEGORY.put("crash.watchdog.fired", "host_resource");
        CATEGORY.put("crash.host.resource", "host_resource");
        CATEGORY.put("crash.host.disk-full", "host_resource");
        CATEGORY.put("crash.host.open-files", "host_resource");
        CATEGORY.put("crash.host.file-access", "host_resource");
        CATEGORY.put("crash.mod.load-mixin", "mod");
        CATEGORY.put("crash.mod.load-mixin-conflict", "mod");
        CATEGORY.put("crash.mod.load-config", "mod");
        CATEGORY.put("crash.mod.load-asset", "mod");
        CATEGORY.put("crash.mod.load-duplicate", "mod");
        CATEGORY.put("crash.mod.load-provider-mismatch", "mod");
        CATEGORY.put("crash.mod.load-worldgen", "mod");
        CATEGORY.put("crash.mod.load-compat", "mod");
        CATEGORY.put("crash.mod.load-ecosystem", "mod");
        CATEGORY.put("crash.mod.load-kubejs-datapack", "mod");
        CATEGORY.put("crash.platform.mismatch", "loader");
        CATEGORY.put("crash.env.lock", "host_resource");
        CATEGORY.put("crash.mod.client-on-server", "mod");
        CATEGORY.put("crash.mod.load-dependency", "mod");
        CATEGORY.put("crash.mod.load-error", "mod");
        CATEGORY.put("crash.mod.load-script", "mod");
        CATEGORY.put("crash.mod.runtime", "mod");
        CATEGORY.put("crash.loader.failed", "loader");
        // LL2 #13-#20
        CATEGORY.put("crash.mod.mekanism-cap-cache", "mod");
        CATEGORY.put("crash.mod.carryon-potion", "mod");
        CATEGORY.put("crash.mod.intdyn-unbound", "mod");
        CATEGORY.put("crash.mod.quark-double-namespace", "mod");
        CATEGORY.put("crash.mod.kotlin-missing-library", "mod");
        CATEGORY.put("crash.mod.mixin-injection-failed", "mod");
        CATEGORY.put("crash.world.nbt-too-big", "host_resource");
        CATEGORY.put("crash.host.native-library-sable", "host_resource");
        CATEGORY.put("crash.client.manual-debug", "unknown");
        // LL4 task 12
        CATEGORY.put("crash.mod.duplicate-registry-key", "mod");
    }

    /** Closed category allowlist accepted from YAML meta.category opt-ins. */
    public static final java.util.Set<String> VALID_CATEGORIES =
            java.util.Set.of("host_resource", "mod", "loader", "unknown");

    private static volatile CrashRuleRegistry builtin;

    private CrashKindRules() {
    }

    public static String sanitizeCategory(String category) {
        return category != null && VALID_CATEGORIES.contains(category) ? category : "unknown";
    }

    public static boolean isKindRule(String ruleId) {
        return ruleId != null && CATEGORY.containsKey(ruleId);
    }

    public static boolean isKindRule(dev.mcstatus.watchtower.core.rulebook.Rule rule) {
        if (rule == null) {
            return false;
        }
        if (isKindRule(rule.id())) {
            return true;
        }
        String explicitCategory = rule.meta().get("category");
        Object type = rule.resultSpec().get("type");
        return explicitCategory != null && !explicitCategory.isBlank()
                && type != null && !String.valueOf(type).isBlank();
    }

    public static boolean isKindRule(CrashRuleModels.CrashRule rule) {
        return rule != null && (isKindRule(rule.id())
                || (rule.emit() != null && rule.emit().failureKind() != null && rule.emit().category() != null));
    }

    public static String categoryOf(String ruleId) {
        return CATEGORY.get(ruleId);
    }

    public static String categoryOf(CrashRuleModels.CrashRule rule) {
        if (rule == null) {
            return null;
        }
        if (CATEGORY.containsKey(rule.id())) {
            return CATEGORY.get(rule.id());
        }
        return rule.emit() != null && rule.emit().category() != null
                ? sanitizeCategory(rule.emit().category())
                : null;
    }

    /** The kind rule that set this final kind (highest priority among those), or null when none did. */
    public static CrashRuleEvaluator.Hit owner(List<CrashRuleEvaluator.Hit> hits, String finalKind) {
        CrashRuleEvaluator.Hit best = null;
        for (CrashRuleEvaluator.Hit hit : hits) {
            boolean kindRule = isKindRule(hit.ruleId()) || (hit.emit() != null && hit.emit().category() != null);
            if (kindRule && hit.emit().failureKind() != null
                    && hit.emit().failureKind().equals(finalKind)
                    && (best == null || hit.priority() > best.priority())) {
                best = hit;
            }
        }
        return best;
    }

    /** The built-in registry for callers with no live rulebook (the ops-cache scan, the narrator, the DR command line). */
    private static CrashRuleRegistry builtin() {
        CrashRuleRegistry r = builtin;
        if (r == null) {
            r = CrashRuleRegistry.load(null, true);
            builtin = r;
        }
        return r;
    }

    /** Test seam: swaps the built-in registry the static path uses. Null goes back to the jar's book. */
    static void useBuiltinForTest(CrashRuleRegistry registry) {
        builtin = registry;
    }

    /** Test seam: the registry the static path holds now (a reload would swap it). */
    static CrashRuleRegistry builtinNowForTest() {
        return builtin;
    }

    /**
     * Runs the built-in kind rules on one crash and returns the answer of the winning rule, or null when no
     * kind rule matches. {@code mods} may be null.
     */
    public static CrashClassifier.Classification classify(JsonObject crash, JsonArray mods,
                                                          CrashClassifier.Sensed sensed) {
        Ruled ruled = classifyRuled(crash, mods, sensed);
        return ruled != null ? ruled.classification() : null;
    }

    /** The winning kind rule's answer and its id. */
    public record Ruled(CrashClassifier.Classification classification, String ruleId) {
    }

    /**
     * Same as {@link #classify}, with the id of the rule that won. This path has no live rulebook, so it runs the
     * built-in one. A kind rule that hit the regex time limit three times is paused for a while and comes back on
     * its own, so the registry is not loaded again for it (a reload would start its count at zero and the rule
     * would never stay paused). The pause is said once in the log.
     */
    public static Ruled classifyRuled(JsonObject crash, JsonArray mods, CrashClassifier.Sensed sensed) {
        return classifyRuledRun(crash, mods, sensed).ruled();
    }

    /** The winning kind rule (null when none matched) and every crash finding the same engine run raised. */
    public record RuledRun(Ruled ruled, List<dev.mcstatus.watchtower.core.rulebook.Finding> findings) {
        public RuledRun {
            findings = findings == null ? List.of() : List.copyOf(findings);
        }
    }

    /** Same run as {@link #classifyRuled}, keeping the findings so the live scan can word the crash row. */
    public static RuledRun classifyRuledRun(JsonObject crash, JsonArray mods, CrashClassifier.Sensed sensed) {
        CrashRuleRegistry registry = builtin();
        CrashRuleEvaluator.EvalContext ctx = CrashRuleEvaluator.EvalContext.of(
                crash, null, mods, null, null, null, null, sensed);
        CrashRuleEvaluator.EngineRun run = CrashRuleEvaluator.runEngine(registry, ctx, null);
        if (run.ruleSwitchedOff()) {
            CrashRuleEvaluator.logRepeated(registry, "kind-rules.paused", "A built-in crash rule is paused after "
                    + "slow regex searches. It comes back on its own.", null);
        }
        return new RuledRun(decide(registry, run, sensed), run.findings());
    }

    /**
     * The kind rule that wins among the rules one engine run matched: the highest priority in the registry's built-in
     * pack. Its id is the row's {@code rule_id}, and its answer is the Java check's answer for that rule (suspect,
     * hints, details), or the bare kind when no check stands behind it. A rule whose answer the checks dropped (a mixin text
     * about another mod) never wins. Null when no kind rule matched.
     */
    public static Ruled decide(CrashRuleRegistry registry, CrashRuleEvaluator.EngineRun run,
                               CrashClassifier.Sensed sensed) {
        if (registry == null || run == null) {
            return null;
        }
        CrashRuleModels.CrashRule bestRule = null;
        String bestId = null;
        int bestPriority = Integer.MIN_VALUE;
        CrashRuleModels.EmitSpec bestEmit = null;
        for (CrashRuleModels.CrashRulePack pack : registry.packs()) {
            if (!pack.builtin()) {
                continue;
            }
            for (CrashRuleModels.CrashRule rule : pack.rules()) {
                if (isKindRule(rule) && run.matched().contains(rule.id()) && rule.priority() > bestPriority
                        && !sensed.dropped().contains(rule.id())) {
                    bestRule = rule;
                    bestId = rule.id();
                    bestPriority = rule.priority();
                    bestEmit = rule.emit();
                }
            }
        }
        if (bestId == null) {
            return null;
        }
        CrashClassifier.Classification candidate = sensed.candidates().get(bestId);
        if (candidate != null) {
            return new Ruled(candidate, bestId);
        }
        JsonObject bareDetails = new JsonObject();
        if (NARRATED_BY_RULE.contains(bestId)) {
            // The narrator has no rule id, and these two rules say a sentence of their own (LL4 task 12 round 3).
            bareDetails.addProperty("narrator_rule", bestId);
        }
        JsonArray fixHints = new JsonArray();
        if (bestEmit.category() != null) {
            if (bestEmit.fixHints() != null) {
                bestEmit.fixHints().forEach(fixHints::add);
            }
            if (bestEmit.ruleSummary() != null && !bestEmit.ruleSummary().isBlank()) {
                bareDetails.addProperty("dynamic_summary", bestEmit.ruleSummary());
            }
            if (bestEmit.ruleTitle() != null && !bestEmit.ruleTitle().isBlank()) {
                bareDetails.addProperty("dynamic_title", bestEmit.ruleTitle());
            }
            if (bestEmit.confidence() != null && !bestEmit.confidence().isBlank()) {
                bareDetails.addProperty("dynamic_confidence", bestEmit.confidence());
            }
        }
        return new Ruled(new CrashClassifier.Classification(categoryOf(bestRule), bestEmit.failureKind(), null,
                bestEmit.noBlame() ? null : sensed.primary(), null, fixHints, bareDetails), bestId);
    }
}
