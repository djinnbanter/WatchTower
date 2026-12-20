package dev.mcstatus.watchtower.core.analyze.frozen;

import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Today's Java answer for the report's mod and security rows (R15b task 10): a known backdoor mod, mod update or
 * compat conflicts, and severe mod problems from the mod log advice. It is used only when no rulebook can decide an
 * id (a broken or missing book, a time-out, a stall, the budget). The conditions are the ones {@code FactsBuilder}
 * raised these rows with before they moved into rules, read from the report bag. A fact that is absent makes its
 * test false, as it does in a rule.
 *
 * <p>The report asks for these rows at three points, in this order: the backdoor scan ({@link #SECURITY_IDS}), the
 * conflicts in the mod recommendations ({@link #CONFLICT_IDS}), and the severe mod problems ({@link #LOAD_IDS}). The
 * backdoor row is one row for all flagged mods, with the first flag's sentence (first wins, ruling D27). A severe
 * problem is critical when the first one's category rank is 5 or more; that 5 has no limit key (ruling D25). A
 * conflict is a warning when a crash or a failed start confirms one of them, else info (LL4 G10).
 */
public final class ReportModFrozen {

    public static final String BACKDOOR = "issue.security.backdoor-mod";
    public static final String UPDATE_CONFLICT = "issue.mod.update-conflict";
    public static final String LOAD_FAILED = "issue.mod.load-failed";

    /** The id the backdoor scan asks. */
    public static final Set<String> SECURITY_IDS = ordered(BACKDOOR);
    /** The id the mod recommendations ask. */
    public static final Set<String> CONFLICT_IDS = ordered(UPDATE_CONFLICT);
    /** The id the severe mod problems ask. */
    public static final Set<String> LOAD_IDS = ordered(LOAD_FAILED);
    /** Every rule id of this family, in raiser order. */
    public static final Set<String> IDS = ordered(BACKDOOR, UPDATE_CONFLICT, LOAD_FAILED);

    public static final String SEVERE_COUNT = "report.mod.severe_count";
    public static final String FIRST_SEVERE_RANK = "report.mod.first_severe_rank";
    public static final String UPDATE_CONFLICT_COUNT = "report.mod.update_conflict_count";
    public static final String UPDATE_CONFLICT_CONFIRMED = "report.mod.update_conflict_confirmed";
    public static final String BACKDOOR_COUNT = "report.mod.backdoor_count";

    /** Every fact this family puts in its bags. */
    public static final Set<String> FACTS = Set.of(SEVERE_COUNT, FIRST_SEVERE_RANK, UPDATE_CONFLICT_COUNT,
            UPDATE_CONFLICT_CONFIRMED, BACKDOOR_COUNT);

    /** A severe problem whose category rank is at least this is critical (no limit key, D25). */
    public static final int CRITICAL_RANK = 5;

    private ReportModFrozen() {
    }

    /** Today's answer for {@code ruleId}: a fallback row with its severity, or {@link AdviceDecision#none()}. */
    public static AdviceDecision answer(String ruleId, Facts bag) {
        String severity = switch (ruleId == null ? "" : ruleId) {
            case BACKDOOR -> atLeast(bag, BACKDOOR_COUNT, 1) ? "critical" : "";
            case UPDATE_CONFLICT -> atLeast(bag, UPDATE_CONFLICT_COUNT, 1)
                    ? (atLeast(bag, UPDATE_CONFLICT_CONFIRMED, 1) ? "warning" : "info") : "";
            case LOAD_FAILED -> atLeast(bag, SEVERE_COUNT, 1)
                    ? (atLeast(bag, FIRST_SEVERE_RANK, CRITICAL_RANK) ? "critical" : "warning") : "";
            default -> "";
        };
        if (severity.isEmpty()) {
            return AdviceDecision.none();
        }
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, "", "", Map.of("severity", severity));
    }

    private static boolean atLeast(Facts bag, String fact, double limit) {
        return bag != null && bag.get(fact).orElse(null) instanceof Number n && n.doubleValue() >= limit;
    }

    private static Set<String> ordered(String... ids) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(List.of(ids)));
    }
}
