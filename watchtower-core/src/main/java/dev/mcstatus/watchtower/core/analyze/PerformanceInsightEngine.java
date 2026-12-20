package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.status.SeverityOrder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.InsightFallback;
import dev.mcstatus.watchtower.core.findings.InsightRules;
import dev.mcstatus.watchtower.core.live.PerformanceRollupAccumulator;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;

import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Derives operator-facing performance insights from L1 minute rollup rows.
 */
public final class PerformanceInsightEngine {

    public static final int MIN_MINUTES_PER_HOUR_BUCKET = 10;
    public static final int MAX_OUTLIER_MINUTES = 20;
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private PerformanceInsightEngine() {
    }

    /**
     * The meta {@link ServerScope#fromMeta} reads back as {@code scope}: {@code minecraft_version}, {@code loader},
     * {@code loader_version} and {@code watchtower_version}. For callers that know the running server's scope.
     */
    public static JsonObject metaOf(ServerScope scope) {
        ServerScope s = scope == null ? ServerScope.empty() : scope;
        JsonObject meta = new JsonObject();
        meta.addProperty("minecraft_version", s.minecraftVersion());
        meta.addProperty("loader", s.loader());
        meta.addProperty("loader_version", s.loaderVersion());
        meta.addProperty("watchtower_version", s.watchtowerVersion());
        return meta;
    }

    public static int windowToHours(String window) {
        if (window != null && window.equalsIgnoreCase("30d")) {
            return 720;
        }
        return 168;
    }

    public static JsonObject analyze(
            List<JsonObject> rows, String window, double msptWarn, double tpsWarn, LimitResolver limits) {
        return analyze(rows, window, msptWarn, tpsWarn, Instant.now(), limits);
    }

    public static JsonObject analyze(
            List<JsonObject> rows, String window, double msptWarn, double tpsWarn, Instant now,
            LimitResolver limits) {
        return analyze(rows, window, msptWarn, tpsWarn, now, limits, null);
    }

    /**
     * Same, with the running server's {@code meta} ({@link ServerScope#fromMeta}): the insight rules see the
     * server's Minecraft version and loader, so a rule's {@code applies_to} is matched against them (R15b 5.9).
     */
    public static JsonObject analyze(
            List<JsonObject> rows, String window, double msptWarn, double tpsWarn, Instant now,
            LimitResolver limits, JsonObject meta) {
        String win = window != null && !window.isBlank() ? window : "7d";
        int hours = windowToHours(win);
        JsonObject out = new JsonObject();
        out.addProperty("window", win);
        out.addProperty("hours", hours);
        out.addProperty("generated_at", now.atZone(ZoneOffset.UTC).format(ISO));
        out.addProperty("mspt_warn", msptWarn);
        out.addProperty("tps_warn", tpsWarn);
        out.addProperty("enabled", true);
        out.addProperty("sufficient_data", rows != null && rows.size() >= 60);

        List<JsonObject> sorted = sortRowsByTime(rows);
        JsonObject busyQuiet = buildBusyQuiet(sorted);
        PlayerBinsBuild playerBinsBuild = buildPlayerBins(sorted);
        JsonArray playerBins = playerBinsBuild.bins;
        OutlierCounts outlierCounts = countOutlierMinutes(sorted, msptWarn);
        JsonArray outliers = buildOutlierMinutes(sorted, msptWarn);
        JsonArray stickyLag = buildStickyLagEpisodes(sorted, msptWarn, limits);
        JsonArray insights = buildInsights(busyQuiet, playerBins, outlierCounts.idle, stickyLag, win, limits, meta);

        out.add("busy_quiet", busyQuiet);
        out.add("player_bins", playerBins);
        out.addProperty("players_band_scale", playerBinsBuild.scale);
        out.addProperty("players_band_scale_source", "observed_peak");
        out.add("outlier_minutes", outliers);
        out.add("sticky_lag", stickyLag);
        out.add("insights", insights);
        return out;
    }

