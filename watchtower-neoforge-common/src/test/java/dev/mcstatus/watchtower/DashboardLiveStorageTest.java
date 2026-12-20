package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
import dev.mcstatus.watchtower.http.routes.OverviewRoutes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DashboardLiveStorageTest {

    @org.junit.jupiter.api.io.TempDir
    java.nio.file.Path dir;

    private FakeServerContext ctx() {
        return new FakeServerContext(dir);
    }

    @AfterEach
    void tearDown() {
        ctx().storage().close();
        WatchtowerStorage.close();
        WatchtowerStorage.forgetBindingsForTest();
        WatchtowerStorage.resetHealthForTest();
    }

    @Test
    void storageKeyAbsentWhenHealthy() {
        JsonObject body = new JsonObject();
        OverviewRoutes.addStorageHealth(body, ctx());
        assertFalse(body.has("storage"));
    }

    @Test
    void storageKeyPresentWhileDegraded() {
        ctx().storage().health().enter(StorageHealth.Cause.STOPPED_SAVING, "secret detail text", Instant.now());
        JsonObject body = new JsonObject();
        OverviewRoutes.addStorageHealth(body, ctx());
        assertTrue(body.has("storage"));
        JsonObject storage = body.getAsJsonObject("storage");
        assertEquals("degraded", storage.get("state").getAsString());
        assertEquals("stopped", storage.get("cause").getAsString());
        Instant since = Instant.parse(storage.get("since").getAsString());
        assertTrue(since.isBefore(Instant.now().plusSeconds(5)));
        assertFalse(storage.has("detail"));
        assertFalse(body.toString().contains("secret detail text"));
    }

    @Test
    void healthyKeepsTheDiskUsageStorageObjectUntouched() {
        JsonObject body = new JsonObject();
        JsonObject disk = new JsonObject();
        disk.addProperty("world_bytes", 3969128L);
        body.add("storage", disk);
        OverviewRoutes.addStorageHealth(body, ctx());
        JsonObject storage = body.getAsJsonObject("storage");
        assertEquals(3969128L, storage.get("world_bytes").getAsLong());
        assertFalse(storage.has("state"));
    }

    @Test
    void degradedAddsHealthBesideTheDiskUsageFields() {
        ctx().storage().health().enter(StorageHealth.Cause.DAMAGED, "x", Instant.now());
        JsonObject body = new JsonObject();
        JsonObject disk = new JsonObject();
        disk.addProperty("world_bytes", 3969128L);
        body.add("storage", disk);
        OverviewRoutes.addStorageHealth(body, ctx());
        JsonObject storage = body.getAsJsonObject("storage");
        assertEquals(3969128L, storage.get("world_bytes").getAsLong());
        assertEquals("degraded", storage.get("state").getAsString());
        assertEquals("damaged", storage.get("cause").getAsString());
    }

    @Test
    void damagedCauseMapsToDamaged() {
        ctx().storage().health().enter(StorageHealth.Cause.DAMAGED, "x", Instant.now());
        JsonObject body = new JsonObject();
        OverviewRoutes.addStorageHealth(body, ctx());
        assertEquals("damaged", body.getAsJsonObject("storage").get("cause").getAsString());
    }
}
