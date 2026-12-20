package dev.mcstatus.watchtower.core.brief;

import dev.mcstatus.watchtower.core.collect.CrashDetails;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.util.TimeParse;

import java.util.ArrayList;
import java.util.List;

/**
 * TL;DR summary builder ported from mc-status-analyze.py build_tldr.
 */
public final class TldrBuilder {

    private TldrBuilder() {
    }

    /** True only when the player count is known and is 0 (an unknown count keeps the hung line). */
    private static boolean emptyServer(JsonObject mc) {
        Double n = Json.numOrNull(mc, "players_online_now");
        return n != null && n == 0;
    }

    public static String buildTldr(JsonObject facts) {
        JsonObject health = obj(facts, "health");
        JsonObject mc = obj(facts, "minecraft");
        JsonArray issues = array(facts, "issues");
        JsonObject optional = obj(facts, "optional");
        JsonObject dh = optional != null ? obj(optional, "dh_pregen") : null;
        boolean javaUp = Json.bool(health, "java_running", false);
        boolean javaUnknown = !javaUp && Json.bool(health, "java_running_unknown", false);
        Double gap = Json.numOrNull(health, "log_gap_minutes");
        JsonObject thresholds = obj(facts, "thresholds");
        double logStaleMin = Json.numOrNull(thresholds, "log_stale_minutes") != null
                ? Json.numOrNull(thresholds, "log_stale_minutes") : 15.0;

        List<String> parts = new ArrayList<>();

        if (javaUnknown) {
            parts.add(RulebookText.say("text.brief.java_unknown", RulebookText.values()));
        } else if (!javaUp) {
            parts.add(RulebookText.say("text.brief.java_down", RulebookText.values()));
        } else if (gap != null && gap > logStaleMin && !emptyServer(mc)) {
            parts.add(RulebookText.say("text.brief.java_hung", RulebookText.values()));
        } else {
            parts.add(RulebookText.say("text.brief.java_up", RulebookText.values()));
        }

        List<JsonObject> active = activeIssues(issues);
        for (JsonObject i : active) {
            String iid = Json.str(i, "id", null);
            if ("issue.memory.oom".equals(iid)) {
                parts.add(RulebookText.say("text.brief.oom", RulebookText.values()));
                break;
            }
            if ("issue.log.stale".equals(iid)) {
                parts.add(RulebookText.say("text.brief.log_stale", RulebookText.values()));
                break;
            }
            if ("issue.panel.down".equals(iid)) {
                String msg = Json.str(i, "message", null);
                parts.add(msg != null && !msg.isEmpty() ? msg : RulebookText.say("text.brief.panel_down", RulebookText.values()));
                break;
            }
            if ("issue.pregen.dh-stall".equals(iid)) {
                parts.add(RulebookText.say("text.brief.dh_pregen_stall", RulebookText.values()));
                break;
            }
            if ("issue.pregen.chunky-stall".equals(iid)) {
                parts.add(RulebookText.say("text.brief.chunky_pregen_stall", RulebookText.values()));
                break;
            }
            if ("issue.pregen.chunk-errors".equals(iid)) {
                parts.add(RulebookText.say("text.brief.chunk_gen_failing", RulebookText.values()));
                break;
            }
        }

        JsonObject hostEnv = optional != null ? obj(optional, "host_environment") : null;
        if (hostEnv != null && "container".equals(Json.str(hostEnv, "deployment", null)) && parts.size() <= 1) {
            parts.add(RulebookText.say("text.brief.container", RulebookText.values()));
        }

        List<JsonObject> histCrashes = new ArrayList<>();
        if (issues != null) {
            for (JsonElement el : issues) {
                JsonObject i = el.getAsJsonObject();
                if ("issue.crash.report-waiting".equals(Json.str(i, "id", null)) && Json.bool(i, "historical", false)) {
                    histCrashes.add(i);
                }
            }
        }
        String crashSummary = null;
        if (optional != null && optional.has("crash_summaries")) {
            JsonArray summaries = optional.getAsJsonArray("crash_summaries");
            if (!summaries.isEmpty()) {
                JsonObject first = summaries.get(0).getAsJsonObject();
                crashSummary = CrashDetails.formatLabel(
                        Json.str(first, "exception", null), Json.str(first, "mod_file", null), Json.str(first, "summary", null));
            }
        }
        if (crashSummary == null) {
            crashSummary = mc != null ? Json.str(mc, "crash_summary", null) : null;
        }
        if (!histCrashes.isEmpty()) {
            int n = dev.mcstatus.watchtower.core.collect.CrashReportScanner.countForFacts(facts);
            String msg = RulebookText.say("text.brief.crash_earlier", RulebookText.values("count", n));
            if (crashSummary != null) {
                String cs = crashSummary.length() > 120 ? crashSummary.substring(0, 120) : crashSummary;
                msg += " " + RulebookText.say("text.brief.crash_latest", RulebookText.values("summary", cs));
            }
            parts.add(msg);
        } else if (hasIssueId(issues, "issue.crash.report-waiting")) {
            parts.add(RulebookText.say("text.brief.crash_new", RulebookText.values()));
        } else {
            int waiting = unreviewedCrashReason(facts);
            if (waiting > 0) {
                parts.add(RulebookText.say("text.brief.crashes_waiting", RulebookText.values("count", waiting)));
            }
        }

        if (hasIssueId(issues, "issue.host.manual-reboot")) {
            JsonArray events = array(facts, "events");
            if (events != null && !events.isEmpty()) {
                for (JsonElement el : events) {
                    JsonObject e = el.getAsJsonObject();
                    if ("reboot".equals(Json.str(e, "type", null))) {
                        parts.add(RulebookText.say("text.brief.reboot",
                                RulebookText.values("time", TimeParse.fmtTime(Json.str(e, "time", null)))));
                        break;
                    }
                }
            }
        }

        if (dh != null) {
            JsonObject last = obj(dh, "last");
            String radius = BriefFormatters.fmtDhRadius(last);
            String pctSuffix = BriefFormatters.fmtDhProgressSuffix(last);
            if (Json.bool(dh, "pregen_paused", false)) {
                parts.add(RulebookText.say("text.brief.dh_pregen_paused",
                        RulebookText.values("radius", radius, "suffix", pctSuffix)));
            } else if (Json.bool(dh, "pregen_active", false)) {
                parts.add(RulebookText.say("text.brief.dh_pregen_active",
                        RulebookText.values("radius", radius, "suffix", pctSuffix)));
            }
        }

        JsonObject sparkProfile = optional != null ? obj(optional, "spark_profile") : null;
        if (sparkProfile != null && dev.mcstatus.watchtower.core.collect.SparkProfileFacts.isFresh(sparkProfile, 24)) {
            String sparkLine = BriefFormatters.formatSparkOneLiner(sparkProfile);
            if (sparkLine != null) {
                parts.add(RulebookText.say("text.brief.spark_profile", RulebookText.values("line", sparkLine)));
            }
        }

        if (hasIssueId(issues, "issue.session.attach-historical")) {
            JsonObject suIssue = findIssue(issues, "issue.session.attach-historical");
            if (suIssue != null) {
                String message = strOr(suIssue, "message", RulebookText.say("text.brief.crafty_default", RulebookText.values()));
                message = firstSentence(message);
                parts.add(RulebookText.say("text.brief.crafty_service", RulebookText.values("message", message)));
            }
        }

        JsonObject playerStats = mc != null ? obj(mc, "player_stats") : null;
        int cantKeepUp = mc != null ? integer(mc, "cant_keep_up_count", 0) : 0;
        if (cantKeepUp > 0 && playerStats != null && playerStats.has("concurrent_at_worst_lag")
                && !playerStats.get("concurrent_at_worst_lag").isJsonNull()) {
            int n = playerStats.get("concurrent_at_worst_lag").getAsInt();
            if (n > 0) {
                parts.add(RulebookText.say("text.brief.lag_players", RulebookText.values("players", n)));
            } else {
                parts.add(RulebookText.say("text.brief.lag_no_players", RulebookText.values()));
            }
        }

        List<JsonObject> activeCritical = new ArrayList<>();
        for (JsonObject i : active) {
            if ("critical".equals(Json.str(i, "severity", null))) {
                activeCritical.add(i);
            }
        }
        if (!activeCritical.isEmpty()) {
            parts.add(RulebookText.say("text.brief.act_critical", RulebookText.values()));
        } else if (!histCrashes.isEmpty()) {
            parts.add(RulebookText.say("text.brief.act_review_crashes", RulebookText.values()));
        } else if (active.isEmpty()) {
            parts.add(RulebookText.say("text.brief.act_none", RulebookText.values()));
        }

        return String.join(" ", parts);
    }

