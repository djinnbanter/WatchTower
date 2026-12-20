package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ExternalKillPanelKillTest {

    private static OpsStore storeWith(String time, String detail) throws Exception {
        OpsStore store = new InMemoryOpsStore();
        JsonObject ev = new JsonObject();
        ev.addProperty("type", "panel_command");
        ev.addProperty("detail", detail);
        if (time != null) {
            ev.addProperty("time", time);
        }
        JsonArray events = new JsonArray();
        events.add(ev);
        JsonObject activity = new JsonObject();
        activity.add(OpsCacheSchema.ACTIVITY_EVENTS, events);
        store.save(s -> s.document().add(OpsCacheSchema.ACTIVITY, activity));
        return store;
    }

    private static int panelKills(String detail) throws Exception {
        return ExternalKillPostmortemScheduler.extractPanelKillEvents(storeWith(null, detail)).size();
    }

    /** CraftyCollector writes the audit stamp with the space swapped for T: comma fraction, no zone. */
    @Test
    void craftyActivityTimeBecomesAUtcInstantTheDetectorReads() throws Exception {
        JsonArray kills = ExternalKillPostmortemScheduler.extractPanelKillEvents(
                storeWith("2026-11-16T10:41:03,552", "User ran kill_server"));
        assertEquals(1, kills.size());
        String time = kills.get(0).getAsJsonObject().get("time").getAsString();
        assertEquals(Instant.parse("2026-11-16T10:41:03.552Z"), Instant.parse(time));
    }

    @Test
    void isoActivityTimeIsKept() throws Exception {
        JsonArray kills = ExternalKillPostmortemScheduler.extractPanelKillEvents(
                storeWith("2026-11-16T10:41:03Z", "User ran kill_server"));
        assertEquals(Instant.parse("2026-11-16T10:41:03Z"),
                Instant.parse(kills.get(0).getAsJsonObject().get("time").getAsString()));
    }

    @Test
    void unreadableActivityTimeBecomesUntimed() throws Exception {
        JsonArray kills = ExternalKillPostmortemScheduler.extractPanelKillEvents(
                storeWith("not-a-time", "User ran kill_server"));
        assertEquals(1, kills.size());
        assertFalse(kills.get(0).getAsJsonObject().has("time"));
    }

    @Test
    void skillpackIsNotAPanelKill() throws Exception {
        assertEquals(0, panelKills("User ran start_server skillpack"));
    }

    @Test
    void killServerIsAPanelKill() throws Exception {
        assertEquals(1, panelKills("User ran kill_server"));
    }

    @Test
    void stopServerIsNotAPanelKill() throws Exception {
        assertEquals(0, panelKills("User ran stop_server"));
    }
}
