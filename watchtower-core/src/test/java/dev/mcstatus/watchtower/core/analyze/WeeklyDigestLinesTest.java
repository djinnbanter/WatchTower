package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A5: the weekly digest is a headline, one short line per area and one "Do this". It never repeats the action,
 * never prints an ISO date or a capped count, and does not count the first scan as added mods.
 * Numbers come from the AMP pack of 14 Dec: 3 unreviewed crashes from 25 Nov, 289 startup warnings from 12 mods,
 * 120 jars on the first scan.
 */
class WeeklyDigestLinesTest {

    private static final Instant NOW = Instant.parse("2026-12-13T23:31:44Z");
    private static final WeeklyDigestBuilder.Settings SETTINGS = new WeeklyDigestBuilder.Settings(true, 7, 8);
    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final WeeklyDigestBuilder.DayInputs UTC =
            new WeeklyDigestBuilder.DayInputs(ZoneOffset.UTC, List.of(), null, List.of());

    private static JsonObject scorecard(String grade, String word) {
        JsonObject s = new JsonObject();
        s.addProperty("grade", grade);
        s.addProperty("grade_word", word);
        return s;
    }

    private static JsonObject build(String opsJson, JsonObject scorecard) {
        JsonObject ops = JsonParser.parseString(opsJson).getAsJsonObject();
        return WeeklyDigestBuilder.build(ops, scorecard, rows(), null, "auto", SETTINGS, NOW,
                LimitResolver.bookOnly(RulebookService.builtin().current()), UTC);
    }

