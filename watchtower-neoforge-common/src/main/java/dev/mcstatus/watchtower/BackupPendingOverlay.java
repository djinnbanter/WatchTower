package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.BackupVerifier;
import dev.mcstatus.watchtower.core.analyze.BackupVerifyAttacher;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Shows "being checked" on backup rows at read time. The scheduler's queue and active set are the only truth; the
 * answer is a copy, and the stored document is never changed or written back.
 */
public final class BackupPendingOverlay {

    private BackupPendingOverlay() {
    }

    /** The ops-cache document with {@code pending} on every inventory row whose path is in {@code paths}. */
    public static JsonObject onDocument(JsonObject doc, Set<String> paths) {
        return onDocument(doc, plain(paths));
    }

    private static Map<String, JsonObject> plain(Set<String> paths) {
        Map<String, JsonObject> out = new LinkedHashMap<>();
        if (paths != null) {
            for (String p : paths) {
                out.put(p, new JsonObject());
            }
        }
        return out;
    }

    /**
     * As above, each path with what its check is doing ({@code step}, {@code by}, {@code files_seen}), copied onto
     * the pending row. Memory only: nothing here is stored.
     */
    public static JsonObject onDocument(JsonObject doc, Map<String, JsonObject> paths) {
        if (doc == null || paths == null || paths.isEmpty() || !doc.has(OpsCacheSchema.BACKUPS_LIVE)
                || !doc.get(OpsCacheSchema.BACKUPS_LIVE).isJsonObject()) {
            return doc;
        }
        JsonObject live = doc.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE);
        if (!live.has("inventory") || !live.get("inventory").isJsonArray()) {
            return doc;
        }
        JsonObject out = doc.deepCopy();
        out.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE).add(
                "inventory", onInventory(live.getAsJsonArray("inventory"), paths));
        return out;
    }

    /** A copy of the inventory rows with {@code pending} on the ones in {@code paths}; null stays null. */
    public static JsonElement onInventory(JsonElement inventory, Set<String> paths) {
        return onInventory(inventory, plain(paths));
    }

    /** As above, with each path's step detail. */
    public static JsonElement onInventory(JsonElement inventory, Map<String, JsonObject> paths) {
        if (inventory == null || !inventory.isJsonArray() || paths == null || paths.isEmpty()) {
            return inventory;
        }
        JsonArray out = new JsonArray();
        for (JsonElement el : inventory.getAsJsonArray()) {
            JsonObject detail = el.isJsonObject() ? pendingDetail(el.getAsJsonObject(), paths) : null;
            if (detail != null) {
                JsonObject row = el.getAsJsonObject().deepCopy();
                row.add("verify", pending(detail));
                out.add(row);
            } else {
                out.add(el);
            }
        }
        return out;
    }

    private static JsonObject pendingDetail(JsonObject row, Map<String, JsonObject> paths) {
        if (!row.has("path") || !row.get("path").isJsonPrimitive()) {
            return null;
        }
        // The scheduler keys paths with the same separator rule the store writer uses.
        String key = BackupVerifyAttacher.normalizePath(row.get("path").getAsString());
        for (Map.Entry<String, JsonObject> p : paths.entrySet()) {
            if (key.equals(BackupVerifyAttacher.normalizePath(p.getKey()))) {
                return p.getValue() == null ? new JsonObject() : p.getValue();
            }
        }
        return null;
    }

    private static JsonObject pending(JsonObject detail) {
        JsonObject v = new JsonObject();
        v.addProperty("status", BackupVerifier.STATUS_PENDING);
        v.addProperty("mode", "light");
        v.add("findings", new JsonArray());
        for (String k : new String[] {"step", "by", "files_seen"}) {
            if (detail.has(k) && !detail.get(k).isJsonNull()) {
                v.add(k, detail.get(k));
            }
        }
        return v;
    }
}