    /**
     * How many crash reports the status names as the reason for Critical (status reason code
     * {@code unreviewed_crashes}); 0 when that reason is not there. Reads the status only, never sets it.
     */
    static int unreviewedCrashReason(JsonObject facts) {
        JsonObject status = obj(facts, "status");
        JsonArray reasons = status != null ? array(status, "reasons") : null;
        if (reasons == null) {
            return 0;
        }
        boolean found = false;
        for (JsonElement el : reasons) {
            if (el.isJsonObject() && "unreviewed_crashes".equals(Json.str(el.getAsJsonObject(), "code", null))) {
                found = true;
                break;
            }
        }
        if (!found) {
            return 0;
        }
        Double n = Json.numOrNull(status, "unreviewed_crashes");
        if (n == null) {
            JsonObject mc = obj(facts, "minecraft");
            n = mc != null ? Json.numOrNull(mc, "unreviewed_crashes") : null;
        }
        return n != null ? n.intValue() : 0;
    }

    private static List<JsonObject> activeIssues(JsonArray issues) {
        List<JsonObject> active = new ArrayList<>();
        if (issues == null) {
            return active;
        }
        for (JsonElement el : issues) {
            JsonObject i = el.getAsJsonObject();
            if (!Json.bool(i, "historical", false)
                    && !dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink.isRulebookNotice(Json.str(i, "id", null))) {
                active.add(i);
            }
        }
        return active;
    }

