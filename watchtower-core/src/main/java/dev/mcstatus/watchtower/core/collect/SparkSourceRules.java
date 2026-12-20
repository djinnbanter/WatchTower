package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilder;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceFallback;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * R13 T10: the source-family decisions for one mod come from the {@code spark.*} rules (own share, involvement,
 * Create presence, log rows, the compare card). The row text, ids and evidence stay in
 * {@link SparkRecommendationBuilder}. The frozen answer below is the pre-T10 Java logic: it decides a family when
 * no rule does, when a rule's answer is not one the family allows, and every family when a number is not finite
 * (a fact bag cannot hold one).
 *
 * <p>Create wording is not chosen by a mod id here. The fact {@code spark.source.is_create} is true
 * when the mod is on {@code list.spark.create_mods}, which holds only {@code create}. The addons on
 * {@code list.mods.create_ecosystem} get no Create wording here.
 */
public final class SparkSourceRules {

    public static final String OWN_SHARE = "spark.own-share";
    public static final String INVOLVEMENT = "spark.involvement";
    public static final String CREATE_PRESENCE = "spark.create-presence";
    public static final String LOGS_OBSERVED = "spark.logs-observed";
    public static final String LOGS_REVIEW = "spark.logs-review";
    public static final String COMPARE = "spark.compare";

    /** The involvement cut of the high-involvement row. A literal that lives with its rule (D10), not retuned. */
    static final double INVOLVEMENT_CUT = 40;
    /** The involvement cut that lets the Create compare card show below the own-share cut. */
    static final double CREATE_INVOLVEMENT_CUT = 25;

    private SparkSourceRules() {
    }

    /** What one candidate mod looks like. {@code involvement} is null when the rollup has none. */
    public record Mod(String modId, double ownPct, Double involvementPct, int logHits, boolean logSevere) {
        public static Mod of(String modId, double ownPct, Double involvementPct) {
            return new Mod(modId, ownPct, involvementPct, 0, false);
        }
    }

    /** The facts the source bag carries. A method, so the fact-supply check reads this list. */
    public static Set<String> factNames() {
        return new LinkedHashSet<>(java.util.List.of("spark.source.own_pct", "spark.source.involvement_pct",
                "spark.source.is_create", "spark.source.log_hits", "spark.source.log_severe"));
    }

    private static Map<String, String> words() {
        return Map.of(OWN_SHARE, "own_share", INVOLVEMENT, "involvement", CREATE_PRESENCE, "create_present",
                LOGS_OBSERVED, "mod_logs", LOGS_REVIEW, "log_review", COMPARE, "compare");
    }

    public static boolean isCreateMod(String modId, LimitResolver limits) {
        return modId != null && limits.list("list.spark.create_mods").contains(modId);
    }

    public static boolean isSableMod(String modId, LimitResolver limits) {
        return modId != null && limits.list("list.spark.sable_mods").contains(modId);
    }

    static Facts bag(Mod m, LimitResolver limits) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        if (Double.isFinite(m.ownPct())) {
            b.put("spark.source.own_pct", m.ownPct());
        }
        if (m.involvementPct() != null && Double.isFinite(m.involvementPct())) {
            b.put("spark.source.involvement_pct", m.involvementPct());
        }
        b.put("spark.source.is_create", isCreateMod(m.modId(), limits));
        b.put("spark.source.log_hits", (double) m.logHits());
        b.put("spark.source.log_severe", m.logSevere());
        return b.build();
    }

    private static boolean nonFinite(Mod m) {
        return !Double.isFinite(m.ownPct()) || (m.involvementPct() != null && !Double.isFinite(m.involvementPct()));
    }

    /**
     * The answers to use, one per asked family; an empty verdict means the family prints nothing. A rule answer
     * counts only when its verdict is the family's word and its severity is a row word. The raw answers go in
     * {@code sink} (key family plus ":" plus the mod id) when it is not null.
     */
    public static Map<String, AdviceDecision> decide(Mod m, Set<String> families, LimitResolver limits,
                                               Map<String, AdviceDecision> sink) {
        AdviceFallback frozen = (family, facts) -> frozen(family, m, limits);
        Map<String, AdviceDecision> raw = new LinkedHashMap<>();
        if (nonFinite(m)) {
            for (String family : families) {
                raw.put(family, frozen.answer(family, null));
            }
        } else {
            raw.putAll(AdviceRules.decideAll(bag(m, limits), new LinkedHashSet<>(families), frozen, limits));
        }
        Map<String, AdviceDecision> used = new LinkedHashMap<>();
        for (String family : families) {
            AdviceDecision answered = raw.get(family);
            if (sink != null) {
                sink.put(family + ":" + m.modId(), answered);
            }
            AdviceDecision d = answered != null && usable(family, answered)
                    ? answered : frozen(family, m, limits);
            used.put(family, bumped(family, d, m, limits));
        }
        return used;
    }

    private static boolean usable(String family, AdviceDecision d) {
        if (!words().getOrDefault(family, "?").equals(d.verdict())) {
            return false;
        }
        return validSeverity(d.data().get("severity"));
    }

    private static boolean validSeverity(Object sev) {
        return "critical".equals(sev) || "warn".equals(sev) || "info".equals(sev);
    }

    /** Own share and the compare card turn from info to warn at the warn cut (the spec's one-id split, 3.2). */
    private static AdviceDecision bumped(String family, AdviceDecision d, Mod m, LimitResolver limits) {
        if (d.verdict().isEmpty() || !(OWN_SHARE.equals(family) || COMPARE.equals(family))) {
            return d;
        }
        if ("info".equals(d.data().get("severity")) && m.ownPct() >= limits.value("limit.spark.own_share_warn_pct")) {
            Map<String, Object> data = new LinkedHashMap<>(d.data());
            data.put("severity", "warn");
            return new AdviceDecision(d.ruleId(), d.verdict(), d.action(), data);
        }
        return d;
    }

    /** The pre-T10 Java answer for one family. */
    static AdviceDecision frozen(String family, Mod m, LimitResolver limits) {
        double cut = limits.value("limit.spark.own_share_pct");
        double warn = limits.value("limit.spark.own_share_warn_pct");
        boolean eco = isCreateMod(m.modId(), limits);
        double inv = m.involvementPct() == null ? 0 : m.involvementPct();
        String sev = "info";
        boolean fires = false;
        switch (family) {
            case OWN_SHARE -> {
                fires = m.ownPct() >= cut;
                sev = m.ownPct() >= warn ? "warn" : "info";
            }
            case INVOLVEMENT -> fires = m.involvementPct() != null && m.involvementPct() >= INVOLVEMENT_CUT
                    && m.ownPct() < cut;
            case CREATE_PRESENCE -> fires = eco && m.ownPct() > 0 && m.ownPct() < cut;
            case LOGS_OBSERVED -> {
                fires = m.logHits() > 0;
                sev = "warn";
            }
            case LOGS_REVIEW -> {
                fires = m.logSevere();
                sev = "warn";
            }
            case COMPARE -> {
                fires = m.ownPct() >= cut || (eco && inv >= CREATE_INVOLVEMENT_CUT);
                sev = m.ownPct() >= warn ? "warn" : "info";
            }
            default -> {
            }
        }
        if (!fires) {
            return AdviceDecision.none();
        }
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, words().get(family), "", Map.of("severity", sev));
    }
}
