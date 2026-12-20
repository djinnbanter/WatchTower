package dev.mcstatus.watchtower.core.analyze;

import java.util.Locale;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceFallback;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Json;
import java.util.Set;

/**
 * Conservative RAM / {@code -Xmx} right-sizing advisor (1.1.2 + 1.1.26 envelope).
 * Wallet-framed; never raises RAM when the window GC verdict says tick/GC-bound,
 * and never pushes {@code -Xmx} past host/container headroom.
 */
public final class RamSizingAdvisor {

    public static final String VERDICT_INSUFFICIENT = "insufficient_data";
    public static final String VERDICT_OVER = "over_provisioned";
    public static final String VERDICT_UNDER = "under_provisioned";
    public static final String VERDICT_RIGHT = "right_sized";
    public static final String VERDICT_ENVELOPE_TIGHT = "envelope_tight";

    public static final String ENVELOPE_OK = "ok";
    public static final String ENVELOPE_LOW = "low";
    public static final String ENVELOPE_CRITICAL = "critical";
    public static final String ENVELOPE_UNKNOWN = "unknown";

    private RamSizingAdvisor() {
    }

    public static String classifyEnvelope(double hostMemGb, double xmxGb, LimitResolver limits) {
        if (Double.isNaN(hostMemGb) || hostMemGb <= 0 || Double.isNaN(xmxGb) || xmxGb <= 0) {
            return ENVELOPE_UNKNOWN;
        }
        double outside = hostMemGb - xmxGb;
        double frac = xmxGb / hostMemGb;
        if (frac >= limits.value("limit.ram.envelope_critical")
                || outside < limits.value("limit.ram.envelope_critical_outside_gb")) {
            return ENVELOPE_CRITICAL;
        }
        if (frac >= limits.value("limit.ram.envelope_low")
                || outside < limits.value("limit.ram.envelope_low_outside_gb")) {
            return ENVELOPE_LOW;
        }
        return ENVELOPE_OK;
    }

    public static double safeXmxMaxGb(double hostMemGb, LimitResolver limits) {
        if (Double.isNaN(hostMemGb) || hostMemGb <= 0) {
            return Double.NaN;
        }
        return Math.max(limits.value("limit.ram.envelope_safe_xmx_floor_gb"),
                Math.floor(hostMemGb * limits.value("limit.ram.envelope_safe_xmx_frac")));
    }

    /**
     * Compact live/Overview snapshot. When envelope is {@link #ENVELOPE_UNKNOWN}, only
     * {@code envelope} is set.
     */
    public static JsonObject envelopeSnapshot(
            double hostMemGb, double xmxGb, String ramSource, LimitResolver limits) {
        JsonObject o = new JsonObject();
        String env = classifyEnvelope(hostMemGb, xmxGb, limits);
        o.addProperty("envelope", env);
        if (!ENVELOPE_UNKNOWN.equals(env)) {
            o.addProperty("host_mem_gb", round2(hostMemGb));
            o.addProperty("xmx_gb", round2(xmxGb));
            o.addProperty("outside_headroom_gb", round2(hostMemGb - xmxGb));
            if (ramSource != null && !ramSource.isBlank()) {
                o.addProperty("ram_source", ramSource);
            }
        }
        return o;
    }

    /**
     * @param window          Insights window id ({@code 7d}/{@code 30d})
     * @param stats           heap window stats from {@link PerformanceInsightEngine#buildRamSizingStats}
     * @param xmxGb           current allocated heap (NaN if unknown)
     * @param xmxSource       {@code live} / {@code report} / {@code unknown}
     * @param gcVerdict       window-recomputed {@link GcAdvisor} verdict
     */
    public static JsonObject evaluate(
            String window,
            JsonObject stats,
            double xmxGb,
            String xmxSource,
            String gcVerdict,
            LimitResolver limits
    ) {
        return evaluate(window, stats, xmxGb, xmxSource, gcVerdict, Double.NaN, null, limits);
    }