    public static String rowsToCsv(List<JsonObject> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append("ts,tps_avg,tps_min,mspt_avg,mspt_p95,mspt_jitter_max,players_max,");
        sb.append("heap_used_gb_avg,mem_used_gb_avg,cpu_pct_avg,heap_pressure_pct_avg,gc_pause_pct_avg,low_tps_flag\n");
        for (JsonObject row : sortRowsByTime(rows)) {
            sb.append(csvCell(row, "ts"));
            sb.append(',').append(csvCell(row, "tps_avg"));
            sb.append(',').append(csvCell(row, "tps_min"));
            sb.append(',').append(csvCell(row, "mspt_avg"));
            sb.append(',').append(csvCell(row, "mspt_p95"));
            sb.append(',').append(csvCell(row, "mspt_jitter_max"));
            sb.append(',').append(csvCell(row, "players_max"));
            sb.append(',').append(csvCell(row, "heap_used_gb_avg"));
            sb.append(',').append(csvCell(row, "mem_used_gb_avg"));
            sb.append(',').append(csvCell(row, "cpu_pct_avg"));
            sb.append(',').append(csvCell(row, "heap_pressure_pct_avg"));
            sb.append(',').append(csvCell(row, "gc_pause_pct_avg"));
            sb.append(',').append(csvCell(row, "low_tps_flag"));
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String csvCell(JsonObject row, String key) {
        if (!row.has(key) || row.get(key).isJsonNull()) {
            return "";
        }
        String v = row.get(key).getAsString();
        if (v.contains(",") || v.contains("\"")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }

    private static List<JsonObject> sortRowsByTime(List<JsonObject> rows) {
        List<JsonObject> sorted = new ArrayList<>();
        if (rows == null) {
            return sorted;
        }
        sorted.addAll(rows);
        sorted.sort(Comparator.comparingLong(PerformanceInsightEngine::rowEpoch));
        return sorted;
    }

    private static long rowEpoch(JsonObject row) {
        if (!row.has("ts")) {
            return 0;
        }
        try {
            return Instant.parse(row.get("ts").getAsString()).getEpochSecond();
        } catch (Exception e) {
            return 0;
        }
    }

    static JsonObject buildBusyQuiet(List<JsonObject> rows) {
        Map<Integer, HourBucket> buckets = new HashMap<>();
        for (JsonObject row : rows) {
            if (!row.has("ts")) {
                continue;
            }
            int hour;
            try {
                hour = Instant.parse(row.get("ts").getAsString()).atZone(ZoneOffset.UTC).getHour();
            } catch (Exception e) {
                continue;
            }
            HourBucket b = buckets.computeIfAbsent(hour, k -> new HourBucket());
            b.minutes++;
            if (row.has("players_max")) {
                b.playersSum += row.get("players_max").getAsInt();
            }
            Double mspt = msptOf(row);
            if (mspt != null) {
                b.msptSum += mspt;
                b.msptMinutes++;
            }
        }

        List<HourBucket> ranked = new ArrayList<>();
        for (Map.Entry<Integer, HourBucket> e : buckets.entrySet()) {
            if (e.getValue().minutes >= MIN_MINUTES_PER_HOUR_BUCKET) {
                e.getValue().hourUtc = e.getKey();
                ranked.add(e.getValue());
            }
        }
        ranked.sort((a, b) -> {
            double ap = a.avgPlayers();
            double bp = b.avgPlayers();
            if (Double.compare(bp, ap) != 0) {
                return Double.compare(bp, ap);
            }
            return Double.compare(b.avgMspt(), a.avgMspt());
        });

        JsonObject out = new JsonObject();
        JsonArray busy = new JsonArray();
        JsonArray quiet = new JsonArray();
        for (int i = 0; i < Math.min(3, ranked.size()); i++) {
            busy.add(ranked.get(i).toJson(true));
        }
        for (int i = ranked.size() - 1; i >= Math.max(0, ranked.size() - 3); i--) {
            quiet.add(ranked.get(i).toJson(false));
        }
        out.add("busy_hours", busy);
        out.add("quiet_hours", quiet);
        // The busiest hour's average MSPT against the median hour's. Left out when the median is 0.
        List<Double> hourMspt = new ArrayList<>();
        for (HourBucket h : ranked) {
            hourMspt.add(h.avgMspt());
        }
        if (!ranked.isEmpty()) {
            java.util.Collections.sort(hourMspt);
            int n = hourMspt.size();
            double median = n % 2 == 1 ? hourMspt.get(n / 2) : (hourMspt.get(n / 2 - 1) + hourMspt.get(n / 2)) / 2.0;
            if (median > 0) {
                out.addProperty("top_vs_median_ratio", PerformanceRollupAccumulator.round2(ranked.get(0).avgMspt() / median));
            }
        }
        return out;
    }

    /**
     * Player-load bins scaled to observed peak concurrent players in the window.
     * Empty ({@code 0}) plus up to three occupied terciles of {@code [1..scale]}.
     */
    static PlayerBinsBuild buildPlayerBins(List<JsonObject> rows) {
        int scale = observedPlayerPeak(rows);
        int[][] occupied = occupiedPlayerRanges(scale);
        BinAccumulator[] bins = new BinAccumulator[1 + occupied.length];
        bins[0] = new BinAccumulator("0");
        for (int i = 0; i < occupied.length; i++) {
            bins[i + 1] = new BinAccumulator(rangeLabel(occupied[i][0], occupied[i][1]));
        }

        if (rows != null) {
            for (JsonObject row : rows) {
                int players = row.has("players_max") ? Math.max(0, row.get("players_max").getAsInt()) : 0;
                int idx = bandIndexForPlayers(players, scale, occupied);
                bins[idx].add(row);
            }
        }

        JsonArray arr = new JsonArray();
        for (BinAccumulator bin : bins) {
            if (bin.minutes > 0) {
                arr.add(bin.toJson());
            }
        }
        return new PlayerBinsBuild(arr, scale);
    }

    static int observedPlayerPeak(List<JsonObject> rows) {
        int scale = 0;
        if (rows == null) {
            return 0;
        }
        for (JsonObject row : rows) {
            if (row.has("players_max")) {
                scale = Math.max(scale, row.get("players_max").getAsInt());
            }
        }
        return Math.max(0, scale);
    }

    /**
     * Occupied ranges for {@code [1..scale]}. Peak 1 → one band; peak 2 → two;
     * peak 3+ → three terciles.
     */
    static int[][] occupiedPlayerRanges(int scale) {
        if (scale <= 0) {
            return new int[0][];
        }
        if (scale == 1) {
            return new int[][]{{1, 1}};
        }
        if (scale == 2) {
            return new int[][]{{1, 1}, {2, 2}};
        }
        int t1 = Math.max(1, scale / 3);
        int t2 = Math.max(t1 + 1, (2 * scale) / 3);
        if (t2 >= scale) {
            t2 = scale - 1;
        }
        if (t1 >= t2) {
            t1 = 1;
            t2 = Math.max(2, scale - 1);
        }
        return new int[][]{{1, t1}, {t1 + 1, t2}, {t2 + 1, scale}};
    }

    static String rangeLabel(int lo, int hi) {
        if (lo == hi) {
            return String.valueOf(lo);
        }
        return lo + "-" + hi;
    }

    private static int bandIndexForPlayers(int players, int scale, int[][] occupied) {
        if (players <= 0 || occupied.length == 0) {
            return 0;
        }
        if (players > scale) {
            return occupied.length; // last occupied slot
        }
        for (int i = 0; i < occupied.length; i++) {
            if (players >= occupied[i][0] && players <= occupied[i][1]) {
                return i + 1;
            }
        }
        return occupied.length;
    }

    static final class PlayerBinsBuild {
        final JsonArray bins;
        final int scale;

        PlayerBinsBuild(JsonArray bins, int scale) {
            this.bins = bins;
            this.scale = scale;
        }
    }

    /** The mspt_avg of a row, or null when it is absent or JSON null. */
    private static Double msptOf(JsonObject row) {
        JsonElement el = row.get("mspt_avg");
        return el == null || el.isJsonNull() ? null : el.getAsDouble();
    }

    /** Every slow minute (idle, or well above its hour's median), newest first. */
    private static List<JsonObject> scanOutlierMinutes(List<JsonObject> rows, double msptWarn) {
        double[] hourMedian = hourOfDayMedianMspt(rows);
        List<JsonObject> outliers = new ArrayList<>();
        for (JsonObject row : rows) {
            Double msptBoxed = msptOf(row);
            if (msptBoxed == null) {
                continue;
            }
            double mspt = msptBoxed;
            if (mspt < msptWarn) {
                continue;
            }
            int players = row.has("players_max") ? row.get("players_max").getAsInt() : 0;
            int hour = hourUtc(row);
            double median = hour >= 0 && hour < 24 ? hourMedian[hour] : 0;
            boolean idle = players == 0;
            boolean spike = median > 0 && mspt > median * 1.5;
            if (!idle && !spike) {
                continue;
            }
            JsonObject o = new JsonObject();
            o.addProperty("ts", row.get("ts").getAsString());
            o.addProperty("players_max", players);
            o.addProperty("mspt_avg", mspt);
            if (row.has("mem_used_gb_avg")) {
                o.addProperty("mem_used_gb_avg", row.get("mem_used_gb_avg").getAsDouble());
            }
            o.addProperty("reason", idle ? "high_mspt_idle" : "high_mspt_vs_hour_median");
            outliers.add(o);
        }
        outliers.sort((a, b) -> Long.compare(rowEpoch(b), rowEpoch(a)));
        return outliers;
    }

    /** The example list: the newest {@link #MAX_OUTLIER_MINUTES} slow minutes. */
    private static JsonArray buildOutlierMinutes(List<JsonObject> rows, double msptWarn) {
        return outlierExamples(scanOutlierMinutes(rows, msptWarn));
    }

    private static JsonArray outlierExamples(List<JsonObject> all) {
        JsonArray arr = new JsonArray();
        for (int i = 0; i < Math.min(MAX_OUTLIER_MINUTES, all.size()); i++) {
            arr.add(all.get(i));
        }
        return arr;
    }

    private static boolean isIdleOutlier(JsonObject o) {
        return o.has("reason") && "high_mspt_idle".equals(o.get("reason").getAsString());
    }

    /** Slow-minute totals over every row, not just the 20 examples. */
    static final class OutlierCounts {
        final int total;
        final int idle;

        OutlierCounts(int total, int idle) {
            this.total = total;
            this.idle = idle;
        }
    }

    static OutlierCounts countOutlierMinutes(List<JsonObject> rows, double msptWarn) {
        List<JsonObject> all = scanOutlierMinutes(rows, msptWarn);
        int idle = 0;
        for (JsonObject o : all) {
            if (isIdleOutlier(o)) {
                idle++;
            }
        }
        return new OutlierCounts(all.size(), idle);
    }

    private static double[] hourOfDayMedianMspt(List<JsonObject> rows) {
        Map<Integer, List<Double>> byHour = new HashMap<>();
        for (JsonObject row : rows) {
            Double mspt = msptOf(row);
            if (mspt == null || !row.has("ts")) {
                continue;
            }
            int hour = hourUtc(row);
            if (hour < 0) {
                continue;
            }
            byHour.computeIfAbsent(hour, k -> new ArrayList<>()).add(mspt);
        }
        double[] medians = new double[24];
        for (int h = 0; h < 24; h++) {
            List<Double> vals = byHour.get(h);
            if (vals == null || vals.isEmpty()) {
                continue;
            }
            vals.sort(Double::compareTo);
            int idx = vals.size() / 2;
            medians[h] = vals.get(idx);
        }
        return medians;
    }

    private static int hourUtc(JsonObject row) {
        try {
            return Instant.parse(row.get("ts").getAsString()).atZone(ZoneOffset.UTC).getHour();
        } catch (Exception e) {
            return -1;
        }
    }

    private static JsonArray buildStickyLagEpisodes(
            List<JsonObject> rows, double msptWarn, LimitResolver limits) {
        final double stickyLagMinMinutes = limits.value("limit.insights.sticky_lag_minutes");
        JsonArray episodes = new JsonArray();
        boolean hadPlayers = false;
        int idleHighMsptStreak = 0;
        long episodeStart = 0;
        double peakMspt = 0;

        for (JsonObject row : rows) {
            int players = row.has("players_max") ? row.get("players_max").getAsInt() : 0;
            Double msptBoxed = msptOf(row);
            boolean hasMspt = msptBoxed != null;
            double mspt = hasMspt ? msptBoxed : 0;
            long epoch = rowEpoch(row);

            if (players > 0) {
                if (idleHighMsptStreak >= stickyLagMinMinutes) {
                    episodes.add(stickyEpisode(episodeStart, epoch, idleHighMsptStreak, peakMspt));
                }
                hadPlayers = true;
                idleHighMsptStreak = 0;
                peakMspt = 0;
                continue;
            }
            if (!hadPlayers) {
                continue;
            }
            if (!hasMspt) {
                // idle row with no reading (rollup gap): neither extends nor resets the streak
                continue;
            }
            if (mspt >= msptWarn) {
                if (idleHighMsptStreak == 0) {
                    episodeStart = epoch;
                }
                idleHighMsptStreak++;
                peakMspt = Math.max(peakMspt, mspt);
            } else if (idleHighMsptStreak >= stickyLagMinMinutes) {
                episodes.add(stickyEpisode(episodeStart, epoch, idleHighMsptStreak, peakMspt));
                idleHighMsptStreak = 0;
                peakMspt = 0;
            } else {
                idleHighMsptStreak = 0;
                peakMspt = 0;
            }
        }
        if (idleHighMsptStreak >= stickyLagMinMinutes) {
            long end = rows.isEmpty() ? episodeStart : rowEpoch(rows.get(rows.size() - 1));
            episodes.add(stickyEpisode(episodeStart, end, idleHighMsptStreak, peakMspt));
        }
        return episodes;
    }

    private static JsonObject stickyEpisode(long startEpoch, long endEpoch, int durationMin, double peakMspt) {
        JsonObject ep = new JsonObject();
        ep.addProperty("started_at", Instant.ofEpochSecond(startEpoch).toString());
        ep.addProperty("ended_at", Instant.ofEpochSecond(endEpoch).toString());
        ep.addProperty("duration_min", durationMin);
        ep.addProperty("peak_mspt", PerformanceRollupAccumulator.round1(peakMspt));
        ep.addProperty("narrative", RulebookText.say("text.insight.sticky_narrative", RulebookText.values(
                "minutes", String.format(Locale.US, "%d", durationMin),
                "peak", String.format(Locale.US, "%.0f", peakMspt))));
        return ep;
    }

    private static JsonArray buildInsights(
            JsonObject busyQuiet,
            JsonArray playerBins,
            long idleOutliers,
            JsonArray stickyLag,
            String window,
            LimitResolver limits,
            JsonObject meta
    ) {
        List<JsonObject> insights = collectInsights(busyQuiet, playerBins, idleOutliers, stickyLag, window, limits,
                meta);
        JsonArray arr = new JsonArray();
        for (int i = 0; i < Math.min(5, insights.size()); i++) {
            arr.add(insights.get(i));
        }
        return arr;
    }

    /** Full insight list for Performance tab (no 5-item cap); idle slow minutes counted from the example list. */
    static JsonArray buildInsightsFull(
            JsonObject busyQuiet,
            JsonArray playerBins,
            JsonArray outliers,
            JsonArray stickyLag,
            String window,
            LimitResolver limits
    ) {
        return buildInsightsFull(busyQuiet, playerBins, idleExamples(outliers), stickyLag, window, limits);
    }

    /** Full insight list for Performance tab (no 5-item cap), with no server scope. */
    static JsonArray buildInsightsFull(
            JsonObject busyQuiet,
            JsonArray playerBins,
            long idleOutliers,
            JsonArray stickyLag,
            String window,
            LimitResolver limits
    ) {
        return buildInsightsFull(busyQuiet, playerBins, idleOutliers, stickyLag, window, limits, null);
    }

    /** Full insight list for Performance tab (no 5-item cap); {@code meta} is the running server's meta. */
    static JsonArray buildInsightsFull(
            JsonObject busyQuiet,
            JsonArray playerBins,
            long idleOutliers,
            JsonArray stickyLag,
            String window,
            LimitResolver limits,
            JsonObject meta
    ) {
        List<JsonObject> insights = collectInsights(busyQuiet, playerBins, idleOutliers, stickyLag, window, limits,
                meta);
        JsonArray arr = new JsonArray();
        insights.forEach(arr::add);
        return arr;
    }

    /** The idle slow minutes among the example list. */
    private static long idleExamples(JsonArray outliers) {
        long idle = 0;
        if (outliers != null) {
            for (int i = 0; i < outliers.size(); i++) {
                if (isIdleOutlier(outliers.get(i).getAsJsonObject())) {
                    idle++;
                }
            }
        }
        return idle;
    }

    // ------------------------------------------------------------------ the five list cards (R14 T9)

    private static final String CARD_STICKY = "insight.lag.sticky";
    private static final String CARD_BUSY = "insight.hours.busy";
    private static final String CARD_QUIET = "insight.hours.quiet";
    private static final String CARD_IDLE = "insight.lag.outlier-idle";
    private static final String CARD_CORRELATION = "insight.lag.player-correlation";

    /** The list cards this class builds, in the order they are added to the list (the sort is stable). */
    static final List<String> LIST_CARD_IDS =
            List.of(CARD_STICKY, CARD_BUSY, CARD_QUIET, CARD_IDLE, CARD_CORRELATION);

    /**
     * The ids of the insight cards Java builds itself. A rule with one of these ids decides the card (whether it
     * shows, how severe); it never adds a second card. Callers that append rule findings drop these ids.
     */
    public static java.util.Set<String> javaCardIds() {
        return java.util.Set.copyOf(LIST_CARD_IDS);
    }

    /** The severity of each card when no rule gives a usable one. Today's answer, kept as the frozen fallback. */
    private static String frozenSeverity(String id) {
        switch (id) {
            case CARD_STICKY:
            case CARD_IDLE:
                return "warning";
            default:
                return "info";
        }
    }

    /** The facts {@link #cardBag} puts in the bag. Set here, so the fact-supply check reads this list. */
    public static java.util.Set<String> factNames() {
        return java.util.Set.of("insights.sticky.episode_count", "insights.busy.hour_count",
                "insights.quiet.hour_count", "insights.outlier_idle.count", "insights.players.busy_idle_ratio",
                "insights.players.busy_mspt", "insights.busy.top_avg_players", "insights.busy.top_vs_median_ratio",
                "insights.quiet.bottom_avg_players");
    }

    /**
     * Puts the list-card facts in {@code b}. A number that cannot be worked out is left out, so a rule never reads a
     * guess: the busy over idle ratio is absent when there is no idle reading or the idle reading is zero.
     */
    private static void putCardFacts(Facts.Builder b, JsonObject busyQuiet, JsonArray playerBins,
                                     long idleOutliers, JsonArray stickyLag) {
        b.put("insights.sticky.episode_count", stickyLag == null ? 0 : stickyLag.size());
        b.put("insights.busy.hour_count", hourCount(busyQuiet, "busy_hours"));
        b.put("insights.quiet.hour_count", hourCount(busyQuiet, "quiet_hours"));
        b.put("insights.outlier_idle.count", Math.max(0L, idleOutliers));
        double[] pair = idleAndBusyMspt(playerBins);
        if (pair != null && pair[0] > 0) {
            AdviceBags.putFinite(b, "insights.players.busy_idle_ratio", pair[1] / pair[0]);
        }
        if (pair != null) {
            AdviceBags.putFinite(b, "insights.players.busy_mspt", pair[1]);
        }
        Double top = firstAvgPlayers(busyQuiet, "busy_hours");
        if (top != null) {
            AdviceBags.putFinite(b, "insights.busy.top_avg_players", top);
        }
        Double bottom = firstAvgPlayers(busyQuiet, "quiet_hours");
        if (bottom != null) {
            AdviceBags.putFinite(b, "insights.quiet.bottom_avg_players", bottom);
        }
        if (busyQuiet != null && busyQuiet.has("top_vs_median_ratio") && busyQuiet.get("top_vs_median_ratio").isJsonPrimitive()) {
            AdviceBags.putFinite(b, "insights.busy.top_vs_median_ratio", busyQuiet.get("top_vs_median_ratio").getAsDouble());
        }
    }

    /** The average players of the first hour in {@code key}, or null when there is none. */
    private static Double firstAvgPlayers(JsonObject busyQuiet, String key) {
        if (busyQuiet == null || !busyQuiet.has(key) || !busyQuiet.get(key).isJsonArray()
                || busyQuiet.getAsJsonArray(key).isEmpty()) {
            return null;
        }
        JsonObject h = busyQuiet.getAsJsonArray(key).get(0).getAsJsonObject();
        return h.has("avg_players") ? h.get("avg_players").getAsDouble() : null;
    }

    /** The list-card facts for rules, from the pieces this class works out. */
    public static Facts cardBag(JsonObject busyQuiet, JsonArray playerBins, long idleOutliers, JsonArray stickyLag) {
        return cardBag(busyQuiet, playerBins, idleOutliers, stickyLag, null);
    }

    /** Same, scoped to the server {@code meta} describes ({@link ServerScope#fromMeta}; none when null). */
    public static Facts cardBag(JsonObject busyQuiet, JsonArray playerBins, long idleOutliers, JsonArray stickyLag,
                                JsonObject meta) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin()).scope(ServerScope.fromMeta(meta));
        putCardFacts(b, busyQuiet, playerBins, idleOutliers, stickyLag);
        return b.build();
    }

    /**
     * The list-card facts read back from a finished analysis, for the fact supply. The idle count comes from the
     * example list (20 minutes at most), which is all an analysis holds.
     */
    public static void putCardFacts(JsonObject analysis, Facts.Builder out) {
        if (analysis == null) {
            return;
        }
        JsonObject bq = analysis.has("busy_quiet") && analysis.get("busy_quiet").isJsonObject()
                ? analysis.getAsJsonObject("busy_quiet") : new JsonObject();
        JsonArray bins = analysis.has("player_bins") && analysis.get("player_bins").isJsonArray()
                ? analysis.getAsJsonArray("player_bins") : new JsonArray();
        JsonArray sticky = analysis.has("sticky_lag") && analysis.get("sticky_lag").isJsonArray()
                ? analysis.getAsJsonArray("sticky_lag") : new JsonArray();
        JsonArray examples = analysis.has("outlier_minutes") && analysis.get("outlier_minutes").isJsonArray()
                ? analysis.getAsJsonArray("outlier_minutes") : new JsonArray();
        putCardFacts(out, bq, bins, idleExamples(examples), sticky);
    }

    private static int hourCount(JsonObject busyQuiet, String key) {
        return busyQuiet != null && busyQuiet.has(key) && busyQuiet.get(key).isJsonArray()
                ? busyQuiet.getAsJsonArray(key).size() : 0;
    }

    /**
     * The idle and the busy MSPT from the player bins, as {idle, busy}, or null when the list is short or either
     * reading is missing. Bins are ordered empty, light, mid, busy; the last occupied band wins the busy side.
     */
    private static double[] idleAndBusyMspt(JsonArray playerBins) {
        if (playerBins == null || playerBins.size() < 2) {
            return null;
        }
        double idleMspt = -1;
        double busyMspt = -1;
        for (int i = 0; i < playerBins.size(); i++) {
            JsonObject b = playerBins.get(i).getAsJsonObject();
            if (!b.has("mspt_avg") || !b.has("players_band")) {
                continue;
            }
            String band = b.get("players_band").getAsString();
            double mspt = b.get("mspt_avg").getAsDouble();
            if ("0".equals(band)) {
                idleMspt = mspt;
            } else {
                busyMspt = mspt;
            }
        }
        return idleMspt >= 0 && busyMspt >= 0 ? new double[] {idleMspt, busyMspt} : null;
    }

    /** Today's answer for one list card, frozen: exists or not, and how severe. Goes with the Java audit (R15). */
    public static AdviceDecision frozen(String id, JsonObject busyQuiet, JsonArray playerBins, long idleOutliers,
                                        JsonArray stickyLag) {
        boolean exists = switch (id) {
            case CARD_STICKY -> stickyLag != null && stickyLag.size() > 0;
            case CARD_BUSY -> {
                Double top = firstAvgPlayers(busyQuiet, "busy_hours");
                yield top != null && top >= 2 && busyQuiet.has("top_vs_median_ratio")
                        && busyQuiet.get("top_vs_median_ratio").getAsDouble() >= 1.5;
            }
            case CARD_QUIET -> {
                Double bottom = firstAvgPlayers(busyQuiet, "quiet_hours");
                yield bottom != null && bottom < 0.5 && hourCount(busyQuiet, "busy_hours") > 0;
            }
            case CARD_IDLE -> idleOutliers >= 2;
            case CARD_CORRELATION -> {
                double[] pair = idleAndBusyMspt(playerBins);
                yield pair != null && pair[1] > pair[0] * 2.0 && pair[1] >= 25;
            }
            default -> false;
        };
        if (!exists) {
            return AdviceDecision.none();
        }
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, "card", "",
                Map.of("severity", frozenSeverity(id)));
    }

