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
 * R13 T13: whether each Spark recommendation exists, and its severity word, come from the {@code spark.*} rules.
 * The row text, ids, evidence, priorities and the ranking stay in {@link SparkRecommendationBuilder}. One rule
 * pass answers every family of one profile.
 *
 * <p>The frozen answer below is the pre-T13 Java logic. It decides a family when no rule does, when a rule's answer
 * is not one the family allows (a verdict word that is not the family's, a blank one, a severity that is not a row
 * word), and every family when a number is not finite.
 *
 * <p>The facts are the world facts of {@link SparkWorldRules} plus the capture mode, the world's entity count and
 * whether a Create mod is in the profile.
 */
public final class SparkRecRules {

    public static final String CAPTURE_REPEAT = "spark.rec-capture-repeat";
    public static final String INSPECT = "spark.rec-inspect-hotspots";
    public static final String SWAP = "spark.rec-check-swap";
    public static final String VIEW = "spark.rec-view-distance";
    public static final String SIMULATION = "spark.rec-simulation-distance";
    public static final String IDLE = "spark.rec-idle-timeout";
    public static final String BROADCAST = "spark.rec-entity-broadcast";
    public static final String CHAINED = "spark.rec-chained-neighbor-updates";

    /** Every family this class asks. */
    static final List<String> FAMILIES = List.of(CAPTURE_REPEAT, INSPECT, SWAP, VIEW, SIMULATION, IDLE, BROADCAST,
            CHAINED);

    /** The verdict word a family allows. A rule answer counts only when its verdict is this word. */
    private static final Map<String, String> WORD = Map.of(
            CAPTURE_REPEAT, "capture_repeat",
            INSPECT, "inspect_hotspots",
            SWAP, "check_swap",
            VIEW, "view_distance",
            SIMULATION, "simulation_distance",
            IDLE, "idle_timeout",
            BROADCAST, "entity_broadcast",
            CHAINED, "chained_neighbor_updates");

    /** The numbers and flags the families read: the world's, plus what only these families need. */
    public record Inputs(SparkWorldRules.Inputs world, Integer worldEntities, boolean createPresent, boolean allocation) {
    }

    /** The facts this class adds to the world's. The capture mode is already declared by the profile rules. */
    public static Set<String> factNames() {
        return Set.of("spark.context.world_entities", "spark.source.create_present");
    }

    static Facts bag(Inputs in) {
        FactCatalogue catalogue = FactCatalogue.builtin();
        Facts.Builder b = SparkWorldRules.bag(in.world()).toBuilder(catalogue);
        b.put("spark.capture.is_allocation", in.allocation());
        if (in.worldEntities() != null) {
            b.put("spark.context.world_entities", (double) in.worldEntities());
        }
        b.put("spark.source.create_present", in.createPresent());
        return b.build();
    }

    /**
     * One answer per family; an empty verdict means the family prints nothing. A rule answer counts only when its
     * verdict is the family's word and its severity is a row word. The raw answers go in {@code sink} (keyed by
     * family) when it is not null.
     */
    public static Map<String, AdviceDecision> decide(Inputs in, LimitResolver limits, Map<String, AdviceDecision> sink) {
        SparkCuts cuts = SparkCuts.of(limits);
        AdviceFallback frozen = (family, facts) -> frozen(family, in, cuts);
        Map<String, AdviceDecision> raw = new LinkedHashMap<>();
        if (SparkWorldRules.nonFinite(in.world())) {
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
        if (!d.verdict().equals(WORD.get(family))) {
            return false;
        }
        Object sev = d.data().get("severity");
        return "critical".equals(sev) || "warn".equals(sev) || "info".equals(sev);
    }

    /** The pre-T13 Java answer for one family. */
    static AdviceDecision frozen(String family, Inputs in, SparkCuts cuts) {
        SparkWorldRules.Inputs w = in.world();
        String sev = "warn";
        boolean fires;
        switch (family) {
            case CAPTURE_REPEAT -> {
                sev = "info";
                fires = true;
            }
            case INSPECT -> {
                AdviceDecision hot = SparkWorldRules.frozen(SparkWorldRules.HOTSPOTS, w, cuts);
                String variant = SparkWorldRules.variant(hot);
                fires = SparkWorldRules.fires(hot) && variant != null && !variant.startsWith("quiet");
            }
            case SWAP -> {
                sev = "info";
                fires = w.swapUsed() != null && w.swapUsed() > 0;
            }
            default -> {
                boolean lagging = w.tps() != null && w.tps() < cuts.tpsWarn()
                        || w.msptP95OfContext() != null && w.msptP95OfContext() > cuts.msptWarn();
                fires = lagging && switch (family) {
                    case VIEW -> w.view() != null && w.view() >= 16;
                    case SIMULATION -> w.simulation() != null && w.simulation() >= 12;
                    case IDLE -> w.idle() != null && w.idle() == 0
                            && SparkWorldRules.fires(SparkWorldRules.frozen(SparkWorldRules.UNATTENDED, w, cuts));
                    case BROADCAST -> w.broadcast() != null && w.broadcast() >= 100
                            && w.view() != null && w.view() >= 14
                            && in.worldEntities() != null && in.worldEntities() >= 2000;
                    case CHAINED -> w.chained() != null && (w.chained() > 1_000_000 || w.chained() < 0);
                    default -> false;
                };
            }
        }
        if (!fires) {
            return AdviceDecision.none();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("severity", sev);
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, WORD.get(family), "", data);
    }

    /** The severity word on a decision: critical, warn or info. */
    public static String severity(AdviceDecision d) {
        return String.valueOf(d.data().get("severity"));
    }

    public static boolean fires(AdviceDecision d) {
        return d != null && !d.verdict().isEmpty();
    }
}
