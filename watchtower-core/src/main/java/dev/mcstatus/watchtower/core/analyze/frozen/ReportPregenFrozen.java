package dev.mcstatus.watchtower.core.analyze.frozen;

import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Today's Java answer for the report's pregen rows (R15b task 9): the Distant Horizons stall and high-load rows, and
 * the Chunky stall, slow-rate, high-load and chunk-error rows. It is used only when no rulebook can decide an id (a
 * broken or missing book, a time-out, a stall, the budget). The conditions are the ones {@code FactsBuilder} raised
 * these rows with before they moved into rules, read from the report bag. A fact that is absent makes its test
 * false, as it does in a rule. The pregen facts are only put while the game runs and the pregen block is there.
 *
 * <p>The Chunky slow-rate and high-load rows are checked only when neither Chunky stall branch fired: Chunky is
 * running, its last progress line is known, and it logged progress within the stall limit. The stall has two
 * branches (running but quiet, or stopped and quiet or paused) and the slow rate has two (under the floor, or under
 * half the recent average); the report keeps one row per id, the first branch's (ruling D27). The one hour, the half
 * and the 10 minutes after a restart have no limit key (ruling D25) and stay literals here and in the rules.
 */
public final class ReportPregenFrozen {

    public static final String DH_STALL = "issue.pregen.dh-stall";
    public static final String DH_THROTTLE = "issue.pregen.dh-throttle";
    public static final String CHUNKY_STALL = "issue.pregen.chunky-stall";
    public static final String CHUNKY_DEGRADED = "issue.pregen.chunky-degraded";
    public static final String CHUNKY_THROTTLE = "issue.pregen.chunky-throttle";
    public static final String CHUNK_ERRORS = "issue.pregen.chunk-errors";

