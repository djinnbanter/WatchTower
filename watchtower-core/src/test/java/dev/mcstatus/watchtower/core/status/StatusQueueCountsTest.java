package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** D2a: the status counts follow the queue the Desk renders, boot, lag peek and crash rows included. */
class StatusQueueCountsTest {

    private static JsonArray list() {
        return JsonParser.parseString("["
                + "{\"key\":\"crash:unreviewed\",\"severity\":\"critical\",\"in_queue\":true},"
                + "{\"key\":\"BOOT_ERR:a:load:0\",\"severity\":\"warning\",\"in_queue\":true},"
                + "{\"key\":\"lag:a1\",\"severity\":\"warning\",\"in_queue\":true},"
                + "{\"key\":\"BOOT_WARN:x\",\"severity\":\"info\",\"in_queue\":true},"
                + "{\"key\":\"issue:old\",\"severity\":\"warning\",\"in_queue\":false}]").getAsJsonArray();
    }

    @Test
    void countsFollowTheQueue() {
        JsonObject status = new JsonObject();
        status.addProperty("open_issue_count", 0);
        status.addProperty("needs_you_count", 1);
        status.addProperty("issues_badge_count", 0);
        JsonObject out = StatusQueueCounts.overlay(status, list());
        assertEquals(3, out.get("needs_you_count").getAsInt(), "crash card, boot error and lag peek");
        assertEquals(3, out.get("issues_badge_count").getAsInt(), "the queue minus the crash card");
        assertEquals(3, out.get("open_issue_count").getAsInt());
        assertEquals(0, status.get("open_issue_count").getAsInt(), "the stored block is not changed");
    }

    @Test
    void aReviewedPeekRowLeavesTheCount() {
        JsonObject out = StatusQueueCounts.overlay(new JsonObject(), list(), java.util.Set.of("lag:a1"));
        assertEquals(2, out.get("needs_you_count").getAsInt());
        assertEquals(2, out.get("issues_badge_count").getAsInt());
    }

    @Test
    void noListLeavesStatusAlone() {
        JsonObject status = new JsonObject();
        status.addProperty("needs_you_count", 4);
        assertEquals(4, StatusQueueCounts.overlay(status, null).get("needs_you_count").getAsInt());
    }
}
