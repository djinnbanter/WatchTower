package dev.mcstatus.watchtower.core.config;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Which mod owns which config file. The loader module registers a supplier at startup; this class holds no loader
 * types. Keys are paths relative to the server root with forward slashes, values are mod ids.
 */
public final class ConfigOwners {

    private static volatile Supplier<Map<String, String>> supplier;

    private ConfigOwners() {
    }

    public static void set(Supplier<Map<String, String>> s) {
        supplier = s;
    }

    /** Empty when nothing is registered or the supplier throws. Read fresh on every call. */
    public static Map<String, String> snapshot() {
        Supplier<Map<String, String>> s = supplier;
        if (s == null) {
            return Collections.emptyMap();
        }
        try {
            Map<String, String> m = s.get();
            return m == null ? Collections.emptyMap() : m;
        } catch (RuntimeException | LinkageError e) {
            return Collections.emptyMap();
        }
    }

    /** Path of {@code file} under {@code serverRoot} with forward slashes; empty when null or outside the root. */
    public static Optional<String> relativise(Path serverRoot, Path file) {
        if (serverRoot == null || file == null) {
            return Optional.empty();
        }
        try {
            Path root = serverRoot.toAbsolutePath().normalize();
            Path f = file.toAbsolutePath().normalize();
            if (!f.startsWith(root) || f.equals(root)) {
                return Optional.empty();
            }
            return Optional.of(root.relativize(f).toString().replace('\\', '/'));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** Adds {@code owner_mod_id} to each row whose {@code path} has a known owner. */
    public static void attach(List<JsonObject> rows) {
        Map<String, String> owners = snapshot();
        if (owners.isEmpty()) {
            return;
        }
        for (JsonObject row : rows) {
            if (row.has("path") && !row.get("path").isJsonNull()) {
                String owner = owners.get(row.get("path").getAsString());
                if (owner != null && !owner.isBlank()) {
                    row.addProperty("owner_mod_id", owner);
                }
            }
        }
    }
}
