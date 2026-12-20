package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Text the owner can copy: a JVM memory flag or a teleport to the spot a crash points at. WatchTower only
 * shows these. It never runs them, and no command ever holds a player name. There is no kill command.
 */
public final class IssueCopyCommands {

    public static final String KIND_JVM_FLAG = "jvm_flag";
    public static final String KIND_TELEPORT = "teleport";

    private static final Pattern POS = Pattern.compile(
            "^\\s*(-?\\d{1,8})(?:\\.\\d+)?(?:\\s*,\\s*|\\s+)(-?\\d{1,8})(?:\\.\\d+)?(?:\\s*,\\s*|\\s+)(-?\\d{1,8})(?:\\.\\d+)?\\s*$");
    private static final long MAX_XMX_GB = 4096;

    private IssueCopyCommands() {
    }

    /** {@code -Xmx<N>G} from the low end of the RAM advice range, or nothing when the advice has no number. */
    public static JsonArray fromRamSizing(JsonObject ramSizing) {
        JsonArray out = new JsonArray();
        if (ramSizing == null || !ramSizing.has("suggested_xmx_gb_min")
                || !ramSizing.get("suggested_xmx_gb_min").isJsonPrimitive()
                || !ramSizing.get("suggested_xmx_gb_min").getAsJsonPrimitive().isNumber()) {
            return out;
        }
        long gb = Math.round(ramSizing.get("suggested_xmx_gb_min").getAsDouble());
        if (gb < 1 || gb > MAX_XMX_GB) {
            return out;
        }
        out.add(command("Set the max memory", "-Xmx" + gb + "G", KIND_JVM_FLAG));
        return out;
    }

    /** {@code /tp @s x y z} from a crash's ticking position. The player name is never read. */
    public static JsonArray fromTicking(JsonObject ticking) {
        JsonArray out = new JsonArray();
        if (ticking == null) {
            return out;
        }
        String pos = Json.str(ticking, "pos", "");
        Matcher m = POS.matcher(pos);
        if (!m.matches()) {
            return out;
        }
        out.add(command("Teleport to the spot", "/tp @s " + m.group(1) + " " + m.group(2) + " " + m.group(3),
                KIND_TELEPORT));
        return out;
    }

    public static JsonArray merge(JsonArray... lists) {
        JsonArray out = new JsonArray();
        for (JsonArray list : lists) {
            if (list == null) {
                continue;
            }
            for (JsonElement el : list) {
                out.add(el);
            }
        }
        return out;
    }

    private static JsonObject command(String label, String text, String kind) {
        JsonObject o = new JsonObject();
        o.addProperty("label", label);
        o.addProperty("text", text);
        o.addProperty("kind", kind);
        return o;
    }
}
