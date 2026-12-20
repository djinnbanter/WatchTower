package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * g13r5, item 3: "Critical, 0 crashes" read as a contradiction when the grade was Critical only because
 * one old crash report had not been reviewed. The line names the unreviewed reports and says the 0 is this week's.
 */
class WeeklyDigestUnreviewedTest {

    private static final Instant NOW = Instant.parse("2026-11-22T04:19:00Z");
    private static final WeeklyDigestBuilder.Settings SETTINGS =
            new WeeklyDigestBuilder.Settings(true, 7, 8);

    private static String summary(String crashesBlock) {
        JsonObject scorecard = new JsonObject();
        scorecard.addProperty("grade", "critical");
        scorecard.addProperty("grade_word", "Critical");
        JsonObject ops = JsonParser.parseString("{\"crashes\":" + crashesBlock + "}").getAsJsonObject();
        return WeeklyDigestBuilder.build(ops, scorecard, List.of(), null, "auto", SETTINGS, NOW,
                LimitResolver.bookOnly(RulebookService.builtin().current())).get("summary").getAsString();
    }

    @Test
    void anOldUnreviewedCrashIsNamedNextToTheGrade() {
        // The crash is from 26 Oct, outside the 7-day window, and still unreviewed.
        String s = summary("{\"count\":1,\"unreviewed\":1,\"entries\":[{\"file\":\"crash-2026-10-26_10.00.00-server.txt\","
                + "\"mtime\":1793008800}]}");
        assertEquals("1 crash report from 26 Oct still needs a look, so the server grade is Critical."
                + " No new crashes this week.", s);
    }

    @Test
    void severalUnreviewedAndOneNewThisWeek() {
        String s = summary("{\"count\":3,\"unreviewed\":2,\"entries\":[{\"file\":\"crash-a.txt\","
                + "\"mtime\":1795320000,\"primary_mod_id\":\"foo\"}]}");
        assertEquals("2 crash reports from 22 Nov still need a look, so the server grade is Critical."
                + " 1 new crash this week.", s);
    }

    @Test
    void nothingUnreviewedKeepsTheOldLine() {
        assertEquals("No crashes this week. The server grade is Critical.",
                summary("{\"count\":0,\"unreviewed\":0,\"entries\":[]}"));
    }
}
