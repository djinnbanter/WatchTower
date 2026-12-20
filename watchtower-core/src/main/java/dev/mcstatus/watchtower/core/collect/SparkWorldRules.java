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
 * R13 T12: whether the entity, system, context, attribution and datapack findings exist, their severity word and
 * the wording variant they print come from the {@code spark.*} rules. The row text, ids and evidence stay in
 * {@link SparkRecommendationBuilder}. One rule pass answers every family of one profile.
 *
 * <p>The frozen answer below is the pre-T12 Java logic. It decides a family when no rule does, when a rule's answer
 * is not one the family allows (a verdict word that is not the family's, a blank one, a severity that is not a row
 * word, a variant the family does not print), and every family when a number is not finite (a fact bag cannot hold
 * one).
 *
 * <p>Four families have wording variants: the composition row, the concentration row, the hotspot row and the
 * CPU row. The rule says which variant by {@code data.variant}; the builder prints the wording of that variant.
 */
public final class SparkWorldRules {

    public static final String COMPOSITION = "spark.entity-composition";
    public static final String CONCENTRATION = "spark.entity-concentration";
    public static final String HOTSPOTS = "spark.entity-hotspots";
    public static final String DISTANT = "spark.entity-distant-hotspots";
    public static final String UNATTENDED = "spark.entity-unattended-hotspots";
    public static final String DATAPACKS = "spark.context-datapacks";
    public static final String UNRESOLVED = "spark.attribution-unresolved";
    public static final String CPU = "spark.system-cpu-pressure";
    public static final String TICK_VS_CPU = "spark.system-tick-vs-cpu";
    public static final String SWAP = "spark.system-swap-pressure";
    public static final String GC = "spark.system-gc-context";
    public static final String DISTANCE = "spark.context-distance-settings";
    public static final String IDLE = "spark.context-idle-timeout";
    public static final String BROADCAST = "spark.context-entity-broadcast";
    public static final String CHAINED = "spark.context-chained-neighbor-updates";
    public static final String SPECTATORS = "spark.context-spectators-generate-chunks";
    public static final String PLAYERS = "spark.context-players";

    /** Every family this class asks, in the order the builder reads them. */
    static final List<String> FAMILIES = List.of(COMPOSITION, CONCENTRATION, HOTSPOTS, DISTANT, UNATTENDED,
            DATAPACKS, PLAYERS, UNRESOLVED, CPU, TICK_VS_CPU, SWAP, GC, DISTANCE, IDLE, BROADCAST, CHAINED,
            SPECTATORS);

    /** The verdict word a family allows. A rule answer counts only when its verdict is this word. */
    private static final Map<String, String> WORD = Map.ofEntries(
            Map.entry(COMPOSITION, "entity_composition"),
            Map.entry(CONCENTRATION, "entity_concentration"),
            Map.entry(HOTSPOTS, "entity_hotspots"),
            Map.entry(DISTANT, "distant_hotspots"),
            Map.entry(UNATTENDED, "unattended_hotspots"),
            Map.entry(DATAPACKS, "datapack_context"),
            Map.entry(UNRESOLVED, "unresolved_attribution"),
            Map.entry(CPU, "cpu_pressure"),
            Map.entry(TICK_VS_CPU, "tick_vs_cpu"),
            Map.entry(SWAP, "swap_pressure"),
            Map.entry(GC, "gc_context"),
            Map.entry(DISTANCE, "distance_settings"),
            Map.entry(IDLE, "idle_timeout"),
            Map.entry(BROADCAST, "entity_broadcast"),
            Map.entry(CHAINED, "chained_neighbor_updates"),
            Map.entry(SPECTATORS, "spectators_generate_chunks"),
            Map.entry(PLAYERS, "player_context"));

    /** The wording variants of the families that have some. */
    private static final Map<String, Set<String>> VARIANTS = Map.of(
            COMPOSITION, Set.of("custom", "marker", "xp", "glue"),
            CONCENTRATION, Set.of("plain", "quiet"),
            HOTSPOTS, Set.of("plain", "marker", "quiet_plain", "quiet_marker"),
            CPU, Set.of("observed", "host_more"));

    private SparkWorldRules() {
    }

    /**
     * The scan of the hotspot list: how many busy chunks are far from every player, how many are in a dimension
     * with no player, the farthest distance and the cut that was used.
     */
    public record Scan(int distant, int unattended, Integer worstDistance, int threshold, Set<String> unattendedDimensions) {
    }

    /** The four limits of the hotspot scan. */
    public record ScanCuts(double floorEntities, double marginChunks, double minChunks, double noSettingChunks) {
        public static ScanCuts of(LimitResolver limits) {
            return new ScanCuts(
                    limits.value("limit.spark.hotspot_floor_entities"),
                    limits.value("limit.spark.distance_margin_chunks"),
                    limits.value("limit.spark.distance_min_chunks"),
                    limits.value("limit.spark.distance_no_setting_chunks"));
        }

