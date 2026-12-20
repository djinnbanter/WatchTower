package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Beta.4 task 1.3: the Issues badge no longer counts the crash-report pointer; the grade still does. */
class StatusProjectionIssuesBadgeTest {

    private static JsonObject open(String severity, String id) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("severity", severity);
        o.addProperty("status", "open");
        return o;
    }

    @Test
    void badgeLeavesOutCrashes() {
        JsonArray rows = new JsonArray();
        rows.add(open("warning", "a"));
        rows.add(open("critical", "b"));
        Status s = StatusRows.of(rows, 3, false);
        assertEquals(3, s.needsYouCount());
        assertEquals(2, s.issuesBadgeCount());
        assertEquals("critical", s.grade());
        JsonObject json = s.toJson();
        assertEquals(3, json.get("needs_you_count").getAsInt());
        assertEquals(2, json.get("issues_badge_count").getAsInt());
    }

    @Test
    void badgeCountsInfoRowsToo() {
        JsonArray rows = new JsonArray();
        for (int i = 0; i < 5; i++) {
            rows.add(open("info", "n" + i));
        }
        Status s = StatusRows.of(rows, 0, false);
        assertEquals(5, s.openIssueCount());
        assertEquals(5, s.issuesBadgeCount());
    }

    @Test
    void badgeEqualsNeedsYouWhenNoCrashIsWaiting() {
        JsonArray rows = new JsonArray();
        rows.add(open("warning", "a"));
        rows.add(open("info", "n"));
        Status s = StatusRows.of(rows, 0, false);
        assertEquals(1, s.needsYouCount());
        assertEquals(2, s.issuesBadgeCount(), "the badge counts every open row, info too");
    }
}
