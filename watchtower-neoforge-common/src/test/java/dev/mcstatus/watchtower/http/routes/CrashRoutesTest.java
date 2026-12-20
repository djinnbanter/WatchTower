package dev.mcstatus.watchtower.http.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CrashRoutesTest {

    @TempDir
    Path temp;

    @Test
    void acksBodyServesTheReviewedGroupsWithWhoAndWhen() throws Exception {
        Path state = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        StateManager.acknowledgeCrash(state, "crash-a.txt", Instant.parse("2026-10-30T07:50:00Z"), "wtadmin", null, null);
        StateManager.recordAcknowledgedGroup(state, "fp-create-npe", Instant.parse("2026-10-30T07:51:00Z"), "wtadmin", 3);

        JsonObject body = CrashRoutes.acksBody(state);
        assertTrue(body.getAsJsonObject("acknowledged_crashes").has("crash-a.txt"));
        JsonObject group = body.getAsJsonObject("acknowledged_groups").getAsJsonObject("fp-create-npe");
        assertEquals("wtadmin", group.get("by").getAsString());
        assertTrue(group.has("acked_at"));
        assertEquals(3, group.get("member_count").getAsInt());
    }

    @Test
    void acksBodyHasAnEmptyGroupsObjectWhenNothingWasReviewed() throws Exception {
        JsonObject body = CrashRoutes.acksBody(temp.resolve(WatchtowerFiles.STATE_FILENAME));
        assertTrue(body.has("acknowledged_groups"));
        assertFalse(body.getAsJsonObject("acknowledged_groups").entrySet().iterator().hasNext());
    }
}
