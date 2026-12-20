package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceFallback;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Projects days-until-full from L1 free-space trends (Netdata-style fill rate).
 */
public final class DiskProjectionAnalyzer {

    public static final String VERDICT_FILLING = "filling";
    public static final String VERDICT_STABLE = "stable";
    public static final String VERDICT_INSUFFICIENT = "insufficient";

    public static final String CONFIDENCE_OK = "ok";
    public static final String CONFIDENCE_LOW = "low";
    public static final String CONFIDENCE_INSUFFICIENT = "insufficient";

    private DiskProjectionAnalyzer() {
    }

    /** Tests only: no production code calls the overloads without limits. Production passes the live limits. */
    public static JsonObject analyze(
            List<JsonObject> l1Rows,
            Double diskFreeGbNow,
            Double diskUsePctNow,
            int lookbackHours,
            int minSpanHours,
            double outlierGb,
            JsonObject storageOptional
    ) {
        return analyze(l1Rows, diskFreeGbNow, diskUsePctNow, lookbackHours, minSpanHours, outlierGb,
                storageOptional, Instant.now());
    }

    public static JsonObject analyze(
            List<JsonObject> l1Rows,
            Double diskFreeGbNow,
            Double diskUsePctNow,
            int lookbackHours,
            int minSpanHours,
            double outlierGb,
            JsonObject storageOptional,
            Instant now
    ) {
        return analyze(l1Rows, diskFreeGbNow, diskUsePctNow, lookbackHours, minSpanHours, outlierGb,
                storageOptional, now, LimitResolver.bookOnly(RulebookService.builtinBook()));
    }

    /**
     * The projection, with the verdict decided by the {@code advice.disk.*} rules. If no rule gives a usable
     * answer, today's whole answer ({@link #frozenAnalyze}) is used.
     */
    public static JsonObject analyze(
            List<JsonObject> l1Rows,
            Double diskFreeGbNow,
            Double diskUsePctNow,
            int lookbackHours,
            int minSpanHours,
            double outlierGb,
            JsonObject storageOptional,
            Instant now,
            LimitResolver limits
    ) {
        Prep p = prepare(l1Rows, diskFreeGbNow, diskUsePctNow, lookbackHours, minSpanHours, outlierGb, now);
        AdviceDecision d = decide(bagOf(p, diskFreeGbNow), p, limits);
        if (d.fromFallback() || AdviceBags.anyInfinite(p.spanHours, p.fillRate, p.freeNow)) {
            return frozenTail(p, diskFreeGbNow, storageOptional, limits);
        }
        JsonObject out = p.out;
        if (VERDICT_INSUFFICIENT.equals(d.verdict())) {
            if (REASON_NOT_ENOUGH_HISTORY.equals(d.data().get("reason"))) {
                return insufficient(out, RulebookText.say(sentence(d, "text.advice.disk.not_enough_history"),
                        RulebookText.values()));
            }
            return insufficient(out, RulebookText.say(sentence(d, "text.advice.disk.need_span"), RulebookText.values(
                    "min", String.format(Locale.US, "%d", p.minSpan),
                    "span", String.format(Locale.US, "%.1f", p.spanHours))));
        }

        String confidence = p.spanHours >= limits.value("limit.disk.projection_ok_hours")
                ? CONFIDENCE_OK : CONFIDENCE_LOW;
        out.addProperty("confidence", confidence);
        out.addProperty("fill_rate_gb_per_day", round2(p.fillRate));

        String driver = driverHint(storageOptional);
        if (driver != null) {
            out.addProperty("driver_hint", driver);
        }

        if (VERDICT_STABLE.equals(d.verdict())) {
            out.addProperty("verdict", VERDICT_STABLE);
            out.addProperty("message", RulebookText.say(sentence(d, "text.advice.disk.stable"), RulebookText.values()));
            return out;
        }

        if (REASON_FULL.equals(d.data().get("reason"))) {
            out.addProperty("verdict", VERDICT_FILLING);
            out.addProperty("days_until_full", 0.0);
            out.addProperty("message", RulebookText.say(sentence(d, "text.advice.disk.full"), RulebookText.values()));
            return out;
        }

        double daysUntil = p.freeNow / p.fillRate;
        out.addProperty("verdict", VERDICT_FILLING);
        out.addProperty("days_until_full", round1(daysUntil));
        out.addProperty("message", RulebookText.say(sentence(d, "text.advice.disk.days_until_full"),
                RulebookText.values("days", String.format(Locale.US, "%.0f", daysUntil))));
        return out;
    }

