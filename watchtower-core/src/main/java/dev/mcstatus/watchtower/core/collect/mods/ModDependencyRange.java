package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ModVersionRange;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The yes / no / unknown answer to "is the installed version of this dependency inside the range the jar
 * declares". One answer, worked out with {@link ModVersionRange} (and so {@code VersionCompare}), and sent to
 * the Desk as {@code in_range} on each dependency. The Desk shows it and never compares versions itself
 * (R13 Q6).
 */
public final class ModDependencyRange {

    public static final String YES = "yes";
    public static final String NO = "no";
    public static final String UNKNOWN = "unknown";

    private ModDependencyRange() {
    }

    public static String verdict(String range, String installedVersion) {
        if (range == null || range.isBlank() || installedVersion == null || installedVersion.isBlank()) {
            return UNKNOWN;
        }
        return switch (ModVersionRange.parse(range).contains(installedVersion.strip())) {
            case SATISFIED -> YES;
            case NOT_SATISFIED -> NO;
            case UNKNOWN -> UNKNOWN;
        };
    }

    /**
     * Writes {@code in_range} on every dependency that declares a {@code versionRange}, against the installed
     * version of the mod it names. A dependency with no range gets no field. A partner that is not installed
     * reads "unknown". Safe to run twice.
     */
    public static void annotate(JsonArray mods) {
        if (mods == null) {
            return;
        }
        Map<String, String> installed = new HashMap<>();
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String id = Json.str(mod, "id", null);
            if (id == null) {
                id = Json.str(mod, "mod_id", null);
            }
            if (id != null) {
                installed.putIfAbsent(id.toLowerCase(Locale.ROOT), Json.str(mod, "version", null));
            }
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject() || !el.getAsJsonObject().has("dependencies")
                    || !el.getAsJsonObject().get("dependencies").isJsonArray()) {
                continue;
            }
            for (JsonElement depEl : el.getAsJsonObject().getAsJsonArray("dependencies")) {
                if (!depEl.isJsonObject()) {
                    continue;
                }
                JsonObject dep = depEl.getAsJsonObject();
                String range = Json.str(dep, "versionRange", null);
                if (range == null || range.isBlank()) {
                    continue;
                }
                String depId = Json.str(dep, "modId", null);
                if (depId == null) {
                    depId = Json.str(dep, "mod_id", null);
                }
                String version = depId == null ? null : installed.get(depId.toLowerCase(Locale.ROOT));
                dep.addProperty("in_range", verdict(range, version));
            }
        }
    }

}
