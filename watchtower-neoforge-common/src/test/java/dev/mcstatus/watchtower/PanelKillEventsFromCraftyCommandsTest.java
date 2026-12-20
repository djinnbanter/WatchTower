package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.ExternalKillDetector;
import dev.mcstatus.watchtower.core.collect.host.KernelOomProbe;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R53 T4c part B (D-101): the scheduler reads {@code optional.crafty_commands} with {@code cmd}. */
class PanelKillEventsFromCraftyCommandsTest {

    private static final Path FIX = Path.of("..", "samples", "collect", "crafty-commands-fold", "ops-cache.json");

    @TempDir
    Path temp;

    private static JsonObject fixture() throws Exception {
        return JsonParser.parseString(Files.readString(FIX)).getAsJsonObject();
    }

    private static OpsStore storeWith(JsonObject doc) throws Exception {
        OpsStore store = new InMemoryOpsStore();
        store.save(s -> {
            for (String k : doc.keySet()) {
                s.document().add(k, doc.get(k));
            }
        });
        return store;
    }

    @Test
    void craftyCommandsReadFromOptionalWithCmd() throws Exception {
        JsonArray kills = ExternalKillPostmortemScheduler.extractPanelKillEvents(storeWith(fixture()));
        assertEquals(1, kills.size(), "the kill_server row is found, the start_server row is not");
        assertTrue(kills.get(0).getAsJsonObject().get("detail").getAsString().contains("kill_server"));
        assertEquals("2026-11-16T10:41:03.552Z", kills.get(0).getAsJsonObject().get("time").getAsString(),
                "Crafty audit time is UTC; the verdict window needs an ISO instant");
    }

    @Test
    void oldTopLevelShapeIsNotRead() throws Exception {
        // The shape nobody writes: top-level crafty_commands with message. It must not count.
        JsonObject doc = JsonParser.parseString(
                "{\"crafty_commands\":[{\"message\":\"User ran kill_server\"}]}").getAsJsonObject();
        assertEquals(0, ExternalKillPostmortemScheduler.extractPanelKillEvents(storeWith(doc)).size());
    }

    @Test
    void craftyCommandKillChangesVerdict() throws Exception {
        JsonArray kills = ExternalKillPostmortemScheduler.extractPanelKillEvents(storeWith(fixture()));
        JsonObject session = new JsonObject();
        session.addProperty("boot_at", "2026-11-16T09:00:00Z");
        session.addProperty("last_alive_at", "2026-11-16T10:41:00Z");
        String now = "2026-11-16T10:50:00Z";
        JsonObject withKill = ExternalKillDetector.detect(session, temp, KernelOomProbe.Result.empty(), -1, kills, now);
        JsonObject without = ExternalKillDetector.detect(session, temp, KernelOomProbe.Result.empty(), -1,
                new JsonArray(), now);
        assertEquals("high", withKill.get("confidence").getAsString());
        assertEquals("low", without.get("confidence").getAsString());
    }
}
