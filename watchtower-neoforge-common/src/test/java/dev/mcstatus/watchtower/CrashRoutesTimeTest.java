package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.http.routes.CrashRoutes;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** The crash route sends a time for every crash and a last_at for every group, even for rows that only have a file mtime. */
class CrashRoutesTimeTest {

    private static JsonArray arr(String json) {
        return JsonParser.parseString(json).getAsJsonArray();
    }

    @Test
    void opsOnlyRowWithMtimeGetsIsoTimeAndGroupLastAt() {
        // 2026-11-15T10:00:00Z = 1794736800
        JsonArray entries = arr("[{\"file\":\"crash-a.txt\",\"mtime\":1794736800,\"failure_kind\":\"mod_load_dependency\"},"
                + "{\"file\":\"crash-b.txt\",\"mtime\":1794650400,\"failure_kind\":\"mod_load_dependency\"}]");
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(new JsonArray(), entries, null, new JsonObject());
        JsonObject group = out.getAsJsonArray("groups").get(0).getAsJsonObject();
        assertEquals("2026-11-15T10:00:00Z", group.get("last_at").getAsString());
        assertEquals("2026-11-14T10:00:00Z", group.get("first_at").getAsString());
        for (var m : group.getAsJsonArray("members")) {
            assertNotNull(m.getAsJsonObject().get("time"));
        }
    }

    @Test
    void summaryRowWithoutTimeTakesTheOpsMtime() {
        JsonArray summaries = arr("[{\"file\":\"crash-a.txt\",\"failure_kind\":\"mod_load_dependency\"}]");
        JsonArray entries = arr("[{\"file\":\"crash-a.txt\",\"mtime\":1794736800}]");
        JsonArray out = CrashRoutes.mergeCrashRows(summaries, entries);
        assertEquals("2026-11-15T10:00:00Z", out.get(0).getAsJsonObject().get("time").getAsString());
    }

    @Test
    void existingTimeIsKept() {
        JsonArray summaries = arr("[{\"file\":\"crash-a.txt\",\"time\":\"2026-11-15T09:59:00Z\",\"mtime\":1794736800}]");
        JsonArray out = CrashRoutes.mergeCrashRows(summaries, new JsonArray());
        assertEquals("2026-11-15T09:59:00Z", out.get(0).getAsJsonObject().get("time").getAsString());
    }

    @Test
    void externalKillRowCarriesATime() {
        JsonObject ops = JsonParser.parseString(
                "{\"external_kill\":{\"subtype\":\"oom\",\"killed_at\":\"2026-11-15T08:00:00Z\"}}").getAsJsonObject();
        JsonArray entries = new JsonArray();
        CrashRoutes.appendExternalKillRows(ops, entries);
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(new JsonArray(), entries, null, new JsonObject());
        JsonObject group = out.getAsJsonArray("groups").get(0).getAsJsonObject();
        assertEquals("2026-11-15T08:00:00Z", group.get("last_at").getAsString());
    }

    @Test
    void groupOfRowsWithNoUsableTimeHasNoLastAtAndStaysValid() {
        JsonArray entries = arr("[{\"file\":\"crash-a.txt\",\"failure_kind\":\"mod_load_dependency\"},"
                + "{\"file\":\"crash-b.txt\",\"mtime\":0,\"failure_kind\":\"mod_load_dependency\"},"
                + "{\"file\":\"crash-c.txt\",\"mtime\":-5,\"failure_kind\":\"mod_load_dependency\"}]");
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(new JsonArray(), entries, null, new JsonObject());
        JsonObject group = out.getAsJsonArray("groups").get(0).getAsJsonObject();
        assertFalse(group.has("last_at"), group.toString());
        assertFalse(group.has("first_at"), group.toString());
        assertEquals(3, group.get("count").getAsInt());
        for (var m : group.getAsJsonArray("members")) {
            assertFalse(m.getAsJsonObject().has("time"));
            assertTrue(m.getAsJsonObject().has("file"));
        }
        assertDoesNotThrow(() -> JsonParser.parseString(out.toString()));
    }

    @Test
    void millisecondMtimeIsReadAsMilliseconds() {
        JsonArray entries = arr("[{\"file\":\"crash-a.txt\",\"mtime\":1794736800000}]");
        JsonArray out = CrashRoutes.mergeCrashRows(new JsonArray(), entries);
        assertEquals("2026-11-15T10:00:00Z", out.get(0).getAsJsonObject().get("time").getAsString());
    }

    @Test
    void externalKillWithAnOffsetKeepsItsInstantAsUtc() {
        JsonObject ops = JsonParser.parseString(
                "{\"external_kill\":{\"subtype\":\"oom\",\"killed_at\":\"2026-11-15T10:00:00+02:00\"}}").getAsJsonObject();
        JsonArray entries = new JsonArray();
        CrashRoutes.appendExternalKillRows(ops, entries);
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(new JsonArray(), entries, null, new JsonObject());
        JsonObject group = out.getAsJsonArray("groups").get(0).getAsJsonObject();
        assertEquals("2026-11-15T08:00:00Z", group.get("last_at").getAsString());
        assertEquals("2026-11-15T08:00:00Z",
                group.getAsJsonArray("members").get(0).getAsJsonObject().get("time").getAsString());
    }
}