    private static boolean hasIssueId(JsonArray issues, String id) {
        return findIssue(issues, id) != null;
    }

    private static JsonObject findIssue(JsonArray issues, String id) {
        if (issues == null) {
            return null;
        }
        for (JsonElement el : issues) {
            JsonObject i = el.getAsJsonObject();
            if (id.equals(Json.str(i, "id", null))) {
                return i;
            }
        }
        return null;
    }

    private static JsonObject obj(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull() || !o.get(key).isJsonObject()) {
            return null;
        }
        return o.getAsJsonObject(key);
    }

    private static JsonArray array(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull() || !o.get(key).isJsonArray()) {
            return null;
        }
        return o.getAsJsonArray(key);
    }

    private static String strOr(JsonObject o, String key, String def) {
        String s = Json.str(o, key, null);
        return s != null ? s : def;
    }

    private static int integer(JsonObject o, String key, int def) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return def;
        }
        return o.get(key).getAsInt();
    }

    private static final String[] ABBREVIATIONS = {"e.g", "i.e", "etc", "vs", "approx", "incl"};

    /**
     * The first sentence of {@code message}, without its closing period. A period ends the sentence only
     * when a space and a capital letter follow it and the word before it is not an abbreviation.
     */
    static String firstSentence(String message) {
        int from = 0;
        while (true) {
            int at = message.indexOf(". ", from);
            if (at < 0) {
                break;
            }
            from = at + 1;
            if (at + 2 >= message.length() || !Character.isUpperCase(message.charAt(at + 2))) {
                continue;
            }
            String before = message.substring(0, at).toLowerCase(java.util.Locale.ROOT);
            boolean abbreviation = false;
            for (String abbr : ABBREVIATIONS) {
                if (before.endsWith(abbr)) {
                    abbreviation = true;
                    break;
                }
            }
            if (!abbreviation) {
                message = message.substring(0, at);
                break;
            }
        }
        return message.endsWith(".") ? message.substring(0, message.length() - 1) : message;
    }

}
