package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class DetectorCheckCatalog {

    public record Check(String key, String name) {}

    public static final List<Check> CHECKS = List.of(
            new Check("WORLD_PRESSURE_ENABLED", "Overloaded world"),
            new Check("CLIENT_ON_SERVER_ISSUES_ENABLED", "Client mod on the server"),
            new Check("JOIN_CLINIC_ENABLED", "Player cannot join"),
            new Check("SILENT_FAIL_DETECT_ENABLED", "Quiet script failure"),
            new Check("EXTERNAL_KILL_DETECT_ENABLED", "Host killed the process"),
            new Check("WORLD_RISK_ENABLED", "Disabled mod still tied to the world"));

    private static final Set<String> KNOWN_KEYS = Set.copyOf(
            CHECKS.stream().map(Check::key).toList());

    private DetectorCheckCatalog() {}

    public static boolean known(String key) {
        return KNOWN_KEYS.contains(key);
    }

    public static JsonArray toJson(Map<String, String> conf) {
        Map<String, String> map = conf == null ? Map.of() : conf;
        JsonArray out = new JsonArray();
        for (Check check : CHECKS) {
            JsonObject row = new JsonObject();
            row.addProperty("key", check.key());
            row.addProperty("name", check.name());
            row.addProperty("enabled", readBool(map, check.key()));
            out.add(row);
        }
        return out;
    }

    public static Map<String, String> updates(JsonObject checks) {
        Map<String, String> out = new LinkedHashMap<>();
        if (checks == null) {
            return out;
        }
        for (Map.Entry<String, JsonElement> entry : checks.entrySet()) {
            String key = entry.getKey();
            if (!known(key)) {
                continue;
            }
            JsonElement value = entry.getValue();
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
                continue;
            }
            out.put(key, value.getAsBoolean() ? "true" : "false");
        }
        return out;
    }

    /** Missing or blank is true; {@code 1}, {@code true}, and {@code yes} are true. */
    private static boolean readBool(Map<String, String> map, String key) {
        String raw = map.get(key);
        if (raw == null || raw.isBlank()) {
            return true;
        }
        String v = raw.toLowerCase(Locale.ROOT);
        return v.equals("1") || v.equals("true") || v.equals("yes");
    }
}
