package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** R13 T7: the pre-move RestartHygieneAdvisor, copied verbatim (renamed), the reference the grid compares to. Do not edit. */
/**
 * Uptime & restart hygiene advisor (1.1.6). Pure evaluation — never restarts or schedules.
 *
 * <p>Suggests a maintenance restart when JVM uptime is long enough and recent GC/heap
 * metrics degrade versus the prior window. Quiet windows are UTC-canonical ISO instants.
 */
final class RestartHygieneReference {

    public static final int MIN_SAMPLE_MINUTES = 180;
    public static final int MIN_CELL_SAMPLES = 10;

    private RestartHygieneReference() {
    }

    /**
     * Evaluate restart hygiene. Input fields:
     * enabled, now (ISO), uptime_sec, current_stats, prior_stats, hour_of_week[].
     */
    public static JsonObject evaluate(JsonObject input, LimitResolver limits) {
        if (input == null) {
            input = new JsonObject();
        }
        Instant now = parseNow(input);
        String checkedAt = now.toString();

        if (!bool(input, "enabled", true)) {
            return suppressed("disabled", checkedAt);
        }

        Double uptimeSec = jsonDouble(input, "uptime_sec");
        if (uptimeSec == null || uptimeSec < limits.value("limit.restart.min_uptime_sec")) {
            return suppressed("low_uptime", checkedAt);
        }

        JsonObject current = obj(input, "current_stats");
        JsonObject prior = obj(input, "prior_stats");
        if (current == null || prior == null) {
            return suppressed("insufficient_metrics", checkedAt);
        }
        int curSamples = (int) dbl(current, "sample_minutes", 0);
        int priorSamples = (int) dbl(prior, "sample_minutes", 0);
        if (curSamples < MIN_SAMPLE_MINUTES || priorSamples < MIN_SAMPLE_MINUTES) {
            return suppressed("insufficient_metrics", checkedAt);
        }

        Double curGc = jsonDouble(current, "gc_pause_pct_avg");
        Double priorGc = jsonDouble(prior, "gc_pause_pct_avg");
        Double curHeap = jsonDouble(current, "heap_pressure_pct_p95");
        if (curHeap == null) {
            curHeap = jsonDouble(current, "heap_pressure_pct_avg");
        }
        Double priorHeap = jsonDouble(prior, "heap_pressure_pct_p95");
        if (priorHeap == null) {
            priorHeap = jsonDouble(prior, "heap_pressure_pct_avg");
        }

        boolean gcRising = false;
        double gcDeltaPct = 0;
        if (curGc != null && priorGc != null) {
            double abs = curGc - priorGc;
            double rel = priorGc > 0 ? abs / priorGc : (abs > 0 ? 1.0 : 0);
            gcRising = abs >= limits.value("limit.restart.gc_rise_abs")
                    && rel >= limits.value("limit.restart.gc_rise_rel");
            if (priorGc > 0) {
                gcDeltaPct = round1((abs / priorGc) * 100.0);
            } else if (abs > 0) {
                gcDeltaPct = 100.0;
            }
        }

        boolean heapBad = false;
        if (curHeap != null) {
            if (curHeap >= limits.value("limit.band.heap_pct.warn")) {
                heapBad = true;
            } else if (priorHeap != null && (curHeap - priorHeap) >= limits.value("limit.restart.heap_rise_abs")) {
                heapBad = true;
            }
        }

        if (!gcRising && !heapBad) {
            return suppressed("healthy_metrics", checkedAt);
        }

        JsonArray signals = new JsonArray();
        if (gcRising && curGc != null && priorGc != null) {
            JsonObject sig = new JsonObject();
            sig.addProperty("id", "gc_rising");
            sig.addProperty("current", round2(curGc));
            sig.addProperty("prior", round2(priorGc));
            sig.addProperty("delta_pct", gcDeltaPct);
            signals.add(sig);
        }
        if (curHeap != null) {
            JsonObject sig = new JsonObject();
            sig.addProperty("id", heapBad ? "heap_pressure" : "heap_stable");
            sig.addProperty("current", round2(curHeap));
            if (priorHeap != null) {
                sig.addProperty("prior", round2(priorHeap));
            }
            signals.add(sig);
        }

        boolean warn = (curGc != null && curGc >= limits.value("limit.gc.pause_pct"))
                || (curHeap != null && curHeap > limits.value("limit.band.heap_pct.danger"));
        String severity = warn ? "warning" : "info";

        JsonObject out = new JsonObject();
        out.addProperty("active", true);
        out.addProperty("severity", severity);
        out.addProperty("headline", RulebookText.say("text.advice.restart.hygiene_headline", RulebookText.values()));
        out.addProperty("uptime_sec", Math.round(uptimeSec));
        out.add("signals", signals);
        out.addProperty("checked_at", checkedAt);

        JsonArray hourOfWeek = arr(input, "hour_of_week");
        JsonObject quiet = findNextQuietWindow(hourOfWeek, now);
        if (quiet != null) {
            out.add("quiet_window", quiet);
        }
        return out;
    }

