package dev.mcstatus.watchtower.core.report.crashpage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Json;

import java.time.Instant;
import java.time.ZoneId;
import dev.mcstatus.watchtower.core.util.Times;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The three inline SVG charts of the crash page and the numbers they share with the vital tiles. No script and no
 * image: the SVG carries only lines, text and rectangles, coloured by the page's CSS variables.
 */
final class CrashPageCharts {

    // text-ids: text.crash_page.chart_aria, text.crash_page.chart_budget, text.crash_page.chart_target,
    // text-ids: text.crash_page.chart_crash, text.crash_page.chart_froze_crash, text.crash_page.chart_aria_plain

    private static final int W = 880;
    private static final int L = 40;
    private static final int R = 14;
    private static final int T = 24;
    private static final int B = 26;
    /** The tick-time budget of a 20 TPS server. */
    static final int BUDGET_MS = 50;
    static final int TARGET_TPS = 20;

    private CrashPageCharts() {}

    /** One sample: epoch seconds and a value. */
    record Pt(long t, double v) {}

    /** The time range a chart draws. {@code crashKnown} says whether the crash marker is drawn. */
    record Domain(long x0, long x1, boolean crashKnown, ZoneId zone, int minutes, long frozenSec, boolean windowKnown) {}

    /** The largest value each series may hold. A sample above its cap is damaged data and is dropped. */
    static final double CAP_TPS = 100;
    static final double CAP_MSPT = 600_000;
    static final double CAP_PLAYERS = 100_000;

    // ------------------------------------------------------------------ numbers

    /** True for a finite number from 0 up to {@code cap}. */
    static boolean sane(double v, double cap) {
        return !Double.isNaN(v) && !Double.isInfinite(v) && v >= 0 && v <= cap;
    }

    /** Samples of a series object, oldest first. Entries with a bad time, a negative, damaged or absurd value are skipped. */
    static List<Pt> points(JsonObject series, double cap) {
        List<Pt> out = new ArrayList<>();
        JsonArray arr = series == null ? null : Json.arr(series, "points").orElse(null);
        if (arr == null) {
            return out;
        }
        for (JsonElement e : arr) {
            if (!e.isJsonObject()) {
                continue;
            }
            JsonObject o = e.getAsJsonObject();
            JsonElement v = o.get("v");
            String t = Json.str(o, "t", "");
            if (v == null || !v.isJsonPrimitive() || !((JsonPrimitive) v).isNumber()) {
                continue;
            }
            try {
                double d = v.getAsDouble();
                if (!sane(d, cap)) {
                    continue;
                }
                out.add(new Pt(Instant.parse(t).getEpochSecond(), d));
            } catch (RuntimeException ex) {
                // a bad time is skipped
            }
        }
        out.sort(Comparator.comparingLong(Pt::t));
        return out;
    }

    static List<Pt> within(List<Pt> pts, Domain d) {
        List<Pt> out = new ArrayList<>();
        for (Pt p : pts) {
            if (p.t() >= d.x0() && p.t() <= d.x1() + 2) {
                out.add(p);
            }
        }
        return out;
    }

    static double max(List<Pt> pts) {
        double m = Double.NEGATIVE_INFINITY;
        for (Pt p : pts) {
            m = Math.max(m, p.v());
        }
        return m;
    }

    static double min(List<Pt> pts) {
        double m = Double.POSITIVE_INFINITY;
        for (Pt p : pts) {
            m = Math.min(m, p.v());
        }
        return m;
    }

    static double avg(List<Pt> pts) {
        double s = 0;
        for (Pt p : pts) {
            s += p.v();
        }
        return s / pts.size();
    }

