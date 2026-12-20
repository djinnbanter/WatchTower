package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class AckRecordsTest {

    @TempDir
    Path temp;

    @Test
    void writesSnakeCase() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        Instant when = Instant.parse("2026-06-16T21:00:00Z");
        CrashReviewState.acknowledgeCrash(
                statePath, "crash-a.txt", when, "dashboard", null, null);
        IssueAckState.acknowledgeIssue(statePath, "issue:DISK_HIGH", when, "dashboard");
        CrashReviewState.recordAcknowledgedGroup(statePath, "fp-1", when, "dashboard", 2);

        JsonObject crash = StateManager.getAcknowledgedCrashes(statePath).getAsJsonObject("crash-a.txt");
        JsonObject issue = StateManager.getAcknowledgedIssues(statePath).getAsJsonObject("issue:DISK_HIGH");
        JsonObject group = StateStores.at(statePath).read().getAsJsonObject("acknowledged_groups").getAsJsonObject("fp-1");
        assertEquals(AckRecords.WRITTEN, "acked_at");
        // Both spellings are written so a jar from before the rename still sees the review after a rollback.
        assertEquals(crash.get("acked_at").getAsString(), crash.get("ackedAt").getAsString());
        assertEquals(issue.get("acked_at").getAsString(), issue.get("ackedAt").getAsString());
        assertEquals(group.get("acked_at").getAsString(), group.get("ackedAt").getAsString());
        assertEquals(AckRecords.readTime(crash), crash.get("acked_at").getAsString());
        assertEquals(AckRecords.readTime(issue), issue.get("acked_at").getAsString());
        assertEquals(AckRecords.readTime(group), group.get("acked_at").getAsString());
    }

    @Test
    void readsBothCasings() {
        JsonObject snake = new JsonObject();
        snake.addProperty("acked_at", "2026-01-02T00:00:00+00:00");
        JsonObject camel = new JsonObject();
        camel.addProperty("ackedAt", "2026-01-03T00:00:00+00:00");
        JsonObject both = new JsonObject();
        both.addProperty("acked_at", "2026-01-04T00:00:00+00:00");
        both.addProperty("ackedAt", "2026-01-05T00:00:00+00:00");

        assertEquals("2026-01-02T00:00:00+00:00", AckRecords.readTime(snake));
        assertEquals("2026-01-03T00:00:00+00:00", AckRecords.readTime(camel));
        assertEquals("2026-01-04T00:00:00+00:00", AckRecords.readTime(both));
        assertNull(AckRecords.readTime(new JsonObject()));
    }
}
