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
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * R13 T11: whether the capture, tick, quality, timeline and capacity findings exist, and their severity word,
 * come from the {@code spark.*} rules. The row text, ids and evidence stay in {@link SparkRecommendationBuilder}.
 * One rule pass answers every family of one profile.
 *
 * <p>The frozen answer below is the pre-T11 Java logic. It decides a family when no rule does, when a rule's
 * answer is not one the family allows (a verdict word that is not the family's, a blank one, a severity that is not
 * a row word), and every family when a number is not finite (a fact bag cannot hold one).
 *
 * <p>The tick family has three rules of one family: a base rule (info) and two that win over it, so the one id
 * of the spec can still carry three severity words.
 */
public final class SparkProfileRules {

    public static final String CAPTURE_MODE = "spark.capture-mode";
    public static final String TICK_HEALTH = "spark.tick-health";
    public static final String SHORT_CAPTURE = "spark.quality-short-capture";
    public static final String STALE_CAPTURE = "spark.quality-stale-capture";
    public static final String TICK_FILTERED = "spark.quality-tick-filtered";
    public static final String LAG = "spark.timeline-lag";
    public static final String ENTITIES_ALIGNED = "spark.timeline-entities-aligned";
    public static final String CHUNKS_ALIGNED = "spark.timeline-chunks-aligned";
    public static final String IDLE_SHARE = "spark.capacity-idle-share";

    /** Every family this class asks, in the order the builder reads them. */
    static final List<String> FAMILIES = List.of(CAPTURE_MODE, TICK_HEALTH, SHORT_CAPTURE, STALE_CAPTURE,
            TICK_FILTERED, LAG, ENTITIES_ALIGNED, CHUNKS_ALIGNED, IDLE_SHARE);

    /** The verdict words a family allows. A rule answer counts only when its verdict is one of these. */
    private static final Map<String, Set<String>> WORDS = Map.of(
            CAPTURE_MODE, Set.of("capture_mode"),
            TICK_HEALTH, Set.of("tick_health"),
            SHORT_CAPTURE, Set.of("short_capture"),
            STALE_CAPTURE, Set.of("stale_capture"),
            TICK_FILTERED, Set.of("tick_filtered"),
            LAG, Set.of("sustained_lag", "isolated_lag"),
            ENTITIES_ALIGNED, Set.of("entities_aligned"),
            CHUNKS_ALIGNED, Set.of("chunks_aligned"),
            IDLE_SHARE, Set.of("idle_share"));

    private SparkProfileRules() {
    }

    /** The timeline numbers the rules read. Built once from the profile by the builder. */
    public record Timeline(int size, int breached, int worstIndex, double worstMspt, double minEntities,
                    double maxEntities,
                    int maxEntitiesIndex, double minChunks, double maxChunks, int maxChunksIndex) {
        /** Breached windows beyond half of the windows; above zero means a majority. */
        int breachedMajority() {
            return breached * 2 - size;
        }

        public boolean alignedPossible() {
            return size >= 2 && worstIndex >= 0;
        }

        boolean entitiesAtWorst() {
            return maxEntitiesIndex == worstIndex;
        }

        boolean chunksAtWorst() {
            return maxChunksIndex == worstIndex;
        }

        double entitiesRiseExcess() {
            return (maxEntities - minEntities) - Math.max(100, minEntities * 0.10);
        }

        double chunksRiseExcess() {
            return (maxChunks - minChunks) - Math.max(100, minChunks * 0.10);
        }
    }

    /**
     * What the profile looks like to these families. A null number means the profile does not carry it.
     * {@code timeline} is null when there is no (or an empty) timeline; {@code idlePct} is null when the profile
     * has no source rollups.
     */
    public record Inputs(boolean allocation, Double tps, Double msptP95, Double msptMax5m, Double durationSec,
                  Boolean fresh, Double tickThresholdMs, Timeline timeline, Double idlePct) {

        boolean tickAsked() {
            return !allocation && (tps != null || msptP95 != null || msptMax5m != null);
        }
    }