    /**
     * @param hostMemGb host/container memory total (NaN if unknown)
     * @param ramSource {@code cgroup_v2} / {@code cgroup_v1} / {@code proc} / etc.
     */
    public static JsonObject evaluate(
            String window,
            JsonObject stats,
            double xmxGb,
            String xmxSource,
            String gcVerdict,
            double hostMemGb,
            String ramSource,
            LimitResolver limits
    ) {
        AdviceDecision d = decide(stats, xmxGb, gcVerdict, hostMemGb, limits);
        if (d.fromFallback()) {
            return frozenEvaluate(window, stats, xmxGb, xmxSource, gcVerdict, hostMemGb, ramSource, limits);
        }
        JsonObject out = new JsonObject();
        String win = window != null && !window.isBlank() ? window : "7d";
        out.addProperty("window", win);
        out.addProperty("gc_verdict_source", "window");

        boolean sufficient = stats != null && Json.bool(stats, "sufficient_data", false);
        out.addProperty("sufficient_data", sufficient);
        copyNum(out, stats, "sample_minutes");
        copyNum(out, stats, "span_days");
        copyNum(out, stats, "heap_used_gb_avg");
        copyNum(out, stats, "heap_used_gb_p95");
        copyNum(out, stats, "heap_used_gb_peak");
        copyNum(out, stats, "heap_pressure_pct_avg");
        copyNum(out, stats, "heap_pressure_pct_p95");
        copyNum(out, stats, "heap_pressure_pct_peak");

        String src = xmxSource != null && !xmxSource.isBlank() ? xmxSource : "unknown";
        out.addProperty("xmx_source", src);
        if (!Double.isNaN(xmxGb) && xmxGb > 0) {
            out.addProperty("xmx_gb", round2(xmxGb));
        }

        String gc = gcVerdict != null && !gcVerdict.isBlank() ? gcVerdict : GcAdvisor.VERDICT_HEALTHY;
        out.addProperty("gc_verdict", gc);

        String envelope = classifyEnvelope(hostMemGb, xmxGb, limits);
        out.addProperty("envelope", envelope);
        if (!ENVELOPE_UNKNOWN.equals(envelope)) {
            out.addProperty("host_mem_gb", round2(hostMemGb));
            out.addProperty("outside_headroom_gb", round2(hostMemGb - xmxGb));
            out.addProperty("ram_source", ramSource != null && !ramSource.isBlank() ? ramSource : "unknown");
        }

        double peak = Json.num(stats, "heap_used_gb_peak", Double.NaN);
        boolean xmxKnown = !Double.isNaN(xmxGb) && xmxGb > 0;
        boolean sized = xmxKnown && !Double.isNaN(peak);

        switch (d.verdict()) {
            case VERDICT_ENVELOPE_TIGHT -> {
                boolean tightHost = ENVELOPE_LOW.equals(envelope) || ENVELOPE_CRITICAL.equals(envelope);
                if (!tightHost && sized) {
                    // The under case that found the host short of room: it had the heap numbers first.
                    out.addProperty("headroom_gb", round2(Math.max(0, xmxGb - peak)));
                }
                String env = tightHost ? envelope : ENVELOPE_LOW;
                applyEnvelopeTight(out, hostMemGb, xmxGb, ramSource, env, limits);
            }
            case VERDICT_INSUFFICIENT -> {
                out.addProperty("verdict", VERDICT_INSUFFICIENT);
                out.addProperty("ram_upgrade_blocked", false);
                out.addProperty("advice", insufficientText(stats, limits));
            }
            case VERDICT_UNDER -> {
                out.addProperty("ram_upgrade_blocked", false);
                if (sized) {
                    out.addProperty("headroom_gb", round2(Math.max(0, xmxGb - peak)));
                    long min = Math.max(Math.round(Math.ceil(peak * 1.25)), Math.round(Math.ceil(xmxGb)));
                    long max = Math.max(min + 1, Math.round(Math.ceil(peak * 1.5)));
                    double safeMax = safeXmxMaxGb(hostMemGb, limits);
                    if (!Double.isNaN(safeMax)) {
                        long safe = Math.round(safeMax);
                        long floor = Math.round(Math.ceil(xmxGb));
                        min = Math.max(floor, Math.min(min, safe));
                        max = Math.max(floor, Math.min(max, safe));
                        if (max < min) {
                            max = min;
                        }
                    }
                    out.addProperty("verdict", VERDICT_UNDER);
                    out.addProperty("suggested_xmx_gb_min", min);
                    out.addProperty("suggested_xmx_gb_max", max);
                    out.addProperty("advice", RulebookText.say("text.advice.ram.under_range", RulebookText.values(
                            "peak", String.format(Locale.ROOT, "%.1f", peak),
                            "xmx", String.format(Locale.ROOT, "%.0f", xmxGb),
                            "min", String.format(Locale.ROOT, "%d", min),
                            "max", String.format(Locale.ROOT, "%d", max))));
                } else {
                    out.addProperty("verdict", VERDICT_UNDER);
                    out.addProperty("advice",
                            RulebookText.say("text.advice.ram.under_plain", RulebookText.values()));
                }
            }
            case VERDICT_OVER -> {
                out.addProperty("ram_upgrade_blocked", false);
                out.addProperty("headroom_gb", round2(Math.max(0, xmxGb - peak)));
                long soft = softTargetGb(peak, limits);
                long softMax = Math.min(Math.round(xmxGb) - 1, soft + 1);
                if (softMax < soft) {
                    softMax = soft;
                }
                out.addProperty("verdict", VERDICT_OVER);
                out.addProperty("suggested_xmx_gb_min", soft);
                out.addProperty("suggested_xmx_gb_max", softMax);
                out.addProperty("advice", RulebookText.say("text.advice.ram.over", RulebookText.values(
                        "peak", String.format(Locale.ROOT, "%.1f", peak),
                        "xmx", String.format(Locale.ROOT, "%.0f", xmxGb),
                        "soft", String.format(Locale.ROOT, "%d", soft))));
            }
            default -> {
                boolean blocked = Boolean.TRUE.equals(d.data().get("upgrade_blocked"));
                out.addProperty("ram_upgrade_blocked", blocked);
                if (sized) {
                    out.addProperty("headroom_gb", round2(Math.max(0, xmxGb - peak)));
                }
                out.addProperty("verdict", VERDICT_RIGHT);
                if (blocked) {
                    out.addProperty("advice", RulebookText.say(
                            GcAdvisor.VERDICT_SINGLE_THREAD.equals(gc)
                                    ? "text.advice.ram.blocked_single_thread"
                                    : "text.advice.ram.blocked_gc_flags", RulebookText.values()));
                } else if (sized) {
                    String id = "fine".equals(d.data().get("sizing_note"))
                            ? "text.advice.ram.right_fine" : "text.advice.ram.right_about";
                    out.addProperty("advice", RulebookText.say(id, RulebookText.values(
                            "peak", String.format(Locale.ROOT, "%.1f", peak),
                            "xmx", String.format(Locale.ROOT, "%.0f", xmxGb))));
                } else {
                    out.addProperty("advice",
                            RulebookText.say("text.advice.ram.right_plain", RulebookText.values()));
                }
            }
        }
        return out;
    }

