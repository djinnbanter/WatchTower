package dev.mcstatus.watchtower.core.report.crashpage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The mod-change table, the stack and the log tail of the crash page. Layout helpers for {@link CrashPageHtml}. */
final class CrashPageSections {

    // text-ids: text.crash_page.mod_changes, text.crash_page.mod_count, text.crash_page.col_change,
    // text-ids: text.crash_page.col_mod, text.crash_page.col_before, text.crash_page.col_after,
    // text-ids: text.crash_page.mod_added, text.crash_page.mod_removed, text.crash_page.mod_updated,
    // text-ids: text.crash_page.mod_changed, text.crash_page.where_title, text.crash_page.where_hint,
    // text-ids: text.crash_page.log_title, text.crash_page.log_hint

    private static final Pattern LOG_LEVEL = Pattern.compile("\\[[^\\]\\[]{0,80}/(TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\\]");
    private static final Pattern MOD_UPDATE = Pattern.compile("^(\\S+)\\s+(.+?)\\s+to\\s+(.+)$");
    private static final int MAX_FRAMES = 8;
    /** A log line longer than this is cut and ends in an ellipsis. */
    static final int MAX_LOG_LINE = 2000;

    private CrashPageSections() {}

    private static String modWord(String change) {
        return switch (change) {
            case "added" -> "text.crash_page.mod_added";
            case "removed" -> "text.crash_page.mod_removed";
            case "updated" -> "text.crash_page.mod_updated";
            default -> "text.crash_page.mod_changed";
        };
    }


    private record ModRow(String change, String id, String before, String after) {}

    static void modChangesCard(StringBuilder h, JsonObject row, JsonObject extras, String suspect) {
        JsonElement src = extras != null && extras.has("mod_diff") ? extras.get("mod_diff") : row.get("mod_diff");
        List<ModRow> rows = modRows(src);
        if (rows.isEmpty()) {
            return;
        }
        h.append("<section class=\"card\">\n<div class=\"sec-head\"><h2>")
                .append(CrashPageHtml.escape(CrashPageHtml.say("text.crash_page.mod_changes"))).append("</h2><span class=\"sec-hint\">")
                .append(CrashPageHtml.escape(CrashPageHtml.say("text.crash_page.mod_count", "count", rows.size()))).append("</span></div>\n");
        h.append("<table>\n<thead><tr><th>").append(CrashPageHtml.escape(CrashPageHtml.say("text.crash_page.col_change"))).append("</th><th>")
                .append(CrashPageHtml.escape(CrashPageHtml.say("text.crash_page.col_mod"))).append("</th><th>")
                .append(CrashPageHtml.escape(CrashPageHtml.say("text.crash_page.col_before"))).append("</th><th>")
                .append(CrashPageHtml.escape(CrashPageHtml.say("text.crash_page.col_after"))).append("</th></tr></thead>\n<tbody>");
        for (ModRow r : rows) {
            boolean sus = !suspect.isEmpty() && suspect.equalsIgnoreCase(r.id());
            String tone = switch (r.change()) {
                case "added" -> "good";
                case "removed" -> "mute";
                default -> "needs";
            };
            h.append(sus ? "<tr class=\"sus\">" : "<tr>").append("<td><span class=\"tag ").append(tone).append("\">")
                    .append(CrashPageHtml.escape(CrashPageHtml.say(modWord(r.change())))).append("</span></td><td class=\"m\">")
                    .append(CrashPageHtml.escape(r.id())).append("</td><td class=\"m\">").append(CrashPageHtml.escape(blank(r.before())))
                    .append("</td><td class=\"m\">").append(CrashPageHtml.escape(blank(r.after()))).append("</td></tr>");
        }
        h.append("</tbody>\n</table>\n</section>\n");
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? "-" : s;
    }

