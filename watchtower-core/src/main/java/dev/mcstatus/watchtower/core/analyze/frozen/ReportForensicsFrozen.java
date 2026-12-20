package dev.mcstatus.watchtower.core.analyze.frozen;

import dev.mcstatus.watchtower.core.collect.ModForensicsCollector;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.ReportIssueFallback;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import java.util.Map;

/**
 * Today's Java answer for the three forensics report ids ({@link ModForensicsCollector}), copied unchanged from the
 * collector's old conditions. Asked only when no book could decide an id (R15b spec 5.2): a corrupt jar or a broken
 * config file gives a row, {@code info} while an unreviewed runtime crash exists and {@code warning} otherwise; a
 * class index that went stale after the report's rebuild gives an {@code info} row. Any other id, or no hit, is no
 * row ({@link AdviceDecision#none()}).
 */
public final class ReportForensicsFrozen implements ReportIssueFallback {

    public static final ReportForensicsFrozen INSTANCE = new ReportForensicsFrozen();

    private ReportForensicsFrozen() {
    }

    @Override
    public AdviceDecision answer(String ruleId, Facts bag) {
        if (ruleId == null || bag == null) {
            return AdviceDecision.none();
        }
        boolean activeRuntimeCrash = flag(bag, ModForensicsCollector.FACT_RUNTIME_CRASH_ACTIVE);
        return switch (ruleId) {
            case ModForensicsCollector.CORRUPT_JAR_ID ->
                    count(bag, ModForensicsCollector.FACT_CORRUPT_JAR_COUNT) >= 1
                            ? row(activeRuntimeCrash ? "info" : "warning") : AdviceDecision.none();
            case ModForensicsCollector.CONFIG_CORRUPT_ID ->
                    count(bag, ModForensicsCollector.FACT_CORRUPT_CONFIG_COUNT) >= 1
                            ? row(activeRuntimeCrash ? "info" : "warning") : AdviceDecision.none();
            case ModForensicsCollector.INDEX_STALE_ID ->
                    flag(bag, ModForensicsCollector.FACT_INDEX_STALE) ? row("info") : AdviceDecision.none();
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
