package dev.mcstatus.watchtower.core.analyze.frozen;

import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Today's Java answer for the report's backup rows (R15b task 8): not configured, not found and stale. It is used
 * only when no rulebook can decide an id (a broken or missing book, a time-out, a stall, the budget). The
 * conditions are the ones {@code FactsBuilder} raised these rows with before they moved into rules, read from the
 * report bag. A fact that is absent makes its test false, as it does in a rule.
 *
 * <p>Not found has three branches (no local archive, no external heartbeat, a failed external backup) and stale has
 * three (an old external backup, a stale local backup, no local backup in the last 24 hours). The report keeps one
 * row per id, the first branch's (ruling D27). The 24 hours has no limit key (ruling D25) and stays a literal here
 * and in the rule.
 */
public final class ReportBackupFrozen {

    public static final String NOT_CONFIGURED = "issue.backup.not-configured";
    public static final String NOT_FOUND = "issue.backup.not-found";
    public static final String STALE = "issue.backup.stale";

    /** The rule ids this family asks the seam, in raiser order. */
    public static final Set<String> IDS = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            NOT_CONFIGURED, NOT_FOUND, STALE)));

    public static final String TRACKING = "report.backup.tracking";
    public static final String CONFIGURED = "report.backup.configured";
    public static final String MODE = "report.backup.mode";
    public static final String LOCAL_STATUS = "report.backup.local_status";
    public static final String EXTERNAL_STATUS = "report.backup.external_status";
    public static final String SUPPRESS_LOCAL_NOT_FOUND = "report.backup.suppress_local_not_found";
    public static final String LOCAL_FRESH = "report.backup.local_fresh";
    public static final String EXTERNAL_FRESH = "report.backup.external_fresh";
    public static final String EXTERNAL_STALE = "report.backup.external_stale";
    public static final String LOCAL_STALE = "report.backup.local_stale";
    public static final String LOCAL_AGE_HOURS = "report.backup.local_age_hours";

    /** Every fact this family puts in its bag. */
    public static final Set<String> FACTS = Set.of(TRACKING, CONFIGURED, MODE, LOCAL_STATUS, EXTERNAL_STATUS,
            SUPPRESS_LOCAL_NOT_FOUND, LOCAL_FRESH, EXTERNAL_FRESH, EXTERNAL_STALE, LOCAL_STALE, LOCAL_AGE_HOURS);

    /** The age after which a local backup that is not flagged stale still counts as old, when no stale-hours limit is passed in. */
    static final double LOCAL_MAX_AGE_HOURS = 24.0;

    private ReportBackupFrozen() {
    }

    /** Today's answer for {@code ruleId}: a fallback warning row, or {@link AdviceDecision#none()} for no row. */
    public static AdviceDecision answer(String ruleId, Facts bag) {
        return answer(ruleId, bag, LOCAL_MAX_AGE_HOURS);
    }

    /** Same answer, with the age limit taken from {@code limit.backup.stale_hours}. */
    public static AdviceDecision answer(String ruleId, Facts bag, double staleHours) {
        boolean row = yes(bag, TRACKING) && switch (ruleId == null ? "" : ruleId) {
            case NOT_CONFIGURED -> yes(bag, CONFIGURED) && is(bag, MODE, "none");
            case NOT_FOUND -> localNotFound(bag) || externalMissing(bag) || externalFailed(bag);
            case STALE -> externalStale(bag) || localStale(bag) || localOld(bag, staleHours);
            default -> false;
        };
        if (!row) {
            return AdviceDecision.none();
        }
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, "", "", Map.of("severity", "warning"));
    }

    /** No local archive was found, and the external backup does not hide that. */
    public static boolean localNotFound(Facts bag) {
        return is(bag, LOCAL_STATUS, "not_found") && no(bag, SUPPRESS_LOCAL_NOT_FOUND);
    }

    /** External-only tracking, and no heartbeat has arrived. */
    public static boolean externalMissing(Facts bag) {
        return is(bag, EXTERNAL_STATUS, "missing") && is(bag, MODE, "external_only");
    }

    /** The external backup said it failed, and no fresh local backup covers for it. */
    public static boolean externalFailed(Facts bag) {
        return is(bag, EXTERNAL_STATUS, "failed") && no(bag, LOCAL_FRESH);
    }

    /** The external backup is old, no fresh local backup covers for it, and neither not-found branch took it. */
    public static boolean externalStale(Facts bag) {
        return yes(bag, EXTERNAL_STALE) && no(bag, LOCAL_FRESH) && !is(bag, EXTERNAL_STATUS, "failed")
                && !externalMissing(bag);
    }

    /** The local backup is flagged stale, and no fresh external backup covers for it. */
    public static boolean localStale(Facts bag) {
        return yes(bag, LOCAL_STALE) && no(bag, EXTERNAL_FRESH);
    }

    /** The local backup is not flagged stale but is over 24 hours old, and no fresh external backup covers for it. */
    public static boolean localOld(Facts bag) {
        return localOld(bag, LOCAL_MAX_AGE_HOURS);
    }

    /** The same, with the age limit given. */
    public static boolean localOld(Facts bag, double staleHours) {
        return no(bag, LOCAL_STALE) && above(bag, LOCAL_AGE_HOURS, staleHours) && no(bag, EXTERNAL_FRESH)
                && !is(bag, LOCAL_STATUS, "not_found") && !is(bag, LOCAL_STATUS, "unconfigured");
    }

    private static boolean yes(Facts bag, String fact) {
        return bag != null && Boolean.TRUE.equals(bag.get(fact).orElse(null));
    }

    private static boolean no(Facts bag, String fact) {
        return bag != null && Boolean.FALSE.equals(bag.get(fact).orElse(null));
    }

    private static boolean is(Facts bag, String fact, String value) {
        return bag != null && value.equals(bag.get(fact).orElse(null));
    }

    private static boolean above(Facts bag, String fact, double limit) {
        return bag != null && bag.get(fact).orElse(null) instanceof Number n && n.doubleValue() > limit;
    }
}