    /** A number for a person: no trailing zero, one decimal at most, never the machine's language. */
    static String num(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.05) {
            return String.format(Locale.ROOT, "%d", Math.round(v));
        }
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static String c(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    static String clock(long epoch, ZoneId zone, boolean seconds) {
        return Times.pattern(seconds ? "HH:mm:ss" : "HH:mm", Locale.ENGLISH)
                .withZone(zone).format(Instant.ofEpochSecond(epoch));
    }

    /**
     * Round tick values from 0 up to a top that holds {@code max}, at most four steps. The step comes from the
     * size of the number, so the work does not grow with it. A max that is not a positive finite number reads as 1.
     */
    static double[] niceTicks(double max, boolean wholeOnly) {
        if (Double.isNaN(max) || Double.isInfinite(max) || max <= 0) {
            max = 1;
        }
        double[] bases = wholeOnly ? new double[] {1, 2, 5} : new double[] {1, 2, 2.5, 5};
        double mag = Math.pow(10, Math.floor(Math.log10(max)) - 1);
        if (wholeOnly) {
            mag = Math.max(1, mag);
        }
        double step = max;
        search:
        for (int decade = 0; decade < 6; decade++, mag *= 10) {
            for (double b : bases) {
                if (max / (b * mag) <= 4.0001) {
                    step = b * mag;
                    break search;
                }
            }
        }
        int n = (int) Math.min(8, Math.max(1, Math.ceil(max / step - 1e-9)));
        double[] ticks = new double[n + 1];
        for (int i = 0; i <= n; i++) {
            ticks[i] = i * step;
        }
        return ticks;
    }

    // ------------------------------------------------------------------ charts

    /** Tick time: line and area, dashed 50 ms budget line, y from 0 to at least 60. */
    static String mspt(List<Pt> pts, Domain d, String ariaName) {
        double[] ticks = niceTicks(Math.max(60, max(pts)), false);
        return line(pts, d, ariaName, "var(--ch-mspt)", 0, ticks[ticks.length - 1], ticks, BUDGET_MS,
                say("text.crash_page.chart_budget", "budget", BUDGET_MS), true);
    }

    /** TPS: line, dashed 20 target line, y from min(10, floor(lowest)) to 21. */
    static String tps(List<Pt> pts, Domain d, String ariaName) {
        double yMin = Math.max(0, Math.min(10, Math.floor(min(pts))));
        List<Double> t = new ArrayList<>();
        for (double v = Math.ceil(yMin / 5) * 5; v <= TARGET_TPS; v += 5) {
            t.add(v);
        }
        double[] ticks = t.stream().mapToDouble(Double::doubleValue).toArray();
        return line(pts, d, ariaName, "var(--ch-tps)", yMin, 21, ticks, TARGET_TPS,
                say("text.crash_page.chart_target", "target", TARGET_TPS), false);
    }

    private static String line(List<Pt> pts, Domain d, String ariaName, String color, double yMin, double yMax,
                               double[] ticks, double ref, String refLabel, boolean fill) {
        int h = 200;
        StringBuilder s = open(h, ariaName, d);
        grid(s, d, h, yMin, yMax, ticks, true);
        double yRef = y(ref, yMin, yMax, h);
        s.append("<line x1=\"").append(L).append("\" x2=\"").append(W - R).append("\" y1=\"").append(c(yRef))
                .append("\" y2=\"").append(c(yRef)).append("\" class=\"budget\"/><text x=\"").append(L + 6)
                .append("\" y=\"").append(c(yRef - 6)).append("\" class=\"ax\">")
                .append(CrashPageHtml.escape(refLabel)).append("</text>");
        StringBuilder path = new StringBuilder();
        for (int i = 0; i < pts.size(); i++) {
            path.append(i == 0 ? "M" : " L").append(c(x(pts.get(i).t(), d))).append(' ')
                    .append(c(y(pts.get(i).v(), yMin, yMax, h)));
        }
        double base = y(yMin, yMin, yMax, h);
        if (fill) {
            s.append("<path d=\"").append(path).append(" L").append(c(x(pts.get(pts.size() - 1).t(), d))).append(' ')
                    .append(c(base)).append(" L").append(c(x(pts.get(0).t(), d))).append(' ').append(c(base))
                    .append(" Z\" fill=\"").append(color).append("\" opacity=\"0.10\"/>");
        }
        s.append("<path d=\"").append(path).append("\" fill=\"none\" stroke=\"").append(color)
                .append("\" stroke-width=\"1.8\" stroke-linejoin=\"round\"/>");
        crash(s, d, h);
        return s.append("</svg>").toString();
    }

    /** Players online: one bar per sample, y from 0 to the peak. */
    static String players(List<Pt> pts, Domain d, String ariaName) {
        int h = 134;
        double[] ticks = niceTicks(Math.max(1, max(pts)), true);
        double yMax = ticks[ticks.length - 1];
        StringBuilder s = open(h, ariaName, d);
        grid(s, d, h, 0, yMax, ticks, false);
        double minGap = Double.MAX_VALUE;
        for (int i = 1; i < pts.size(); i++) {
            minGap = Math.min(minGap, x(pts.get(i).t(), d) - x(pts.get(i - 1).t(), d));
        }
        double bw = Math.max(1.5, Math.min(24, minGap * 0.72));
        double base = y(0, 0, yMax, h);
        for (Pt p : pts) {
            double top = y(p.v(), 0, yMax, h);
            double bx = Math.max(L, x(p.t(), d) - bw / 2);
            s.append("<rect x=\"").append(c(bx)).append("\" y=\"").append(c(top)).append("\" width=\"")
                    .append(c(bw)).append("\" height=\"").append(c(base - top))
                    .append("\" fill=\"var(--ch-players)\"/>");
        }
        xLabels(s, d, h);
        crash(s, d, h);
        return s.append("</svg>").toString();
    }

    // ------------------------------------------------------------------ parts

    private static StringBuilder open(int h, String ariaName, Domain d) {
        String aria = d.windowKnown() && d.crashKnown()
                ? say("text.crash_page.chart_aria", "name", ariaName, "minutes", d.minutes())
                : say("text.crash_page.chart_aria_plain", "name", ariaName);
        return new StringBuilder(4096).append("<svg viewBox=\"0 0 ").append(W).append(' ').append(h)
                .append("\" class=\"chart\" role=\"img\" aria-label=\"").append(CrashPageHtml.escape(aria)).append("\">");
    }

    private static void grid(StringBuilder s, Domain d, int h, double yMin, double yMax, double[] ticks, boolean xl) {
        double base = y(yMin, yMin, yMax, h);
        boolean baseTicked = false;
        for (double v : ticks) {
            baseTicked |= Math.abs(v - yMin) < 1e-9;
            double yy = y(v, yMin, yMax, h);
            s.append("<line x1=\"").append(L).append("\" x2=\"").append(W - R).append("\" y1=\"").append(c(yy))
                    .append("\" y2=\"").append(c(yy)).append("\" class=\"grid\"/><text x=\"").append(L - 8)
                    .append("\" y=\"").append(c(yy + 4)).append("\" class=\"ax\" text-anchor=\"end\">")
                    .append(num(v)).append("</text>");
        }
        if (!baseTicked) {
            s.append("<line x1=\"").append(L).append("\" x2=\"").append(W - R).append("\" y1=\"").append(c(base))
                    .append("\" y2=\"").append(c(base)).append("\" class=\"grid\"/>");
        }
        if (d.crashKnown() && d.frozenSec() > 0) {
            double fx = x(Math.max(d.x0(), d.x1() - d.frozenSec()), d);
            s.append("<rect x=\"").append(c(fx)).append("\" y=\"").append(T).append("\" width=\"")
                    .append(c(x(d.x1(), d) - fx)).append("\" height=\"").append(h - T - B)
                    .append("\" class=\"frozen\"/>");
        }
        if (xl) {
            xLabels(s, d, h);
        }
    }

    /** A time label every 2 minutes from the start of the window, in the page's zone. */
    private static void xLabels(StringBuilder s, Domain d, int h) {
        long step = 120L * Math.max(1, (Math.min(d.minutes(), 1440) + 29L) / 30);
        int drawn = 0;
        for (long t = d.x0(); t < d.x1() - 30 && drawn < 60; t += step, drawn++) {
            s.append("<text x=\"").append(c(x(t, d))).append("\" y=\"").append(h - 6)
                    .append("\" class=\"ax\" text-anchor=\"middle\">").append(clock(t, d.zone(), false)).append("</text>");
        }
    }

    /** The dashed red marker at the crash. Its label sits above the plot so no line or axis label meets it. */
    private static void crash(StringBuilder s, Domain d, int h) {
        if (!d.crashKnown()) {
            return;
        }
        double cx = x(d.x1(), d);
        s.append("<line x1=\"").append(c(cx)).append("\" x2=\"").append(c(cx)).append("\" y1=\"").append(T)
                .append("\" y2=\"").append(h - B).append("\" class=\"crashline\"/>");
        s.append("<text x=\"").append(c(cx)).append("\" y=\"").append(T - 10)
                .append("\" class=\"crashlbl\" text-anchor=\"end\">")
                .append(CrashPageHtml.escape(d.frozenSec() > 0
                            ? say("text.crash_page.chart_froze_crash", "secs", d.frozenSec(), "time", clock(d.x1(), d.zone(), true))
                            : say("text.crash_page.chart_crash", "time", clock(d.x1(), d.zone(), true))))
                .append("</text>");
    }

    private static double x(long t, Domain d) {
        double f = (double) (t - d.x0()) / Math.max(1, d.x1() - d.x0());
        return L + Math.max(0, Math.min(1, f)) * (W - L - R);
    }

    private static double y(double v, double yMin, double yMax, int h) {
        double span = yMax - yMin;
        double f = span > 0 ? (v - yMin) / span : 0.5;
        return T + (1 - Math.max(0, Math.min(1, f))) * (h - T - B);
    }

    private static String say(String id, Object... kv) {
        return RulebookText.say(id, RulebookText.values(kv));
    }
}
