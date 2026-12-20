package dev.mcstatus.watchtower.core.analyze.frozen;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.DiskProjectionAnalyzer;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Today's Java answer for the report's host-number rows (R15b task 7): disk, memory, lag, panel, reboot, disk fill,
 * out-of-memory kind and GC pressure. It is used only when no rulebook can decide an id (a broken or missing book, a
 * time-out, a stall, the budget). The conditions are the ones {@code FactsBuilder} raised these rows with before
 * they moved into rules, read from the report bag. A fact that is absent makes its test false, as it does in a rule.
 *
 * <p>The report asks the seam at three points, because the out-of-memory kind and the GC verdict are only known
 * after the crash summaries and the JVM health check: {@link #HOST_IDS}, then {@link #OOM_IDS}, then
 * {@link #GC_IDS}.
 */
public final class ReportHostFrozen {

    public static final String DISK_HIGH = "issue.disk.high";
    public static final String MEM_LOW = "issue.memory.low";
    public static final String CANT_KEEP_UP = "issue.lag.cant-keep-up";
    public static final String MSPT_NOW = "issue.lag.mspt-now";
    public static final String TPS_LOW = "issue.lag.tps-low";
    public static final String PANEL_DOWN = "issue.panel.down";
    public static final String MANUAL_REBOOT = "issue.host.manual-reboot";
    public static final String DISK_FILL = "issue.disk.fill-projected";
    public static final String OOM_NATIVE = "issue.memory.oom-native";
    public static final String OOM_HEAP = "issue.memory.oom-heap";
    public static final String OOM_METASPACE = "issue.memory.oom-metaspace";
    public static final String GC_PRESSURE = "issue.gc.pressure";

    /** The ids asked with the staging numbers, in raiser order. */
    public static final Set<String> HOST_IDS = ordered(DISK_HIGH, MEM_LOW, CANT_KEEP_UP, MSPT_NOW, TPS_LOW,
            PANEL_DOWN, MANUAL_REBOOT, DISK_FILL);
    /** The ids asked once the crash summaries have given the out-of-memory kind. */
    public static final Set<String> OOM_IDS = ordered(OOM_NATIVE, OOM_HEAP, OOM_METASPACE);
    /** The id asked once the JVM health check has run. */
    public static final Set<String> GC_IDS = ordered(GC_PRESSURE);
    /** Every rule id this family asks the seam, in raiser order. */
    public static final Set<String> IDS = ordered(DISK_HIGH, MEM_LOW, CANT_KEEP_UP, MSPT_NOW, TPS_LOW, PANEL_DOWN,
            MANUAL_REBOOT, DISK_FILL, OOM_NATIVE, OOM_HEAP, OOM_METASPACE, GC_PRESSURE);

    public static final String DISK_PCT = "report.disk.use_pct";
    public static final String MEM_AVAILABLE = "report.memory.available_gb";
    /** Free RAM as a share of the total; absent when the total is unknown or comes from a container limit (D11). */
    public static final String MEM_AVAILABLE_PCT = "report.memory.available_pct";
    public static final String CANT_KEEP_UP_SESSION = "report.lag.cant_keep_up_session";
    public static final String CANT_KEEP_UP_HISTORICAL = "report.lag.cant_keep_up_historical";
    public static final String MSPT = "report.lag.mspt_now";
    public static final String TPS = "report.lag.tps_now";
    public static final String PANEL_HAS_DAEMON = "report.panel.has_daemon";
    public static final String PANEL_RUNNING = "report.panel.running";
    public static final String PANEL_SUPPRESSED = "report.panel.suppressed";
    public static final String REBOOTS = "report.host.reboot_count";
    public static final String FILL_VERDICT = "report.disk.projection_verdict";
    public static final String FILL_DAYS = "report.disk.days_until_full";
    public static final String FILL_CONFIDENCE = "report.disk.projection_confidence";
    public static final String OOM_KIND = "report.memory.oom_kind";
    public static final String GC_FLAGGED = "report.gc.pressure";
    /** The memory steps worded for the owner's setup; always present in the out-of-memory bag. */
    public static final String HOST_MEMORY_STEPS = "report.host.memory_steps";

    /** The facts put with the staging numbers. */
    public static final Set<String> HOST_FACTS = Set.of(DISK_PCT, MEM_AVAILABLE, MEM_AVAILABLE_PCT, CANT_KEEP_UP_SESSION,
            CANT_KEEP_UP_HISTORICAL, MSPT, TPS, PANEL_HAS_DAEMON, PANEL_RUNNING, PANEL_SUPPRESSED, REBOOTS,
            FILL_VERDICT, FILL_DAYS, FILL_CONFIDENCE);
    /** Every fact this family puts in its bags. */
    public static final Set<String> FACTS = Set.copyOf(union(HOST_FACTS, Set.of(OOM_KIND, GC_FLAGGED, HOST_MEMORY_STEPS)));

    /** The out-of-memory kind that gives the native row; "metaspace" gives its own row; any other kind gives the heap row. */
    static final String NATIVE = "native";
    static final String METASPACE = "metaspace";

    /**
     * The thresholds the report reads: the staging {@code thresholds.*} numbers, and the book's
     * {@code limit.disk.fill_warning_days}.
     */
    public record Limits(double diskWarnPct, double memWarnAvailGb, double memWarnAvailPct, int cantKeepUpWarn, double msptWarn,
                         double tpsWarn, double fillWarnDays, double fillWarningDays) {
    }

    private ReportHostFrozen() {
    }

    /** Today's answer for {@code ruleId}: a fallback row with its severity, or {@link AdviceDecision#none()}. */
    public static AdviceDecision answer(String ruleId, Facts bag, Limits limits) {
        String severity = switch (ruleId == null ? "" : ruleId) {
            case DISK_HIGH -> above(bag, DISK_PCT, 0) && atLeast(bag, DISK_PCT, limits.diskWarnPct()) ? "warning" : "";
            case MEM_LOW -> below(bag, MEM_AVAILABLE, limits.memWarnAvailGb())
                    && (number(bag, MEM_AVAILABLE_PCT) == null || below(bag, MEM_AVAILABLE_PCT, limits.memWarnAvailPct()))
                    ? "warning" : "";
            case CANT_KEEP_UP -> atLeast(bag, CANT_KEEP_UP_SESSION, limits.cantKeepUpWarn())
                    || atLeast(bag, CANT_KEEP_UP_HISTORICAL, limits.cantKeepUpWarn()) ? "warning" : "";
            case MSPT_NOW -> above(bag, MSPT, limits.msptWarn()) ? "warning" : "";
            case TPS_LOW -> below(bag, TPS, limits.tpsWarn()) ? "warning" : "";
            case PANEL_DOWN -> yes(bag, PANEL_HAS_DAEMON) && no(bag, PANEL_RUNNING) && no(bag, PANEL_SUPPRESSED)
                    ? "warning" : "";
            case MANUAL_REBOOT -> above(bag, REBOOTS, 0) ? "warning" : "";
            case DISK_FILL -> diskFill(bag, limits);
            case OOM_NATIVE -> NATIVE.equals(text(bag, OOM_KIND)) ? "critical" : "";
            case OOM_HEAP -> text(bag, OOM_KIND) != null && !NATIVE.equals(text(bag, OOM_KIND))
                    && !METASPACE.equals(text(bag, OOM_KIND)) ? "critical" : "";
            case OOM_METASPACE -> METASPACE.equals(text(bag, OOM_KIND)) ? "critical" : "";
            case GC_PRESSURE -> yes(bag, GC_FLAGGED) ? "warning" : "";
            default -> "";
        };
        if (severity.isEmpty()) {
            return AdviceDecision.none();
        }
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, "", "", Map.of("severity", severity));
    }

    /** The projection check the report ran, on the projection rebuilt from the bag. */
    private static String diskFill(Facts bag, Limits limits) {
        JsonObject projection = new JsonObject();
        if (text(bag, FILL_VERDICT) != null) {
            projection.addProperty("verdict", text(bag, FILL_VERDICT));
        }
        if (text(bag, FILL_CONFIDENCE) != null) {
            projection.addProperty("confidence", text(bag, FILL_CONFIDENCE));
        }
        Double days = number(bag, FILL_DAYS);
        if (days != null) {
            projection.addProperty("days_until_full", days);
        }
        if (!DiskProjectionAnalyzer.shouldRaiseIssue(projection, limits.fillWarnDays())) {
            return "";
        }
        return days != null && days <= limits.fillWarningDays() ? "warning" : "info";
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

    private static String text(Facts bag, String fact) {
        return bag != null && bag.get(fact).orElse(null) instanceof String s ? s : null;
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

    private static Set<String> ordered(String... ids) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(List.of(ids)));
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        Set<String> out = new LinkedHashSet<>(a);
        out.addAll(b);
        return out;
    }
}