    /** The rule ids this family asks the seam, in raiser order. */
    public static final Set<String> IDS = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            DH_STALL, DH_THROTTLE, CHUNKY_STALL, CHUNKY_DEGRADED, CHUNKY_THROTTLE, CHUNK_ERRORS)));

    public static final String DH_HOURS_SINCE = "report.pregen.dh_hours_since";
    public static final String DH_PAUSED = "report.pregen.dh_paused";
    public static final String DH_ACTIVE = "report.pregen.dh_active";
    public static final String POST_RESTART_PAUSE = "report.pregen.post_restart_pause";
    public static final String CHUNKY_ACTIVE = "report.pregen.chunky_active";
    public static final String CHUNKY_PAUSED = "report.pregen.chunky_paused";
    public static final String CHUNKY_MINUTES_SINCE = "report.pregen.chunky_minutes_since";
    public static final String CHUNKY_HAS_LAST = "report.pregen.chunky_has_last";
    public static final String CHUNKY_RATE = "report.pregen.chunky_rate";
    public static final String CHUNKY_AVG_RATE = "report.pregen.chunky_avg_rate";
    public static final String CHUNKY_RATE_TO_AVG = "report.pregen.chunky_rate_to_avg";
    public static final String CHUNK_FAIL_COUNT = "report.pregen.chunk_fail_count";
    public static final String CPU_PCT = "report.host.cpu_pct";
    public static final String WORST_LAG = "report.lag.worst_ms";
    /** Players online; -1 means the count is unknown. Chunky's throttle row needs at least one player (D12). */
    public static final String PLAYERS_ONLINE = "report.players.online";

    /** Every fact this family puts in its bag. */
    public static final Set<String> FACTS = Set.of(DH_HOURS_SINCE, DH_PAUSED, DH_ACTIVE, POST_RESTART_PAUSE,
            CHUNKY_ACTIVE, CHUNKY_PAUSED, CHUNKY_MINUTES_SINCE, CHUNKY_HAS_LAST, CHUNKY_RATE, CHUNKY_AVG_RATE,
            CHUNKY_RATE_TO_AVG, CHUNK_FAIL_COUNT, CPU_PCT, WORST_LAG, PLAYERS_ONLINE);

    /** Hours of Distant Horizons quiet after which it counts as stalled (no limit key, D25). */
    static final double DH_STALL_HOURS = 1.0;
    /** A Chunky rate under this share of its recent average counts as slow (no limit key, D25). */
    static final double CHUNKY_AVG_SHARE = 0.5;

    /**
     * The thresholds the report reads, the staging {@code thresholds.*} numbers: the Chunky stall minutes, the
     * Chunky rate floor, the chunk-error count, the CPU percent and the tick lag that count as high load.
     */
    public record Limits(double chunkyStallMinutes, double chunkyDegradedCps, int chunkGenFailThreshold,
                         double cpuThrottlePct, double tickLagThrottleMs) {
    }

    private ReportPregenFrozen() {
    }

    /** Today's answer for {@code ruleId}: a fallback row with its severity, or {@link AdviceDecision#none()}. */
    public static AdviceDecision answer(String ruleId, Facts bag, Limits limits) {
        String severity = switch (ruleId == null ? "" : ruleId) {
            case DH_STALL -> dhStall(bag) ? "warning" : "";
            case DH_THROTTLE -> yes(bag, DH_ACTIVE) && highLoad(bag, limits) ? "warning" : "";
            case CHUNKY_STALL -> chunkyStallActive(bag, limits) || chunkyStallPaused(bag, limits) ? "warning" : "";
            case CHUNKY_DEGRADED -> chunkyDegradedFloor(bag, limits) || chunkyDegradedAvg(bag, limits)
                    ? "warning" : "";
            case CHUNKY_THROTTLE -> chunkyRunningWell(bag, limits) && highLoad(bag, limits) && playersNotZero(bag)
                    ? "warning" : "";
            case CHUNK_ERRORS -> yes(bag, CHUNKY_ACTIVE)
                    && atLeast(bag, CHUNK_FAIL_COUNT, limits.chunkGenFailThreshold()) ? "warning" : "";
            default -> "";
        };
        if (severity.isEmpty()) {
            return AdviceDecision.none();
        }
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, "", "", Map.of("severity", severity));
    }

    /** Distant Horizons is not running, is quiet for over an hour or paused, and not only paused by a restart. */
    static boolean dhStall(Facts bag) {
        return no(bag, DH_ACTIVE) && no(bag, POST_RESTART_PAUSE)
                && (above(bag, DH_HOURS_SINCE, DH_STALL_HOURS) || yes(bag, DH_PAUSED));
    }

    /** The CPU or the tick lag is over its high-load limit. */
    static boolean highLoad(Facts bag, Limits limits) {
        return above(bag, CPU_PCT, limits.cpuThrottlePct()) || above(bag, WORST_LAG, limits.tickLagThrottleMs());
    }

    /** Chunky is running but has logged no progress for longer than the stall limit. */
    public static boolean chunkyStallActive(Facts bag, Limits limits) {
        return yes(bag, CHUNKY_ACTIVE) && above(bag, CHUNKY_MINUTES_SINCE, limits.chunkyStallMinutes());
    }

    /** Chunky is not running, its last line is known, and it is quiet past the stall limit or paused. */
    public static boolean chunkyStallPaused(Facts bag, Limits limits) {
        return no(bag, CHUNKY_ACTIVE) && yes(bag, CHUNKY_HAS_LAST)
                && (above(bag, CHUNKY_MINUTES_SINCE, limits.chunkyStallMinutes()) || yes(bag, CHUNKY_PAUSED));
    }

    /** Neither stall branch fired, and Chunky is running with a known last line: the rate and load are checked. */
    static boolean chunkyRunningWell(Facts bag, Limits limits) {
        return yes(bag, CHUNKY_ACTIVE) && yes(bag, CHUNKY_HAS_LAST)
                && atMost(bag, CHUNKY_MINUTES_SINCE, limits.chunkyStallMinutes());
    }

    /** The Chunky rate is under the floor. */
    public static boolean chunkyDegradedFloor(Facts bag, Limits limits) {
        return chunkyRunningWell(bag, limits) && below(bag, CHUNKY_RATE, limits.chunkyDegradedCps());
    }

    /** The Chunky rate is under half its recent average. */
    public static boolean chunkyDegradedAvg(Facts bag, Limits limits) {
        return chunkyRunningWell(bag, limits) && above(bag, CHUNKY_AVG_RATE, 0)
                && below(bag, CHUNKY_RATE_TO_AVG, CHUNKY_AVG_SHARE);
    }

    private static boolean yes(Facts bag, String fact) {
        return bag != null && Boolean.TRUE.equals(bag.get(fact).orElse(null));
    }

    private static boolean no(Facts bag, String fact) {
        return bag != null && Boolean.FALSE.equals(bag.get(fact).orElse(null));
    }

    private static Double number(Facts bag, String fact) {
        return bag != null && bag.get(fact).orElse(null) instanceof Number n ? n.doubleValue() : null;
    }

    /** Players online is a number and not 0 (-1 means unknown, which keeps the row; an absent fact has no number and no row). */
    private static boolean playersNotZero(Facts bag) {
        Double v = number(bag, PLAYERS_ONLINE);
        return v != null && v != 0;
    }

    private static boolean above(Facts bag, String fact, double limit) {
        Double v = number(bag, fact);
        return v != null && v > limit;
    }

    private static boolean below(Facts bag, String fact, double limit) {
        Double v = number(bag, fact);
        return v != null && v < limit;
    }

    private static boolean atLeast(Facts bag, String fact, double limit) {
        Double v = number(bag, fact);
        return v != null && v >= limit;
    }

    private static boolean atMost(Facts bag, String fact, double limit) {
        Double v = number(bag, fact);
        return v != null && v <= limit;
    }
}