    /**
     * Rank adjacent two-hour UTC slots by avg_players then avg_mspt; fallback to best single hour.
     */
    public static JsonObject findNextQuietWindow(JsonArray hourOfWeek, Instant now) {
        if (hourOfWeek == null || hourOfWeek.size() == 0 || now == null) {
            return null;
        }
        Map<String, Cell> cells = new HashMap<>();
        for (JsonElement el : hourOfWeek) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject o = el.getAsJsonObject();
            int dow = (int) dbl(o, "dow", -1);
            int hour = (int) dbl(o, "hour_utc", -1);
            int samples = (int) dbl(o, "sample_minutes", 0);
            if (dow < 0 || hour < 0 || samples < MIN_CELL_SAMPLES) {
                continue;
            }
            cells.put(key(dow, hour), new Cell(
                    dow,
                    hour,
                    dbl(o, "avg_players", 0),
                    dbl(o, "avg_mspt", 0),
                    samples));
        }
        if (cells.isEmpty()) {
            return null;
        }

        ZonedDateTime zNow = now.atZone(ZoneOffset.UTC);
        List<Candidate> pairs = new ArrayList<>();
        List<Candidate> singles = new ArrayList<>();

        for (int dayOffset = 0; dayOffset < 7; dayOffset++) {
            ZonedDateTime day = zNow.plusDays(dayOffset).withMinute(0).withSecond(0).withNano(0);
            for (int hour = 0; hour < 24; hour++) {
                ZonedDateTime start = day.withHour(hour);
                if (!start.toInstant().isAfter(now)) {
                    continue;
                }
                int dow = start.getDayOfWeek().getValue() % 7;
                Cell a = cells.get(key(dow, hour));
                if (a == null) {
                    continue;
                }
                Instant startAt = start.toInstant();
                Instant endSingle = start.plusHours(1).toInstant();
                singles.add(new Candidate(startAt, endSingle, a.avgPlayers, a.avgMspt, a.samples));

                int nextHour = (hour + 1) % 24;
                ZonedDateTime nextStart = start.plusHours(1);
                int nextDow = nextStart.getDayOfWeek().getValue() % 7;
                Cell b = cells.get(key(nextDow, nextHour));
                if (b != null) {
                    double avgPlayers = (a.avgPlayers + b.avgPlayers) / 2.0;
                    double avgMspt = (a.avgMspt + b.avgMspt) / 2.0;
                    int samples = a.samples + b.samples;
                    pairs.add(new Candidate(
                            startAt, start.plusHours(2).toInstant(), avgPlayers, avgMspt, samples));
                }
            }
        }

        Candidate best = pickBest(pairs);
        if (best == null) {
            best = pickBest(singles);
        }
        if (best == null) {
            return null;
        }
        JsonObject quiet = new JsonObject();
        quiet.addProperty("next_start_at", best.startAt.toString());
        quiet.addProperty("next_end_at", best.endAt.toString());
        quiet.addProperty("avg_players", round2(best.avgPlayers));
        quiet.addProperty("avg_mspt", round1(best.avgMspt));
        quiet.addProperty("sample_minutes", best.samples);
        return quiet;
    }

    private static Candidate pickBest(List<Candidate> list) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        list.sort(Comparator
                .comparingDouble((Candidate c) -> c.avgPlayers)
                .thenComparingDouble(c -> c.avgMspt)
                .thenComparing(c -> c.startAt));
        return list.getFirst();
    }

    private static JsonObject suppressed(String reason, String checkedAt) {
        JsonObject o = new JsonObject();
        o.addProperty("active", false);
        o.addProperty("suppressed_reason", reason);
        o.addProperty("checked_at", checkedAt);
        return o;
    }

    private static String key(int dow, int hour) {
        return dow + "|" + hour;
    }

    private static Instant parseNow(JsonObject input) {
        if (input.has("now") && !input.get("now").isJsonNull()) {
            try {
                return Instant.parse(input.get("now").getAsString());
            } catch (Exception ignored) {
            }
        }
        return Instant.now();
    }

    private static JsonObject obj(JsonObject o, String key) {
        if (o == null || !o.has(key) || !o.get(key).isJsonObject()) {
            return null;
        }
        return o.getAsJsonObject(key);
    }

    private static JsonArray arr(JsonObject o, String key) {
        if (o == null || !o.has(key) || !o.get(key).isJsonArray()) {
            return new JsonArray();
        }
        return o.getAsJsonArray(key);
    }

    private static boolean bool(JsonObject o, String key, boolean def) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return def;
        }
        try {
            return o.get(key).getAsBoolean();
        } catch (Exception e) {
            return def;
        }
    }

    private static double dbl(JsonObject o, String key, double def) {
        Double v = jsonDouble(o, key);
        return v != null ? v : def;
    }

    private static Double jsonDouble(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return null;
        }
        try {
            return o.get(key).getAsDouble();
        } catch (Exception e) {
            return null;
        }
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private record Cell(int dow, int hour, double avgPlayers, double avgMspt, int samples) {
    }

    private record Candidate(
            Instant startAt, Instant endAt, double avgPlayers, double avgMspt, int samples) {
    }
}