        /** The distance, in chunks, from which a busy chunk counts as far from the players. */
        public int threshold(Integer viewDistance) {
            return viewDistance != null
                    ? (int) Math.max(viewDistance + marginChunks, minChunks)
                    : (int) noSettingChunks;
        }
    }

    /**
     * What the profile looks like to these families. A null number means the profile does not carry it.
     * {@code hotspotsPresent} is true when the hotspot list is a non-empty array; {@code hotspotIsMarker} is null
     * when it is not.
     */
    public record Inputs(Double xpItemsPct, Double gluePct, Double automationPct, Double markerPct, Double customPct,
                  Integer customCount,
                  String worldGrade, Integer players, Double msptTypical, Double msptP95,
                  Double top20Pct,
                  boolean hotspotsPresent, Integer hotspotTopCount, Integer hotspotTotal, Boolean hotspotIsMarker,
                  Scan scan,
                  Integer datapackTotal, Integer datapackWorldOrUnknown,
                  Double unresolvedPct,
                  Double cpuProcess, Double cpuHost, Double tps, Double msptP95OfContext,
                  Double swapUsed, Double swapTotal, Double gcCollections,
                  Integer view, Integer simulation, Integer idle, Integer broadcast, Integer chained,
                  Boolean spectatorsEnabled,
                  Double idlePct, Double ramUsedPct, Integer worldEntities) {

        /** Host load above the process load, in points; null unless both are known. */
        Double cpuGap() {
            return cpuProcess != null && cpuHost != null ? cpuHost - cpuProcess : null;
        }

        /** Swap in use as a share of the swap there is; zero when the total is not known. */
        Double swapShare() {
            if (swapUsed == null) {
                return null;
            }
            return swapTotal != null && swapTotal > 0 ? (swapUsed / swapTotal) * 100.0 : 0.0;
        }

        public boolean anyShare() {
            return xpItemsPct != null || gluePct != null || automationPct != null || markerPct != null
                    || customPct != null && customCount != null;
        }
    }

    /** The facts these families publish. A method, so the fact-supply check reads this list. */
    public static Set<String> factNames() {
        return new LinkedHashSet<>(List.of(
                "spark.entity.xp_items_pct", "spark.entity.glue_pct", "spark.entity.automation_pct",
                "spark.entity.marker_pct", "spark.entity.custom_pct", "spark.entity.custom_count",
                "spark.entity.world_grade", "spark.entity.mspt_typical", "spark.entity.mspt_p95",
                "spark.entity.top20_pct",
                "spark.entity.hotspot_top_count", "spark.entity.hotspot_total", "spark.entity.hotspot_is_marker",
                "spark.entity.distant_count", "spark.entity.worst_distance", "spark.entity.unattended_count",
                "spark.datapacks.total", "spark.datapacks.world_or_unknown",
                "spark.attribution.unresolved_pct",
                "spark.system.cpu_process_pct", "spark.system.cpu_host_pct", "spark.system.cpu_gap_pct",
                "spark.system.tps_1m", "spark.system.mspt_p95_1m",
                "spark.system.swap_used_gb", "spark.system.swap_share_pct", "spark.system.gc_collections",
                "spark.context.players", "spark.context.view_distance", "spark.context.simulation_distance",
                "spark.context.idle_timeout", "spark.context.broadcast_pct", "spark.context.chained_updates",
                "spark.context.spectators_enabled", "spark.capacity.idle_pct", "spark.system.ram_used_pct",
                "spark.context.world_entities"));
    }