    /** Today's answer per list card as an insight fallback. Public so seam tests in other packages can use it. */
    public static InsightFallback frozenFallback(JsonObject busyQuiet, JsonArray playerBins, long idleOutliers,
                                                 JsonArray stickyLag) {
        return (id, facts) -> frozen(id, busyQuiet, playerBins, idleOutliers, stickyLag);
    }

    /** True when the decision makes a card: a rule answered, or the frozen answer said there is one. */
    public static boolean cardExists(AdviceDecision d) {
        return d != null && (!d.fromFallback() || !d.verdict().isBlank());
    }

    /** One decision per list card, from the {@code insight.*} rules; today's answer where no rule gives one. */
    static Map<String, AdviceDecision> decideCards(JsonObject busyQuiet, JsonArray playerBins, long idleOutliers,
                                                   JsonArray stickyLag, LimitResolver limits) {
        return decideCards(busyQuiet, playerBins, idleOutliers, stickyLag, limits, null);
    }

    /** Same, for the server {@code meta} describes. */
    static Map<String, AdviceDecision> decideCards(JsonObject busyQuiet, JsonArray playerBins, long idleOutliers,
                                                   JsonArray stickyLag, LimitResolver limits, JsonObject meta) {
        Facts bag = cardBag(busyQuiet, playerBins, idleOutliers, stickyLag, meta);
        return InsightRules.decideAll(bag, new java.util.LinkedHashSet<>(LIST_CARD_IDS),
                frozenFallback(busyQuiet, playerBins, idleOutliers, stickyLag), limits);
    }

