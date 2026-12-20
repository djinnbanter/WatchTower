package dev.mcstatus.watchtower.core.report.crashpage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.crashpage.CrashPageCharts.Domain;
import dev.mcstatus.watchtower.core.report.crashpage.CrashPageCharts.Pt;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Json;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import dev.mcstatus.watchtower.core.util.Times;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders one crash row into a single self-contained HTML file: no script, no font, no image, no fetch. The page
 * writes no crash sentence of its own. Words come from the row and from {@code text.crash_page.*}. The charts are
 * drawn by {@link CrashPageCharts}, the style is {@link CrashPageCss}.
 */
public final class CrashPageHtml {

    // text-ids: text.crash_page.vital_mspt_froze, text.crash_page.vital_mspt_froze_sub, text.crash_page.note_hang
    // text-ids: text.crash_page.title, text.crash_page.heading, text.crash_page.written_by_boot,
    // text-ids: text.crash_page.written_by_dying, text.crash_page.written_by_cli, text.crash_page.rule_label,
    // text-ids: text.crash_page.fact_kind, text.crash_page.fact_mod, text.crash_page.fact_where,
    // text-ids: text.crash_page.fact_fingerprint, text.crash_page.do_this, text.crash_page.do_then,
    // text-ids: text.crash_page.not_certain, text.crash_page.before_title, text.crash_page.before_crash,
    // text-ids: text.crash_page.window_range, text.crash_page.no_snapshot, text.crash_page.vital_mspt,
    // text-ids: text.crash_page.vital_mspt_sub, text.crash_page.vital_tps, text.crash_page.vital_tps_sub,
    // text-ids: text.crash_page.vital_players, text.crash_page.vital_players_sub, text.crash_page.vital_chunk,
    // text-ids: text.crash_page.chunk_running, text.crash_page.note_over, text.crash_page.note_over_climbing,
    // text-ids: text.crash_page.ago_minutes, text.crash_page.ago_under_minute, text.crash_page.chart_mspt,
    // text-ids: text.crash_page.chart_tps, text.crash_page.chart_players, text.crash_page.stats_avg_peak,
    // text-ids: text.crash_page.stats_avg_low, text.crash_page.stats_peak, text.crash_page.full_report,
    // text-ids: text.crash_page.share_with_care, text.crash_page.advisory, text.crash_page.recovery_found
    // text-ids: text.crash_page.note_over_stayed, text.crash_page.value_ms, text.crash_page.value_pct,
    // text-ids: text.crash_page.size_kb, text.crash_page.vital_mspt_last, text.crash_page.vital_mspt_last_untimed,
    // text-ids: text.crash_page.vital_tps_last, text.crash_page.vital_tps_last_untimed, text.crash_page.vital_tps_frozen,
    // text-ids: text.crash_page.vital_players_last, text.crash_page.vital_players_last_untimed,
    // text-ids: text.crash_page.vital_players_frozen

    /** 2: the v3 look (charts, tiles, mod table, stack, log). A page with an older {@code v=} is stale. */
    public static final int VERSION = 2;
    /** Same cap as {@code GET /api/crashes/report}. */
    static final int MAX_TEXT_BYTES = 512 * 1024;

    private static final String ROW_OPEN = "<script type=\"application/json\" id=\"wt-crash-row\">";
    private static final Pattern MARK = Pattern.compile(
            "<meta name=\"watchtower-crash-page\" content=\"v=(\\d+);source=(boot|dying|cli);txt-mtime=(-?\\d+);txt-size=(-?\\d+)\">");
    private static final Pattern NOT_CLOSE_LT = Pattern.compile("<(?!/)");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private CrashPageHtml() {}

