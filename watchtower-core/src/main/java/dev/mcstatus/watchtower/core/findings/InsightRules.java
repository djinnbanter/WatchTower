package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The Insights seam. It is {@link AdviceRules}' pass for the {@code insights} kind: one rule pass per book,
 * the family of a finding is its rule id, and the answer per id is the matching rule with the highest priority.
 * The installed book answers first, then the built-in book, then the caller's {@link InsightFallback}, so a card
 * is never blanked. It never throws.
 *
 * <p>The severity stays the schema word ({@code critical}, {@code warning}, {@code info}), written into the
 * decision's data under {@code severity}. A rule may take it from a fact ({@code severity: {from: fact,
 * fallback: info}}); the runner works that out before this class sees it. A rule whose severity is not a schema
 * word keeps its frozen answer. A rule answers only for its own id: an id asked for but with no firing rule
 * gets its fallback, which may itself say "no card" by answering {@link AdviceDecision#none()}.
 *
 * <p>Hide path (R15b spec 5.9): an installed or official rule that wins with {@code severity: none} answers
 * {@link AdviceDecision#none()}, so the card is not shown. A built-in rule with {@code severity: none} keeps the
 * frozen answer, as before. The server scope rides on the bag ({@link Facts#scope()}); callers build it from the
 * running server's meta.
 */
public final class InsightRules {

    private static final String KIND = "insights";

    /** The word a winning installed or official rule uses to hide its card. */
    private static final String HIDE = "none";

    /** What a built-in {@code none} is turned into: not a schema word, so the frozen answer stays. */
    private static final String BUILTIN_NONE = "none (built-in)";

    static final AdviceRules.Kind INSIGHT = new AdviceRules.Kind(KIND, f -> f.ruleId(), InsightRules::insightSeverity);

    private InsightRules() {
    }

    /** One answer per asked rule id, from one rule pass per book. Never throws, never null. */
    public static Map<String, AdviceDecision> decideAll(Facts bag, Set<String> ruleIds, InsightFallback fallback,
                                                        LimitResolver limits) {
        return decideAll(AdviceRules.liveService(), null, ruleIds, bag, fallback,
                AdviceRules.passWith(limits, KIND));
    }

    /** Same, with the books and the pass given. A null {@code local} means none installed. */
    static Map<String, AdviceDecision> decideAll(RulebookService local, RulebookService builtin,
                                                 Set<String> ruleIds, Facts bag, InsightFallback fallback,
                                                 AdviceRules.Pass pass) {
        AdviceFallback asAdvice = fallback == null ? null : fallback::answer;
        Map<String, AdviceDecision> all = AdviceRules.decideAll(INSIGHT, local, builtin, ruleIds, bag, asAdvice,
                hidingPass(pass));
        Map<String, AdviceDecision> out = new LinkedHashMap<>();
        all.forEach((id, d) -> out.put(id, hides(d) ? AdviceDecision.none() : d));
        return out;
    }

    /** True when a rule (not the fallback) answered with the hide word. */
    private static boolean hides(AdviceDecision d) {
        return d != null && !d.fromFallback() && HIDE.equals(d.data().get("severity"));
    }

    /**
     * The given pass, with each built-in finding whose severity is {@code none} given a word that is not a schema
     * word, so a built-in rule never hides a card. Installed and official findings pass through unchanged.
     */
    private static AdviceRules.Pass hidingPass(AdviceRules.Pass pass) {
        return (service, bag) -> {
            List<Finding> found = pass.run(service, bag);
            if (found == null) {
                return null;
            }
            List<Finding> out = new ArrayList<>(found.size());
            for (Finding f : found) {
                out.add(builtinNone(f) ? withSeverity(f, BUILTIN_NONE) : f);
            }
            return out;
        };
    }

    private static boolean builtinNone(Finding f) {
        return f != null && f.source() == Source.BUILTIN && f.result().get("severity") instanceof String s
                && HIDE.equals(s.trim());
    }

    private static Finding withSeverity(Finding f, String severity) {
        Map<String, Object> result = new LinkedHashMap<>(f.result());
        result.put("severity", severity);
        return new Finding(f.ruleId(), f.showsOn(), f.priority(), result, f.text(), f.data(), f.source(),
                f.rulebookVersion(), f.matchedFacts(), f.summaryUsesRawText());
    }

    /** The insight severity: a schema word, or {@code none} (the hide word); null for any other word. */
    private static String insightSeverity(String word) {
        if (word != null && HIDE.equals(word.trim())) {
            return HIDE;
        }
        return schemaSeverity(word);
    }

    /** The schema severity word, unchanged; null for any other word ({@code warn} is not one). */
    static String schemaSeverity(String word) {
        if (word == null) {
            return null;
        }
        return switch (word.trim()) {
            case "critical" -> "critical";
            case "warning" -> "warning";
            case "info" -> "info";
            default -> null;
        };
    }
}