    private static String cardSeverity(String id, AdviceDecision d) {
        Object sev = d.data().get("severity");
        if (sev instanceof String w && ("critical".equals(w) || "warning".equals(w) || "info".equals(w))) {
            return w;
        }
        return frozenSeverity(id);
    }

    private static List<JsonObject> collectInsights(
            JsonObject busyQuiet,
            JsonArray playerBins,
            long idleOutliers,
            JsonArray stickyLag,
            String window,
            LimitResolver limits,
            JsonObject meta
    ) {
        List<JsonObject> insights = new ArrayList<>();
        Map<String, AdviceDecision> decided = decideCards(busyQuiet, playerBins, idleOutliers, stickyLag, limits,
                meta);

        for (String id : LIST_CARD_IDS) {
            AdviceDecision d = decided.get(id);
            if (!cardExists(d)) {
                continue;
            }
            JsonObject card = buildCard(id, cardSeverity(id, d), busyQuiet, playerBins, idleOutliers, stickyLag, window);
            if (card != null) {
                insights.add(card);
            }
        }

        insights.sort((a, b) -> severityRank(a) - severityRank(b));
        return insights;
    }

    /** The words and tab of one list card. Null when the data the words need is not there. */
    private static JsonObject buildCard(String id, String severity, JsonObject busyQuiet, JsonArray playerBins,
                                        long idleOutliers, JsonArray stickyLag, String window) {
        switch (id) {
            case CARD_STICKY: {
                String detail = RulebookText.say("text.insight.sticky_detail_default", RulebookText.values());
                if (stickyLag != null && stickyLag.size() > 0) {
                    JsonObject latest = stickyLag.get(stickyLag.size() - 1).getAsJsonObject();
                    if (latest.has("narrative")) {
                        detail = latest.get("narrative").getAsString();
                    }
                }
                return insight(id, severity, RulebookText.say("text.insight.sticky_title", RulebookText.values()),
                        detail, "performance");
            }
            case CARD_BUSY: {
                JsonArray busy = busyQuiet.getAsJsonArray("busy_hours");
                StringBuilder detail = new StringBuilder();
                for (int i = 0; i < busy.size(); i++) {
                    JsonObject h = busy.get(i).getAsJsonObject();
                    if (!detail.isEmpty()) {
                        detail.append("; ");
                    }
                    detail.append(h.get("label").getAsString());
                    if (h.has("avg_players")) {
                        detail.append(RulebookText.say("text.insight.avg_players_suffix", RulebookText.values(
                                "n", String.format(Locale.US, "%.1f", h.get("avg_players").getAsDouble()))));
                    }
                }
                return insight(id, severity, RulebookText.say("text.insight.busy_hours_title",
                        RulebookText.values("window", String.valueOf(window))), detail.toString(), "performance");
            }
            case CARD_QUIET: {
                JsonArray quiet = busyQuiet.getAsJsonArray("quiet_hours");
                if (quiet.size() == 0) {
                    return null;
                }
                JsonObject q = quiet.get(0).getAsJsonObject();
                return insight(id, severity, RulebookText.say("text.insight.quiet_hours_title", RulebookText.values()),
                        q.get("label").getAsString() + (q.has("avg_players")
                                ? RulebookText.say("text.insight.avg_players_suffix", RulebookText.values(
                                        "n", String.format(Locale.US, "%.1f", q.get("avg_players").getAsDouble())))
                                : ""),
                        "performance");
            }
            case CARD_IDLE:
                return insight(id, severity, RulebookText.say("text.insight.outlier_idle_title", RulebookText.values()),
                        RulebookText.say("text.insight.outlier_idle_detail",
                                RulebookText.values("count", String.valueOf(idleOutliers))),
                        "issues");
            case CARD_CORRELATION: {
                double[] pair = idleAndBusyMspt(playerBins);
                if (pair == null) {
                    return null;
                }
                return insight(id, severity,
                        RulebookText.say("text.insight.player_correlation_title", RulebookText.values()),
                        RulebookText.say("text.insight.player_correlation_detail", RulebookText.values(
                                "idle", String.format(Locale.US, "%.0f", pair[0]),
                                "busy", String.format(Locale.US, "%.0f", pair[1]))),
                        "performance");
            }
            default:
                return null;
        }
    }

    /** A copy of {@code cards} in severity order (critical, warning, info); equal severities keep their order. */
    static JsonArray sortBySeverity(JsonArray cards) {
        List<JsonObject> list = new ArrayList<>();
        for (int i = 0; i < cards.size(); i++) {
            list.add(cards.get(i).getAsJsonObject());
        }
        list.sort((a, b) -> severityRank(a) - severityRank(b));
        JsonArray out = new JsonArray();
        list.forEach(out::add);
        return out;
    }

    /** Sort rank, critical lowest. Unknown severity still ranks like info. */
    static int severityRank(JsonObject insight) {
        String sev = insight.has("severity") ? insight.get("severity").getAsString() : "info";
        return 3 - Math.max(SeverityOrder.rank(sev), 1);
    }

    public static JsonArray buildHourOfWeek(List<JsonObject> rows) {
        WeekCell[][] grid = new WeekCell[7][24];
        for (int d = 0; d < 7; d++) {
            for (int h = 0; h < 24; h++) {
                grid[d][h] = new WeekCell(d, h);
            }
        }
        for (JsonObject row : rows) {
            if (!row.has("ts")) {
                continue;
            }
            try {
                var zdt = Instant.parse(row.get("ts").getAsString()).atZone(ZoneOffset.UTC);
                int dow = zdt.getDayOfWeek().getValue() % 7;
                int hour = zdt.getHour();
                WeekCell cell = grid[dow][hour];
                cell.minutes++;
                if (row.has("players_max")) {
                    cell.playersSum += row.get("players_max").getAsInt();
                }
                Double mspt = msptOf(row);
                if (mspt != null) {
                    cell.msptSum += mspt;
                    cell.msptMinutes++;
                }
                if (row.has("tps_avg")) {
                    cell.tpsSum += row.get("tps_avg").getAsDouble();
                }
                if (row.has("low_tps_flag") && row.get("low_tps_flag").getAsBoolean()) {
                    cell.lowTps++;
                }
            } catch (Exception ignored) {
            }
        }
        JsonArray cells = new JsonArray();
        for (int d = 0; d < 7; d++) {
            for (int h = 0; h < 24; h++) {
                if (grid[d][h].minutes > 0) {
                    cells.add(grid[d][h].toJson());
                }
            }
        }
        return cells;
    }

    static JsonArray buildDailySeries(List<JsonObject> rows) {
        Map<String, DayBucket> byDay = new HashMap<>();
        for (JsonObject row : rows) {
            if (!row.has("ts")) {
                continue;
            }
            try {
                var zdt = Instant.parse(row.get("ts").getAsString()).atZone(ZoneOffset.UTC);
                String day = zdt.toLocalDate().toString();
                DayBucket b = byDay.computeIfAbsent(day, k -> new DayBucket(day));
                b.add(row);
            } catch (Exception ignored) {
            }
        }
        List<DayBucket> sorted = new ArrayList<>(byDay.values());
        sorted.sort(Comparator.comparing(b -> b.date));
        JsonArray arr = new JsonArray();
        sorted.forEach(b -> arr.add(b.toJson()));
        return arr;
    }

