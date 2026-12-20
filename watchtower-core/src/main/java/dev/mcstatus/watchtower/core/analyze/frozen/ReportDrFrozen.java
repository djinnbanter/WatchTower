package dev.mcstatus.watchtower.core.analyze.frozen;

import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.ReportIssueFallback;
import dev.mcstatus.watchtower.core.report.dr.DrCrashLoopAnalyzer;
import dev.mcstatus.watchtower.core.report.dr.DrModListDiffAnalyzer;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import java.util.Map;

/**
 * Today's Java answer for the three DR bundle report ids ({@link DrCrashLoopAnalyzer}, {@link DrModListDiffAnalyzer}),
 * copied unchanged from the analyzers' old conditions. Asked only when no book could decide an id (R15b spec 5.2):
 * two or more restart attempts, or two or more attempts with failure signals, is a {@code critical} crash loop; a
 * failed attempt with no crash report is a {@code warning}; a changed mod set is a {@code warning}, or
 * {@code critical} when an added or updated mod is named in an issue already raised. Any other id, or no hit, is no
 * row ({@link AdviceDecision#none()}).
 */
public final class ReportDrFrozen implements ReportIssueFallback {

    public static final ReportDrFrozen INSTANCE = new ReportDrFrozen();

    private ReportDrFrozen() {
    }

    @Override
    public AdviceDecision answer(String ruleId, Facts bag) {
        if (ruleId == null || bag == null) {
            return AdviceDecision.none();
        }
        return switch (ruleId) {
            case DrCrashLoopAnalyzer.CRASH_LOOP_ID ->
                    count(bag, DrCrashLoopAnalyzer.FACT_RESTART_ATTEMPTS) >= 2
                            || count(bag, DrCrashLoopAnalyzer.FACT_FAILURE_ATTEMPTS) >= 2
                            ? row("critical") : AdviceDecision.none();
            case DrCrashLoopAnalyzer.REPORT_MISSING_ID ->
                    count(bag, DrCrashLoopAnalyzer.FACT_LOGS_ONLY_FAILURES) > 0 ? row("warning") : AdviceDecision.none();
            case DrModListDiffAnalyzer.SET_CHANGED_ID ->
                    count(bag, DrModListDiffAnalyzer.FACT_MODS_ADDED) > 0
                            || count(bag, DrModListDiffAnalyzer.FACT_MODS_REMOVED) > 0
                            || count(bag, DrModListDiffAnalyzer.FACT_MODS_UPDATED) > 0
                            ? row(flag(bag, DrModListDiffAnalyzer.FACT_CHANGED_MOD_IN_ISSUE) ? "critical" : "warning")
                            : AdviceDecision.none();
            default -> AdviceDecision.none();
        };
    }

    private static AdviceDecision row(String severity) {
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, "", "", Map.of("severity", severity));
    }

    private static double count(Facts bag, String name) {
        return bag.get(name).orElse(null) instanceof Number n ? n.doubleValue() : 0;
    }

    private static boolean flag(Facts bag, String name) {
        return Boolean.TRUE.equals(bag.get(name).orElse(null));
    }
}