    private static List<ModRow> modRows(JsonElement el) {
        List<ModRow> out = new ArrayList<>();
        if (el == null || el.isJsonNull()) {
            return out;
        }
        if (el.isJsonPrimitive()) {
            modString(out, "changed", el.getAsString());
        } else if (el.isJsonArray()) {
            for (JsonElement e : el.getAsJsonArray()) {
                if (e.isJsonPrimitive()) {
                    modString(out, "changed", e.getAsString());
                } else if (e.isJsonObject()) {
                    JsonObject o = e.getAsJsonObject();
                    String id = CrashPageHtml.firstNonBlank(Json.str(o, "id", ""), Json.str(o, "mod_id", ""), Json.str(o, "name", ""));
                    String ch = CrashPageHtml.firstNonBlank(Json.str(o, "change", ""), Json.str(o, "type", "")).toLowerCase(Locale.ROOT);
                    String kind = ch.startsWith("add") ? "added" : ch.startsWith("remov") ? "removed"
                            : ch.startsWith("upd") ? "updated" : "changed";
                    if (!id.isEmpty()) {
                        out.add(new ModRow(kind, id, CrashPageHtml.firstNonBlank(Json.str(o, "from", ""), Json.str(o, "before", "")),
                                CrashPageHtml.firstNonBlank(Json.str(o, "to", ""), Json.str(o, "after", ""))));
                    }
                }
            }
        } else if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            for (String k : new String[] {"updated", "changed", "added", "removed"}) {
                for (String s : CrashPageHtml.strings(o.get(k))) {
                    modString(out, k, s);
                }
            }
        }
        return out;
    }

    /** {@code "create 5.1.2 to 6.0.0"}, {@code "createaddition 1.3.1"} or just {@code "id"}. */
    private static void modString(List<ModRow> out, String kind, String s) {
        if (s == null || s.isBlank()) {
            return;
        }
        String t = s.strip();
        Matcher m = MOD_UPDATE.matcher(t);
        if (m.matches() && !"added".equals(kind) && !"removed".equals(kind)) {
            out.add(new ModRow(kind, m.group(1), m.group(2), m.group(3)));
            return;
        }
        int sp = t.indexOf(' ');
        String id = sp < 0 ? t : t.substring(0, sp);
        String ver = sp < 0 ? "" : t.substring(sp + 1).strip();
        out.add(switch (kind) {
            case "removed" -> new ModRow(kind, id, ver, "");
            default -> new ModRow(kind, id, "", ver);
        });
    }

    // ------------------------------------------------------------------ stack

    private record Frame(String mod, String method, String source) {}

    private record Shown(Frame frame, int times) {}

    static void whereCard(StringBuilder h, JsonObject row, String suspect) {
        String exc = CrashPageHtml.firstNonBlank(Json.str(row, "root_exception", ""), Json.str(row, "exception", ""));
        List<Frame> frames = new ArrayList<>();
        JsonArray arr = Json.arr(row, "stack_frames").orElse(new JsonArray());
        for (JsonElement e : arr) {
            if (e.isJsonObject() && frames.size() < 200) {
                JsonObject f = e.getAsJsonObject();
                frames.add(new Frame(Json.str(f, "mod_id", ""), Json.str(f, "method", ""), Json.str(f, "source", "")));
            }
        }
        if (frames.isEmpty() && exc.isEmpty()) {
            return;
        }
        h.append("<section class=\"card\">\n<div class=\"sec-head\"><h2>").append(CrashPageHtml.escape(CrashPageHtml.say("text.crash_page.where_title")))
                .append("</h2>");
        if (!frames.isEmpty()) {
            h.append("<span class=\"sec-hint\">").append(CrashPageHtml.escape(CrashPageHtml.say("text.crash_page.where_hint"))).append("</span>");
        }
        h.append("</div>\n");
        if (!exc.isEmpty()) {
            h.append("<p class=\"exc\">").append(CrashPageHtml.escape(exc)).append("</p>\n");
        }
        if (!frames.isEmpty()) {
            h.append("<ul class=\"frames\">");
            List<Shown> shown = collapse(frames);
            for (Shown s : shown.subList(0, Math.min(MAX_FRAMES, shown.size()))) {
                Frame f = s.frame();
                boolean hot = !suspect.isEmpty() && suspect.equalsIgnoreCase(f.mod());
                h.append(hot ? "<li class=\"hot\">" : "<li>").append("<span class=\"mod\">").append(CrashPageHtml.escape(f.mod()))
                        .append("</span><span class=\"fn\">").append(CrashPageHtml.escape(f.method())).append("</span>");
                if (s.times() > 1) {
                    h.append("<span class=\"rep\">\u00D7").append(s.times()).append("</span>");
                }
                h.append("<span class=\"src\">").append(CrashPageHtml.escape(f.source())).append("</span></li>");
            }
            h.append("</ul>\n");
        }
        h.append("</section>\n");
    }

    /** Folds a block of 1 to 4 frames that repeats back to back into one block with a count. */
    static <T> List<int[]> repeats(List<T> items) {
        List<int[]> out = new ArrayList<>();
        int n = items.size();
        int i = 0;
        while (i < n) {
            int bestP = 1;
            int bestR = 1;
            for (int p = 1; p <= 4 && i + 2 * p <= n; p++) {
                int r = 1;
                while (i + (r + 1) * p <= n && items.subList(i, i + p).equals(items.subList(i + r * p, i + (r + 1) * p))) {
                    r++;
                }
                if (r >= 2) {
                    bestP = p;
                    bestR = r;
                    break;
                }
            }
            for (int k = 0; k < bestP; k++) {
                out.add(new int[] {i + k, bestR});
            }
            i += bestP * bestR;
        }
        return out;
    }

    private static List<Shown> collapse(List<Frame> frames) {
        List<Shown> out = new ArrayList<>();
        for (int[] r : repeats(frames)) {
            out.add(new Shown(frames.get(r[0]), r[1]));
        }
        return out;
    }

    // ------------------------------------------------------------------ log and text

    static void logCard(StringBuilder h, JsonObject row) {
        JsonObject pre = Json.obj(row, "pre_crash").orElse(null);
        if (pre == null) {
            return;
        }
        List<String> tail = CrashPageHtml.strings(pre.get("log_tail"));
        if (tail.isEmpty() && Json.str(pre, "log_tail", "").length() > 0) {
            tail = List.of(Json.str(pre, "log_tail", "").split("\\R"));
        }
        if (tail.isEmpty()) {
            return;
        }
        h.append("<section class=\"card\">\n<div class=\"sec-head\"><h2>").append(CrashPageHtml.escape(CrashPageHtml.say("text.crash_page.log_title")))
                .append("</h2><span class=\"sec-hint\">")
                .append(CrashPageHtml.escape(CrashPageHtml.say("text.crash_page.log_hint", "count", tail.size()))).append("</span></div>\n<div class=\"log\">");
        for (String full : tail) {
            String line = full.length() > MAX_LOG_LINE ? cutLine(full) : full;
            h.append("<div class=\"").append(logClass(line)).append("\">").append(CrashPageHtml.escape(line)).append("</div>");
        }
        h.append("</div>\n</section>\n");
    }

    private static String cutLine(String s) {
        int end = MAX_LOG_LINE;
        // Do not split a surrogate pair.
        if (Character.isHighSurrogate(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end) + "…";
    }

    /** The colour class of one log line, from its first {@code [thread/LEVEL]} token. */
    static String logClass(String line) {
        Matcher m = LOG_LEVEL.matcher(line);
        if (!m.find()) {
            return "lv-info";
        }
        return switch (m.group(1)) {
            case "WARN" -> "lv-warn";
            case "ERROR", "FATAL" -> "lv-error";
            default -> "lv-info";
        };
    }
}