    /** The advice family of the RAM rules ({@code advice.ram.*}). */
    static final String FAMILY = "ram";

    /** The facts {@link #ramBag} puts in the advice bag. Set here, so the fact-supply check reads this list. */
    public static Set<String> factNames() {
        return Set.of("gc.verdict", "ram.sufficient_data", "ram.envelope", "ram.safe_xmx_gb",
                "ram.pressure_p95_pct", "ram.peak_frac_of_xmx", "ram.safe_xmx_below_xmx",
                "ram.soft_target_at_or_above_xmx");
    }

    /**
     * The sentence for "not enough data". A window that spans long enough but holds too few readings gets its
     * own words; a window that is too short keeps the "7 days" sentence.
     */
    private static String insufficientText(JsonObject stats, LimitResolver limits) {
        double span = Json.num(stats, "span_days", Double.NaN);
        boolean spanOk = !Double.isNaN(span) && span + (1.0 / 24.0) >= limits.value("limit.ram.min_span_days");
        if (spanOk) {
            return RulebookText.say("text.advice.ram.insufficient_samples", RulebookText.values());
        }
        return RulebookText.say("text.advice.ram.insufficient_history", RulebookText.values());
    }

    /** The p95 heap pressure, or the average when there is no p95. NaN when neither is there. */
    private static double pressureP95(JsonObject stats) {
        double p = Json.num(stats, "heap_pressure_pct_p95", Double.NaN);
        return Double.isNaN(p) ? Json.num(stats, "heap_pressure_pct_avg", Double.NaN) : p;
    }