    static Facts bag(Inputs in) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        putFinite(b, "spark.entity.xp_items_pct", in.xpItemsPct());
        putFinite(b, "spark.entity.glue_pct", in.gluePct());
        putFinite(b, "spark.entity.automation_pct", in.automationPct());
        putFinite(b, "spark.entity.marker_pct", in.markerPct());
        putFinite(b, "spark.entity.custom_pct", in.customPct());
        putInt(b, "spark.entity.custom_count", in.customCount());
        if (in.worldGrade() != null) {
            b.put("spark.entity.world_grade", in.worldGrade());
        }
        putFinite(b, "spark.entity.mspt_typical", in.msptTypical());
        putFinite(b, "spark.entity.mspt_p95", in.msptP95());
        putFinite(b, "spark.entity.top20_pct", in.top20Pct());
        if (in.hotspotsPresent()) {
            putInt(b, "spark.entity.hotspot_top_count", in.hotspotTopCount());
            putInt(b, "spark.entity.hotspot_total", in.hotspotTotal());
            if (in.hotspotIsMarker() != null) {
                b.put("spark.entity.hotspot_is_marker", in.hotspotIsMarker());
            }
            Scan s = in.scan();
            if (s != null) {
                b.put("spark.entity.distant_count", (double) s.distant());
                b.put("spark.entity.unattended_count", (double) s.unattended());
                putInt(b, "spark.entity.worst_distance", s.worstDistance());
            }
        }
        putInt(b, "spark.datapacks.total", in.datapackTotal());
        putInt(b, "spark.datapacks.world_or_unknown", in.datapackWorldOrUnknown());
        putFinite(b, "spark.attribution.unresolved_pct", in.unresolvedPct());
        putFinite(b, "spark.system.cpu_process_pct", in.cpuProcess());
        putFinite(b, "spark.system.cpu_host_pct", in.cpuHost());
        putFinite(b, "spark.system.cpu_gap_pct", in.cpuGap());
        putFinite(b, "spark.system.tps_1m", in.tps());
        putFinite(b, "spark.system.mspt_p95_1m", in.msptP95OfContext());
        putFinite(b, "spark.system.swap_used_gb", in.swapUsed());
        putFinite(b, "spark.system.swap_share_pct", in.swapShare());
        putFinite(b, "spark.system.gc_collections", in.gcCollections());
        putInt(b, "spark.context.players", in.players());
        putInt(b, "spark.context.view_distance", in.view());
        putInt(b, "spark.context.simulation_distance", in.simulation());
        putInt(b, "spark.context.idle_timeout", in.idle());
        putInt(b, "spark.context.broadcast_pct", in.broadcast());
        putInt(b, "spark.context.chained_updates", in.chained());
        if (in.spectatorsEnabled() != null) {
            b.put("spark.context.spectators_enabled", in.spectatorsEnabled());
        }
        putFinite(b, "spark.capacity.idle_pct", in.idlePct());
        putFinite(b, "spark.system.ram_used_pct", in.ramUsedPct());
        putInt(b, "spark.context.world_entities", in.worldEntities());
        return b.build();
    }

    private static void putFinite(Facts.Builder b, String name, Double value) {
        if (value != null && Double.isFinite(value)) {
            b.put(name, value);
        }
    }

    private static void putInt(Facts.Builder b, String name, Integer value) {
        if (value != null) {
            b.put(name, (double) value);
        }
    }

    static boolean nonFinite(Inputs in) {
        for (Double d : new Double[] {in.xpItemsPct(), in.gluePct(), in.automationPct(), in.markerPct(),
                in.customPct(), in.msptTypical(), in.msptP95(), in.top20Pct(), in.unresolvedPct(), in.cpuProcess(),
                in.cpuHost(), in.tps(), in.msptP95OfContext(), in.swapUsed(), in.swapTotal(), in.gcCollections(),
                in.idlePct(), in.ramUsedPct()}) {
            if (d != null && !Double.isFinite(d)) {
                return true;
            }
        }
        Double share = in.swapShare();
        return share != null && !Double.isFinite(share);
    }

    /**
     * One answer per family; an empty verdict means the family prints nothing. A rule answer counts only when its
     * verdict is one of the family's words, its severity is a row word and, where the family has variants, its
     * variant is one the family prints. The raw answers go in {@code sink} (keyed by family) when it is not null.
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
        if (!d.verdict().equals(WORD.get(family))) {
            return false;
        }
        Object sev = d.data().get("severity");
        if (!("critical".equals(sev) || "warn".equals(sev) || "info".equals(sev))) {
            return false;
        }
        Set<String> variants = VARIANTS.get(family);
        return variants == null || variants.contains(String.valueOf(d.data().get("variant")));
    }

    /** The pre-T12 Java answer for one family. */
    static AdviceDecision frozen(String family, Inputs in, SparkCuts cuts) {
        String sev = "info";
        String variant = null;
        boolean fires = false;
        switch (family) {
            case COMPOSITION -> {
                boolean xp = in.xpItemsPct() != null && in.xpItemsPct() >= 40;
                boolean glue = in.gluePct() != null && in.gluePct() >= 15;
                boolean auto = in.automationPct() != null && in.automationPct() >= 50;
                boolean marker = in.markerPct() != null && in.markerPct() >= 20;
                boolean custom = in.customPct() != null && in.customPct() >= 8
                        && in.customCount() != null && in.customCount() >= 80;
                variant = custom && !xp && !auto && !glue ? "custom"
                        : marker && !xp && !auto ? "marker"
                        : xp || auto ? "xp" : "glue";
                // Only the xp/automation row needs a crowd (500 loaded entities, sourced in the fact sheet).
                fires = (xp || glue || auto || marker || custom) && (!"xp".equals(variant) || crowd(in, 500));
                // A marker-heavy world is not a warning by itself, so the marker row stays info.
                sev = (xp || auto || custom) && !"marker".equals(variant) ? "warn" : "info";
            }
            case CONCENTRATION -> {
                fires = in.top20Pct() != null && in.top20Pct() >= 40;
                variant = quiet(in) ? "quiet" : "plain";
            }
            case HOTSPOTS -> {
                fires = in.hotspotsPresent()
                        && (in.hotspotTopCount() != null && in.hotspotTopCount() >= 100
                        || in.hotspotTotal() != null && in.hotspotTotal() >= 100);
                boolean quiet = quiet(in);
                boolean marker = Boolean.TRUE.equals(in.hotspotIsMarker());
                variant = quiet && marker ? "quiet_marker" : marker ? "marker" : quiet ? "quiet_plain" : "plain";
                sev = quiet || marker ? "info" : "warn";
            }
            case DISTANT -> fires = in.scan() != null && in.scan().distant() > 0 && in.scan().worstDistance() != null;
            case UNATTENDED -> {
                fires = in.scan() != null && in.scan().unattended() > 0 && !quiet(in);
                sev = "info";
            }
            case DATAPACKS -> fires = in.datapackTotal() != null && in.datapackWorldOrUnknown() != null
                    && in.datapackTotal() >= 8 && in.datapackWorldOrUnknown() >= 5;
            case UNRESOLVED -> fires = in.unresolvedPct() != null && in.unresolvedPct() >= 40
                    && in.idlePct() != null && in.idlePct() < 50;
            case CPU -> {
                fires = in.cpuProcess() != null && in.cpuHost() != null
                        && (in.cpuProcess() >= 80 || in.cpuHost() >= 90);
                variant = in.cpuHost() != null && in.cpuProcess() != null && in.cpuHost() - in.cpuProcess() >= 25
                        ? "host_more" : "observed";
                sev = "warn";
            }
            case TICK_VS_CPU -> fires = (in.tps() != null && in.tps() < cuts.tpsCritical()
                    || in.msptP95OfContext() != null && in.msptP95OfContext() > cuts.msptCritical())
                    && in.cpuProcess() != null && in.cpuProcess() < 55;
            case SWAP -> {
                fires = in.swapUsed() != null && in.swapUsed() > 0;
                Double share = in.swapShare();
                boolean heavy = share != null && share >= 25 || in.swapUsed() != null && in.swapUsed() >= 20;
                sev = fires && in.ramUsedPct() != null && in.ramUsedPct() >= 85 && heavy ? "warn" : "info";
            }
            case GC -> fires = in.gcCollections() != null && in.gcCollections() > 0;
            case DISTANCE -> fires = in.view() != null && in.view() >= 16
                    || in.simulation() != null && in.simulation() >= 12;
            case IDLE -> fires = in.idle() != null && in.idle() == 0;
            case BROADCAST -> fires = in.broadcast() != null && in.broadcast() >= 100
                    && in.view() != null && in.view() >= 16;
            case CHAINED -> fires = in.chained() != null && (in.chained() > 1_000_000 || in.chained() < 0);
            case SPECTATORS -> fires = Boolean.TRUE.equals(in.spectatorsEnabled());
            case PLAYERS -> fires = in.players() != null && in.players() >= 1
                    && (in.tps() != null || in.msptP95OfContext() != null);
            default -> {
            }
        }
        if (!fires) {
            return AdviceDecision.none();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("severity", sev);
        if (variant != null) {
            data.put("variant", variant);
        }
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, WORD.get(family), "", data);
    }

    /** The world has at least {@code floor} loaded entities. An unknown count never counts as a crowd. */
    private static boolean crowd(Inputs in, int floor) {
        return in.worldEntities() != null && in.worldEntities() >= floor;
    }

    /** A healthy world nobody is on and nothing is slow in. The pre-T12 test, over the same numbers. */
    private static boolean quiet(Inputs in) {
        return "healthy".equals(in.worldGrade()) && in.players() != null && in.players() <= 0
                && in.msptTypical() != null && in.msptTypical() <= 10
                && in.msptP95() != null && in.msptP95() <= 20;
    }

    /** The severity word on a decision: critical, warn or info. */
    public static String severity(AdviceDecision d) {
        return String.valueOf(d.data().get("severity"));
    }

    /** The wording variant on a decision, or null when the family has none. */
    public static String variant(AdviceDecision d) {
        Object v = d.data().get("variant");
        return v == null ? null : String.valueOf(v);
    }

    public static boolean fires(AdviceDecision d) {
        return d != null && !d.verdict().isEmpty();
    }
}
