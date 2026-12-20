package dev.mcstatus.watchtower.core.backup.source;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.Json;

/**
 * What one check found. {@code state} is {@code ok} (a backup newer than the fresh window), {@code stale} (backups
 * exist, the newest is old), {@code empty} (none) or {@code error} (the check did not finish; see {@code errorCode}).
 * The error is a code, never a sentence and never holds a key or a bucket name: the words come from the rulebook
 * text when a screen needs them. {@code truncated} is true when the check stopped before the end of the list, so the
 * count and the newest time cover only part of it.
 */
public record SourceResult(String id, String label, String state, int count, String newestAt, Long newestSizeBytes,
        String checkedAt, String errorCode, boolean truncated) {

    /** A result that read the whole list. */
    public SourceResult(String id, String label, String state, int count, String newestAt, Long newestSizeBytes,
            String checkedAt, String errorCode) {
        this(id, label, state, count, newestAt, newestSizeBytes, checkedAt, errorCode, false);
    }

    public static final String OK = "ok";
    public static final String STALE = "stale";
    public static final String EMPTY = "empty";
    public static final String ERROR = "error";

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("label", label);
        o.addProperty("state", state);
        o.addProperty("count", count);
        if (newestAt != null) {
            o.addProperty("newest_at", newestAt);
        }
        if (newestSizeBytes != null) {
            o.addProperty("newest_size_bytes", newestSizeBytes);
        }
        o.addProperty("checked_at", checkedAt);
        if (errorCode != null) {
            o.addProperty("error_code", errorCode);
        }
        if (truncated) {
            o.addProperty("truncated", true);
        }
        return o;
    }

    public static SourceResult fromJson(JsonObject o) {
        return new SourceResult(Json.str(o, "id", null), Json.str(o, "label", null), Json.str(o, "state", null),
                o.has("count") && o.get("count").isJsonPrimitive() ? o.get("count").getAsInt() : 0,
                Json.str(o, "newest_at", null),
                o.has("newest_size_bytes") && o.get("newest_size_bytes").isJsonPrimitive()
                        ? o.get("newest_size_bytes").getAsLong() : null,
                Json.str(o, "checked_at", null), Json.str(o, "error_code", null),
                o.has("truncated") && o.get("truncated").isJsonPrimitive() && o.get("truncated").getAsBoolean());
    }

}
