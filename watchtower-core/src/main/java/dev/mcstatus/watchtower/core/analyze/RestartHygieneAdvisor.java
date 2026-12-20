package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceFallback;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Json;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Uptime & restart hygiene advisor (1.1.6). Pure evaluation — never restarts or schedules.
 *
 * <p>Suggests a maintenance restart when JVM uptime is long enough and recent GC/heap
 * metrics degrade versus the prior window. Quiet windows are UTC-canonical ISO instants.
 */
public final class RestartHygieneAdvisor {

    public static final int MIN_SAMPLE_MINUTES = 180;
    public static final int MIN_CELL_SAMPLES = 10;

    private RestartHygieneAdvisor() {
    }

    /**
     * Evaluate restart hygiene. Input fields:
     * enabled, now (ISO), uptime_sec, current_stats, prior_stats, hour_of_week[].
     */
    public static JsonObject evaluate(JsonObject input, LimitResolver limits) {
        return evaluate(input, limits, null);
    }

    /**
     * The facts the signal bag carries. A method, not a static set, so the fact-supply check reads this list.
     * The rise facts are only set when both windows have the number.
     */
    public static Set<String> factNames() {
        return new LinkedHashSet<>(List.of("restart.gc_rise_abs", "restart.gc_rise_rel", "restart.heap_pct",
                "restart.heap_rise"));
    }

    /** The two signal families. The gate, the overall severity and the quiet window stay in this class. */
    private static List<String> families() {
        return List.of("restart.gc", "restart.heap");
    }

    private static Map<String, Set<String>> allowed() {
        return Map.of("restart.gc", Set.of("gc_rising"), "restart.heap", Set.of("heap_pressure", "heap_stable"));
    }

