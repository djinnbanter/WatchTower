package dev.mcstatus.watchtower.core.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ConfigOwnersTest {

    @AfterEach
    void reset() {
        ConfigOwners.set(null);
    }

    @Test
    void snapshotIsEmptyWhenUnset() {
        ConfigOwners.set(null);
        assertTrue(ConfigOwners.snapshot().isEmpty());
    }

    @Test
    void snapshotIsEmptyWhenTheSupplierThrows() {
        ConfigOwners.set(() -> {
            throw new IllegalStateException("tracker not ready");
        });
        assertTrue(ConfigOwners.snapshot().isEmpty());
    }

    @Test
    void snapshotReadsTheSupplierEachCall() {
        int[] calls = {0};
        ConfigOwners.set(() -> Map.of("config/a.toml", "m" + (++calls[0])));
        assertEquals("m1", ConfigOwners.snapshot().get("config/a.toml"));
        assertEquals("m2", ConfigOwners.snapshot().get("config/a.toml"));
    }

    @Test
    void relativiseTurnsBackslashesIntoSlashes() {
        Path root = Path.of("C:\\srv");
        Path file = root.resolve("config").resolve("create-server.toml");
        assertEquals("config/create-server.toml", ConfigOwners.relativise(root, file).orElseThrow());
    }

    @Test
    void relativiseGivesEmptyOutsideTheRootAndForNull() {
        Path root = Path.of("srv").toAbsolutePath();
        Path outside = root.getParent().resolve("other").resolve("x.toml");
        assertTrue(ConfigOwners.relativise(root, outside).isEmpty());
        assertTrue(ConfigOwners.relativise(root, null).isEmpty());
    }

    @Test
    void relativiseKeepsWorldServerConfigs() {
        Path root = Path.of("srv").toAbsolutePath();
        assertEquals("world/serverconfig/create-server.toml",
                ConfigOwners.relativise(root, root.resolve("world/serverconfig/create-server.toml")).orElseThrow());
    }

    @Test
    void attachOwnersAddsOwnerModIdOnlyWhereKnown() {
        List<JsonObject> rows = new ArrayList<>();
        for (String p : List.of("config/create-server.toml", "config/create-stuff-additions.toml", "config/other.toml")) {
            JsonObject r = new JsonObject();
            r.addProperty("path", p);
            rows.add(r);
        }
        ConfigOwners.set(() -> Map.of("config/create-server.toml", "create", "config/create-stuff-additions.toml", "create_sa"));
        ConfigOwners.attach(rows);
        assertEquals("create", rows.get(0).get("owner_mod_id").getAsString());
        assertEquals("create_sa", rows.get(1).get("owner_mod_id").getAsString());
        assertFalse(rows.get(2).has("owner_mod_id"));
    }
}