    /** The soft Xmx target: not under the floor, and 40 percent over the week's peak. */
    private static long softTargetGb(double peak, LimitResolver limits) {
        return Math.max(Math.round(limits.value("limit.ram.min_xmx_gb")), Math.round(Math.ceil(peak * 1.4)));
    }

    /**
     * The bag the RAM rules read. A missing number is left out, so a rule never sees a guess. The two
     * comparisons a rule cannot make itself (peak against Xmx, the safe cap against Xmx) are worked out here
     * and published as a ratio and as yes/no.
     */
    static Facts ramBag(JsonObject stats, double xmxGb, String gcVerdict, double hostMemGb, LimitResolver limits) {
        boolean xmxKnown = !Double.isNaN(xmxGb) && xmxGb > 0;
        double peak = Json.num(stats, "heap_used_gb_peak", Double.NaN);
        double pressure = pressureP95(stats);
        String gc = gcVerdict != null && !gcVerdict.isBlank() ? gcVerdict : GcAdvisor.VERDICT_HEALTHY;
        Facts.Builder b = Facts.builder(FactCatalogue.builtin())
                .put("gc.verdict", gc)
                .put("ram.sufficient_data", stats != null && Json.bool(stats, "sufficient_data", false))
                .put("ram.envelope", classifyEnvelope(hostMemGb, xmxGb, limits));
        AdviceBags.putFinite(b, "ram.pressure_p95_pct", pressure);
        double safeMax = safeXmxMaxGb(hostMemGb, limits);
        if (Double.isFinite(safeMax)) {
            b.put("ram.safe_xmx_gb", safeMax);
            if (xmxKnown) {
                // The safe cap wins over the ceil(Xmx) floor (RC A6): when even the smallest raise, ceil(Xmx), is
                // past the cap, the host cannot spare more heap.
                b.put("ram.safe_xmx_below_xmx", Math.round(safeMax) < Math.round(Math.ceil(xmxGb)));
            }
        }
        if (xmxKnown && Double.isFinite(peak) && Double.isFinite(xmxGb)) {
            AdviceBags.putFinite(b, "ram.peak_frac_of_xmx", peak / xmxGb);
            b.put("ram.soft_target_at_or_above_xmx", softTargetGb(peak, limits) >= Math.round(xmxGb));
        }
        return b.build();
    }

    /**
     * The RAM verdict, decided by the {@code advice.ram.*} rules. A fallback decision means no rule gave a
     * usable answer, and the caller uses today's whole answer. An answer is unusable when its verdict word is
     * blank or unknown, or when it needs a number the inputs do not have (an envelope verdict with no host
     * memory, an over verdict with no peak or Xmx).
     */
    static AdviceDecision decide(JsonObject stats, double xmxGb, String gcVerdict, double hostMemGb,
                                 LimitResolver limits) {
        Facts bag = ramBag(stats, xmxGb, gcVerdict, hostMemGb, limits);
        AdviceFallback none = (family, facts) -> AdviceDecision.none();
        AdviceDecision d = AdviceRules.decide(FAMILY, bag, none, limits);
        if (d.fromFallback() || !usable(d, stats, xmxGb, hostMemGb, limits)
                || AdviceBags.anyInfinite(xmxGb, hostMemGb, Json.num(stats, "heap_used_gb_peak", Double.NaN),
                pressureP95(stats))) {
            return AdviceDecision.none();
        }
        return d;
    }

