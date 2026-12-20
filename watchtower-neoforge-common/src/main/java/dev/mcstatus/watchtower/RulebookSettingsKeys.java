package dev.mcstatus.watchtower;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.update.RulebookUpdate;

import java.util.Map;

/**
 * The two rulebook keys in {@code POST /api/settings}: {@code rulebookUpdates} (boolean) and
 * {@code rulebookSource} ({@code official} or {@code builtin}). {@code handleSettings} calls this for the
 * text edit, the "did we write" check and the {@code GET} field, so tests need no running server.
 */
public final class RulebookSettingsKeys {

    private RulebookSettingsKeys() {
    }

    /** {@code on} or {@code off} when the body carries a real boolean; otherwise null. */
    private static String updatesValue(JsonObject json) {
        JsonElement e = json.get("rulebookUpdates");
        if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean()) {
            return e.getAsBoolean() ? "on" : "off";
        }
        return null;
    }

    /** {@code official} or {@code builtin}; anything else (including a non-string) is ignored. */
    private static String sourceValue(JsonObject json) {
        JsonElement e = json.get("rulebookSource");
        if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
            String v = e.getAsString().trim().toLowerCase(java.util.Locale.ROOT);
            if (v.equals("official") || v.equals("builtin")) {
                return v;
            }
        }
        return null;
    }

    /** True when the body holds at least one valid rulebook key. */
    public static boolean writes(JsonObject json) {
        return updatesValue(json) != null || sourceValue(json) != null;
    }

    /** The conf text with the valid rulebook keys written, one key at a time. Other lines are untouched. */
    public static String apply(String text, JsonObject json) {
        String out = text;
        String updates = updatesValue(json);
        if (updates != null) {
            out = WatchtowerConfWriter.upsertLine(out, RulebookUpdate.UPDATES_KEY, updates);
        }
        String source = sourceValue(json);
        if (source != null) {
            out = WatchtowerConfWriter.upsertLine(out, RulebookUpdate.SOURCE_KEY, source);
        }
        return out;
    }

    /** Adds {@code rulebook_updates} (true when {@code RULEBOOK_UPDATES=on}) to the settings answer. */
    public static void addTo(JsonObject out, Map<String, String> conf) {
        String raw = conf.get(RulebookUpdate.UPDATES_KEY);
        // A missing key is the default, which is on (12 Dec 2026).
        String effective = raw == null ? dev.mcstatus.watchtower.core.config.ConfKeys.RULEBOOK_UPDATES.defaultValue() : raw;
        out.addProperty("rulebook_updates", "on".equalsIgnoreCase(effective.strip()));
        String source = sourceForDesk(conf.get(RulebookUpdate.SOURCE_KEY));
        if (source != null) {
            out.addProperty("rulebook_source", source);
        }
    }

    /**
     * The source the owner set in the conf, or null when the key is missing or blank (so the default
     * {@code builtin} is not mistaken for a choice). Only {@code official} and {@code builtin} go out as
     * written. Anything else, such as a URL or a stray word that could carry a login or token, goes out as
     * {@code custom}: the Desk only needs to know it is not {@code official} or {@code builtin}.
     */
    static String sourceForDesk(String raw) {
        if (raw == null) {
            return null;
        }
        String v = raw.strip().toLowerCase(java.util.Locale.ROOT);
        if (v.isEmpty()) {
            return null;
        }
        return "official".equals(v) || "builtin".equals(v) ? v : "custom";
    }
}
