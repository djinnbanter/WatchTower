package dev.mcstatus.watchtower.core.report.crashpage;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashPageHtmlTest {

    private static final Instant AT = Instant.parse("2026-12-07T10:00:00Z");

    private static CrashPage page(JsonObject row, String text) {
        return new CrashPage(row, text, 1700000000L, 1234L, CrashPage.Source.BOOT, AT, null);
    }

    private static JsonArray arr(String... s) {
        JsonArray a = new JsonArray();
        for (String x : s) {
            a.add(x);
        }
        return a;
    }

    private static String say(String id) {
        return RulebookText.say(id, RulebookText.values());
    }

    @Test
    void escapesEveryValue() {
        JsonObject row = new JsonObject();
        row.addProperty("title", "<b>&\"'");
        String html = CrashPageHtml.render(page(row, "x"));
        assertTrue(html.contains("&lt;b&gt;&amp;&quot;&#39;"));
        assertFalse(html.contains("<b>"));
    }

    @Test
    void crashTextWithScriptStaysText() {
        String html = CrashPageHtml.render(page(new JsonObject(), "</script><script>alert(1)</script>"));
        assertFalse(html.contains("<script>alert"));
        assertEquals(1, count(html, "<script type=\"application/json\" id=\"wt-crash-row\">"));
        assertEquals(1, count(html, "<script"));
    }

    @Test
    void embeddedRowRoundTrips() {
        JsonObject row = new JsonObject();
        row.addProperty("summary", "a</script>b");
        row.addProperty("note", "<script>x<!--y");
        String html = CrashPageHtml.render(page(row, "t"));
        assertTrue(html.contains("a<\\/script>b"));
        assertEquals(row, CrashPageHtml.embeddedRow(html).get());
        assertEquals(Optional.empty(), CrashPageHtml.embeddedRow("<html></html>"));
    }

    @Test
    void markRoundTrips() {
        CrashPage p = new CrashPage(new JsonObject(), "t", 1700000123L, 987L, CrashPage.Source.DYING, AT, null);
        CrashPageHtml.Mark m = CrashPageHtml.mark(CrashPageHtml.render(p)).get();
        assertEquals(2, m.version());
        assertEquals(CrashPage.Source.DYING, m.source());
        assertEquals(1700000123L, m.txtMtimeEpoch());
        assertEquals(987L, m.txtSize());
        assertEquals(2, CrashPageHtml.VERSION);
    }

    @Test
    void stepsFallBack() {
        JsonObject row = new JsonObject();
        row.add("fix_hints", arr("hint one", "hint two"));
        String html = CrashPageHtml.render(page(row, "t"));
        assertTrue(html.contains("<p class=\"first\">hint one</p>"));
        assertTrue(html.contains("<li>hint two</li>"));
        row.add("fix_steps", arr("step one", "step two"));
        html = CrashPageHtml.render(page(row, "t"));
        assertTrue(html.contains("<p class=\"first\">step one</p>"));
        assertTrue(html.contains("<li>step two</li>"));
        assertFalse(html.contains("<p class=\"first\">hint one</p>"));
        JsonObject plan = new JsonObject();
        plan.add("steps", arr("plan one", "plan two"));
        row.add("fix_plan", plan);
        html = CrashPageHtml.render(page(row, "t"));
        assertTrue(html.contains("<p class=\"first\">plan one</p>"));
        assertTrue(html.contains("<li>plan two</li>"));
        assertFalse(html.contains("<p class=\"first\">step one</p>"));
    }

    @Test
    void manualReviewSaysNotCertain() {
        JsonObject row = new JsonObject();
        row.addProperty("manual_review", true);
        assertTrue(CrashPageHtml.render(page(row, "t")).contains(CrashPageHtml.escape(say("text.crash_page.not_certain"))));
        row.addProperty("manual_review", false);
        assertFalse(CrashPageHtml.render(page(row, "t")).contains(CrashPageHtml.escape(say("text.crash_page.not_certain"))));
    }

    @Test
    void noSnapshotLine() {
        JsonObject row = new JsonObject();
        String none = CrashPageHtml.escape(say("text.crash_page.no_snapshot"));
        assertTrue(CrashPageHtml.render(page(row, "t")).contains(none));
        row.add("pre_crash", JsonParser.parseString(
                "{\"tps\":{\"min\":9.38,\"max\":20,\"last\":9.38,\"points\":[{\"t\":\"x\",\"v\":20},{\"t\":\"y\",\"v\":9.38}]},"
                        + "\"log_tail\":[\"[12:00:00] [Server thread/WARN] slow\"]}"));
        String html = CrashPageHtml.render(page(row, "t"));
        assertFalse(html.contains(none));
        assertTrue(html.contains("<p class=\"v bad\">9.4</p>"), html);
        assertTrue(html.contains("lowest 9.4"));
        assertTrue(html.contains("<div class=\"lv-warn\">[12:00:00] [Server thread/WARN] slow</div>"));
    }

    @Test
    void cutsAt512k() {
        String text = "a".repeat(600 * 1024);
        String html = CrashPageHtml.render(page(new JsonObject(), text));
        Matcher m = Pattern.compile("<pre class=\"txt\">(a*)</pre>").matcher(html);
        assertTrue(m.find());
        assertEquals(512 * 1024, m.group(1).length());
        String cutLine = RulebookText.say("text.crash_page.text_cut",
                RulebookText.values("shown", 512 * 1024, "total", 600 * 1024));
        assertTrue(html.contains(cutLine));
        assertFalse(CrashPageHtml.render(page(new JsonObject(), "short")).contains(cutLine));
    }

    @Test
    void noExecutableScriptOrRemoteUrl() {
        JsonObject row = new JsonObject();
        row.addProperty("title", "t");
        row.add("fix_hints", arr("one"));
        String html = CrashPageHtml.render(page(row, "plain text"));
        assertEquals(1, count(html, "<script"));
        assertFalse(html.contains("src="));
        assertFalse(html.contains("http://"));
        assertFalse(html.contains("https://"));
    }

    private static int count(String s, String needle) {
        int n = 0;
        for (int i = s.indexOf(needle); i >= 0; i = s.indexOf(needle, i + 1)) {
            n++;
        }
        return n;
    }

    @Test
    void embeddedRowDropsCommandsFromPreCrash() {
        JsonObject row = new JsonObject();
        JsonObject pre = new JsonObject();
        pre.addProperty("log_tail", "kept");
        com.google.gson.JsonArray cmds = new com.google.gson.JsonArray();
        cmds.add("Steve ran /op Steve");
        pre.add("commands", cmds);
        row.add("pre_crash", pre);
        String html = CrashPageHtml.render(page(row, "t"));
        JsonObject back = CrashPageHtml.embeddedRow(html).orElseThrow();
        assertFalse(back.getAsJsonObject("pre_crash").has("commands"));
        assertTrue(back.getAsJsonObject("pre_crash").has("log_tail"));
        assertFalse(html.contains("Steve ran"), html);
        assertTrue(row.getAsJsonObject("pre_crash").has("commands"), "caller's row is not changed");
    }
}