    /** 7 minutes of ticks, the same thin sample the AMP pack had. */
    private static List<JsonObject> rows() {
        List<JsonObject> out = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            out.add(JsonParser.parseString("{\"ts\":\"2026-12-13T23:2" + i + ":00Z\",\"tps_avg\":20,\"mspt_avg\":2.1}")
                    .getAsJsonObject());
        }
        return out;
    }

    private static final String AMP_CRASHES = "\"crashes\":{\"count\":3,\"unreviewed\":3,\"entries\":["
            + "{\"file\":\"crash-2026-11-25_13.29.05-server.txt\",\"mtime\":1795613345,\"primary_mod_id\":\"distanthorizons\"},"
            + "{\"file\":\"crash-2026-11-25_13.28.06-server.txt\",\"mtime\":1795613286,\"primary_mod_id\":\"distanthorizons\"},"
            + "{\"file\":\"crash-2026-11-25_13.08.25-fml.txt\",\"mtime\":1795612105}]}";

    private static final String AMP_OPS = "{" + AMP_CRASHES + ","
            + "\"startup_profile\":{\"warning_event_count\":289,\"warning_mod_count\":12},"
            + "\"mod_log_errors\":{\"entries\":[{\"mod_id\":\"railways\",\"total\":246,\"verdict\":\"nothing_to_do\","
            + "\"reason\":\"Railways ships track files for 6 mods you do not have.\"}],"
            + "\"summary\":{\"mods\":12,\"lines\":289,\"needs_action\":0,\"worth_a_look\":1,\"safe_to_ignore\":11}},"
            + "\"mods_inventory\":{\"jar_count\":120,\"diff\":{\"added_count\":120,\"removed_count\":0,\"changed_count\":0}},"
            + "\"disk_projection\":{\"confidence\":\"low\",\"disk_use_pct\":12},"
            + "\"issues_live\":[{\"id\":\"issue.mod.log.railways\",\"severity\":\"warning\",\"status\":\"open\","
            + "\"message\":\"The game could not load more than 40 data files, for example railways:blocks/track_byg_embur. "
            + "WatchTower kept the reasons of 40 of them. The newest of these lines is from 2026-12-13.\"}]}";

    private static String all(JsonObject entry) {
        return entry.toString();
    }

    private static JsonObject line(JsonObject entry, String area) {
        for (JsonElement el : entry.getAsJsonArray("lines")) {
            if (area.equals(el.getAsJsonObject().get("area").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        return null;
    }

    @Test
    void headlineSaysWhyTheGradeIsCriticalAndNamesTheOldDate() {
        JsonObject d = build(AMP_OPS, scorecard("critical", "Critical"));
        assertEquals("3 crash reports from 25 Nov still need a look, so the server grade is Critical."
                + " No new crashes this week.", d.get("headline").getAsString());
        assertEquals(d.get("headline").getAsString(), d.get("summary").getAsString());
    }

    // Beta.4 task 4.3: crashes that make the grade Critical come first, before anything about the week.
    @Test
    void headlineLeadsWithCrashesWhenTheyMakeItCritical() {
        JsonObject d = build(AMP_OPS, scorecard("critical", "Critical"));
        String headline = d.get("headline").getAsString();
        assertTrue(headline.startsWith("3 crash reports from 25 Nov still need a look"), headline);
        assertTrue(headline.indexOf("Critical") > 0 && headline.indexOf("Critical") < headline.indexOf("this week"), headline);
    }

    @Test
    void oneLinePerAreaWithItsNumber() {
        JsonObject d = build(AMP_OPS, scorecard("critical", "Critical"));
        assertEquals("3 not reviewed yet, 0 new this week", line(d, "crashes").get("text").getAsString());
        assertEquals(3, line(d, "crashes").get("number").getAsInt());
        assertEquals("289 warnings while the server started, from 12 mods",
                line(d, "startup").get("text").getAsString());
        assertEquals(289, line(d, "startup").get("number").getAsInt());
        assertEquals("289 log lines from 12 mods, 1 needs a look", line(d, "mod_errors").get("text").getAsString());
        assertEquals("Tick time averaged 2.1 ms, too little data to compare with last week",
                line(d, "performance").get("text").getAsString());
        assertEquals("WatchTower started tracking 120 mods", line(d, "mods").get("text").getAsString());
        assertEquals(120, line(d, "mods").get("number").getAsInt());
    }

    @Test
    void theFirstScanIsNotCountedAsAddedMods() {
        JsonObject d = build(AMP_OPS, scorecard("critical", "Critical"));
        JsonObject mods = d.getAsJsonObject("mods");
        assertEquals(0, mods.get("added").getAsInt());
        assertEquals(120, mods.get("tracked").getAsInt());
        assertTrue(mods.get("baseline").getAsBoolean());
        assertFalse(line(d, "mods").get("text").getAsString().contains("added"));
    }

    @Test
    void realChangesStillCount() {
        String ops = "{\"mods_inventory\":{\"jar_count\":58,\"diff\":{\"added_count\":3,\"removed_count\":2,\"changed_count\":4}}}";
        JsonObject d = build(ops, scorecard("healthy", "Healthy"));
        assertEquals(3, d.getAsJsonObject("mods").get("added").getAsInt());
        assertFalse(d.getAsJsonObject("mods").has("baseline"));
        assertEquals("3 added, 2 removed, 4 updated", line(d, "mods").get("text").getAsString());
    }

    @Test
    void theActionIsSaidOnceAndIsShort() {
        JsonObject d = build(AMP_OPS, scorecard("critical", "Critical"));
        JsonObject action = d.getAsJsonObject("top_action");
        assertNotNull(action);
        assertEquals("Review the 3 crash reports on the Crashes page.", action.get("message").getAsString());
        assertEquals("crashes", action.get("tab_link").getAsString());
        String msg = action.get("message").getAsString();
        String everything = all(d);
        assertEquals(everything.indexOf(msg), everything.lastIndexOf(msg), "the action must appear once");
        assertFalse(d.get("summary").getAsString().contains("Do this"));
        assertFalse(everything.contains("Do this next"));
    }

    @Test
    void noIsoDatesAndNoCappedCountsAnywhereInTheText() {
        JsonObject d = build(AMP_OPS, scorecard("critical", "Critical"));
        String text = d.get("headline").getAsString() + d.get("summary").getAsString()
                + d.getAsJsonObject("top_action").get("message").getAsString();
        for (JsonElement el : d.getAsJsonArray("lines")) {
            text += el.getAsJsonObject().get("text").getAsString();
        }
        assertFalse(ISO_DATE.matcher(text).find(), text);
        assertFalse(text.contains("more than 40"), text);
        assertFalse(text.contains("kept the reasons"), text);
        assertFalse(text.contains("railways:"), text);
    }

    @Test
    void aFixThisModErrorBecomesTheActionWhenNoCrashWaits() {
        String ops = "{\"mod_log_errors\":{\"entries\":[{\"mod_id\":\"powergrid\",\"total\":1,\"verdict\":\"fix_this\","
                + "\"reason\":\"Powergrid could not start its native backend, so it falls back to a slower one.\"}],"
                + "\"summary\":{\"mods\":1,\"lines\":1,\"needs_action\":1,\"worth_a_look\":0,\"safe_to_ignore\":0}}}";
        JsonObject d = build(ops, scorecard("degraded", "Degraded"));
        assertEquals("Powergrid could not start its native backend, so it falls back to a slower one.",
                d.getAsJsonObject("top_action").get("message").getAsString());
        assertEquals("mods", d.getAsJsonObject("top_action").get("tab_link").getAsString());
    }

    @Test
    void aLongIssueSentenceIsCutToOneShortSentenceWithoutRawIdsOrIsoDates() {
        String ops = "{\"issues_live\":[{\"id\":\"issue.backup.stale\",\"severity\":\"warning\",\"status\":\"open\","
                + "\"message\":\"No backup in the last 24 hours, for example world/region/r.0.0.mca was not copied. "
                + "The newest backup is from 2026-12-10. Check the backup job.\"}]}";
        JsonObject d = build(ops, scorecard("degraded", "Degraded"));
        String msg = d.getAsJsonObject("top_action").get("message").getAsString();
        assertEquals("No backup in the last 24 hours.", msg);
    }

    @Test
    void anIsoDateInsideTheActionIsWrittenForPeople() {
        String ops = "{\"issues_live\":[{\"id\":\"issue.backup.stale\",\"severity\":\"warning\",\"status\":\"open\","
                + "\"message\":\"The newest backup is from 2026-12-10.\"}]}";
        JsonObject d = build(ops, scorecard("degraded", "Degraded"));
        assertEquals("The newest backup is from Thu 10 Dec.", d.getAsJsonObject("top_action").get("message").getAsString());
    }

    @Test
    void theHeadlineAgreesWithTheGrade() {
        JsonObject healthy = build("{}", scorecard("healthy", "Healthy"));
        assertEquals("No crashes this week.", healthy.get("headline").getAsString());
        assertFalse(healthy.get("headline").getAsString().contains("grade"));

        JsonObject degraded = build("{}", scorecard("degraded", "Degraded"));
        assertEquals("No crashes this week. The server grade is Degraded.", degraded.get("headline").getAsString());

        // A new crash this week and nothing old waiting.
        String ops = "{\"crashes\":{\"count\":2,\"unreviewed\":0,\"entries\":["
                + "{\"file\":\"a\",\"mtime\":1797200000,\"primary_mod_id\":\"create\"},"
                + "{\"file\":\"b\",\"mtime\":1797210000,\"primary_mod_id\":\"create\"}]}}";
        JsonObject crashed = build(ops, scorecard("critical", "Critical"));
        assertEquals("2 crashes this week. The server grade is Critical.", crashed.get("headline").getAsString());
        assertEquals("2 new this week, most often blamed on create", line(crashed, "crashes").get("text").getAsString());
    }

    @Test
    void oneOldCrashUsesTheSingularVerb() {
        String ops = "{\"crashes\":{\"count\":1,\"unreviewed\":1,\"entries\":["
                + "{\"file\":\"c\",\"mtime\":1795613345}]}}";
        JsonObject d = build(ops, scorecard("critical", "Critical"));
        assertEquals("1 crash report from 25 Nov still needs a look, so the server grade is Critical."
                + " No new crashes this week.", d.get("headline").getAsString());
        assertEquals("Review the crash report on the Crashes page.",
                d.getAsJsonObject("top_action").get("message").getAsString());
    }

    @Test
    void crashesFromSeveralDaysNameTheRange() {
        String ops = "{\"crashes\":{\"count\":2,\"unreviewed\":2,\"entries\":["
                + "{\"file\":\"c\",\"mtime\":1795613345},{\"file\":\"d\",\"mtime\":1796000000}]}}";
        JsonObject d = build(ops, scorecard("critical", "Critical"));
        assertTrue(d.get("headline").getAsString().startsWith("2 crash reports from 25 Nov to 30 Nov still need a look"),
                d.get("headline").getAsString());
    }

    @Test
    void aWeekWithNothingToReportStillHasAHeadlineAndNoAction() {
        JsonObject d = build("{}", scorecard("healthy", "Healthy"));
        assertTrue(d.get("top_action").isJsonNull());
        JsonArray lines = d.getAsJsonArray("lines");
        assertNotNull(lines);
        assertEquals("Tick time averaged 2.1 ms, too little data to compare with last week",
                line(d, "performance").get("text").getAsString());
    }
}
