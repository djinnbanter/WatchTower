package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R45 spec 3.5: {@code backups_live.inventory_summary} has one shape, the object
 * {@code {file_count, total_gb}} both Desk readers use, whatever the collector handed in.
 */
class InventorySummaryTest {

    @TempDir
    Path temp;

    private JsonObject write(JsonElement inventory) throws IOException {
        OpsStore store = OpsStores.at(temp.resolve(WatchtowerFiles.OPS_CACHE_FILENAME),
                temp.resolve(WatchtowerFiles.STATE_FILENAME));
        JsonObject cache = OpsCacheWriter.applyBackupsLive(store, null, inventory);
        return cache.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE);
    }

    private static void assertOneShape(JsonObject block, int files, double totalGb) {
        assertTrue(block.has("inventory_summary"), "inventory_summary missing");
        assertTrue(block.get("inventory_summary").isJsonObject(), "inventory_summary is not an object");
        JsonObject s = block.getAsJsonObject("inventory_summary");
        assertEquals(Set.of("file_count", "total_gb"), s.keySet());
        assertEquals(files, s.get("file_count").getAsInt());
        assertEquals(totalGb, s.get("total_gb").getAsDouble(), 0.0001);
    }

    @Test
    void oneShape() throws IOException {
        JsonArray list = new JsonArray();
        JsonObject a = new JsonObject();
        a.addProperty("file", "world-a.zip");
        a.addProperty("size_gb", 1.25);
        list.add(a);
        assertOneShape(write(list), 1, 1.3);

        JsonObject summary = new JsonObject();
        summary.addProperty("file_count", 2);
        summary.addProperty("total_gb", 3.8);
        summary.addProperty("note", "extra keys do not leak");
        assertOneShape(write(summary), 2, 3.8);

        assertFalse(write(new JsonPrimitive("not a summary")).has("inventory_summary"),
                "a value that is neither a list nor a summary object writes no summary");
    }

    /** The 15-file cap is said out loud next to the list, and only when it cut something. */
    @Test
    void truncationFlagRidesBesideTheInventory() throws IOException {
        JsonArray list = new JsonArray();
        JsonObject a = new JsonObject();
        a.addProperty("file", "world-a.zip");
        a.addProperty("size_gb", 1.0);
        list.add(a);
        JsonObject cut = new JsonObject();
        cut.addProperty("status", "success");
        cut.addProperty("inventory_truncated", true);
        OpsStore store = OpsStores.at(temp.resolve(WatchtowerFiles.OPS_CACHE_FILENAME),
                temp.resolve(WatchtowerFiles.STATE_FILENAME));
        JsonObject block = OpsCacheWriter.applyBackupsLive(store, cut, list).getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE);
        assertTrue(block.get("inventory_truncated").getAsBoolean());
        assertFalse(block.getAsJsonObject("last_backup").has("inventory_truncated"), "the flag is not copied onto last_backup");

        JsonObject whole = new JsonObject();
        whole.addProperty("status", "success");
        JsonObject block2 = OpsCacheWriter.applyBackupsLive(store, whole, list).getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE);
        assertFalse(block2.has("inventory_truncated"), "a whole list sends no flag");
    }
}