    static JsonObject buildPeriodCompare(
            List<JsonObject> currentRows,
            List<JsonObject> priorRows,
            JsonArray currentSticky,
            JsonArray priorSticky,
            int currentOutlierCount,
            int priorOutlierCount,
            String window
    ) {
        JsonObject out = new JsonObject();
        out.addProperty("window", window);
        out.add("current", periodStats(currentRows, currentSticky, currentOutlierCount));
        out.add("prior", periodStats(priorRows, priorSticky, priorOutlierCount));
        JsonObject deltas = new JsonObject();
        JsonObject cur = out.getAsJsonObject("current");
        JsonObject pri = out.getAsJsonObject("prior");
        addDelta(deltas, "mspt_avg", cur, pri);
        addDelta(deltas, "low_tps_minutes", cur, pri);
        addDelta(deltas, "players_peak", cur, pri);
        addDelta(deltas, "sticky_episode_count", cur, pri);
        addDelta(deltas, "outlier_count", cur, pri);
        out.add("deltas", deltas);
        return out;
    }

    static JsonObject buildSummaryExtended(
            List<JsonObject> rows,
            JsonArray stickyLag,
            JsonArray outliers
    ) {
        return buildSummaryExtended(rows, stickyLag, outliers.size());
    }

    static JsonObject buildSummaryExtended(
            List<JsonObject> rows,
            JsonArray stickyLag,
            int outlierCount
    ) {
        JsonObject s = new JsonObject();
        s.addProperty("sample_minutes", rows.size());
        if (rows.isEmpty()) {
            return s;
        }
        List<Double> mspt = new ArrayList<>();
        List<Double> msptP95 = new ArrayList<>();
        List<Double> jitter = new ArrayList<>();
        List<Double> heap = new ArrayList<>();
        List<Double> heapPeakCandidates = new ArrayList<>();
        List<Double> mem = new ArrayList<>();
        List<Double> cpu = new ArrayList<>();
        List<Double> tps = new ArrayList<>();
        List<Integer> players = new ArrayList<>();
        List<Double> heapPressure = new ArrayList<>();
        List<Double> heapPressurePeakCandidates = new ArrayList<>();
        List<Double> heapAfterGc = new ArrayList<>();
        List<Double> gcPause = new ArrayList<>();
        int lowTps = 0;
        for (JsonObject row : rows) {
            Double msptRow = msptOf(row);
            if (msptRow != null) {
                mspt.add(msptRow);
            }
            if (row.has("mspt_p95")) {
                msptP95.add(row.get("mspt_p95").getAsDouble());
            }
            if (row.has("mspt_jitter_max")) {
                jitter.add(row.get("mspt_jitter_max").getAsDouble());
            }
            if (row.has("heap_used_gb_avg")) {
                heap.add(row.get("heap_used_gb_avg").getAsDouble());
            }
            if (row.has("heap_used_gb_max")) {
                heapPeakCandidates.add(row.get("heap_used_gb_max").getAsDouble());
            } else if (row.has("heap_used_gb_avg")) {
                heapPeakCandidates.add(row.get("heap_used_gb_avg").getAsDouble());
            }
            if (row.has("mem_used_gb_avg")) {
                mem.add(row.get("mem_used_gb_avg").getAsDouble());
            }
            if (row.has("cpu_pct_avg")) {
                cpu.add(row.get("cpu_pct_avg").getAsDouble());
            }
            if (row.has("heap_pressure_pct_avg")) {
                heapPressure.add(row.get("heap_pressure_pct_avg").getAsDouble());
            }
            if (row.has("heap_after_gc_pct_avg") && !row.get("heap_after_gc_pct_avg").isJsonNull()) {
                heapAfterGc.add(row.get("heap_after_gc_pct_avg").getAsDouble());
            }
            if (row.has("heap_pressure_pct_max")) {
                heapPressurePeakCandidates.add(row.get("heap_pressure_pct_max").getAsDouble());
            } else if (row.has("heap_pressure_pct_avg")) {
                heapPressurePeakCandidates.add(row.get("heap_pressure_pct_avg").getAsDouble());
            }
            if (row.has("gc_pause_pct_avg")) {
                gcPause.add(row.get("gc_pause_pct_avg").getAsDouble());
            }
            if (row.has("tps_avg")) {
                tps.add(row.get("tps_avg").getAsDouble());
            }
            if (row.has("players_max")) {
                players.add(row.get("players_max").getAsInt());
            }
            if (row.has("low_tps_flag") && row.get("low_tps_flag").getAsBoolean()) {
                lowTps++;
            }
        }
        if (!tps.isEmpty()) {
            s.addProperty("tps_avg", PerformanceRollupAccumulator.round2(PerformanceRollupAccumulator.avg(tps)));
        }
        if (!mspt.isEmpty()) {
            s.addProperty("mspt_avg", PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.avg(mspt)));
        }
        if (!msptP95.isEmpty()) {
            s.addProperty("mspt_p95", PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.p95(msptP95)));
        }
        if (!jitter.isEmpty()) {
            s.addProperty("mspt_jitter_max", PerformanceRollupAccumulator.round1(java.util.Collections.max(jitter)));
        }
        if (!heap.isEmpty()) {
            s.addProperty("heap_used_gb_avg", PerformanceRollupAccumulator.round2(PerformanceRollupAccumulator.avg(heap)));
            s.addProperty("heap_used_gb_p95", PerformanceRollupAccumulator.round2(PerformanceRollupAccumulator.p95(heap)));
        }
        if (!heapPeakCandidates.isEmpty()) {
            s.addProperty("heap_used_gb_peak",
                    PerformanceRollupAccumulator.round2(java.util.Collections.max(heapPeakCandidates)));
        }
        if (!mem.isEmpty()) {
            s.addProperty("mem_used_gb_avg", PerformanceRollupAccumulator.round2(PerformanceRollupAccumulator.avg(mem)));
        }
        if (!cpu.isEmpty()) {
            s.addProperty("cpu_pct_avg", PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.avg(cpu)));
        }
        if (!heapPressure.isEmpty()) {
            s.addProperty("heap_pressure_pct_avg",
                    PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.avg(heapPressure)));
            s.addProperty("heap_pressure_pct_p95",
                    PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.p95(heapPressure)));
        }
        if (!heapAfterGc.isEmpty()) {
            s.addProperty("heap_after_gc_pct_avg",
                    PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.avg(heapAfterGc)));
            s.addProperty("heap_after_gc_pct_p95",
                    PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.p95(heapAfterGc)));
        }
        if (!heapPressurePeakCandidates.isEmpty()) {
            s.addProperty("heap_pressure_pct_peak",
                    PerformanceRollupAccumulator.round1(java.util.Collections.max(heapPressurePeakCandidates)));
        }
        if (!gcPause.isEmpty()) {
            s.addProperty("gc_pause_pct_avg",
                    PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.avg(gcPause)));
        }
        if (!players.isEmpty()) {
            s.addProperty("players_peak", java.util.Collections.max(players));
        }
        s.addProperty("low_tps_minutes", lowTps);
        s.addProperty("sticky_episode_count", stickyLag.size());
        s.addProperty("outlier_count", outlierCount);
        return s;
    }

    /** A rollup row that carries a heap reading (the same field the heap average is built from). */
    private static boolean hasHeapReading(JsonObject row) {
        return row.has("heap_used_gb_avg") && !row.get("heap_used_gb_avg").isJsonNull();
    }

    /**
     * Heap peak/p95 + span coverage for {@link RamSizingAdvisor}, plus window GC input fields.
     */
    public static JsonObject buildRamSizingStats(List<JsonObject> rows, LimitResolver limits) {
        JsonObject s = new JsonObject();
        List<JsonObject> sorted = sortRowsByTime(rows);
        s.addProperty("sample_minutes", sorted.size());
        if (sorted.isEmpty()) {
            s.addProperty("sufficient_data", false);
            s.addProperty("span_days", 0);
            return s;
        }
        // Only rows with a heap reading count, for the span and for the floor: a server whose rollups carry no JVM
        // numbers has no heap history (RC A6).
        List<JsonObject> heap = sorted.stream().filter(PerformanceInsightEngine::hasHeapReading).toList();
        long heapRows = heap.size();
        double spanDays = heap.isEmpty() ? 0
                : Math.max(0, (rowEpoch(heap.getLast()) - rowEpoch(heap.getFirst())) / 86400.0);
        s.addProperty("span_days", PerformanceRollupAccumulator.round2(spanDays));
        // Minute buckets at the window edge often land just under 7.0 calendar days.
        // Enough means a long enough span and enough readings in it: two sparse hours a week apart are not a week.
        double minSamples = limits.value("limit.ram.min_samples");
        if (Double.isNaN(minSamples)) {
            minSamples = 1440;
        }
        s.addProperty("sufficient_data", spanDays + (1.0 / 24.0) >= limits.value("limit.ram.min_span_days")
                && heapRows >= minSamples);

        JsonObject summary = buildSummaryExtended(sorted, new JsonArray(), new JsonArray());
        for (String key : List.of(
                "heap_used_gb_avg", "heap_used_gb_p95", "heap_used_gb_peak",
                "heap_pressure_pct_avg", "heap_pressure_pct_p95", "heap_pressure_pct_peak",
                "heap_after_gc_pct_avg", "heap_after_gc_pct_p95",
                "gc_pause_pct_avg", "mspt_avg", "mspt_p95")) {
            if (summary.has(key)) {
                s.add(key, summary.get(key));
            }
        }
        return s;
    }

    /**
     * Build {@link GcAdvisor} input from window L1 stats (not last-report verdict).
     */
    public static JsonObject buildWindowGcAdvisorInput(JsonObject ramStats, double msptWarn) {
        JsonObject in = new JsonObject();
        if (ramStats == null) {
            return in;
        }
        // The verdict reads the heap after collections. The RAM stats keep the before-GC p95 for sizing, but
        // it is not used here: with no after-GC number the heap is missing, not guessed (spec 9.2, Q2).
        if (ramStats.has("heap_after_gc_pct_p95")) {
            in.addProperty("heap_pressure_pct", ramStats.get("heap_after_gc_pct_p95").getAsDouble());
            in.addProperty("sustained_heap_pressure", true);
        } else if (ramStats.has("heap_after_gc_pct_avg")) {
            in.addProperty("heap_pressure_pct", ramStats.get("heap_after_gc_pct_avg").getAsDouble());
            in.addProperty("sustained_heap_pressure", true);
        }
        if (ramStats.has("gc_pause_pct_avg")) {
            in.addProperty("gc_pause_pct_of_wall", ramStats.get("gc_pause_pct_avg").getAsDouble());
            in.addProperty("sustained_gc_pause", true);
        }
        double mspt = Double.NaN;
        if (ramStats.has("mspt_p95")) {
            mspt = ramStats.get("mspt_p95").getAsDouble();
        } else if (ramStats.has("mspt_avg")) {
            mspt = ramStats.get("mspt_avg").getAsDouble();
        }
        if (!Double.isNaN(mspt)) {
            in.addProperty("mspt", mspt);
            if (mspt >= msptWarn) {
                in.addProperty("tick_lag", true);
            }
        }
        return in;
    }

    /**
     * Window p50/p95 of minute averages for performance baseline compare (1.1.5).
     */
    public static JsonObject buildBaselineMetrics(List<JsonObject> rows) {
        JsonObject out = new JsonObject();
        List<JsonObject> sorted = sortRowsByTime(rows);
        out.addProperty("sample_minutes", sorted.size());
        if (sorted.isEmpty()) {
            return out;
        }
        List<Double> tps = new ArrayList<>();
        List<Double> mspt = new ArrayList<>();
        List<Double> heap = new ArrayList<>();
        List<Integer> players = new ArrayList<>();
        for (JsonObject row : sorted) {
            if (row.has("tps_avg") && !row.get("tps_avg").isJsonNull()) {
                tps.add(row.get("tps_avg").getAsDouble());
            }
            if (row.has("mspt_avg") && !row.get("mspt_avg").isJsonNull()) {
                mspt.add(row.get("mspt_avg").getAsDouble());
            }
            if (row.has("heap_pressure_pct_avg") && !row.get("heap_pressure_pct_avg").isJsonNull()) {
                heap.add(row.get("heap_pressure_pct_avg").getAsDouble());
            }
            if (row.has("players_max") && !row.get("players_max").isJsonNull()) {
                players.add(row.get("players_max").getAsInt());
            }
        }
        if (!tps.isEmpty()) {
            out.addProperty("tps_p50", PerformanceRollupAccumulator.round2(PerformanceRollupAccumulator.p50(tps)));
            out.addProperty("tps_p95", PerformanceRollupAccumulator.round2(PerformanceRollupAccumulator.p95(tps)));
        }
        if (!mspt.isEmpty()) {
            out.addProperty("mspt_p50", PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.p50(mspt)));
            out.addProperty("mspt_p95", PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.p95(mspt)));
        }
        if (!heap.isEmpty()) {
            out.addProperty("heap_pressure_pct_p50",
                    PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.p50(heap)));
            out.addProperty("heap_pressure_pct_p95",
                    PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.p95(heap)));
        }
        if (!players.isEmpty()) {
            out.addProperty("players_peak", java.util.Collections.max(players));
        }
        return out;
    }

    // ------------------------------------------------------------------ the correlation cards (R14 T10)

    private static final String CORR_OUTLIERS_UP = "insight.lag.outliers-up";
    private static final String CORR_MSPT_TREND = "insight.lag.mspt-trend";
    private static final String CORR_IDLE = "insight.lag.idle";
    private static final String CORR_STICKY = "insight.lag.sticky-sessions";
    private static final String CORR_BUSY_MSPT = "insight.hours.busy-mspt";

    /** The correlation cards pass 1 answers. They do not depend on one another. */
    static final List<String> CORRELATION_FIRST_PASS_IDS =
            List.of(CORR_OUTLIERS_UP, CORR_MSPT_TREND, CORR_IDLE, CORR_STICKY);

    /**
     * The ids of the correlation cards Java builds itself (pass 1 and the busy-hour card of pass 2). A rule with one
     * of these ids decides that card and never adds a second one.
     */
    public static java.util.Set<String> correlationCardIds() {
        java.util.Set<String> all = new java.util.LinkedHashSet<>(CORRELATION_FIRST_PASS_IDS);
        all.add(CORR_BUSY_MSPT);
        return java.util.Set.copyOf(all);
    }

    /** The facts {@link #correlationBag} puts in the bag when every input is there. */
    public static java.util.Set<String> correlationFactNames() {
        return java.util.Set.of("insights.outliers.delta", "insights.outliers.prior", "insights.mspt.delta_abs",
                "insights.mspt_trend.severity", "insights.idle_outliers.count", "insights.sticky.episode_count",
                "insights.busy.top_avg_mspt", "insights.correlations.count");
    }

    /** The named number of one period-compare delta, or null when the delta or the number is not there. */
    private static Double deltaNumber(JsonObject periodCompare, String delta, String field) {
        if (periodCompare == null || !periodCompare.has("deltas") || !periodCompare.get("deltas").isJsonObject()) {
            return null;
        }
        JsonObject deltas = periodCompare.getAsJsonObject("deltas");
        if (!deltas.has(delta) || !deltas.get(delta).isJsonObject()) {
            return null;
        }
        JsonObject d = deltas.getAsJsonObject(delta);
        if (!d.has(field) || !d.get(field).isJsonPrimitive() || !d.get(field).getAsJsonPrimitive().isNumber()) {
            return null;
        }
        return d.get(field).getAsDouble();
    }

    /** The average MSPT of the busiest hour, or null when there is no busy hour or it has no reading. */
    private static Double topBusyAvgMspt(JsonObject busyQuiet) {
        if (busyQuiet == null || !busyQuiet.has("busy_hours") || !busyQuiet.get("busy_hours").isJsonArray()) {
            return null;
        }
        JsonArray busy = busyQuiet.getAsJsonArray("busy_hours");
        if (busy.size() == 0 || !busy.get(0).isJsonObject()) {
            return null;
        }
        JsonObject h = busy.get(0).getAsJsonObject();
        if (!h.has("avg_mspt") || !h.get("avg_mspt").isJsonPrimitive()
                || !h.get("avg_mspt").getAsJsonPrimitive().isNumber()) {
            return null;
        }
        return h.get("avg_mspt").getAsDouble();
    }

    /**
     * Puts the correlation facts in {@code b}. A number that is not there is left out, so a rule never reads a
     * guess. {@code count} (how many cards pass 1 made) is put only for pass 2. The idle count is the full count of
     * slow idle minutes (R14 Q1).
     */
    public static void putCorrelationFacts(Facts.Builder b, JsonObject busyQuiet, JsonArray stickyLag,
                                           JsonObject periodCompare, long idleOutliers, Integer count) {
        Double outDelta = deltaNumber(periodCompare, "outlier_count", "delta");
        if (outDelta != null) {
            AdviceBags.putFinite(b, "insights.outliers.delta", outDelta);
        }
        Double outPrior = deltaNumber(periodCompare, "outlier_count", "prior");
        if (outPrior != null) {
            AdviceBags.putFinite(b, "insights.outliers.prior", outPrior);
        }
        Double msptDelta = deltaNumber(periodCompare, "mspt_avg", "delta");
        if (msptDelta != null && !msptDelta.isNaN() && !msptDelta.isInfinite()) {
            AdviceBags.putFinite(b, "insights.mspt.delta_abs", Math.abs(msptDelta));
            b.put("insights.mspt_trend.severity", msptDelta > 0 ? "warning" : "info");
        }
        b.put("insights.idle_outliers.count", Math.max(0L, idleOutliers));
        b.put("insights.sticky.episode_count", stickyLag == null ? 0 : stickyLag.size());
        Double top = topBusyAvgMspt(busyQuiet);
        if (top != null) {
            AdviceBags.putFinite(b, "insights.busy.top_avg_mspt", top);
        }
        if (count != null) {
            b.put("insights.correlations.count", count.intValue());
        }
    }

    /** The correlation facts for rules, from the pieces {@link #buildCorrelations} works from. */
    public static Facts correlationBag(JsonObject busyQuiet, JsonArray stickyLag, JsonObject periodCompare,
                                       long idleOutliers, Integer count) {
        return correlationBag(busyQuiet, stickyLag, periodCompare, idleOutliers, count, null);
    }

    /** Same, scoped to the server {@code meta} describes ({@link ServerScope#fromMeta}; none when null). */
    public static Facts correlationBag(JsonObject busyQuiet, JsonArray stickyLag, JsonObject periodCompare,
                                       long idleOutliers, Integer count, JsonObject meta) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin()).scope(ServerScope.fromMeta(meta));
        putCorrelationFacts(b, busyQuiet, stickyLag, periodCompare, idleOutliers, count);
        return b.build();
    }

    /**
     * Today's answer for one correlation card, frozen: exists or not, and how severe. {@code count} is how many
     * cards pass 1 made; only the busy-hour card reads it. Goes with the Java audit (R15).
     */
    public static AdviceDecision frozenCorrelation(String id, JsonObject busyQuiet, JsonArray stickyLag,
                                                   JsonObject periodCompare, long idleOutliers, int count) {
        String severity = null;
        switch (id) {
            case CORR_OUTLIERS_UP: {
                Double delta = deltaNumber(periodCompare, "outlier_count", "delta");
                Double prior = deltaNumber(periodCompare, "outlier_count", "prior");
                if (delta != null && delta > 0 && prior != null && prior > 0) {
                    severity = "warning";
                }
                break;
            }
            case CORR_MSPT_TREND: {
                Double delta = deltaNumber(periodCompare, "mspt_avg", "delta");
                if (delta != null && Math.abs(delta) >= 2) {
                    severity = delta > 0 ? "warning" : "info";
                }
                break;
            }
            case CORR_IDLE:
                if (idleOutliers >= 3) {
                    severity = "warning";
                }
                break;
            case CORR_STICKY:
                if (stickyLag != null && stickyLag.size() > 0) {
                    severity = "warning";
                }
                break;
            case CORR_BUSY_MSPT: {
                Double top = topBusyAvgMspt(busyQuiet);
                if (count > 0 && top != null && top > 25) {
                    severity = "info";
                }
                break;
            }
            default:
                break;
        }
        if (severity == null) {
            return AdviceDecision.none();
        }
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, "card", "", Map.of("severity", severity));
    }

    /** Pass 1: one decision for each of the four correlation cards that do not depend on one another. */
    static Map<String, AdviceDecision> decideCorrelationsFirst(JsonObject busyQuiet, JsonArray stickyLag,
                                                               JsonObject periodCompare, long idleOutliers,
                                                               LimitResolver limits) {
        return decideCorrelationsFirst(busyQuiet, stickyLag, periodCompare, idleOutliers, limits, null);
    }

    /** Same, for the server {@code meta} describes. */
    static Map<String, AdviceDecision> decideCorrelationsFirst(JsonObject busyQuiet, JsonArray stickyLag,
                                                               JsonObject periodCompare, long idleOutliers,
                                                               LimitResolver limits, JsonObject meta) {
        Facts bag = correlationBag(busyQuiet, stickyLag, periodCompare, idleOutliers, null, meta);
        return InsightRules.decideAll(bag, new java.util.LinkedHashSet<>(CORRELATION_FIRST_PASS_IDS),
                (id, facts) -> frozenCorrelation(id, busyQuiet, stickyLag, periodCompare, idleOutliers, 0), limits);
    }

    /** Pass 2: the busy-hour card, which only shows beside another correlation card ({@code count} of them). */
    static AdviceDecision decideBusyMspt(JsonObject busyQuiet, JsonArray stickyLag, JsonObject periodCompare,
                                         long idleOutliers, int count, LimitResolver limits) {
        return decideBusyMspt(busyQuiet, stickyLag, periodCompare, idleOutliers, count, limits, null);
    }

    /** Same, for the server {@code meta} describes. */
    static AdviceDecision decideBusyMspt(JsonObject busyQuiet, JsonArray stickyLag, JsonObject periodCompare,
                                         long idleOutliers, int count, LimitResolver limits, JsonObject meta) {
        Facts bag = correlationBag(busyQuiet, stickyLag, periodCompare, idleOutliers, count, meta);
        return InsightRules.decideAll(bag, new java.util.LinkedHashSet<>(List.of(CORR_BUSY_MSPT)),
                (id, facts) -> frozenCorrelation(id, busyQuiet, stickyLag, periodCompare, idleOutliers, count),
                limits).get(CORR_BUSY_MSPT);
    }

    /** The severity of a correlation card: the rule's word when it is a schema word, else today's answer. */
    private static String correlationSeverity(AdviceDecision d, AdviceDecision frozen) {
        Object sev = d.data().get("severity");
        if (sev instanceof String w && ("critical".equals(w) || "warning".equals(w) || "info".equals(w))) {
            return w;
        }
        Object old = frozen.data().get("severity");
        return old instanceof String w ? w : "info";
    }

    /**
     * The correlation cards. Rules decide whether each card exists and how severe it is: pass 1 answers the four
     * independent cards, then the number of cards made so far is published and pass 2 answers the busy-hour card.
     * Java keeps the words, the order (outliers up, MSPT trend, idle lag, sticky sessions, busy hour) and the cap of
     * six, which real input cannot reach (at most five cards are built here). {@code idleOutliers} is the full count
     * of slow idle minutes (R14 Q1), not the 20 kept as examples.
     */
    static JsonArray buildCorrelations(
            JsonObject busyQuiet,
            JsonArray stickyLag,
            JsonObject periodCompare,
            long idleOutliers,
            LimitResolver limits
    ) {
        return buildCorrelations(busyQuiet, stickyLag, periodCompare, idleOutliers, limits, null);
    }

    /** Same, for the server {@code meta} describes. */
    static JsonArray buildCorrelations(
            JsonObject busyQuiet,
            JsonArray stickyLag,
            JsonObject periodCompare,
            long idleOutliers,
            LimitResolver limits,
            JsonObject meta
    ) {
        List<JsonObject> out = new ArrayList<>();
        Map<String, AdviceDecision> first = decideCorrelationsFirst(busyQuiet, stickyLag, periodCompare, idleOutliers,
                limits, meta);

        AdviceDecision up = first.get(CORR_OUTLIERS_UP);
        Double upDelta = deltaNumber(periodCompare, "outlier_count", "delta");
        Double upPrior = deltaNumber(periodCompare, "outlier_count", "prior");
        if (PerformanceInsightEngine.cardExists(up) && upDelta != null && upPrior != null && upPrior > 0
                && periodCompare.has("window")) {
            double pct = 100.0 * upDelta / upPrior;
            out.add(correlationCallout(CORR_OUTLIERS_UP,
                    correlationSeverity(up, frozenCorrelation(CORR_OUTLIERS_UP, busyQuiet, stickyLag, periodCompare, idleOutliers, 0)),
                    RulebookText.say("text.insight.outliers_up_title", RulebookText.values()),
                    RulebookText.say("text.insight.outliers_up_detail", RulebookText.values(
                            "pct", String.format(Locale.US, "%.0f", pct),
                            "window", periodCompare.get("window").getAsString()))));
        }

        AdviceDecision trend = first.get(CORR_MSPT_TREND);
        Double trendDelta = deltaNumber(periodCompare, "mspt_avg", "delta");
        Double trendNow = deltaNumber(periodCompare, "mspt_avg", "current");
        Double trendPrior = deltaNumber(periodCompare, "mspt_avg", "prior");
        if (PerformanceInsightEngine.cardExists(trend) && trendDelta != null && trendNow != null && trendPrior != null) {
            boolean upward = trendDelta > 0;
            out.add(correlationCallout(CORR_MSPT_TREND,
                    correlationSeverity(trend, frozenCorrelation(CORR_MSPT_TREND, busyQuiet, stickyLag, periodCompare, idleOutliers, 0)),
                    upward ? RulebookText.say("text.insight.mspt_trend_title_up", RulebookText.values())
                            : RulebookText.say("text.insight.mspt_trend_title_down", RulebookText.values()),
                    RulebookText.say("text.insight.mspt_trend_detail", RulebookText.values(
                            "now", String.format(Locale.US, "%.1f", trendNow),
                            "prior", String.format(Locale.US, "%.1f", trendPrior)))));
        }

        AdviceDecision idle = first.get(CORR_IDLE);
        if (PerformanceInsightEngine.cardExists(idle)) {
            out.add(correlationCallout(CORR_IDLE,
                    correlationSeverity(idle, frozenCorrelation(CORR_IDLE, busyQuiet, stickyLag, periodCompare, idleOutliers, 0)),
                    RulebookText.say("text.insight.idle_lag_title", RulebookText.values()),
                    RulebookText.say("text.insight.idle_lag_detail", RulebookText.values("count", String.valueOf(idleOutliers)))));
        }

        AdviceDecision sticky = first.get(CORR_STICKY);
        if (PerformanceInsightEngine.cardExists(sticky) && stickyLag != null) {
            out.add(correlationCallout(CORR_STICKY,
                    correlationSeverity(sticky, frozenCorrelation(CORR_STICKY, busyQuiet, stickyLag, periodCompare, idleOutliers, 0)),
                    RulebookText.say("text.insight.sticky_sessions_title", RulebookText.values()),
                    RulebookText.say("text.insight.sticky_sessions_detail", RulebookText.values("count", String.valueOf(stickyLag.size())))));
        }

        // Pass 2: the busy-hour card shows only when another correlation card was made.
        int made = out.size();
        AdviceDecision busyMspt = decideBusyMspt(busyQuiet, stickyLag, periodCompare, idleOutliers, made, limits,
                meta);
        Double top = topBusyAvgMspt(busyQuiet);
        if (PerformanceInsightEngine.cardExists(busyMspt) && top != null) {
            JsonObject h = busyQuiet.getAsJsonArray("busy_hours").get(0).getAsJsonObject();
            if (h.has("label")) {
                out.add(correlationCallout(CORR_BUSY_MSPT,
                        correlationSeverity(busyMspt, frozenCorrelation(CORR_BUSY_MSPT, busyQuiet, stickyLag, periodCompare, idleOutliers, made)),
                        RulebookText.say("text.insight.busy_hour_mspt_title", RulebookText.values()),
                        RulebookText.say("text.insight.busy_hour_mspt_detail", RulebookText.values(
                                "label", h.get("label").getAsString(),
                                "ms", String.valueOf(Math.round(top))))));
            }
        }

        // Real input cannot reach this cap: at most five cards are built above.
        JsonArray arr = new JsonArray();
        for (int i = 0; i < Math.min(6, out.size()); i++) {
            arr.add(out.get(i));
        }
        return arr;
    }

    static WindowSplit splitWindowRows(List<JsonObject> allRows, int windowHours) {
        return splitWindowRows(allRows, windowHours, Instant.now());
    }

    static WindowSplit splitWindowRows(List<JsonObject> allRows, int windowHours, Instant nowInstant) {
        long now = nowInstant.getEpochSecond();
        long currentStart = now - (long) windowHours * 3600L;
        long priorStart = now - (long) windowHours * 2 * 3600L;
        List<JsonObject> current = new ArrayList<>();
        List<JsonObject> prior = new ArrayList<>();
        for (JsonObject row : allRows) {
            long epoch = rowEpoch(row);
            if (epoch >= currentStart) {
                current.add(row);
            } else if (epoch >= priorStart) {
                prior.add(row);
            }
        }
        return new WindowSplit(current, prior, currentStart);
    }

    public static long rowEpochPublic(JsonObject row) {
        return rowEpoch(row);
    }

    private static JsonObject periodStats(List<JsonObject> rows, JsonArray sticky, int outlierCount) {
        JsonObject s = buildSummaryExtended(rows, sticky, outlierCount);
        return s;
    }

    private static void addDelta(JsonObject deltas, String key, JsonObject cur, JsonObject pri) {
        if (!cur.has(key) || !pri.has(key)) {
            return;
        }
        double c = cur.get(key).getAsDouble();
        double p = pri.get(key).getAsDouble();
        JsonObject d = new JsonObject();
        d.addProperty("current", c);
        d.addProperty("prior", p);
        d.addProperty("delta", PerformanceRollupAccumulator.round2(c - p));
        deltas.add(key, d);
    }

    private static JsonObject correlationCallout(String id, String severity, String title, String detail) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("severity", severity);
        o.addProperty("title", title);
        o.addProperty("detail", detail);
        return o;
    }

    static final class WindowSplit {
        final List<JsonObject> current;
        final List<JsonObject> prior;
        final long currentStartEpoch;

        WindowSplit(List<JsonObject> current, List<JsonObject> prior, long currentStartEpoch) {
            this.current = current;
            this.prior = prior;
            this.currentStartEpoch = currentStartEpoch;
        }
    }

    private static final class WeekCell {
        final int dow;
        final int hourUtc;
        int minutes;
        double playersSum;
        double msptSum;
        int msptMinutes;
        double tpsSum;
        int lowTps;

        WeekCell(int dow, int hourUtc) {
            this.dow = dow;
            this.hourUtc = hourUtc;
        }

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("dow", dow);
            o.addProperty("hour_utc", hourUtc);
            o.addProperty("sample_minutes", minutes);
            if (minutes > 0) {
                o.addProperty("avg_players", PerformanceRollupAccumulator.round2(playersSum / minutes));
                o.addProperty("avg_mspt", PerformanceRollupAccumulator.round1(msptMinutes == 0 ? 0 : msptSum / msptMinutes));
                if (tpsSum > 0) {
                    o.addProperty("avg_tps", PerformanceRollupAccumulator.round2(tpsSum / minutes));
                }
            }
            o.addProperty("low_tps_minutes", lowTps);
            return o;
        }
    }

    private static final class DayBucket {
        final String date;
        int minutes;
        final List<Double> tps = new ArrayList<>();
        final List<Double> mspt = new ArrayList<>();
        final List<Double> msptP95 = new ArrayList<>();
        final List<Integer> players = new ArrayList<>();
        final List<Double> heap = new ArrayList<>();
        final List<Double> cpu = new ArrayList<>();
        final List<Double> heapPressure = new ArrayList<>();
        final List<Double> gcPause = new ArrayList<>();
        int lowTps;

        DayBucket(String date) {
            this.date = date;
        }

        void add(JsonObject row) {
            minutes++;
            if (row.has("tps_avg")) {
                tps.add(row.get("tps_avg").getAsDouble());
            }
            Double msptDay = msptOf(row);
            if (msptDay != null) {
                mspt.add(msptDay);
            }
            if (row.has("mspt_p95")) {
                msptP95.add(row.get("mspt_p95").getAsDouble());
            }
            if (row.has("players_max")) {
                players.add(row.get("players_max").getAsInt());
            }
            if (row.has("heap_used_gb_avg")) {
                heap.add(row.get("heap_used_gb_avg").getAsDouble());
            }
            if (row.has("cpu_pct_avg")) {
                cpu.add(row.get("cpu_pct_avg").getAsDouble());
            }
            if (row.has("heap_pressure_pct_avg")) {
                heapPressure.add(row.get("heap_pressure_pct_avg").getAsDouble());
            }
            if (row.has("gc_pause_pct_avg")) {
                gcPause.add(row.get("gc_pause_pct_avg").getAsDouble());
            }
            if (row.has("low_tps_flag") && row.get("low_tps_flag").getAsBoolean()) {
                lowTps++;
            }
        }

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("date", date);
            o.addProperty("minutes", minutes);
            if (!tps.isEmpty()) {
                o.addProperty("tps_avg", PerformanceRollupAccumulator.round2(PerformanceRollupAccumulator.avg(tps)));
            }
            if (!mspt.isEmpty()) {
                o.addProperty("mspt_avg", PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.avg(mspt)));
            }
            if (!msptP95.isEmpty()) {
                o.addProperty("mspt_p95", PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.p95(msptP95)));
            }
            if (!players.isEmpty()) {
                o.addProperty("players_peak", java.util.Collections.max(players));
            }
            if (!heap.isEmpty()) {
                o.addProperty("heap_avg", PerformanceRollupAccumulator.round2(PerformanceRollupAccumulator.avg(heap)));
            }
            if (!cpu.isEmpty()) {
                o.addProperty("cpu_avg", PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.avg(cpu)));
            }
            if (!heapPressure.isEmpty()) {
                o.addProperty("heap_pressure_pct_avg",
                        PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.avg(heapPressure)));
            }
            if (!gcPause.isEmpty()) {
                o.addProperty("gc_pause_pct_avg",
                        PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.avg(gcPause)));
            }
            o.addProperty("low_tps_minutes", lowTps);
            return o;
        }
    }

    private static JsonObject insight(String id, String severity, String title, String detail, String tab) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("severity", severity);
        o.addProperty("title", title);
        o.addProperty("detail", detail);
        o.addProperty("tab", tab);
        return o;
    }

    private static final class HourBucket {
        int hourUtc;
        int minutes;
        double playersSum;
        double msptSum;
        int msptMinutes;

        double avgPlayers() {
            return minutes == 0 ? 0 : playersSum / minutes;
        }

        double avgMspt() {
            return msptMinutes == 0 ? 0 : msptSum / msptMinutes;
        }

        JsonObject toJson(boolean busy) {
            JsonObject o = new JsonObject();
            o.addProperty("hour_utc", hourUtc);
            o.addProperty("label", RulebookText.say("text.insight.hour_label", RulebookText.values(
                    "from", String.format(Locale.US, "%02d", hourUtc),
                    "to", String.format(Locale.US, "%02d", (hourUtc + 1) % 24))));
            o.addProperty("avg_players", PerformanceRollupAccumulator.round2(avgPlayers()));
            o.addProperty("avg_mspt", PerformanceRollupAccumulator.round1(avgMspt()));
            o.addProperty("sample_minutes", minutes);
            o.addProperty("busy", busy);
            return o;
        }
    }

    private static final class BinAccumulator {
        final String band;
        int minutes;
        final List<Double> mspt = new ArrayList<>();
        final List<Double> tps = new ArrayList<>();
        // Each rollup row is one minute, so a plain mean of the minute values is the minutes-weighted mean.
        final List<Double> msptP95 = new ArrayList<>();
        final List<Double> heapGb = new ArrayList<>();
        final List<Double> cpuPct = new ArrayList<>();
        int lowTpsMinutes;

        BinAccumulator(String band) {
            this.band = band;
        }

        void add(JsonObject row) {
            minutes++;
            addNumber(msptP95, row, "mspt_p95");
            addNumber(heapGb, row, "heap_used_gb_avg");
            addNumber(cpuPct, row, "cpu_pct_avg");
            JsonElement low = row.get("low_tps_flag");
            if (low != null && low.isJsonPrimitive() && low.getAsBoolean()) {
                lowTpsMinutes++;
            }
            Double m = msptOf(row);
            if (m != null) {
                mspt.add(m);
            }
            if (row.has("tps_avg")) {
                tps.add(row.get("tps_avg").getAsDouble());
            }
        }

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("players_band", band);
            o.addProperty("minutes", minutes);
            if (!mspt.isEmpty()) {
                o.addProperty("mspt_avg", PerformanceRollupAccumulator.round1(PerformanceRollupAccumulator.avg(mspt)));
            }
            if (!tps.isEmpty()) {
                o.addProperty("tps_avg", PerformanceRollupAccumulator.round2(PerformanceRollupAccumulator.avg(tps)));
            }
            // The worst 5% of tick time is the average of the per-minute p95 values: close, not exact. The Desk says "about".
            addMean(o, "mspt_p95", msptP95, 1);
            addMean(o, "heap_avg_gb", heapGb, 2);
            addMean(o, "cpu_avg_pct", cpuPct, 1);
            o.addProperty("low_tps_minutes", lowTpsMinutes);
            return o;
        }

        private static void addNumber(List<Double> into, JsonObject row, String key) {
            JsonElement el = row.get(key);
            if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
                into.add(el.getAsDouble());
            }
        }

        private static void addMean(JsonObject o, String key, List<Double> values, int places) {
            if (values.isEmpty()) {
                o.add(key, com.google.gson.JsonNull.INSTANCE);
                return;
            }
            double mean = PerformanceRollupAccumulator.avg(values);
            o.addProperty(key, places == 1
                    ? PerformanceRollupAccumulator.round1(mean) : PerformanceRollupAccumulator.round2(mean));
        }
    }
}
