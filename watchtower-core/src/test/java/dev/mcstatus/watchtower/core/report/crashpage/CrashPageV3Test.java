package dev.mcstatus.watchtower.core.report.crashpage;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The v3 layout: charts, tiles, the budget note, the stack, the mod table and the log colours. */
class CrashPageV3Test {

    /** 2026-06-22T14:33:07Z */
    private static final long CRASH = 1782138787L;
    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final Instant AT = Instant.parse("2026-12-07T10:00:00Z");

    private static CrashPage page(JsonObject row, JsonObject extras) {
        return new CrashPage(row, "crash text", CRASH, 10L, CrashPage.Source.BOOT, AT, extras);
    }

    private static String render(String rowJson) {
        return CrashPageHtml.render(page(JsonParser.parseString(rowJson).getAsJsonObject(), null), UTC);
    }

    /** Samples every {@code step} seconds ending at the crash. */
    private static String series(int step, double... v) {
        return seriesEnding(CRASH, step, v);
    }

    private static String seriesEnding(long end, int step, double... v) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) {
            if (i > 0) {
                b.append(',');
            }
            long t = end - (long) (v.length - 1 - i) * step;
            b.append("{\"t\":\"").append(Instant.ofEpochSecond(t)).append("\",\"v\":").append(v[i]).append('}');
        }
        return b.append(']').toString();
    }

    private static String pre(String inner) {
        return "{\"pre_crash\":{\"window_minutes\":10," + inner + "}}";
    }

    private static String say(String id) {
        return CrashPageHtml.escape(RulebookText.say(id, RulebookText.values()));
    }

    private static int count(String s, String needle) {
        int n = 0;
        for (int i = s.indexOf(needle); i >= 0; i = s.indexOf(needle, i + 1)) {
            n++;
        }
        return n;
    }

    @Test
    void chartWithZeroOneAndManyPoints() {
        String none = render(pre("\"mspt\":{\"points\":[]}"));
        assertFalse(none.contains("<svg"));
        String one = render(pre("\"mspt\":{\"last\":12.0,\"max\":12.0,\"points\":" + series(60, 12) + "}"));
        assertFalse(one.contains("<svg"), "one point draws no chart");
        assertTrue(one.contains("<p class=\"v ok\">12 ms</p>"), "the tile still shows");
        String many = render(pre("\"mspt\":{\"points\":" + series(60, 10, 12, 11, 13) + "}"));
        assertEquals(1, count(many, "<svg"));
        assertTrue(many.contains("role=\"img\""));
        assertTrue(many.contains("aria-label=\"Tick time, ms over the 10 minutes before the crash\""));
        assertTrue(many.contains("Crash 14:33:07"));
        assertTrue(many.contains("class=\"crashline\""));
    }

    @Test
    void allThreeChartsDrawWhenTheyHaveData() {
        String html = render(pre("\"tps\":{\"points\":" + series(60, 20, 19, 18) + "},"
                + "\"mspt\":{\"points\":" + series(60, 30, 35, 40) + "},"
                + "\"players\":{\"points\":" + series(60, 1, 2, 2) + "}"));
        assertEquals(3, count(html, "<svg"));
        assertTrue(html.contains("<rect "), "players are bars");
        assertTrue(html.contains("20 target"));
        assertTrue(html.contains("50 ms budget"));
        assertEquals(3, count(html, "Crash 14:33:07"));
    }

    @Test
    void budgetNoteOnlyWhenCrossedAndClimbingOnlyWhenTrue() {
        String calm = render(pre("\"mspt\":{\"points\":" + series(60, 20, 30, 40, 45) + "}"));
        assertFalse(calm.contains("class=\"note\""), "no note when tick time stayed under the budget");
        // 4 minutes before the crash: 50.1 at index 1 of 5 samples a minute apart... crosses, then stays over
        String climbing = render(pre("\"mspt\":{\"points\":" + series(60, 20, 55, 60, 70, 80) + "}"));
        assertTrue(climbing.contains("Tick time went over the 50 ms budget at 14:30:07, 3 minutes before the crash, and kept climbing."), climbing);
        String dipped = render(pre("\"mspt\":{\"points\":" + series(60, 20, 55, 30, 70, 80) + "}"));
        assertTrue(dipped.contains("went over the 50 ms budget at 14:30:07, 3 minutes before the crash."), dipped);
        assertFalse(dipped.contains("kept climbing"));
    }

    @Test
    void tileTones() {
        String bad = render(pre("\"mspt\":{\"last\":61,\"max\":65,\"points\":[]},\"tps\":{\"last\":14,\"min\":12,\"points\":[]}"));
        assertTrue(bad.contains("<p class=\"v bad\">61 ms</p>"));
        assertTrue(bad.contains("peak 65 ms · budget 50 ms"));
        assertTrue(bad.contains("<p class=\"v bad\">14</p>"));
        String warn = render(pre("\"mspt\":{\"last\":45,\"points\":[]},\"tps\":{\"last\":17,\"points\":[]}"));
        assertTrue(warn.contains("<p class=\"v warn\">45 ms</p>"));
        assertTrue(warn.contains("<p class=\"v warn\">17</p>"));
        String chunk = render(pre("\"chunk_gen\":{\"active\":true,\"source\":\"squaremap\",\"pct\":41.2}"));
        assertTrue(chunk.contains("<p class=\"v warn\">41.2%</p>"));
    }

    @Test
    void noPreCrashGivesNoSnapshotLineAndNoSvg() {
        String html = render("{\"title\":\"t\"}");
        assertTrue(html.contains(say("text.crash_page.no_snapshot")));
        assertFalse(html.contains("<svg"));
        assertFalse(html.contains("class=\"log\""));
    }

    @Test
    void repeatedFramesCollapseToCount() {
        String same = "{\"mod_id\":\"m\",\"method\":\"a.B.c\",\"source\":\"B.java:1\"}";
        String other = "{\"mod_id\":\"n\",\"method\":\"a.B.d\",\"source\":\"B.java:2\"}";
        String html = render("{\"stack_frames\":[" + same + "," + same + "," + same + "," + other + "]}");
        assertEquals(1, count(html, "<span class=\"fn\">a.B.c</span>"));
        assertTrue(html.contains("<span class=\"rep\">\u00D73</span>"));
        // two frames that alternate fold too: the lab watchdog row
        String alt = render("{\"stack_frames\":[" + same + "," + other + "," + same + "," + other + "]}");
        assertEquals(1, count(alt, "<span class=\"fn\">a.B.c</span>"));
        assertEquals(1, count(alt, "<span class=\"fn\">a.B.d</span>"));
        assertEquals(2, count(alt, "\u00D72"));
        assertEquals(List.of(new int[] {0, 3}, new int[] {3, 1}).stream().map(a -> a[0] + ":" + a[1]).toList(),
                CrashPageSections.repeats(List.of("x", "x", "x", "y")).stream().map(a -> a[0] + ":" + a[1]).toList());
    }

    @Test
    void suspectFramesAreHotAndTheCardHidesWithoutFrames() {
        String html = render("{\"suspect_mod_id\":\"create\",\"root_exception\":\"java.lang.Error: boom\","
                + "\"stack_frames\":[{\"mod_id\":\"create\",\"method\":\"x.Y.z\",\"source\":\"Y.java:1\"},"
                + "{\"mod_id\":\"minecraft\",\"method\":\"x.Y.w\",\"source\":\"Y.java:2\"}]}");
        assertTrue(html.contains("<li class=\"hot\"><span class=\"mod\">create</span>"));
        assertTrue(html.contains("<li><span class=\"mod\">minecraft</span>"));
        assertTrue(html.contains("<p class=\"exc\">java.lang.Error: boom</p>"));
        assertFalse(render("{\"title\":\"t\"}").contains(say("text.crash_page.where_title")));
    }

    @Test
    void logLevelsGetColourClasses() {
        String html = render(pre("\"log_tail\":[\"[12:00:00] [Server thread/INFO] [x]: fine\","
                + "\"[12:00:01] [Server thread/WARN] [x]: slow\",\"[12:00:02] [Server Watchdog/ERROR] [x]: bad\","
                + "\"[12:00:03] [Server thread/FATAL] [x]: worse\",\"no level here\"]"));
        assertTrue(html.contains("<div class=\"lv-info\">[12:00:00]"));
        assertTrue(html.contains("<div class=\"lv-warn\">[12:00:01]"));
        assertTrue(html.contains("<div class=\"lv-error\">[12:00:02]"));
        assertTrue(html.contains("<div class=\"lv-error\">[12:00:03]"));
        assertTrue(html.contains("<div class=\"lv-info\">no level here</div>"));
        assertTrue(html.contains("last 5 lines of latest.log"));
    }

    @Test
    void modChangeTableOnlyWithData() {
        JsonObject row = JsonParser.parseString("{\"suspect_mod_id\":\"create\"}").getAsJsonObject();
        assertFalse(CrashPageHtml.render(page(row, null), UTC).contains("<table>"));
        JsonObject extras = JsonParser.parseString("{\"mod_diff\":{\"added\":[\"createaddition 1.3.1\"],"
                + "\"removed\":[\"flywheel 0.6.11\"],\"updated\":[\"create 5.1.2 to 6.0.0\"]}}").getAsJsonObject();
        String html = CrashPageHtml.render(page(row, extras), UTC);
        assertTrue(html.contains("<table>"));
        assertTrue(html.contains("<tr class=\"sus\"><td><span class=\"tag needs\">updated</span></td><td class=\"m\">create</td>"
                + "<td class=\"m\">5.1.2</td><td class=\"m\">6.0.0</td></tr>"));
        assertTrue(html.contains("<span class=\"tag good\">added</span></td><td class=\"m\">createaddition</td><td class=\"m\">-</td><td class=\"m\">1.3.1</td>"));
        assertTrue(html.contains("<span class=\"tag mute\">removed</span></td><td class=\"m\">flywheel</td><td class=\"m\">0.6.11</td><td class=\"m\">-</td>"));
        assertTrue(html.contains("3 changes"));
        JsonObject empty = JsonParser.parseString("{\"mod_diff\":{\"added\":[],\"removed\":[],\"updated\":[]}}").getAsJsonObject();
        assertFalse(CrashPageHtml.render(page(row, empty), UTC).contains("<table>"));
    }

    @Test
    void recoveryCardOnlyWithExtras() {
        JsonObject extras = JsonParser.parseString("{\"brief_headline\":\"The server loops on start.\","
                + "\"correlation_lines\":[\"line one\"]}").getAsJsonObject();
        String html = CrashPageHtml.render(page(new JsonObject(), extras), UTC);
        assertTrue(html.contains(say("text.crash_page.recovery_found")));
        assertTrue(html.contains("<li>line one</li>"));
        assertFalse(CrashPageHtml.render(page(new JsonObject(), null), UTC).contains(say("text.crash_page.recovery_found")));
    }

    @Test
    void readableTimeUsesTheMtimeEpochInTheGivenZone() {
        String html = render("{\"file\":\"crash-x.txt\",\"time\":\"2001-01-01T00:00:00Z\"}");
        assertTrue(html.contains("<p class=\"when\">Mon 22 Jun 2026, 14:33:07 UTC \u00B7 crash-x.txt</p>"), html);
        String paris = CrashPageHtml.render(page(new JsonObject(), null), ZoneId.of("Europe/Paris"));
        assertTrue(paris.contains("Mon 22 Jun 2026, 16:33:07 CEST"), paris);
        assertFalse(html.contains("2026-06-22T14:33"));
        // no mtime: no time line at all
        CrashPage none = new CrashPage(new JsonObject(), "t", 0L, 0L, CrashPage.Source.CLI, AT, null);
        assertFalse(CrashPageHtml.render(none, UTC).contains("class=\"when\""));
    }

    @Test
    void everyInterpolatedFieldEscapesScript() {
        String x = "<script>alert(1)</script>";
        JsonObject row = JsonParser.parseString("{\"title\":\"" + x + "\",\"plain_english\":\"" + x + "\","
                + "\"likely_cause\":\"" + x + "\",\"rule_id\":\"" + x + "\",\"confidence_label\":\"" + x + "\","
                + "\"suspect_mod_id\":\"" + x + "\",\"fingerprint\":\"" + x + "\",\"where\":\"" + x + "\","
                + "\"file\":\"" + x + "\",\"root_exception\":\"" + x + "\","
                + "\"fix_plan\":{\"chip_label\":\"" + x + "\",\"steps\":[\"" + x + "\",\"" + x + "\"]},"
                + "\"stack_frames\":[{\"mod_id\":\"" + x + "\",\"method\":\"" + x + "\",\"source\":\"" + x + "\"}],"
                + "\"pre_crash\":{\"window_minutes\":10,\"chunk_gen\":{\"active\":true,\"source\":\"" + x + "\"},"
                + "\"log_tail\":[\"" + x + "\"]}}").getAsJsonObject();
        JsonObject extras = JsonParser.parseString("{\"brief_headline\":\"" + x + "\",\"correlation_lines\":[\"" + x
                + "\"],\"mod_diff\":{\"added\":[\"" + x + " 1.0\"],\"updated\":[\"" + x + " a to b\"]}}").getAsJsonObject();
        String html = CrashPageHtml.render(new CrashPage(row, x, CRASH, 99L, CrashPage.Source.CLI, AT, extras), UTC);
        assertFalse(html.contains("<script>alert"), html);
        assertEquals(1, count(html, "<script"), "only the data block");
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
    }

    @Test
    void pageHasNoRemoteReference() {
        String html = render(pre("\"mspt\":{\"points\":" + series(60, 20, 60, 70) + "}"));
        assertFalse(html.contains("http://"));
        assertFalse(html.contains("https://"));
        assertFalse(html.contains("<script src"));
        assertFalse(html.contains("@import"));
        assertFalse(html.contains("url("));
        assertFalse(html.contains("<img"));
    }

    @Test
    void versionTwoMakesAVersionOnePageStale(@TempDir Path dir) throws IOException {
        Path txt = dir.resolve("crash-a.txt");
        Files.writeString(txt, "text");
        long mtime = Files.getLastModifiedTime(txt).toInstant().getEpochSecond();
        CrashPage p = new CrashPage(new JsonObject(), "text", mtime, Files.size(txt), CrashPage.Source.BOOT, AT, null);
        String html = CrashPageHtml.render(p, UTC);
        Files.writeString(CrashPageFiles.pagePathFor(txt), html);
        assertFalse(CrashPageFiles.needsWrite(txt));
        Files.writeString(CrashPageFiles.pagePathFor(txt), html.replace("content=\"v=2;", "content=\"v=1;"));
        assertTrue(CrashPageFiles.needsWrite(txt), "a v1 page is rewritten");
        assertEquals(2, CrashPageHtml.VERSION);
    }

    @Test
    void windowRangeStartsWindowMinutesBeforeTheCrash() {
        String html = render(pre("\"mspt\":{\"last\":10,\"points\":[]}"));
        assertTrue(html.contains("<span class=\"sec-hint\">14:23:07 to 14:33:07 UTC</span>"), html);
        String five = render("{\"pre_crash\":{\"window_minutes\":5,\"mspt\":{\"last\":10,\"points\":[]}}}");
        assertTrue(five.contains("14:28:07 to 14:33:07 UTC"), five);
    }

    @Test
    void hangPageShowsTheFreezeNotTheLastSample() {
        String row = "{\"failure_kind\":\"watchdog\",\"watchdog_tick_ms\":60000,\"pre_crash\":{\"window_minutes\":10,"
                + "\"mspt\":{\"last\":0.2,\"max\":5.2,\"points\":" + series(60, 20, 55, 0.2, 0.2) + "},"
                + "\"tps\":{\"last\":20,\"points\":" + series(60, 20, 20, 20) + "},"
                + "\"players\":{\"last\":1,\"points\":" + series(60, 1, 1, 1) + "}}}";
        String html = render(row);
        assertTrue(html.contains("<p class=\"v bad\">Froze for 60 s</p>"), html);
        assertTrue(html.contains("last sample before it: 0.2 ms"));
        assertTrue(html.contains("<p class=\"v neutral\">20</p>"), "the TPS tile has no ok colour on a hang");
        assertTrue(html.contains(say("text.crash_page.vital_tps_frozen")));
        assertTrue(html.contains(say("text.crash_page.vital_players_frozen")));
        assertFalse(html.contains(">TPS at crash<"));
        assertFalse(html.contains("<p class=\"v ok\">20</p>"));
        assertEquals(3, count(html, "class=\"frozen\""), "one shaded span per chart");
        assertEquals(3, count(html, "Froze 60 s, crash 14:33:07"));
        assertFalse(html.contains("Crash 14:33:07"), "merged label replaces the plain crash label");
        assertTrue(html.contains("The server stopped ticking at 14:32:07 and the watchdog stopped it 60 s later."), html);
        assertFalse(html.contains("went over the 50 ms budget"), "the budget note gives way on a hang");
        // not a hang: nothing shaded
        String calm = render(pre("\"mspt\":{\"points\":" + series(60, 20, 30, 40) + "}"));
        assertFalse(calm.contains("class=\"frozen\""));
    }

    @Test
    void detailsClosedWithFileAndSize() {
        CrashPage p = new CrashPage(JsonParser.parseString("{\"file\":\"crash-x.txt\"}").getAsJsonObject(), "abc", CRASH,
                48213L, CrashPage.Source.BOOT, AT, null);
        String html = CrashPageHtml.render(p, UTC);
        assertTrue(html.contains("<details>\n<summary>" + say("text.crash_page.full_report")
                + "<span class=\"sf\">crash-x.txt \u00B7 47.1 KB</span></summary>"), html);
        assertFalse(html.contains("<details open"));
    }

    // ------------------------------------------------------------------ honest words

    @Test
    void stayedOverIsNotClimbing() {
        String falling = render(pre("\"mspt\":{\"points\":" + series(60, 20, 80, 70, 60) + "}"));
        assertTrue(falling.contains("budget at 14:31:07, 2 minutes before the crash, and stayed over it."), falling);
        assertFalse(falling.contains("kept climbing"));
        String rising = render(pre("\"mspt\":{\"points\":" + series(60, 20, 60, 70, 90) + "}"));
        assertTrue(rising.contains("and kept climbing."), rising);
        assertFalse(rising.contains("stayed over it"));
        String back = render(pre("\"mspt\":{\"points\":" + series(60, 20, 80, 70, 30) + "}"));
        assertFalse(back.contains("kept climbing"));
        assertFalse(back.contains("stayed over it"));
        assertTrue(back.contains("class=\"note\""), "the plain over-budget line stays");
    }

    @Test
    void atCrashOnlyWhenTheLastSampleIsClose() {
        String near = render(pre("\"mspt\":{\"points\":" + seriesEnding(CRASH - 20, 60, 10, 12, 11) + "},"
                + "\"tps\":{\"points\":" + seriesEnding(CRASH - 20, 60, 20, 20, 20) + "}"));
        assertTrue(near.contains(">Tick time at crash<"), near);
        assertTrue(near.contains(">TPS at crash<"));
        String far = render(pre("\"mspt\":{\"points\":" + seriesEnding(CRASH - 300, 60, 10, 12, 11) + "},"
                + "\"tps\":{\"points\":" + seriesEnding(CRASH - 300, 60, 20, 20, 20) + "},"
                + "\"players\":{\"points\":" + seriesEnding(CRASH - 300, 60, 1, 2, 2) + "}"));
        assertTrue(far.contains(">Tick time, last sample 14:28:07<"), far);
        assertTrue(far.contains(">TPS, last sample 14:28:07<"));
        assertTrue(far.contains(">Players online, last sample 14:28:07<"));
        assertFalse(far.contains(">TPS at crash<"));
    }

    @Test
    void unitsComeFromTheRulebook() {
        String html = render(pre("\"mspt\":{\"last\":12,\"points\":[]},\"chunk_gen\":{\"pct\":41.2,\"active\":false}"));
        assertTrue(html.contains("<p class=\"v ok\">12 ms</p>"));
        assertTrue(html.contains("<p class=\"v ok\">41.2%</p>"));
    }

    @Test
    void ariaLabelPluralAndFallback() {
        String one = render("{\"pre_crash\":{\"window_minutes\":1,\"mspt\":{\"points\":" + series(10, 10, 12, 11) + "}}}");
        assertTrue(one.contains("aria-label=\"Tick time, ms over the 1 minute before the crash\""), one);
        String unknown = render("{\"pre_crash\":{\"mspt\":{\"points\":" + series(10, 10, 12, 11) + "}}}");
        assertTrue(unknown.contains("aria-label=\"Tick time, ms in the time before the crash\""), unknown);
        assertFalse(unknown.contains("over the 10 minutes"));
    }

    // ------------------------------------------------------------------ edge cases

    /** The page rendered whole and stayed small. */
    private static String sane(String html) {
        assertTrue(html.contains("</html>"), "the page is whole");
        assertTrue(html.length() < 1_000_000, "page size " + html.length());
        return html;
    }

    @Test
    void equalValuesDrawAFlatChart() {
        String html = sane(render(pre("\"tps\":{\"points\":" + series(60, 20, 20, 20) + "},"
                + "\"mspt\":{\"points\":" + series(60, 30, 30, 30) + "},"
                + "\"players\":{\"points\":" + series(60, 2, 2, 2) + "}")));
        assertEquals(3, count(html, "<svg"));
        assertFalse(html.contains("NaN"));
        assertFalse(html.contains("Infinity"));
    }

    @Test
    void negativeValuesAreDropped() {
        String html = sane(render(pre("\"tps\":{\"points\":" + series(60, -1e7, -1e300, -5) + "},"
                + "\"mspt\":{\"points\":" + series(60, -1, -2, -3) + "},"
                + "\"players\":{\"points\":" + series(60, -1, -2, -3) + "}")));
        assertEquals(0, count(html, "<svg"));
        assertTrue(html.contains(say("text.crash_page.no_snapshot")));
    }

    @Test
    void absurdValuesAreDropped() {
        String html = sane(render(pre("\"tps\":{\"points\":" + series(60, 1e9, 2e9, 3e9) + "},"
                + "\"mspt\":{\"points\":" + series(60, 1e300, 1e15, 7e6) + "},"
                + "\"players\":{\"points\":" + series(60, 1e12, 5e11, 1e10) + "}")));
        assertEquals(0, count(html, "<svg"));
        // the top of the allowed range still draws
        String top = sane(render(pre("\"mspt\":{\"points\":" + series(60, 100, 600000, 500000) + "}")));
        assertEquals(1, count(top, "<svg"));
    }

    @Test
    void nanAndInfinityNeverReachThePage() {
        String row = "{\"pre_crash\":{\"window_minutes\":10,"
                + "\"mspt\":{\"last\":NaN,\"max\":1e999,\"points\":" + series(60, 10, 12, 11) + "},"
                + "\"tps\":{\"last\":1e999,\"min\":-1e999,\"points\":[{\"t\":\"" + Instant.ofEpochSecond(CRASH - 60)
                + "\",\"v\":1e999},{\"t\":\"" + Instant.ofEpochSecond(CRASH - 30) + "\",\"v\":NaN},{\"t\":\""
                + Instant.ofEpochSecond(CRASH) + "\",\"v\":19.5}]},"
                + "\"players\":{\"last\":NaN,\"max\":NaN,\"points\":" + series(60, 1, 2, 3) + "}}}";
        String html = sane(render(row));
        String shown = html.substring(0, html.indexOf("<script type=\"application/json\""));
        assertFalse(shown.contains("NaN"), "NaN shown");
        assertFalse(shown.contains("Infinity"), "Infinity shown");
        assertTrue(shown.contains("<p class=\"v ok\">11 ms</p>"), "tile falls back to the samples");
        assertEquals(2, count(shown, "<svg"), "only tick time and players have two good samples");
    }

    @Test
    void pointsOutsideTheWindowAreDropped() {
        String html = sane(render(pre("\"mspt\":{\"last\":12,\"points\":" + seriesEnding(CRASH - 3600, 60, 10, 12, 11) + "}")));
        assertEquals(0, count(html, "<svg"));
        assertTrue(html.contains("<p class=\"v ok\">12 ms</p>"));
    }

    @Test
    void anUnparseableTimeSkipsOnlyThatPoint() {
        String pts = "[{\"t\":\"garbage\",\"v\":10},{\"t\":\"" + Instant.ofEpochSecond(CRASH - 120) + "\",\"v\":10},"
                + "{\"t\":\"" + Instant.ofEpochSecond(CRASH - 60) + "\",\"v\":12},{\"t\":\"\",\"v\":99}]";
        String html = sane(render(pre("\"mspt\":{\"points\":" + pts + "}")));
        assertEquals(1, count(html, "<svg"));
        assertTrue(html.contains("avg 11 \u00B7 peak 12"), html);
    }

    @Test
    void unknownCrashTimeDrawsNoMarker() {
        JsonObject row = JsonParser.parseString(pre("\"mspt\":{\"points\":" + series(60, 20, 80, 90) + "},"
                + "\"tps\":{\"points\":" + series(60, 20, 19, 18) + "}")).getAsJsonObject();
        String html = sane(CrashPageHtml.render(new CrashPage(row, "t", 0L, 10L, CrashPage.Source.BOOT, AT, null), UTC));
        assertFalse(html.contains("class=\"crashline\""));
        assertFalse(html.contains("went over the 50 ms budget"));
        assertFalse(html.contains("class=\"frozen\""));
        assertFalse(html.contains("class=\"sec-hint\""));
        assertEquals(2, count(html, "<svg"));
        assertFalse(html.contains("NaN"));
        assertTrue(html.contains("in the time before the crash"), "no claim of a 10 minute window");
    }

    @Test
    void oddWindowSizesStillRender() {
        for (String w : List.of("0", "-5", "0.2", "1e18", "1e999", "99999", "1440")) {
            String html = sane(render("{\"pre_crash\":{\"window_minutes\":" + w + ",\"mspt\":{\"points\":"
                    + series(60, 10, 12, 11, 13) + "}}}"));
            assertEquals(1, count(html, "<svg"), w);
            assertTrue(count(html, "class=\"ax\" text-anchor=\"middle\"") <= 60, "x labels bounded for " + w);
        }
        String none = render("{\"pre_crash\":{\"window_minutes\":-5,\"mspt\":{\"points\":" + series(60, 10, 12) + "}}}");
        assertTrue(none.contains("<h2>" + say("text.crash_page.before_crash") + "</h2>"), none);
        String huge = render("{\"pre_crash\":{\"window_minutes\":1e18,\"mspt\":{\"points\":" + series(60, 10, 12) + "}}}");
        assertTrue(huge.contains("The 1440 minutes before the crash"), huge);
        String tiny = render("{\"pre_crash\":{\"window_minutes\":0.2,\"mspt\":{\"points\":" + series(10, 10, 12) + "}}}");
        assertTrue(tiny.contains("The 1 minute before the crash"), tiny);
    }

    @Test
    void aWatchdogLongerThanTheWindowIsClampedToIt() {
        String html = sane(render("{\"watchdog_tick_ms\":90000000,\"pre_crash\":{\"window_minutes\":10,"
                + "\"mspt\":{\"last\":0.2,\"points\":" + series(60, 20, 30, 0.2) + "},"
                + "\"tps\":{\"points\":" + series(60, 20, 20, 20) + "}}}"));
        assertEquals(2, count(html, "class=\"frozen\""));
        assertTrue(html.contains("<rect x=\"40.0\""), "the shade starts at the left edge of the plot");
        assertTrue(html.contains("Froze for 600 s"), html);
        String absurd = sane(render("{\"watchdog_tick_ms\":1e999,\"pre_crash\":{\"window_minutes\":10,"
                + "\"mspt\":{\"points\":" + series(60, 20, 30, 40) + "}}}"));
        assertEquals(1, count(absurd, "<svg"));
    }

    @Test
    void longAndDamagedLogLinesAreBounded() {
        String line = "[Server thread/ERROR] " + "x".repeat(5000);
        String html = sane(render(pre("\"log_tail\":[\"" + line + "\"]")));
        assertTrue(html.contains("<div class=\"lv-error\">[Server thread/ERROR] " + "x".repeat(2000 - 22) + "\u2026</div>"));
        String shown = html.substring(0, html.indexOf("<script type=\"application/json\""));
        assertFalse(shown.contains("x".repeat(2000)));
        long start = System.nanoTime();
        String bracket = CrashPageSections.logClass("[".repeat(200_000));
        assertEquals("lv-info", bracket);
        assertTrue(System.nanoTime() - start < 2_000_000_000L, "the level scan is bounded");
        assertEquals("lv-warn", CrashPageSections.logClass("[12:00:00] [Server thread/WARN] slow"));
    }
}
