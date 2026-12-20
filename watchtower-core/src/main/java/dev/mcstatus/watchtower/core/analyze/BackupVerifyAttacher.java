package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Merge / preserve backup {@code verify} objects on inventory rows by absolute path (1.1.20).
 */
public final class BackupVerifyAttacher {

    private BackupVerifyAttacher() {
    }

    /** Attach verify results onto matching inventory items (mutates array in place). */
    public static void attach(JsonArray inventory, Map<String, JsonObject> verifyByPath) {
        if (inventory == null || verifyByPath == null || verifyByPath.isEmpty()) {
            return;
        }
        for (JsonElement el : inventory) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject item = el.getAsJsonObject();
            String path = pathKey(item);
            if (path.isEmpty()) {
                continue;
            }
            JsonObject verify = verifyByPath.get(path);
            if (verify != null) {
                item.add("verify", verify.deepCopy());
            }
        }
    }

    /**
     * Copy {@code verify} from previous {@code backups_live} inventory onto a fresh inventory
     * when paths match and the fresh row has no verify yet.
     */
    public static JsonArray mergePreserving(JsonArray fresh, JsonObject previousBackupsLive) {
        if (fresh == null) {
            return new JsonArray();
        }
        JsonArray out = fresh.deepCopy();
        Map<String, JsonObject> prior = indexVerifyByPath(previousBackupsLive);
        Map<String, JsonObject> counts = indexCountsByPath(previousBackupsLive);
        Map<String, JsonObject> rows = indexRowsByPath(previousBackupsLive);
        if (prior.isEmpty() && counts.isEmpty()) {
            return out;
        }
        for (JsonElement el : out) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject item = el.getAsJsonObject();
            String path = pathKey(item);
            // Only the same backup keeps its old count and verify. A backup rewritten under the same name has a
            // new time or size, so it is counted and verified again.
            if (!sameBackup(rows.get(path), item)) {
                continue;
            }
            JsonObject c = counts.get(path);
            if (c != null && !item.has(COUNT_FILES)) {
                item.add(COUNT_FILES, c.get(COUNT_FILES));
                item.add(COUNT_SIZE, c.get(COUNT_SIZE));
            }
            if (item.has("verify") && item.get("verify").isJsonObject()) {
                continue;
            }
            JsonObject v = prior.get(path);
            if (v != null) {
                item.add("verify", v.deepCopy());
            }
        }
        return out;
    }

    /** Row fields the first-sight count writes (R29). A rescan keeps them so a backup is counted once. */
    public static final String COUNT_FILES = "file_count";
    public static final String COUNT_SIZE = "size_bytes";

    private static final String[] IDENTITY_FIELDS = {"time", "size_gb", "mtime", "bytes"};

    private static Map<String, JsonObject> indexRowsByPath(JsonObject backupsLive) {
        Map<String, JsonObject> map = new LinkedHashMap<>();
        if (backupsLive == null || !backupsLive.has("inventory") || !backupsLive.get("inventory").isJsonArray()) {
            return map;
        }
        for (JsonElement el : backupsLive.getAsJsonArray("inventory")) {
            if (el.isJsonObject()) {
                String path = pathKey(el.getAsJsonObject());
                if (!path.isEmpty()) {
                    map.put(path, el.getAsJsonObject());
                }
            }
        }
        return map;
    }

    /** Same path is not enough: time, size, mtime and bytes must not differ where both rows have them. */
    private static boolean sameBackup(JsonObject before, JsonObject now) {
        if (before == null) {
            return false;
        }
        for (String f : IDENTITY_FIELDS) {
            JsonElement a = before.has(f) ? before.get(f) : null;
            JsonElement b = now.has(f) ? now.get(f) : null;
            // A field only one side has says nothing either way; two different values mean a different backup.
            if (a != null && b != null && !a.equals(b)) {
                return false;
            }
        }
        return true;
    }

    static Map<String, JsonObject> indexCountsByPath(JsonObject backupsLive) {
        Map<String, JsonObject> map = new LinkedHashMap<>();
        if (backupsLive == null || !backupsLive.has("inventory") || !backupsLive.get("inventory").isJsonArray()) {
            return map;
        }
        for (JsonElement el : backupsLive.getAsJsonArray("inventory")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject item = el.getAsJsonObject();
            String path = pathKey(item);
            if (!path.isEmpty() && item.has(COUNT_FILES) && item.has(COUNT_SIZE)) {
                map.put(path, item);
            }
        }
        return map;
    }

    public static Map<String, JsonObject> indexVerifyByPath(JsonObject backupsLive) {
        Map<String, JsonObject> map = new LinkedHashMap<>();
        if (backupsLive == null || !backupsLive.has("inventory") || !backupsLive.get("inventory").isJsonArray()) {
            return map;
        }
        for (JsonElement el : backupsLive.getAsJsonArray("inventory")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject item = el.getAsJsonObject();
            String path = pathKey(item);
            if (path.isEmpty()) {
                continue;
            }
            if (item.has("verify") && item.get("verify").isJsonObject()) {
                map.put(path, item.getAsJsonObject("verify").deepCopy());
            }
        }
        return map;
    }

    public static String pathKey(JsonObject item) {
        if (item == null) {
            return "";
        }
        if (item.has("path") && item.get("path").isJsonPrimitive()) {
            return normalizePath(item.get("path").getAsString());
        }
        if (item.has("file") && item.get("file").isJsonPrimitive()) {
            return normalizePath(item.get("file").getAsString());
        }
        return "";
    }

    public static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return "";
        }
        return path.trim().replace('\\', '/');
    }
}
