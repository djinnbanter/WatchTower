package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * G13 finding: a kernel journal OOM line dated before this boot is history in the report, the same way an
 * older "can't keep up" count is. The row is still raised, with the rule's severity and wording.
 */
class FactsBuilderOomHistoryTest {

    private static final String BOOT = "2026-07-28T10:00:00Z";

    private static JsonObject build(String minecraftExtra, String... eventTimes) {
        StringBuilder ev = new StringBuilder();
        for (String t : eventTimes) {
            if (ev.length() > 0) {
                ev.append(',');
            }
            ev.append("{\"type\":\"kernel_oom\",\"verified\":true,\"time\":\"").append(t)
                    .append("\",\"evidence\":[{\"file\":\"journalctl-k\",\"quote\":\"").append(t)
                    .append(" mc kernel: Out of memory: Killed process 4242 (java)\"}]}");
        }
        JsonObject staging = JsonParser.parseString("{\"flags\":{\"java_running\":true},\"minecraft\":{"
                + minecraftExtra + "},\"events\":[" + ev + "]}").getAsJsonObject();
        return FactsBuilder.buildFacts(staging, Instant.parse("2026-07-28T15:00:00Z"),
                LimitResolver.bookOnly(RulebookService.builtin().current()));
    }

    /** One event whose time field is cut short, as HostEventScanner cuts it (25 chars), with the full line as evidence. */
    private static JsonObject buildCut(String fullLine) {
        String cut = fullLine.substring(0, 25);
        JsonObject staging = JsonParser.parseString("{\"flags\":{\"java_running\":true},\"minecraft\":{\"server_started\":\""
                + BOOT + "\"},\"events\":[{\"type\":\"kernel_oom\",\"verified\":true,\"time\":\"" + cut
                + "\",\"evidence\":[{\"file\":\"journalctl-k\",\"quote\":\"" + fullLine
                + " mc kernel: Out of memory: Killed process 4242 (java)\"}]}]}").getAsJsonObject();
        return FactsBuilder.buildFacts(staging, Instant.parse("2026-07-28T15:00:00Z"),
                LimitResolver.bookOnly(RulebookService.builtin().current()));
    }

