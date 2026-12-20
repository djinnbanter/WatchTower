package dev.mcstatus.watchtower.core.analyze.frozen;

import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Today's Java answer for the report's server, log, session and crash rows (R15b task 6), used only when no
 * rulebook can decide an id (a broken or missing book, a time-out, a stall, the budget). The conditions are the
 * ones {@code FactsBuilder} raised these rows with before they moved into rules, read from the report bag. A fact
 * that is absent makes its test false, as it does in a rule. The 30-minute gap of the second abnormal-stop branch
 * has no limit key (ruling D25) and stays a literal here and in the rule.
 */
public final class ReportServerFrozen {

    public static final String SERVER_DOWN = "issue.server.down";
    public static final String ABNORMAL_STOP = "issue.server.abnormal-stop";
    public static final String LOG_STALE = "issue.log.stale";
    public static final String SESSION_ATTACH = "issue.session.attach";
    public static final String SESSION_ATTACH_HISTORICAL = "issue.session.attach-historical";
    public static final String OOM = "issue.memory.oom";
    public static final String CRASH_REPORT = "issue.crash.report-waiting";

    /** The rule ids this family asks the seam, in raiser order. */
    public static final Set<String> IDS = java.util.Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            SERVER_DOWN, ABNORMAL_STOP, LOG_STALE, SESSION_ATTACH, SESSION_ATTACH_HISTORICAL, OOM, CRASH_REPORT)));

    public static final String JAVA_DOWN = "report.server.java_down";
    public static final String JAVA_RUNNING = "report.server.java_running";
    public static final String LOG_ACTIVITY = "report.server.log_activity";
    public static final String CLEAN_STOP = "report.server.clean_stop";
    public static final String LOG_GAP = "report.log.gap_minutes";
    public static final String PLAYERS = "report.players.online";
    public static final String LAST_LOG_TIME = "report.log.last_time_seen";
    public static final String SESSION_CLOSES = "report.session.close_count";
    public static final String SU_CRAFTY_CLOSES = "report.session.su_crafty_count";
    public static final String OOM_IN_LOG = "report.memory.oom_in_log";
    public static final String KERNEL_OOM = "report.memory.kernel_oom_count";
    public static final String UNREVIEWED_CRASHES = "report.crash.unreviewed_count";
    /** The memory steps worded for the owner's setup (a panel or a host); always present, the unknown steps when the setup is not known. */
    public static final String HOST_MEMORY_STEPS = "report.host.memory_steps";

    /** Every fact this family puts in its bag. */
    public static final Set<String> FACTS = Set.of(JAVA_DOWN, JAVA_RUNNING, LOG_ACTIVITY, CLEAN_STOP, LOG_GAP,
            LAST_LOG_TIME, SESSION_CLOSES, SU_CRAFTY_CLOSES, OOM_IN_LOG, KERNEL_OOM, UNREVIEWED_CRASHES, HOST_MEMORY_STEPS, PLAYERS);

    /** The gap after which a stopped server with no clean shutdown counts as an abnormal stop (no limit key). */
    static final double ABNORMAL_GAP_MINUTES = 30;

    private ReportServerFrozen() {
    }

    /**
     * Today's answer for {@code ruleId}: a fallback row with its severity, or {@link AdviceDecision#none()} for no
     * row. {@code logStaleMinutes} is the stale-log threshold the report reads ({@code thresholds.log_stale_minutes}).
     */
    public static AdviceDecision answer(String ruleId, Facts bag, double logStaleMinutes) {
        boolean row = switch (ruleId == null ? "" : ruleId) {
            case SERVER_DOWN -> yes(bag, JAVA_DOWN) && yes(bag, LOG_ACTIVITY) && yes(bag, CLEAN_STOP);
            case ABNORMAL_STOP -> (yes(bag, LOG_ACTIVITY) && yes(bag, JAVA_DOWN) && no(bag, CLEAN_STOP))
                    || (yes(bag, JAVA_DOWN) && above(bag, LOG_GAP, ABNORMAL_GAP_MINUTES) && no(bag, CLEAN_STOP));
            case LOG_STALE -> above(bag, LOG_GAP, logStaleMinutes) && yes(bag, JAVA_RUNNING) && playersNotZero(bag);
            case SESSION_ATTACH -> above(bag, SESSION_CLOSES, 0) && yes(bag, LAST_LOG_TIME) && yes(bag, JAVA_DOWN);
            case SESSION_ATTACH_HISTORICAL -> above(bag, SU_CRAFTY_CLOSES, 0) && yes(bag, JAVA_RUNNING);
            case OOM -> yes(bag, OOM_IN_LOG) || above(bag, KERNEL_OOM, 0);
            case CRASH_REPORT -> above(bag, UNREVIEWED_CRASHES, 0);
            default -> false;
        };
        if (!row) {
            return AdviceDecision.none();
        }
        String severity = switch (ruleId) {
            case SERVER_DOWN, LOG_STALE, SESSION_ATTACH, SESSION_ATTACH_HISTORICAL -> "warning";
            default -> "critical";
        };
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, "", "", Map.of("severity", severity));
    }

    /** Players online is a number and not 0 (-1 means the count is unknown, so the row stays). */
    private static boolean playersNotZero(Facts bag) {
        return bag != null && bag.get(PLAYERS).orElse(null) instanceof Number n && n.doubleValue() != 0;
    }

    private static boolean yes(Facts bag, String fact) {
        return bag != null && Boolean.TRUE.equals(bag.get(fact).orElse(null));
    }

    private static boolean no(Facts bag, String fact) {
        return bag != null && Boolean.FALSE.equals(bag.get(fact).orElse(null));
    }

    private static boolean above(Facts bag, String fact, double limit) {
        return bag != null && bag.get(fact).orElse(null) instanceof Number n && n.doubleValue() > limit;
    }
}
