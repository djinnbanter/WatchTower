package dev.mcstatus.watchtower.http;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;

/**
 * Response strings that sit under the server directory are sent server-relative.
 * The stored document is left unchanged.
 */
public final class ResponsePaths {
    private static final ThreadLocal<Path> ROOT = new ThreadLocal<>();

    private ResponsePaths() {
    }

    public static void bind(Path serverDirectory) {
        if (serverDirectory == null) {
            ROOT.remove();
            return;
        }
        ROOT.set(serverDirectory.toAbsolutePath().normalize());
    }

    public static void clear() {
        ROOT.remove();
    }

    public static JsonObject forResponse(JsonObject json) {
        Path root = ROOT.get();
        if (root == null || json == null) {
            return json;
        }
        JsonObject copy = json.deepCopy();
        rewrite(copy, root);
        return copy;
    }

    private static void rewrite(JsonElement element, Path root) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                rewrite(child, root);
            }
            return;
        }
        if (!element.isJsonObject()) {
            return;
        }
        JsonObject object = element.getAsJsonObject();
        for (String key : new ArrayList<>(object.keySet())) {
            JsonElement value = object.get(key);
            if (value == null || value.isJsonNull()) {
                continue;
            }
            if ("breadcrumbs".equals(key) && value.isJsonArray()) {
                // Crumbs stay absolute. Rewritten to server-relative they turn the server folder into ".", which has no
                // name to show, and a crumb the browser sends back must be a path the folder list accepts.
                continue;
            }
            if (isPathField(key) && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
                object.addProperty(key, display(root, value.getAsString()));
                continue;
            }
            rewrite(value, root);
        }
    }

    private static boolean isPathField(String key) {
        return "path".equals(key)
                || "dest".equals(key)
                || "facts_path".equals(key)
                || "brief_path".equals(key)
                || "zip_path".equals(key)
                || "backup_external_marker".equals(key)
                || "marker_path".equals(key);
    }

    static String display(Path root, String value) {
        if (value == null || value.isBlank()) {
            return value;
        }
        try {
            Path path = Path.of(value);
            if (!path.isAbsolute()) {
                return value;
            }
            Path normal = path.toAbsolutePath().normalize();
            if (!normal.startsWith(root)) {
                return value;
            }
            String relative = root.relativize(normal).toString().replace('\\', '/');
            return relative.isEmpty() ? "." : relative;
        } catch (InvalidPathException e) {
            return value;
        }
    }
}
