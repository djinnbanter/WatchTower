package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine;
import dev.mcstatus.watchtower.core.findings.FactInputs;
import dev.mcstatus.watchtower.core.findings.FactSupply;
import dev.mcstatus.watchtower.core.findings.FindingSet;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.rulebook.AdviceOut;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.InsightsOut;
import dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Adds rule-made cards to a page answer: Insights cards after the built-in ones, advice cards in
 * {@code rule_advice}. A rule failure never breaks the page. With no installed rulebook the object is
 * left as it is. Rules run through {@link Findings}, the one entry for every kind of rule.
 */
public final class RuleCards {

    private static final AtomicBoolean LOGGED = new AtomicBoolean();

    private RuleCards() {
    }

    /** The scope of the running server, as far as the server context knows it. */
    public static ServerScope scopeOf(ServerContext server) {
        if (server == null) {
            return ServerScope.empty();
        }
        return new ServerScope(ModReportConfig.knownOrEmpty(server.minecraftVersion()), "neoforge",
                ModReportConfig.knownOrEmpty(server.loaderVersion()),
                ModReportConfig.knownOrEmpty(server.modVersion()));
    }

    public static void applyInsights(JsonObject analysis, ServerContext server) {
        applyInsights(analysis, liveFindings(), scopeOf(server));
    }

    public static void applyInsights(JsonObject analysis, Findings findings, ServerScope scope) {
        if (analysis == null || findings == null) {
            return;
        }
        try {
            FindingSet set = findings.evaluate(
                    FactSupply.build(new FactInputs(scope, null, analysis, null, List.of())));
            new RuleFindingsSink().toInsights(withoutBuiltinInsights(set.insights()), new InsightsOut(analysis));
        } catch (RuntimeException e) {
            logOnce(e);
        }
    }

    public static void applyAdvice(JsonObject meta, ServerContext server) {
        applyAdvice(meta, liveFindings(), scopeOf(server));
    }

    public static void applyAdvice(JsonObject meta, Findings findings, ServerScope scope) {
        if (meta == null || findings == null) {
            return;
        }
        try {
            FindingSet set = findings.evaluate(
                    FactSupply.build(new FactInputs(scope, null, null, meta, List.of())));
            new RuleFindingsSink().toAdvice(withoutBuiltinSeamAdvice(set.advice()), new AdviceOut(meta));
        } catch (RuntimeException e) {
            logOnce(e);
        }
    }

    /** Ids of the advice families the advisors read through the seam. Their built-in rules decide; they never make a card. */
    private static final List<String> SEAM_PREFIXES =
            List.of("advice.gc.", "advice.ram.", "advice.disk.", "advice.properties.", "advice.launch.",
                    "advice.restart.", "spark.");

    /**
     * Drops the built-in rules of the seam families, so moving an advisor's verdict into a rule adds no Overview
     * card. Official and local advice rules, and built-in rules of other families, still show.
     */
    private static List<Finding> withoutBuiltinSeamAdvice(List<Finding> advice) {
        List<Finding> kept = new ArrayList<>(advice.size());
        for (Finding f : advice) {
            boolean seam = f != null && f.source() == Source.BUILTIN && f.ruleId() != null
                    && SEAM_PREFIXES.stream().anyMatch(f.ruleId()::startsWith);
            if (!seam) {
                kept.add(f);
            }
        }
        return kept;
    }

    /**
     * Drops the insight findings that would show a card twice. The Insights engine reads the answer of every
     * built-in {@code insight.*} rule through the seam and builds the card itself, so those never append. It does
     * the same for any rule, from any book, whose id is a card Java builds: such a rule decides that card (shown or
     * not, how severe) and never adds a second one. Other official and local insight rules, and built-in rules with
     * any other id, still append.
     */
    private static List<Finding> withoutBuiltinInsights(List<Finding> insights) {
        java.util.Set<String> javaCards = new java.util.HashSet<>(PerformanceInsightEngine.javaCardIds());
        javaCards.addAll(PerformanceInsightEngine.correlationCardIds());
        javaCards.add(dev.mcstatus.watchtower.core.analyze.DiskIoLagAlign.INSIGHT_ID);
        List<Finding> kept = new ArrayList<>(insights.size());
        for (Finding f : insights) {
            boolean seam = f != null && f.ruleId() != null
                    && (javaCards.contains(f.ruleId())
                    || (f.source() == Source.BUILTIN && f.ruleId().startsWith("insight.")));
            if (!seam) {
                kept.add(f);
            }
        }
        return kept;
    }

    /** The entry over the installed rulebook, or null before startup installs it. */
    static Findings liveFindings() {
        return RulebookRuntime.isInstalled() ? Findings.live(RulebookRuntime.service()) : null;
    }

    private static void logOnce(RuntimeException e) {
        if (LOGGED.compareAndSet(false, true)) {
            try {
                ModRuntime.logger().warn("Rule-made cards skipped: {}", e.toString());
            } catch (RuntimeException ignored) {
                // The logger is not ready. The page still loads.
            }
        }
    }
}