    /**
     * The sentence id to say for a rule answer: the winning rule's {@code text_id} when the live text has it, else
     * {@code javaId}, today's sentence for that branch (R15b spec 5.8). The values are the branch's own either way.
     */
    private static String sentence(AdviceDecision d, String javaId) {
        String id = d.textId();
        return !id.isEmpty() && RulebookText.template(id) != null ? id : javaId;
    }

    /** The advice family of the disk rules ({@code advice.disk.*}). */
    static final String FAMILY = "disk";

    /** Why a rule called the projection insufficient, or filling at zero free space ({@code result.data.reason}). */
    private static final String REASON_NOT_ENOUGH_HISTORY = "not_enough_history";
    private static final String REASON_NEED_SPAN = "need_span";
    private static final String REASON_FULL = "full";
    private static final String REASON_DAYS = "days";

    /** The facts {@link #diskBag} puts in the advice bag when the disk is filling. A test checks this list. */
    public static Set<String> factNames() {
        return Set.of("disk_projection.kept_hours", "disk_projection.min_span_hours", "disk_projection.span_hours",
                "disk_projection.span_short", "disk_projection.fill_rate_gb_per_day", "disk_projection.free_now_gb");
    }

    /**
     * What the analyzer worked out before any verdict: the hourly points kept, the span they cover, the fill rate
     * and the free space now. A number that cannot be known yet is NaN, and is left out of the bag.
     */
    private record Prep(JsonObject out, List<HourMedian> filtered, int minSpan, int kept, double spanHours,
                        double fillRate, double freeNow) {
    }

    private static Prep prepare(
            List<JsonObject> l1Rows,
            Double diskFreeGbNow,
            Double diskUsePctNow,
            int lookbackHours,
            int minSpanHours,
            double outlierGb,
            Instant now
    ) {
        int lookback = Math.max(1, lookbackHours);
        int minSpan = Math.max(1, minSpanHours);
        double outlier = outlierGb > 0 ? outlierGb : 5.0;

        JsonObject out = new JsonObject();
        out.addProperty("lookback_hours", lookback);
        if (diskFreeGbNow != null) {
            out.addProperty("disk_free_gb", round2(diskFreeGbNow));
        }
        if (diskUsePctNow != null) {
            out.addProperty("disk_use_pct", round1(diskUsePctNow));
        }

        List<JsonObject> rows = filterLookback(l1Rows, lookback, now);
        out.addProperty("sample_minutes", rows.size());

        List<HourMedian> filtered = dropOutlierHours(hourlyMedians(rows), outlier);
        if (filtered.size() < 2) {
            return new Prep(out, filtered, minSpan, filtered.size(), Double.NaN, Double.NaN, Double.NaN);
        }
        HourMedian first = filtered.get(0);
        HourMedian last = filtered.get(filtered.size() - 1);
        double spanHours = (last.epochSec - first.epochSec) / 3600.0;
        double daysSpan = Math.max(1.0 / 24.0, (last.epochSec - first.epochSec) / 86400.0);
        double fillRate = (first.freeGb - last.freeGb) / daysSpan;
        double freeNow = diskFreeGbNow != null ? diskFreeGbNow : last.freeGb;
        return new Prep(out, filtered, minSpan, filtered.size(), spanHours, fillRate, freeNow);
    }