    /** The facts these families publish. A method, so the fact-supply check reads this list. */
    public static Set<String> factNames() {
        return new LinkedHashSet<>(List.of("spark.capture.is_allocation", "spark.tick.tps_1m",
                "spark.tick.mspt_p95_1m", "spark.tick.mspt_max_5m", "spark.quality.duration_sec",
                "spark.quality.is_fresh", "spark.quality.tick_threshold_ms", "spark.timeline.breached_windows",
                "spark.timeline.breached_majority", "spark.timeline.entities_at_worst",
                "spark.timeline.entities_rise_excess", "spark.timeline.chunks_at_worst",
                "spark.timeline.chunks_rise_excess", "spark.capacity.idle_pct", "spark.timeline.worst_mspt",
                "spark.timeline.total_windows"));
    }

    static Facts bag(Inputs in) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        b.put("spark.capture.is_allocation", in.allocation());
        if (in.tickAsked()) {
            putFinite(b, "spark.tick.tps_1m", in.tps());
            putFinite(b, "spark.tick.mspt_p95_1m", in.msptP95());
            putFinite(b, "spark.tick.mspt_max_5m", in.msptMax5m());
        }
        putFinite(b, "spark.quality.duration_sec", in.durationSec());
        if (in.fresh() != null) {
            b.put("spark.quality.is_fresh", in.fresh());
        }
        putFinite(b, "spark.quality.tick_threshold_ms", in.tickThresholdMs());
        Timeline t = in.timeline();
        if (t != null) {
            b.put("spark.timeline.breached_windows", (double) t.breached());
            b.put("spark.timeline.breached_majority", (double) t.breachedMajority());
            if (t.worstMspt() >= 0) {
                putFinite(b, "spark.timeline.worst_mspt", t.worstMspt());
            }
            b.put("spark.timeline.total_windows", (double) t.size());
            if (t.alignedPossible() && t.maxEntitiesIndex() >= 0) {
                b.put("spark.timeline.entities_at_worst", t.entitiesAtWorst());
                putFinite(b, "spark.timeline.entities_rise_excess", t.entitiesRiseExcess());
            }
            if (t.alignedPossible() && t.maxChunksIndex() >= 0) {
                b.put("spark.timeline.chunks_at_worst", t.chunksAtWorst());
                putFinite(b, "spark.timeline.chunks_rise_excess", t.chunksRiseExcess());
            }
        }
        putFinite(b, "spark.capacity.idle_pct", in.idlePct());
        return b.build();
    }

    private static void putFinite(Facts.Builder b, String name, Double value) {
        if (value != null && Double.isFinite(value)) {
            b.put(name, value);
        }
    }

    private static boolean nonFinite(Inputs in) {
        for (Double d : new Double[] {in.tps(), in.msptP95(), in.msptMax5m(), in.durationSec(), in.tickThresholdMs(),
                in.idlePct()}) {
            if (d != null && !Double.isFinite(d)) {
                return true;
            }
        }
        Timeline t = in.timeline();
        return t != null && in.timeline().alignedPossible()
                && (!Double.isFinite(t.entitiesRiseExcess()) && t.maxEntitiesIndex() >= 0
                || !Double.isFinite(t.chunksRiseExcess()) && t.maxChunksIndex() >= 0);
    }

    /**
     * One answer per family; an empty verdict means the family prints nothing. A rule answer counts only when its
     * verdict is one of the family's words and its severity is a row word. The raw answers go in {@code sink}
     * (keyed by family) when it is not null.
     */
    public static Map<String, AdviceDecision> decide(Inputs in, LimitResolver limits, Map<String, AdviceDecision> sink) {
        SparkCuts cuts = SparkCuts.of(limits);
        AdviceFallback frozen = (family, facts) -> frozen(family, in, cuts);
        Map<String, AdviceDecision> raw = new LinkedHashMap<>();
        if (nonFinite(in)) {
            for (String family : FAMILIES) {
                raw.put(family, frozen.answer(family, null));
            }
        } else {
            raw.putAll(AdviceRules.decideAll(bag(in), new LinkedHashSet<>(FAMILIES), frozen, limits));
        }
        Map<String, AdviceDecision> used = new LinkedHashMap<>();
        for (String family : FAMILIES) {
            AdviceDecision answered = raw.get(family);
            if (sink != null) {
                sink.put(family, answered);
            }
            used.put(family, answered != null && usable(family, answered) ? answered : frozen(family, in, cuts));
        }
        return used;
    }

    private static boolean usable(String family, AdviceDecision d) {
        if (!WORDS.getOrDefault(family, Set.of()).contains(d.verdict())) {
            return false;
        }
        Object sev = d.data().get("severity");
        return "critical".equals(sev) || "warn".equals(sev) || "info".equals(sev);
    }

    /** The pre-T11 Java answer for one family. */
    static AdviceDecision frozen(String family, Inputs in, SparkCuts cuts) {
        Timeline t = in.timeline();
        String word = null;
        String sev = "info";
        switch (family) {
            case CAPTURE_MODE -> word = "capture_mode";
            case TICK_HEALTH -> {
                if (in.tickAsked()) {
                    word = "tick_health";
                    sev = tickSeverity(in, cuts);
                }
            }
            case SHORT_CAPTURE -> {
                if (in.durationSec() != null && in.durationSec() < 30) {
                    word = "short_capture";
                    sev = "warn";
                }
            }
            case STALE_CAPTURE -> {
                if (in.fresh() != null && !in.fresh()) {
                    word = "stale_capture";
                }
            }
            case TICK_FILTERED -> {
                if (in.tickThresholdMs() != null && in.tickThresholdMs() > 0) {
                    word = "tick_filtered";
                }
            }
            case LAG -> {
                if (t != null && t.breached() > 0 && t.size() > 1) {
                    boolean sustained = t.breached() > 1 && t.breached() * 2 > t.size();
                    word = sustained ? "sustained_lag" : "isolated_lag";
                    sev = sustained ? "warn" : "info";
                }
            }
            case ENTITIES_ALIGNED -> {
                if (t != null && t.size() >= 5 && t.alignedPossible() && t.entitiesAtWorst()
                        && t.entitiesRiseExcess() >= 0) {
                    word = "entities_aligned";
                }
            }
            case CHUNKS_ALIGNED -> {
                if (t != null && t.size() >= 5 && t.alignedPossible() && t.chunksAtWorst() && t.chunksRiseExcess() >= 0) {
                    word = "chunks_aligned";
                }
            }
            case IDLE_SHARE -> {
                if (in.idlePct() != null && in.idlePct() >= 50) {
                    word = "idle_share";
                }
            }
            default -> {
            }
        }
        if (word == null) {
            return AdviceDecision.none();
        }
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, word, "", Map.of("severity", sev));
    }

    /** Critical, warn or info from the six tick limits, over the numbers the profile has. */
    static String tickSeverity(Inputs in, SparkCuts cuts) {
        Double tps = in.tps();
        Double mspt = in.msptP95();
        // One long tick is judged on the capture's own worst tick, not the platform 5 minute figure.
        Double max5m = in.timeline() != null && Double.isFinite(in.timeline().worstMspt())
                ? in.timeline().worstMspt() : null;
        boolean slowAlso = (tps != null && tps < cuts.tpsWarn()) || (mspt != null && mspt > cuts.msptWarn());
        if ((tps != null && tps < cuts.tpsCritical()) || (mspt != null && mspt > cuts.msptCritical())
                || (max5m != null && max5m >= cuts.hitchCriticalMs() && slowAlso)) {
            return "critical";
        }
        if ((tps != null && tps < cuts.tpsWarn()) || (mspt != null && mspt > cuts.msptWarn())
                || (max5m != null && max5m >= cuts.hitchWarnMs())) {
            return "warn";
        }
        return "info";
    }

    /** The severity word on a decision: critical, warn or info. */
    public static String severity(AdviceDecision d) {
        return String.valueOf(d.data().get("severity"));
    }

    public static boolean fires(AdviceDecision d) {
        return d != null && !d.verdict().isEmpty();
    }
}
