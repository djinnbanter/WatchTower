package dev.mcstatus.watchtower.core.fs;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class StorageBrowseServiceTest {

    @Test
    void browsesNestedFoldersAtArbitraryDepthWithTotalsAndBreadcrumbs(@TempDir Path dir) throws Exception {
        Path deep = dir.resolve("world/dimensions/twilightforest/region");
        Files.createDirectories(deep);
        Files.write(deep.resolve("r.0.0.mca"), new byte[4096]);
        Files.write(deep.resolve("r.0.1.mca"), new byte[2048]);
        Files.write(dir.resolve("server.properties"), new byte[128]);

        JsonObject root = StorageBrowseService.browse(dir, "");
        assertEquals("", root.get("path").getAsString());
        assertEquals(4096 + 2048 + 128, root.get("total_bytes").getAsLong());
        JsonArray rootEntries = root.getAsJsonArray("entries");
        assertEquals("world", rootEntries.get(0).getAsJsonObject().get("name").getAsString());
        assertTrue(rootEntries.get(0).getAsJsonObject().get("has_children").getAsBoolean());

        JsonObject l3 = StorageBrowseService.browse(dir, "world/dimensions/twilightforest");
        assertEquals("world/dimensions/twilightforest", l3.get("path").getAsString());
        JsonArray crumbs = l3.getAsJsonArray("breadcrumbs");
        assertEquals(4, crumbs.size());
        assertEquals("Server folder", crumbs.get(0).getAsJsonObject().get("label").getAsString());
        assertEquals("twilightforest", crumbs.get(3).getAsJsonObject().get("label").getAsString());

        JsonObject l4 = StorageBrowseService.browse(dir, "world/dimensions/twilightforest/region");
        JsonArray regionEntries = l4.getAsJsonArray("entries");
        assertEquals(2, regionEntries.size());
        assertEquals("r.0.0.mca", regionEntries.get(0).getAsJsonObject().get("name").getAsString());
        assertEquals("file", regionEntries.get(0).getAsJsonObject().get("kind").getAsString());
        assertEquals(4096, regionEntries.get(0).getAsJsonObject().get("bytes").getAsLong());
    }

    @Test
    void rejectsPathTraversalOutsideServerRoot(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("world"));
        assertThrows(IllegalArgumentException.class, () -> StorageBrowseService.browse(dir, "../outside"));
    }
}