    private static JsonObject oom(JsonObject facts) {
        JsonArray issues = facts.getAsJsonArray("issues");
        for (JsonElement el : issues) {
            if ("issue.memory.oom".equals(el.getAsJsonObject().get("id").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        return null;
    }

    @Test
    void lineBeforeBootIsHistory() {
        JsonObject o = oom(build("\"server_started\":\"" + BOOT + "\"", "2026-07-28T09:10:00+00:00"));
        assertNotNull(o, "still raised");
        assertTrue(o.get("historical").getAsBoolean());
        assertEquals("critical", o.get("severity").getAsString(), "severity is the rule's, as for other historical rows");
    }

    @Test
    void lineAfterBootIsLive() {
        JsonObject o = oom(build("\"server_started\":\"" + BOOT + "\"", "2026-07-28T10:30:00+00:00"));
        assertNotNull(o);
        assertFalse(o.get("historical").getAsBoolean());
    }

    @Test
    void lineAtBootSecondIsLive() {
        JsonObject o = oom(build("\"server_started\":\"" + BOOT + "\"", "2026-07-28T10:00:00+00:00"));
        assertFalse(o.get("historical").getAsBoolean());
    }

    @Test
    void oneLiveLineAmongOldOnesIsLive() {
        JsonObject o = oom(build("\"server_started\":\"" + BOOT + "\"",
                "2026-07-28T09:10:00+00:00", "2026-07-28T10:30:00+00:00"));
        assertFalse(o.get("historical").getAsBoolean());
    }

    @Test
    void missingBootTimeKeepsCurrentBehaviour() {
        JsonObject o = oom(build("", "2026-07-28T09:10:00+00:00"));
        assertNotNull(o);
        assertFalse(o.get("historical").getAsBoolean());
        assertEquals("critical", o.get("severity").getAsString());
    }

    @Test
    void oomInCurrentLogStaysLive() {
        JsonObject o = oom(build("\"server_started\":\"" + BOOT + "\",\"oom_in_logs\":true", "2026-07-28T09:10:00+00:00"));
        assertFalse(o.get("historical").getAsBoolean());
    }

    @Test
    void historicalRowHasPastTenseWording() {
        JsonObject o = oom(build("\"server_started\":\"" + BOOT + "\"", "2026-07-28T09:10:00+00:00"));
        assertEquals("The host ran out of memory before this boot.", o.get("message").getAsString());
    }

    @Test
    void liveRowKeepsItsWording() {
        JsonObject o = oom(build("\"server_started\":\"" + BOOT + "\"", "2026-07-28T10:30:00+00:00"));
        assertEquals("Out-of-memory condition detected in logs or kernel journal.", o.get("message").getAsString());
    }

    @Test
    void rsyslogLongOffsetLineKeepsItsOffset() {
        // 12:30 at +05:00 is 07:30Z, before boot. Cut to 25 chars the offset is lost and it reads as 12:30 in the
        // display zone, which is after boot in UTC and in every zone east of UTC+2.
        JsonObject o = oom(buildCut("2026-07-28T12:30:00.123456+05:00"));
        assertTrue(o.get("historical").getAsBoolean());
    }

    @Test
    void rsyslogLongOffsetLineAfterBootStaysLive() {
        // 05:30 at -08:00 is 13:30Z, after boot. Cut to 25 chars it reads as 05:30 in the display zone: before boot.
        JsonObject o = oom(buildCut("2026-07-28T05:30:00.123456-08:00"));
        assertFalse(o.get("historical").getAsBoolean());
    }

    @Test
    void undatedLineStaysLive() {
        JsonObject o = oom(build("\"server_started\":\"" + BOOT + "\"", "no time here"));
        assertFalse(o.get("historical").getAsBoolean());
    }

    // G13 round 2: a historical row never opens an issue, so it must not raise the grade either.

    @Test
    void historicalCriticalOomDoesNotRaiseTheGrade() {
        JsonObject facts = build("\"server_started\":\"" + BOOT + "\"", "2026-07-28T09:10:00+00:00");
        assertTrue(oom(facts).get("historical").getAsBoolean());
        JsonObject health = facts.getAsJsonObject("health");
        assertEquals("ok", health.get("status").getAsString());
        assertEquals("ok", health.get("current_status").getAsString());
        assertEquals("", health.get("status_note").getAsString());
    }

    @Test
    void historicalCriticalOomWithOnlyWarningLiveIssuesLeavesTheWordOk() {
        JsonObject facts = build("\"server_started\":\"" + BOOT + "\",\"cant_keep_up_session_count\":500,"
                + "\"cant_keep_up_count\":500", "2026-07-28T09:10:00+00:00");
        assertTrue(oom(facts).get("historical").getAsBoolean());
        assertEquals("critical", oom(facts).get("severity").getAsString(), "the row keeps the rule's severity");
        JsonObject health = facts.getAsJsonObject("health");
        // R64 12a: issue rows no longer set the word; only an unreviewed crash does.
        assertEquals("ok", health.get("status").getAsString());
        assertEquals("warning", health.get("current_status").getAsString());
        assertEquals("Overall ok; current session status is warning.", health.get("status_note").getAsString());
    }

    @Test
    void liveCriticalOomRowIsRaisedButDoesNotSetTheWord() {
        JsonObject facts = build("\"server_started\":\"" + BOOT + "\"", "2026-07-28T10:30:00+00:00");
        assertFalse(oom(facts).get("historical").getAsBoolean());
        assertEquals("critical", oom(facts).get("severity").getAsString());
        assertEquals("ok", facts.getAsJsonObject("health").get("status").getAsString());
    }

    @Test
    void olderLogsLagCountDoesNotRaiseTheGrade() {
        // The session count is under the limit and the older logs' count is over it: a historical warning row.
        JsonObject facts = build("\"server_started\":\"" + BOOT + "\",\"cant_keep_up_session_count\":0,"
                + "\"cant_keep_up_historical_count\":500,\"cant_keep_up_count\":500");
        JsonObject lag = null;
        for (JsonElement el : facts.getAsJsonArray("issues")) {
            if ("issue.lag.cant-keep-up".equals(el.getAsJsonObject().get("id").getAsString())) {
                lag = el.getAsJsonObject();
            }
        }
        assertNotNull(lag, "row still listed");
        assertTrue(lag.get("historical").getAsBoolean());
        assertEquals("ok", facts.getAsJsonObject("health").get("status").getAsString());
    }

    /**
     * The host scanner writes each journal line twice: once as an event's own evidence and once in
     * staging.kernel_oom_evidence. The OOM row must quote each line once.
     */
    @Test
    void eachJournalLineIsQuotedOnce() {
        String a = "2026-07-28T09:10:00+00:00 mc kernel: Out of memory: Killed process 4242 (java)";
        String b = "2026-07-28T09:11:00+00:00 mc kernel: Out of memory: Killed process 4243 (java)";
        StringBuilder events = new StringBuilder();
        StringBuilder flat = new StringBuilder();
        for (String line : new String[] {a, b}) {
            String ev = "{\"file\":\"journalctl-k\",\"quote\":\"" + line + "\",\"time\":\"" + line.substring(0, 25) + "\"}";
            if (events.length() > 0) {
                events.append(',');
                flat.append(',');
            }
            events.append("{\"type\":\"kernel_oom\",\"verified\":true,\"time\":\"").append(line, 0, 25)
                    .append("\",\"evidence\":[").append(ev).append("]}");
            flat.append(ev);
        }
        JsonObject staging = JsonParser.parseString("{\"flags\":{\"java_running\":true},\"minecraft\":{"
                + "\"server_started\":\"" + BOOT + "\"},\"kernel_oom_evidence\":[" + flat + "],\"events\":["
                + events + "]}").getAsJsonObject();
        JsonObject facts = FactsBuilder.buildFacts(staging, Instant.parse("2026-07-28T15:00:00Z"),
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        JsonArray evidence = oom(facts).getAsJsonArray("evidence");
        assertEquals(2, evidence.size(), "two journal lines, two quotes: " + evidence);
    }
}