    /** One HTML escape for every value: {@code & < > " '}. Null reads as empty. */
    public static String escape(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&#39;");
                default -> b.append(c);
            }
        }
        return b.toString();
    }

    /** The page with times in this machine's zone. */
    public static String render(CrashPage page) {
        return render(page, ZoneId.systemDefault());
    }

    /** The page with times in {@code zone}. Tests pass a fixed zone so a golden does not depend on the machine. */
    public static String render(CrashPage page, ZoneId zone) {
        JsonObject row = page.row() == null ? new JsonObject() : page.row().deepCopy();
        // The page never shows the command list, so it must not ride along in the embedded row.
        JsonElement preRaw = row.get("pre_crash");
        if (preRaw != null && preRaw.isJsonObject()) {
            preRaw.getAsJsonObject().remove("commands");
        }
        JsonObject extras = page.cliExtras();
        String file = Json.str(row, "file", "");
        String title = firstNonBlank(Json.str(row, "title", ""), say("text.crash_page.title"));
        String suspect = firstNonBlank(Json.str(row, "suspect_mod_id", ""), Json.str(row, "primary_mod_id", ""));
        long crash = page.txtMtimeEpoch() > 0 ? page.txtMtimeEpoch() : 0;

        StringBuilder h = new StringBuilder(16384);
        h.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n");
        h.append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n");
        h.append("<meta name=\"watchtower-crash-page\" content=\"v=").append(VERSION)
                .append(";source=").append(page.source().id())
                .append(";txt-mtime=").append(page.txtMtimeEpoch())
                .append(";txt-size=").append(page.txtSize()).append("\">\n");
        h.append("<title>").append(escape(title)).append("</title>\n<style>\n").append(CrashPageCss.CSS)
                .append("</style>\n</head>\n<body>\n");

        // 1. Top bar
        h.append("<header class=\"top\">\n  <span class=\"brand\">Watch<span class=\"hl\">Tower</span></span>\n  <span>")
                .append(escape(say("text.crash_page.title"))).append("</span>\n  <span class=\"sp\"></span>\n  <span class=\"src\">")
                .append(escape(writtenBy(page.source()))).append("</span>\n</header>\n<main class=\"wrap\">\n");

        // 2. Heading and time
        h.append("<div>\n<h1 class=\"h1\">").append(escape(say("text.crash_page.heading"))).append("</h1>\n");
        List<String> when = new ArrayList<>();
        if (crash > 0) {
            when.add(Times.pattern("EEE d MMM yyyy, HH:mm:ss z", Locale.ENGLISH).withZone(zone)
                    .format(Instant.ofEpochSecond(crash)));
        }
        if (!file.isEmpty()) {
            when.add(file);
        }
        if (!when.isEmpty()) {
            h.append("<p class=\"when\">").append(escape(String.join(" \u00B7 ", when))).append("</p>\n");
        }
        h.append("</div>\n");

        caseCard(h, row, title, suspect);
        recoveryCard(h, extras);
        preCrashCard(h, row, crash, zone);
        CrashPageSections.modChangesCard(h, row, extras, suspect);
        CrashPageSections.whereCard(h, row, suspect);
        CrashPageSections.logCard(h, row);
        crashTextDetails(h, page, file);

        h.append("<footer class=\"foot\">\n<p>").append(escape(say("text.crash_page.share_with_care")))
                .append("</p>\n<p>").append(escape(say("text.crash_page.advisory"))).append("</p>\n</footer>\n");

        // Data block: not run by the browser.
        h.append(ROW_OPEN).append(embed(row)).append("</script>\n</main>\n</body>\n</html>\n");
        return h.toString();
    }

    /** The crash row stored in the page, or empty when it is missing or damaged. */
    public static Optional<JsonObject> embeddedRow(String html) {
        try {
            if (html == null) {
                return Optional.empty();
            }
            int start = html.indexOf(ROW_OPEN);
            if (start < 0) {
                return Optional.empty();
            }
            start += ROW_OPEN.length();
            int end = html.indexOf("</script>", start);
            if (end < 0) {
                return Optional.empty();
            }
            String json = html.substring(start, end).replace("<\\/", "</");
            JsonElement el = JsonParser.parseString(json);
            return el.isJsonObject() ? Optional.of(el.getAsJsonObject()) : Optional.empty();
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** What the page says about itself: version, writer and the stamp of the {@code .txt} it was built from. */
    public record Mark(int version, CrashPage.Source source, long txtMtimeEpoch, long txtSize) {}

    public static Optional<Mark> mark(String html) {
        try {
            if (html == null) {
                return Optional.empty();
            }
            Matcher m = MARK.matcher(html);
            if (!m.find()) {
                return Optional.empty();
            }
            CrashPage.Source src = CrashPage.Source.fromId(m.group(2));
            if (src == null) {
                return Optional.empty();
            }
            return Optional.of(new Mark(Integer.parseInt(m.group(1)), src,
                    Long.parseLong(m.group(3)), Long.parseLong(m.group(4))));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    // ------------------------------------------------------------------ cards

    private static void caseCard(StringBuilder h, JsonObject row, String title, String suspect) {
        JsonObject plan = Json.obj(row, "fix_plan").orElse(new JsonObject());
        String kind = Json.str(plan, "chip_label", "");
        String tone = "hang".equals(Json.str(plan, "family", "")) ? "needs" : "serious";
        String conf = Json.str(row, "confidence_label", "");
        String rule = Json.str(row, "rule_id", "");

        h.append("<section class=\"card\">\n<div class=\"meta\"><span class=\"dot\"></span>");
        if (!kind.isEmpty()) {
            h.append("<span class=\"tag ").append(tone).append("\">").append(escape(kind)).append("</span>");
        }
        List<String> bits = new ArrayList<>();
        if (!suspect.isEmpty()) {
            bits.add(suspect);
        }
        if (!conf.isEmpty()) {
            bits.add(conf);
        }
        if (!rule.isEmpty()) {
            bits.add(say("text.crash_page.rule_label", "rule", rule));
        }
        for (int i = 0; i < bits.size(); i++) {
            if (i > 0) {
                h.append("<span>\u00B7</span>");
            }
            h.append("<span>").append(escape(bits.get(i))).append("</span>");
        }
        h.append("</div>\n<p class=\"title\">").append(escape(title)).append("</p>\n");

        String plain = firstNonBlank(Json.str(row, "plain_english", ""), Json.str(row, "likely_cause", ""),
                Json.str(row, "summary", ""));
        if (!plain.isEmpty()) {
            h.append("<p class=\"plain\">").append(escape(plain)).append("</p>\n");
        }
        String cause = firstNonBlank(Json.str(row, "likely_cause", ""), Json.str(row, "rule_summary", ""));
        if (cause.equals(plain)) {
            cause = Json.str(row, "rule_summary", "");
        }
        if (!cause.isBlank() && !cause.equals(plain)) {
            h.append("<p class=\"cause\">").append(escape(cause)).append("</p>\n");
        }
        if (Json.bool(row, "manual_review", false) || conf.toLowerCase(Locale.ROOT).startsWith("low")
                || "low".equalsIgnoreCase(Json.str(row, "confidence", ""))) {
            h.append("<p class=\"note\">").append(escape(say("text.crash_page.not_certain"))).append("</p>\n");
        }

        List<String[]> facts = new ArrayList<>();
        addFact(facts, "text.crash_page.fact_kind", kind);
        addFact(facts, "text.crash_page.fact_mod", suspect);
        addFact(facts, "text.crash_page.fact_where", Json.str(row, "where", ""));
        addFact(facts, "text.crash_page.fact_fingerprint", Json.str(row, "fingerprint", ""));
        if (!facts.isEmpty()) {
            h.append("<dl class=\"facts\">\n");
            for (String[] f : facts) {
                h.append("<div><dt>").append(escape(say(f[0]))).append("</dt><dd>").append(escape(f[1])).append("</dd></div>\n");
            }
            h.append("</dl>\n");
        }

        List<String> steps = steps(row);
        String first = !steps.isEmpty() ? steps.get(0) : headline(row);
        if (!first.isEmpty()) {
            h.append("<div class=\"do\">\n<p class=\"lbl\">").append(escape(say("text.crash_page.do_this")))
                    .append("</p>\n<p class=\"first\">").append(escape(first)).append("</p>\n");
            if (steps.size() > 1) {
                h.append("<p class=\"then\">").append(escape(say("text.crash_page.do_then"))).append("</p>\n<ol>");
                for (String s : steps.subList(1, steps.size())) {
                    h.append("<li>").append(escape(s)).append("</li>");
                }
                h.append("</ol>\n");
            }
            h.append("</div>\n");
        }
        h.append("</section>\n");
    }

    private static void addFact(List<String[]> facts, String id, String value) {
        if (value != null && !value.isBlank()) {
            facts.add(new String[] {id, value});
        }
    }

    /** The recovery tool's own findings, after the case card. */
    private static void recoveryCard(StringBuilder h, JsonObject extras) {
        if (extras == null) {
            return;
        }
        String head = Json.str(extras, "brief_headline", "");
        List<String> lines = strings(extras.get("correlation_lines"));
        if (head.isBlank() && lines.isEmpty()) {
            return;
        }
        h.append("<section class=\"card\">\n<div class=\"sec-head\"><h2>")
                .append(escape(say("text.crash_page.recovery_found"))).append("</h2></div>\n");
        if (!head.isBlank()) {
            h.append("<p class=\"plain\">").append(escape(head)).append("</p>\n");
        }
        if (!lines.isEmpty()) {
            h.append("<ul class=\"plain\">\n");
            for (String l : lines) {
                h.append("<li>").append(escape(l)).append("</li>\n");
            }
            h.append("</ul>\n");
        }
        h.append("</section>\n");
    }

    private static void preCrashCard(StringBuilder h, JsonObject row, long crash, ZoneId zone) {
        JsonObject pre = Json.obj(row, "pre_crash").orElse(null);
        int window = pre == null ? 0 : windowMinutes(Json.num(pre, "window_minutes", 0));
        h.append("<section class=\"card\">\n<div class=\"sec-head\"><h2>");
        h.append(escape(window > 0 ? say("text.crash_page.before_title", "minutes", window)
                : say("text.crash_page.before_crash"))).append("</h2>");

        StringBuilder body = new StringBuilder();
        if (pre != null) {
            JsonObject tpsO = Json.obj(pre, "tps").orElse(null);
            JsonObject msptO = Json.obj(pre, "mspt").orElse(null);
            JsonObject playersO = Json.obj(pre, "players").orElse(null);
            List<Pt> tps = CrashPageCharts.points(tpsO, CrashPageCharts.CAP_TPS);
            List<Pt> mspt = CrashPageCharts.points(msptO, CrashPageCharts.CAP_MSPT);
            List<Pt> players = CrashPageCharts.points(playersO, CrashPageCharts.CAP_PLAYERS);

            long latest = 0;
            for (List<Pt> l : List.of(tps, mspt, players)) {
                if (!l.isEmpty()) {
                    latest = Math.max(latest, l.get(l.size() - 1).t());
                }
            }
            int minutes = window > 0 ? window : 10;
            long x1 = crash > 0 ? crash : latest;
            long frozen = Math.min(frozenSeconds(row), minutes * 60L);
            Domain d = new Domain(x1 - minutes * 60L, x1, crash > 0, zone, minutes, frozen, window > 0);
            tps = CrashPageCharts.within(tps, d);
            mspt = CrashPageCharts.within(mspt, d);
            players = CrashPageCharts.within(players, d);

            if (crash > 0) {
                String to = CrashPageCharts.clock(d.x1(), zone, true) + " "
                        + Times.pattern("z", Locale.ENGLISH).withZone(zone).format(Instant.ofEpochSecond(d.x1()));
                h.append("<span class=\"sec-hint\">").append(escape(say("text.crash_page.window_range",
                        "from", CrashPageCharts.clock(d.x0(), zone, true), "to", to))).append("</span>");
            }

            StringBuilder tiles = new StringBuilder();
            msptTile(tiles, msptO, mspt, frozen, crash, zone);
            tpsTile(tiles, tpsO, tps, frozen, crash, zone);
            playersTile(tiles, playersO, players, frozen, crash, zone);
            chunkTile(tiles, Json.obj(pre, "chunk_gen").orElse(null));
            if (tiles.length() > 0) {
                body.append("<div class=\"vitals\">\n").append(tiles).append("</div>\n");
            }
            if (crash > 0) {
                if (frozen > 0) {
                    body.append("<p class=\"note\">").append(escape(say("text.crash_page.note_hang",
                            "time", CrashPageCharts.clock(d.x1() - frozen, zone, true), "secs", frozen))).append("</p>\n");
                } else {
                    budgetNote(body, mspt, d);
                }
            }
            if (mspt.size() >= 2) {
                chartBlock(body, say("text.crash_page.chart_mspt"),
                        say("text.crash_page.stats_avg_peak", "avg", CrashPageCharts.num(CrashPageCharts.avg(mspt)),
                                "peak", CrashPageCharts.num(CrashPageCharts.max(mspt))),
                        CrashPageCharts.mspt(mspt, d, say("text.crash_page.chart_mspt")));
            }
            if (tps.size() >= 2) {
                chartBlock(body, say("text.crash_page.chart_tps"),
                        say("text.crash_page.stats_avg_low", "avg", CrashPageCharts.num(CrashPageCharts.avg(tps)),
                                "low", CrashPageCharts.num(CrashPageCharts.min(tps))),
                        CrashPageCharts.tps(tps, d, say("text.crash_page.chart_tps")));
            }
            if (players.size() >= 2) {
                chartBlock(body, say("text.crash_page.chart_players"),
                        say("text.crash_page.stats_peak", "peak", CrashPageCharts.num(CrashPageCharts.max(players))),
                        CrashPageCharts.players(players, d, say("text.crash_page.chart_players")));
            }
        }
        h.append("</div>\n");
        if (body.length() == 0) {
            h.append("<p>").append(escape(say("text.crash_page.no_snapshot"))).append("</p>\n");
        } else {
            h.append(body);
        }
        h.append("</section>\n");
    }

    private static void vital(StringBuilder b, String labelId, String value, String tone, String sub, Object... labelArgs) {
        b.append("<div class=\"vital\"><p class=\"k\">").append(escape(say(labelId, labelArgs))).append("</p><p class=\"v ")
                .append(tone).append("\">").append(escape(value)).append("</p>");
        if (!sub.isEmpty()) {
            b.append("<p class=\"s\">").append(escape(sub)).append("</p>");
        }
        b.append("</div>\n");
    }

    /** Whole seconds the server stood still before the watchdog stopped it, or 0 when this is not a hang. */
    private static long frozenSeconds(JsonObject row) {
        var ms = Json.num(row, "watchdog_tick_ms");
        if (ms.isEmpty() || Double.isNaN(ms.getAsDouble()) || ms.getAsDouble() < 500) {
            return 0;
        }
        // Past a day the number is damaged; the caller clamps it to the chart window anyway.
        return Math.round(Math.min(ms.getAsDouble(), 86_400_000.0) / 1000.0);
    }

    /** The chart window in minutes: 0 when missing or not a usable number, else 1 to 1440. */
    private static int windowMinutes(double raw) {
        if (Double.isNaN(raw) || Double.isInfinite(raw) || raw <= 0) {
            return 0;
        }
        return (int) Math.max(1, Math.min(1440, Math.round(raw)));
    }

    /** A sample this close to the crash counts as "at the crash". */
    private static final long AT_CRASH_SECS = 30;

    /** The label id of a tile: the "at crash" one only for a sample within 30 s of the crash. */
    private static void sampleTile(StringBuilder b, String atId, String lastId, String untimedId, String frozenId,
                                   List<Pt> pts, long frozen, long crash, ZoneId zone, String value, String tone,
                                   String sub) {
        if (frozen > 0) {
            vital(b, frozenId, value, "neutral", sub);
            return;
        }
        long t = pts.isEmpty() ? 0 : pts.get(pts.size() - 1).t();
        if (crash > 0 && t > 0 && crash - t <= AT_CRASH_SECS && t - crash <= AT_CRASH_SECS) {
            vital(b, atId, value, tone, sub);
        } else if (t > 0) {
            vital(b, lastId, value, tone, sub, "time", CrashPageCharts.clock(t, zone, true));
        } else {
            vital(b, untimedId, value, tone, sub);
        }
    }

    private static void msptTile(StringBuilder b, JsonObject o, List<Pt> pts, long frozen, long crash, ZoneId zone) {
        Double last = last(o, pts, CrashPageCharts.CAP_MSPT);
        if (frozen > 0) {
            vital(b, "text.crash_page.vital_mspt", say("text.crash_page.vital_mspt_froze", "secs", frozen), "bad",
                    last == null ? "" : say("text.crash_page.vital_mspt_froze_sub", "last", CrashPageCharts.num(last)));
            return;
        }
        if (last == null) {
            return;
        }
        Double peak = peak(o, "max", pts, CrashPageCharts.CAP_MSPT);
        String tone = last > CrashPageCharts.BUDGET_MS ? "bad" : last > 40 ? "warn" : "ok";
        sampleTile(b, "text.crash_page.vital_mspt", "text.crash_page.vital_mspt_last",
                "text.crash_page.vital_mspt_last_untimed", "text.crash_page.vital_mspt", pts, 0, crash, zone,
                say("text.crash_page.value_ms", "value", CrashPageCharts.num(last)), tone, peak == null ? ""
                        : say("text.crash_page.vital_mspt_sub", "peak", CrashPageCharts.num(peak), "budget", CrashPageCharts.BUDGET_MS));
    }

    private static void tpsTile(StringBuilder b, JsonObject o, List<Pt> pts, long frozen, long crash, ZoneId zone) {
        Double last = last(o, pts, CrashPageCharts.CAP_TPS);
        if (last == null) {
            return;
        }
        Double low = peak(o, "min", pts, CrashPageCharts.CAP_TPS, false);
        String tone = last < 16 ? "bad" : last < 18 ? "warn" : "ok";
        sampleTile(b, "text.crash_page.vital_tps", "text.crash_page.vital_tps_last",
                "text.crash_page.vital_tps_last_untimed", "text.crash_page.vital_tps_frozen", pts, frozen, crash, zone,
                CrashPageCharts.num(last), tone, low == null ? ""
                        : say("text.crash_page.vital_tps_sub", "low", CrashPageCharts.num(low), "target", CrashPageCharts.TARGET_TPS));
    }

    private static void playersTile(StringBuilder b, JsonObject o, List<Pt> pts, long frozen, long crash, ZoneId zone) {
        Double last = last(o, pts, CrashPageCharts.CAP_PLAYERS);
        if (last == null) {
            return;
        }
        Double peak = peak(o, "max", pts, CrashPageCharts.CAP_PLAYERS);
        sampleTile(b, "text.crash_page.vital_players", "text.crash_page.vital_players_last",
                "text.crash_page.vital_players_last_untimed", "text.crash_page.vital_players_frozen", pts, frozen,
                crash, zone, CrashPageCharts.num(last), "ok", peak == null ? ""
                        : say("text.crash_page.vital_players_sub", "peak", CrashPageCharts.num(peak)));
    }

    private static void chunkTile(StringBuilder b, JsonObject cg) {
        if (cg == null) {
            return;
        }
        boolean active = Json.bool(cg, "active", false);
        var pct = Json.num(cg, "pct");
        boolean pctOk = pct.isPresent() && CrashPageCharts.sane(pct.getAsDouble(), 100);
        if (!pctOk && !active) {
            return;
        }
        String value = pctOk ? say("text.crash_page.value_pct", "value", CrashPageCharts.num(pct.getAsDouble()))
                : say("text.crash_page.chunk_running");
        vital(b, "text.crash_page.vital_chunk", value, active ? "warn" : "ok", Json.str(cg, "source", ""));
    }

    private static Double last(JsonObject o, List<Pt> pts, double cap) {
        if (o != null && Json.num(o, "last").isPresent() && CrashPageCharts.sane(Json.num(o, "last", 0), cap)) {
            return Json.num(o, "last", 0);
        }
        return pts.isEmpty() ? null : pts.get(pts.size() - 1).v();
    }

    private static Double peak(JsonObject o, String key, List<Pt> pts, double cap) {
        return peak(o, key, pts, cap, true);
    }

    /** The row's own max or min when it is a sane number, else the one worked out from the samples. */
    private static Double peak(JsonObject o, String key, List<Pt> pts, double cap, boolean highest) {
        if (o != null && Json.num(o, key).isPresent() && CrashPageCharts.sane(Json.num(o, key, 0), cap)) {
            return Json.num(o, key, 0);
        }
        return pts.isEmpty() ? null : highest ? CrashPageCharts.max(pts) : CrashPageCharts.min(pts);
    }

    /** One line when tick time crossed the budget. "Kept climbing" needs a rising tail, "stayed over it" needs only that it never came back under. */
    private static void budgetNote(StringBuilder b, List<Pt> mspt, Domain d) {
        int first = -1;
        for (int i = 0; i < mspt.size(); i++) {
            if (mspt.get(i).v() > CrashPageCharts.BUDGET_MS) {
                first = i;
                break;
            }
        }
        if (first < 0) {
            return;
        }
        boolean stayed = true;
        for (int i = first; i < mspt.size(); i++) {
            stayed &= mspt.get(i).v() > CrashPageCharts.BUDGET_MS;
        }
        boolean rising = stayed && tailRises(mspt.subList(first, mspt.size()));
        long t = mspt.get(first).t();
        long secs = Math.max(0, d.x1() - t);
        long mins = Math.round(secs / 60.0);
        String ago = secs < 60 || mins < 1 ? say("text.crash_page.ago_under_minute")
                : say("text.crash_page.ago_minutes", "count", mins);
        String id = rising ? "text.crash_page.note_over_climbing"
                : stayed ? "text.crash_page.note_over_stayed" : "text.crash_page.note_over";
        b.append("<p class=\"note\">").append(escape(say(id, "budget", CrashPageCharts.BUDGET_MS,
                "time", CrashPageCharts.clock(t, d.zone(), true), "ago", ago))).append("</p>\n");
    }

    /** The tail really rises: the last third averages higher than the first, and it ends at or above where it began. */
    private static boolean tailRises(List<Pt> tail) {
        int third = tail.size() / 3;
        if (third < 1) {
            return false;
        }
        double head = CrashPageCharts.avg(tail.subList(0, third));
        double end = CrashPageCharts.avg(tail.subList(tail.size() - third, tail.size()));
        return end > head && tail.get(tail.size() - 1).v() >= tail.get(0).v();
    }

    private static void chartBlock(StringBuilder b, String name, String stats, String svg) {
        b.append("<div class=\"chart-title\">").append(escape(name)).append("<span>").append(escape(stats))
                .append("</span></div>\n").append(svg).append('\n');
    }

    private static void crashTextDetails(StringBuilder h, CrashPage page, String file) {
        String text = page.crashText() == null ? "" : page.crashText();
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        long total = Math.max(bytes.length, page.txtSize());
        long shown = bytes.length;
        if (bytes.length > MAX_TEXT_BYTES) {
            text = cutUtf8(bytes, MAX_TEXT_BYTES);
            shown = MAX_TEXT_BYTES;
        }
        List<String> sf = new ArrayList<>();
        if (!file.isEmpty()) {
            sf.add(file);
        }
        if (total > 0) {
            sf.add(say("text.crash_page.size_kb", "kb", String.format(Locale.ROOT, "%.1f", total / 1024.0)));
        }
        h.append("<details>\n<summary>").append(escape(say("text.crash_page.full_report")));
        if (!sf.isEmpty()) {
            h.append("<span class=\"sf\">").append(escape(String.join(" \u00B7 ", sf))).append("</span>");
        }
        h.append("</summary>\n");
        // The writer hands over at most 512 KB, so a text shorter than the file is a cut too.
        if (total > shown) {
            h.append("<p class=\"note\">").append(escape(RulebookText.say("text.crash_page.text_cut",
                    RulebookText.values("shown", shown, "total", total)))).append("</p>\n");
        }
        h.append("<pre class=\"txt\">").append(escape(text)).append("</pre>\n</details>\n");
    }

    // ------------------------------------------------------------------ helpers

    private static List<String> steps(JsonObject row) {
        JsonElement plan = row.get("fix_plan");
        if (plan != null && plan.isJsonObject()) {
            List<String> s = strings(plan.getAsJsonObject().get("steps"));
            if (!s.isEmpty()) {
                return s;
            }
        }
        List<String> s = strings(row.get("fix_steps"));
        return s.isEmpty() ? strings(row.get("fix_hints")) : s;
    }

    private static String headline(JsonObject row) {
        JsonElement plan = row.get("fix_plan");
        String h = plan != null && plan.isJsonObject() ? Json.str(plan.getAsJsonObject(), "headline", "") : "";
        return firstNonBlank(h, Json.str(row, "fix_headline", ""));
    }

    /** The row as JSON for the data block. {@code </} is written {@code <\/}; {@code <!--} and {@code <script} cannot appear raw. */
    private static String embed(JsonObject row) {
        String json = GSON.toJson(row);
        // Any "<" not followed by "/" becomes <, so no tag, comment or script start can appear raw.
        return NOT_CLOSE_LT.matcher(json).replaceAll("\\\\u003c").replace("</", "<\\/");
    }

    private static String cutUtf8(byte[] bytes, int max) {
        int end = max;
        // Back up off a half-written multi-byte character.
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    private static String writtenBy(CrashPage.Source s) {
        return switch (s) {
            case BOOT -> say("text.crash_page.written_by_boot");
            case DYING -> say("text.crash_page.written_by_dying");
            case CLI -> say("text.crash_page.written_by_cli");
        };
    }

    static String say(String id, Object... kv) {
        return RulebookText.say(id, RulebookText.values(kv));
    }

    static List<String> strings(JsonElement el) {
        List<String> out = new ArrayList<>();
        if (el != null && el.isJsonArray()) {
            JsonArray a = el.getAsJsonArray();
            for (JsonElement e : a) {
                if (e.isJsonPrimitive() && !e.getAsString().isBlank()) {
                    out.add(e.getAsString());
                }
            }
        }
        return out;
    }

    static String firstNonBlank(String... vals) {
        for (String v : vals) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "";
    }
}