    private static Facts bagOf(Prep p, Double diskFreeGbNow) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin())
                .put("disk_projection.kept_hours", (double) p.kept)
                .put("disk_projection.min_span_hours", (double) p.minSpan);
        if (p.kept >= 2) {
            AdviceBags.putFinite(b, "disk_projection.span_hours", p.spanHours);
            b.put("disk_projection.span_short", p.spanHours < p.minSpan);
            AdviceBags.putFinite(b, "disk_projection.fill_rate_gb_per_day", p.fillRate);
            AdviceBags.putFinite(b, "disk_projection.free_now_gb", p.freeNow);
        }
        return b.build();
    }

    /** The bag the disk rules read, from the same inputs as {@code analyze}. */
    static Facts diskBag(List<JsonObject> l1Rows, Double diskFreeGbNow, int lookbackHours, int minSpanHours,
                         double outlierGb, Instant now) {
        return bagOf(prepare(l1Rows, diskFreeGbNow, null, lookbackHours, minSpanHours, outlierGb, now),
                diskFreeGbNow);
    }

    /** The disk decision for these inputs. A fallback decision means the frozen analyzer answers. */
    static AdviceDecision decision(List<JsonObject> l1Rows, Double diskFreeGbNow, int lookbackHours,
                                   int minSpanHours, double outlierGb, Instant now, LimitResolver limits) {
        Prep p = prepare(l1Rows, diskFreeGbNow, null, lookbackHours, minSpanHours, outlierGb, now);
        return decide(bagOf(p, diskFreeGbNow), p, limits);
    }

    private static AdviceDecision decide(Facts bag, Prep p, LimitResolver limits) {
        AdviceFallback none = (family, facts) -> AdviceDecision.none();
        AdviceDecision d = AdviceRules.decide(FAMILY, bag, none, limits);
        return d.fromFallback() || !usable(d, p) || AdviceBags.anyInfinite(p.spanHours, p.fillRate, p.freeNow)
                ? AdviceDecision.none() : d;
    }

    /**
     * An answer is unusable when its verdict word is blank or unknown, when it has no reason word it needs, or
     * when it needs a number the inputs cannot give (a growth rate with fewer than two hourly points, a span
     * that is too short to project from, days until full with no free space or no growth).
     */
    private static boolean usable(AdviceDecision d, Prep p) {
        Object reason = d.data().get("reason");
        boolean projectable = p.kept >= 2 && p.spanHours >= p.minSpan;
        return switch (d.verdict()) {
            case VERDICT_INSUFFICIENT -> REASON_NOT_ENOUGH_HISTORY.equals(reason)
                    || (REASON_NEED_SPAN.equals(reason) && p.kept >= 2);
            case VERDICT_STABLE -> projectable;
            case VERDICT_FILLING -> projectable && (REASON_FULL.equals(reason)
                    || (REASON_DAYS.equals(reason) && p.freeNow > 0 && p.fillRate > 0));
            default -> false;
        };
    }

    /**
     * Today's projection, frozen. It is the answer of last resort for {@link #analyze}, and the reference a test
     * compares the rules against. It goes with the Java audit (R15).
     */
    static JsonObject frozenAnalyze(
            List<JsonObject> l1Rows,
            Double diskFreeGbNow,
            Double diskUsePctNow,
            int lookbackHours,
            int minSpanHours,
            double outlierGb,
            JsonObject storageOptional,
            Instant now
    ) {
        return frozenTail(prepare(l1Rows, diskFreeGbNow, diskUsePctNow, lookbackHours, minSpanHours, outlierGb, now),
                diskFreeGbNow, storageOptional, LimitResolver.bookOnly(RulebookService.builtinBook()));
    }

    /**
     * The frozen answer. It reads the same two limits as the rule path ({@code limit.disk.projection_ok_hours} for
     * the confidence, {@code limit.disk.stable_fill_gb_day} for stable; R15b D21), from {@code limits}.
     */
    private static JsonObject frozenTail(Prep p, Double diskFreeGbNow, JsonObject storageOptional,
                                         LimitResolver limits) {
        JsonObject out = p.out;
        List<HourMedian> filtered = p.filtered;
        int minSpan = p.minSpan;

        if (filtered.size() < 2) {
            return insufficient(out, RulebookText.say("text.advice.disk.not_enough_history", RulebookText.values()));
        }

        HourMedian first = filtered.get(0);
        HourMedian last = filtered.get(filtered.size() - 1);
        double spanHours = (last.epochSec - first.epochSec) / 3600.0;
        if (spanHours < minSpan) {
            return insufficient(out, RulebookText.say("text.advice.disk.need_span", RulebookText.values(
                    "min", String.format(Locale.US, "%d", minSpan),
                    "span", String.format(Locale.US, "%.1f", spanHours))));
        }

        double freePast = first.freeGb;
        double freeNowSample = last.freeGb;
        double freeNow = diskFreeGbNow != null ? diskFreeGbNow : freeNowSample;
        double daysSpan = Math.max(1.0 / 24.0, (last.epochSec - first.epochSec) / 86400.0);
        double fillRate = (freePast - freeNowSample) / daysSpan;

        // Null limits read the two numbers this tail had before it took limits.
        double okHours = limits == null ? 24 : limits.value("limit.disk.projection_ok_hours");
        double stableGbDay = limits == null ? 0.01 : limits.value("limit.disk.stable_fill_gb_day");
        String confidence = spanHours >= okHours ? CONFIDENCE_OK : CONFIDENCE_LOW;
        out.addProperty("confidence", confidence);
        out.addProperty("fill_rate_gb_per_day", round2(fillRate));

        String driver = driverHint(storageOptional);
        if (driver != null) {
            out.addProperty("driver_hint", driver);
        }

        // A full disk reads full even when it is not shrinking (RC A6 L463), the order advice.disk.* keeps.
        if (freeNow <= 0) {
            out.addProperty("verdict", VERDICT_FILLING);
            out.addProperty("days_until_full", 0.0);
            out.addProperty("message", RulebookText.say("text.advice.disk.full", RulebookText.values()));
            return out;
        }

        if (fillRate <= stableGbDay) {
            out.addProperty("verdict", VERDICT_STABLE);
            out.addProperty("message", RulebookText.say("text.advice.disk.stable", RulebookText.values()));
            return out;
        }

        double daysUntil = freeNow / fillRate;
        out.addProperty("verdict", VERDICT_FILLING);
        out.addProperty("days_until_full", round1(daysUntil));
        out.addProperty("message", RulebookText.say("text.advice.disk.days_until_full", RulebookText.values(
                "days", String.format(Locale.US, "%.0f", daysUntil))));
        return out;
    }

    /**
     * Whether {@code DISK_FILL_PROJECTED} should fire for this projection.
     */
    public static boolean shouldRaiseIssue(JsonObject projection, double warnDays) {
        if (projection == null || !projection.has("verdict")) {
            return false;
        }
        if (!VERDICT_FILLING.equals(projection.get("verdict").getAsString())) {
            return false;
        }
        String conf = projection.has("confidence") ? projection.get("confidence").getAsString() : "";
        if (CONFIDENCE_INSUFFICIENT.equals(conf)) {
            return false;
        }
        if (!projection.has("days_until_full") || projection.get("days_until_full").isJsonNull()) {
            return false;
        }
        double days = projection.get("days_until_full").getAsDouble();
        return days > 0 && days <= warnDays;
    }

    private static JsonObject insufficient(JsonObject out, String message) {
        out.addProperty("verdict", VERDICT_INSUFFICIENT);
        out.addProperty("confidence", CONFIDENCE_INSUFFICIENT);
        out.addProperty("message", message);
        return out;
    }

    private static List<JsonObject> filterLookback(List<JsonObject> l1Rows, int lookbackHours, Instant now) {
        if (l1Rows == null || l1Rows.isEmpty()) {
            return List.of();
        }
        long cutoff = now.getEpochSecond() - lookbackHours * 3600L;
        List<JsonObject> out = new ArrayList<>();
        for (JsonObject row : l1Rows) {
            if (row == null || !row.has("disk_free_gb_avg") || row.get("disk_free_gb_avg").isJsonNull()) {
                continue;
            }
            long epoch = rowEpoch(row);
            if (epoch >= cutoff) {
                out.add(row);
            }
        }
        out.sort(Comparator.comparingLong(DiskProjectionAnalyzer::rowEpoch));
        return out;
    }

    private static List<HourMedian> hourlyMedians(List<JsonObject> rows) {
        Map<Long, List<Double>> byHour = new LinkedHashMap<>();
        for (JsonObject row : rows) {
            long epoch = rowEpoch(row);
            long hour = epoch - (epoch % 3600);
            byHour.computeIfAbsent(hour, k -> new ArrayList<>())
                    .add(row.get("disk_free_gb_avg").getAsDouble());
        }
        List<HourMedian> hours = new ArrayList<>();
        for (Map.Entry<Long, List<Double>> e : byHour.entrySet()) {
            hours.add(new HourMedian(e.getKey(), median(e.getValue())));
        }
        hours.sort(Comparator.comparingLong(h -> h.epochSec));
        return hours;
    }

    private static List<HourMedian> dropOutlierHours(List<HourMedian> hours, double outlierGb) {
        if (hours.isEmpty()) {
            return List.of();
        }
        List<HourMedian> filtered = new ArrayList<>();
        filtered.add(hours.get(0));
        for (int i = 1; i < hours.size(); i++) {
            HourMedian prev = filtered.get(filtered.size() - 1);
            HourMedian cur = hours.get(i);
            if (Math.abs(prev.freeGb - cur.freeGb) >= outlierGb) {
                continue;
            }
            filtered.add(cur);
        }
        return filtered;
    }

    private static String driverHint(JsonObject storage) {
        if (storage == null) {
            return null;
        }
        if (storage.has("delta_mb_24h") && !storage.get("delta_mb_24h").isJsonNull()) {
            double deltaMb = storage.get("delta_mb_24h").getAsDouble();
            if (Math.abs(deltaMb) >= 100) {
                double gb = deltaMb / 1024.0;
                return String.format(Locale.US, "world %+.1f GB in 24h", gb);
            }
        }
        return null;
    }

    private static long rowEpoch(JsonObject row) {
        if (row.has("ts") && !row.get("ts").isJsonNull()) {
            try {
                return Instant.parse(row.get("ts").getAsString()).getEpochSecond();
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    private static double median(List<Double> values) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int mid = sorted.size() / 2;
        if (sorted.size() % 2 == 0) {
            return (sorted.get(mid - 1) + sorted.get(mid)) / 2.0;
        }
        return sorted.get(mid);
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private record HourMedian(long epochSec, double freeGb) {
    }
}