    /** Same, and each family's decision is also put in {@code sink} when it is not null. */
    static JsonObject evaluate(JsonObject input, LimitResolver limits, Map<String, AdviceDecision> sink) {
        if (input == null) {
            input = new JsonObject();
        }
        Instant now = parseNow(input);
        String checkedAt = now.toString();

        if (!Json.bool(input, "enabled", true)) {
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
        int curSamples = (int) Json.num(current, "sample_minutes", 0);
        int priorSamples = (int) Json.num(prior, "sample_minutes", 0);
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

        Sig sg = new Sig(curGc, priorGc, curHeap, priorHeap, gcRising, heapBad);
        Map<String, AdviceDecision> decisions = decide(sg, limits);
        if (sink != null) {
            sink.putAll(decisions);
        }
        JsonArray signals = new JsonArray();
        if (signalUsed(sg, "restart.gc", decisions.get("restart.gc")) != null) {
            JsonObject sig = new JsonObject();
            sig.addProperty("id", "gc_rising");
            sig.addProperty("current", round2(curGc));
            sig.addProperty("prior", round2(priorGc));
            sig.addProperty("delta_pct", gcDeltaPct);
            signals.add(sig);
        }
        String heapRow = signalUsed(sg, "restart.heap", decisions.get("restart.heap"));
        if (heapRow != null) {
            JsonObject sig = new JsonObject();
            sig.addProperty("id", heapRow);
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

    // ---- the rule pass ----------------------------------------------------------------------------------

    /** What the signal rows are written from. */
    private record Sig(Double curGc, Double priorGc, Double curHeap, Double priorHeap, boolean gcRising,
                       boolean heapBad) {
        boolean nonFinite() {
            for (Double v : new Double[] {curGc, priorGc, curHeap, priorHeap}) {
                if (v != null && !Double.isFinite(v)) {
                    return true;
                }
            }
            return false;
        }
    }

    /** The advice bag for the two signal families. */
    static Facts signalBag(JsonObject input, LimitResolver limits) {
        return bag(signalsOf(input == null ? new JsonObject() : input));
    }

    /** The windows' numbers, read the way the gate reads them. */
    private static Sig signalsOf(JsonObject input) {
        JsonObject current = obj(input, "current_stats");
        JsonObject prior = obj(input, "prior_stats");
        Double curHeap = jsonDouble(current, "heap_pressure_pct_p95");
        if (curHeap == null) {
            curHeap = jsonDouble(current, "heap_pressure_pct_avg");
        }
        Double priorHeap = jsonDouble(prior, "heap_pressure_pct_p95");
        if (priorHeap == null) {
            priorHeap = jsonDouble(prior, "heap_pressure_pct_avg");
        }
        return new Sig(jsonDouble(current, "gc_pause_pct_avg"), jsonDouble(prior, "gc_pause_pct_avg"),
                curHeap, priorHeap, false, false);
    }

    private static Facts bag(Sig s) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        if (s.curGc != null && s.priorGc != null) {
            double abs = s.curGc - s.priorGc;
            double rel = s.priorGc > 0 ? abs / s.priorGc : (abs > 0 ? 1.0 : 0);
            AdviceBags.putFinite(b, "restart.gc_rise_abs", abs);
            AdviceBags.putFinite(b, "restart.gc_rise_rel", rel);
        }
        if (s.curHeap != null) {
            AdviceBags.putFinite(b, "restart.heap_pct", s.curHeap);
            if (s.priorHeap != null) {
                AdviceBags.putFinite(b, "restart.heap_rise", s.curHeap - s.priorHeap);
            }
        }
        return b.build();
    }

    /**
     * One answer per family. The rules decide, with the caller's limits; the frozen answer decides a family when
     * no rule does, and every family when a number is not finite (a bag cannot hold it).
     */
    private static Map<String, AdviceDecision> decide(Sig s, LimitResolver limits) {
        AdviceFallback frozen = (family, facts) -> frozenAnswer(s, family);
        Map<String, AdviceDecision> out = new LinkedHashMap<>();
        if (s.nonFinite()) {
            for (String family : families()) {
                out.put(family, frozen.answer(family, null));
            }
            return out;
        }
        return AdviceRules.decideAll(bag(s), new LinkedHashSet<>(families()), frozen, limits);
    }

    private static AdviceDecision frozenAnswer(Sig s, String family) {
        String verdict = "";
        if ("restart.gc".equals(family)) {
            verdict = s.gcRising && s.curGc != null && s.priorGc != null ? "gc_rising" : "";
        } else if ("restart.heap".equals(family) && s.curHeap != null) {
            verdict = s.heapBad ? "heap_pressure" : "heap_stable";
        }
        if (verdict.isEmpty()) {
            return AdviceDecision.none();
        }
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, verdict, "",
                Map.of("severity", "heap_stable".equals(verdict) ? "info" : "warn"));
    }

    /**
     * The row word for a family's answer, or null when the family prints nothing. A rule answer counts only when
     * its word is the family's and the numbers the row prints exist; otherwise the frozen answer is used.
     */
    private static String signalUsed(Sig s, String family, AdviceDecision answered) {
        AdviceDecision d = answered != null && usable(s, family, answered) ? answered : frozenAnswer(s, family);
        return d.verdict().isEmpty() ? null : d.verdict();
    }

    private static boolean usable(Sig s, String family, AdviceDecision d) {
        Set<String> ok = allowed().get(family);
        if (ok == null || !ok.contains(d.verdict())) {
            return false;
        }
        Object sev = d.data().get("severity");
        if (!"critical".equals(sev) && !"warn".equals(sev) && !"info".equals(sev)) {
            return false;
        }
        return "restart.gc".equals(family) ? s.curGc != null && s.priorGc != null : s.curHeap != null;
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
            int dow = (int) Json.num(o, "dow", -1);
            int hour = (int) Json.num(o, "hour_utc", -1);
            int samples = (int) Json.num(o, "sample_minutes", 0);
            if (dow < 0 || hour < 0 || samples < MIN_CELL_SAMPLES) {
                continue;
            }
            cells.put(key(dow, hour), new Cell(
                    dow,
                    hour,
                    Json.num(o, "avg_players", 0),
                    Json.num(o, "avg_mspt", 0),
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
