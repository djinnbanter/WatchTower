package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogsRoutesNoticeTest {

    @Test
    void logsTruncatedSendsNotice() {
        JsonObject body = LogsRoutes.contentBody("latest.log", "x", true, 3_145_728L, 2000);
        assertTrue(body.has("notice"), "a cut tail carries a notice");
        String notice = body.get("notice").getAsString();
        assertTrue(notice.contains("2000"), "the notice names the line count: " + notice);
        assertTrue(notice.contains("3.0 MB"), "the notice names the file size: " + notice);
    }

    @Test
    void wholeTailSendsNoNotice() {
        JsonObject body = LogsRoutes.contentBody("latest.log", "x", false, 900L, 12);
        assertFalse(body.has("notice"));
    }
}