    private static boolean usable(AdviceDecision d, JsonObject stats, double xmxGb, double hostMemGb,
                                  LimitResolver limits) {
        boolean xmxKnown = !Double.isNaN(xmxGb) && xmxGb > 0;
        return switch (d.verdict()) {
            case VERDICT_ENVELOPE_TIGHT -> xmxKnown && !Double.isNaN(safeXmxMaxGb(hostMemGb, limits));
            case VERDICT_OVER -> xmxKnown && !Double.isNaN(Json.num(stats, "heap_used_gb_peak", Double.NaN));
            case VERDICT_INSUFFICIENT, VERDICT_UNDER, VERDICT_RIGHT -> true;
            default -> false;
        };
    }

    /**
     * Today's RAM sizing, frozen. It is the answer of last resort for {@link #evaluate}, and the reference a
     * test compares the rules against. It goes with the Java audit (R15).
     */
    static JsonObject frozenEvaluate(
            String window,
            JsonObject stats,
            double xmxGb,
            String xmxSource,
            String gcVerdict,
            double hostMemGb,
            String ramSource,
            LimitResolver limits
    ) {
        double underPressureP95Min = limits.value("limit.ram.under_pressure_p95_min");
        double overPeakFrac = limits.value("limit.ram.over_peak_frac");
        double overPressureP95Max = limits.value("limit.ram.over_pressure_p95_max");
        JsonObject out = new JsonObject();
        String win = window != null && !window.isBlank() ? window : "7d";
        out.addProperty("window", win);
        out.addProperty("gc_verdict_source", "window");

        boolean sufficient = stats != null && Json.bool(stats, "sufficient_data", false);
        out.addProperty("sufficient_data", sufficient);
        copyNum(out, stats, "sample_minutes");
        copyNum(out, stats, "span_days");
        copyNum(out, stats, "heap_used_gb_avg");
        copyNum(out, stats, "heap_used_gb_p95");
        copyNum(out, stats, "heap_used_gb_peak");
        copyNum(out, stats, "heap_pressure_pct_avg");
        copyNum(out, stats, "heap_pressure_pct_p95");
        copyNum(out, stats, "heap_pressure_pct_peak");

        String src = xmxSource != null && !xmxSource.isBlank() ? xmxSource : "unknown";
        out.addProperty("xmx_source", src);
        if (!Double.isNaN(xmxGb) && xmxGb > 0) {
            out.addProperty("xmx_gb", round2(xmxGb));
        }

        String gc = gcVerdict != null && !gcVerdict.isBlank() ? gcVerdict : GcAdvisor.VERDICT_HEALTHY;
        out.addProperty("gc_verdict", gc);

        String envelope = classifyEnvelope(hostMemGb, xmxGb, limits);
        out.addProperty("envelope", envelope);
        if (!ENVELOPE_UNKNOWN.equals(envelope)) {
            out.addProperty("host_mem_gb", round2(hostMemGb));
            out.addProperty("outside_headroom_gb", round2(hostMemGb - xmxGb));
            out.addProperty("ram_source", ramSource != null && !ramSource.isBlank() ? ramSource : "unknown");
        }

        // Envelope does not need 7d heap history — tight host wins immediately.
        if (ENVELOPE_LOW.equals(envelope) || ENVELOPE_CRITICAL.equals(envelope)) {
            applyEnvelopeTight(out, hostMemGb, xmxGb, ramSource, envelope, limits);
            return out;
        }

        if (!sufficient) {
            out.addProperty("verdict", VERDICT_INSUFFICIENT);
            out.addProperty("ram_upgrade_blocked", false);
            out.addProperty("advice", insufficientText(stats, limits));
            return out;
        }

        double peak = Json.num(stats, "heap_used_gb_peak", Double.NaN);
        double pressureP95 = Json.num(stats, "heap_pressure_pct_p95", Double.NaN);
        if (Double.isNaN(pressureP95)) {
            pressureP95 = Json.num(stats, "heap_pressure_pct_avg", Double.NaN);
        }

        boolean upgradeBlocked = GcAdvisor.VERDICT_SINGLE_THREAD.equals(gc)
                || (GcAdvisor.VERDICT_GC_BOUND.equals(gc)
                && (Double.isNaN(pressureP95) || pressureP95 < underPressureP95Min));
        out.addProperty("ram_upgrade_blocked", upgradeBlocked);

        if (!Double.isNaN(xmxGb) && xmxGb > 0 && !Double.isNaN(peak)) {
            out.addProperty("headroom_gb", round2(Math.max(0, xmxGb - peak)));
        }

        if (upgradeBlocked) {
            out.addProperty("verdict", VERDICT_RIGHT);
            if (GcAdvisor.VERDICT_SINGLE_THREAD.equals(gc)) {
                out.addProperty("advice",
                        RulebookText.say("text.advice.ram.blocked_single_thread", RulebookText.values()));
            } else {
                out.addProperty("advice",
                        RulebookText.say("text.advice.ram.blocked_gc_flags", RulebookText.values()));
            }
            return out;
        }

        boolean under = GcAdvisor.VERDICT_HEAP_BOUND.equals(gc)
                || (!Double.isNaN(pressureP95) && pressureP95 >= underPressureP95Min);
        if (under) {
            if (!Double.isNaN(xmxGb) && xmxGb > 0 && !Double.isNaN(peak)) {
                long min = Math.max(Math.round(Math.ceil(peak * 1.25)), Math.round(Math.ceil(xmxGb)));
                long max = Math.max(min + 1, Math.round(Math.ceil(peak * 1.5)));
                double safeMax = safeXmxMaxGb(hostMemGb, limits);
                if (!Double.isNaN(safeMax)) {
                    long safe = Math.round(safeMax);
                    if (safe < Math.round(Math.ceil(xmxGb))) {
                        // Would need more heap than the host can spare — treat as envelope story.
                        applyEnvelopeTight(out, hostMemGb, xmxGb, ramSource, ENVELOPE_LOW, limits);
                        return out;
                    }
                    long floor = Math.round(Math.ceil(xmxGb));
                    min = Math.max(floor, Math.min(min, safe));
                    max = Math.max(floor, Math.min(max, safe));
                    if (max < min) {
                        max = min;
                    }
                }
                out.addProperty("verdict", VERDICT_UNDER);
                out.addProperty("suggested_xmx_gb_min", min);
                out.addProperty("suggested_xmx_gb_max", max);
                out.addProperty("advice", RulebookText.say("text.advice.ram.under_range", RulebookText.values(
                        "peak", String.format(Locale.ROOT, "%.1f", peak),
                        "xmx", String.format(Locale.ROOT, "%.0f", xmxGb),
                        "min", String.format(Locale.ROOT, "%d", min),
                        "max", String.format(Locale.ROOT, "%d", max))));
            } else {
                out.addProperty("verdict", VERDICT_UNDER);
                out.addProperty("advice",
                        RulebookText.say("text.advice.ram.under_plain", RulebookText.values()));
            }
            return out;
        }

        boolean clearlyOver = !Double.isNaN(xmxGb) && xmxGb > 0
                && !Double.isNaN(peak)
                && peak <= xmxGb * overPeakFrac
                && !Double.isNaN(pressureP95)
                && pressureP95 <= overPressureP95Max
                && (GcAdvisor.VERDICT_HEALTHY.equals(gc) || GcAdvisor.VERDICT_GC_BOUND.equals(gc));

        if (clearlyOver && GcAdvisor.VERDICT_HEALTHY.equals(gc)) {
            long soft = Math.max(Math.round(limits.value("limit.ram.min_xmx_gb")), Math.round(Math.ceil(peak * 1.4)));
            if (soft >= Math.round(xmxGb)) {
                out.addProperty("verdict", VERDICT_RIGHT);
                out.addProperty("advice", RulebookText.say("text.advice.ram.right_fine", RulebookText.values(
                        "peak", String.format(Locale.ROOT, "%.1f", peak),
                        "xmx", String.format(Locale.ROOT, "%.0f", xmxGb))));
                return out;
            }
            long softMax = Math.min(Math.round(xmxGb) - 1, soft + 1);
            if (softMax < soft) {
                softMax = soft;
            }
            out.addProperty("verdict", VERDICT_OVER);
            out.addProperty("suggested_xmx_gb_min", soft);
            out.addProperty("suggested_xmx_gb_max", softMax);
            out.addProperty("advice", RulebookText.say("text.advice.ram.over", RulebookText.values(
                    "peak", String.format(Locale.ROOT, "%.1f", peak),
                    "xmx", String.format(Locale.ROOT, "%.0f", xmxGb),
                    "soft", String.format(Locale.ROOT, "%d", soft))));
            return out;
        }

        out.addProperty("verdict", VERDICT_RIGHT);
        if (!Double.isNaN(xmxGb) && xmxGb > 0 && !Double.isNaN(peak)) {
            out.addProperty("advice", RulebookText.say("text.advice.ram.right_about", RulebookText.values(
                    "peak", String.format(Locale.ROOT, "%.1f", peak),
                    "xmx", String.format(Locale.ROOT, "%.0f", xmxGb))));
        } else {
            out.addProperty("advice", RulebookText.say("text.advice.ram.right_plain", RulebookText.values()));
        }
        return out;
    }

    private static void applyEnvelopeTight(
            JsonObject out,
            double hostMemGb,
            double xmxGb,
            String ramSource,
            String envelope,
            LimitResolver limits
    ) {
        out.addProperty("verdict", VERDICT_ENVELOPE_TIGHT);
        out.addProperty("ram_upgrade_blocked", true);
        out.addProperty("envelope", envelope);
        out.addProperty("host_mem_gb", round2(hostMemGb));
        out.addProperty("outside_headroom_gb", round2(hostMemGb - xmxGb));
        out.addProperty("ram_source", ramSource != null && !ramSource.isBlank() ? ramSource : "unknown");

        long safe = Math.round(safeXmxMaxGb(hostMemGb, limits));
        long suggestMin = Math.max(Math.round(limits.value("limit.ram.envelope_safe_xmx_floor_gb")), safe - 1);
        long suggestMax = safe;
        if (suggestMin > suggestMax) {
            suggestMin = suggestMax;
        }
        out.addProperty("suggested_xmx_gb_min", suggestMin);
        out.addProperty("suggested_xmx_gb_max", suggestMax);

        String sourceLabel = ramSourceLabel(ramSource);
        out.addProperty("advice", RulebookText.say("text.advice.ram.envelope_tight", RulebookText.values(
                "host", gb(hostMemGb),
                "source", sourceLabel,
                "xmx", gb(xmxGb),
                "min", String.format(Locale.ROOT, "%d", suggestMin),
                "max", String.format(Locale.ROOT, "%d", suggestMax))));
    }

    /**
     * GB for the host-short words: whole numbers as before, one decimal otherwise, so a cut from -Xmx 8.4 to 7-8
     * reads as a cut (RC A6 review).
     */
    static String gb(double v) {
        double tenths = Math.round(v * 10.0) / 10.0;
        return tenths == Math.rint(tenths)
                ? String.format(java.util.Locale.US, "%.0f", tenths)
                : String.format(java.util.Locale.US, "%.1f", tenths);
    }

    private static String ramSourceLabel(String ramSource) {
        if (ramSource == null || ramSource.isBlank()) {
            return "host";
        }
        if (ramSource.startsWith("cgroup")) {
            return "cgroup";
        }
        if ("proc".equals(ramSource)) {
            return "host";
        }
        return ramSource;
    }

    private static void copyNum(JsonObject out, JsonObject stats, String key) {
        if (stats == null || !stats.has(key) || stats.get(key).isJsonNull()) {
            return;
        }
        out.add(key, stats.get(key));
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
