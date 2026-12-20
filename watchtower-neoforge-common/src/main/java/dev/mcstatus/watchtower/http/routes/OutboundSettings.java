package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.WatchtowerConfWriter;
import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.net.OutboundCall;
import dev.mcstatus.watchtower.core.net.OutboundCalls;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * R52 T7a: the Internet use switches in {@code POST /api/settings}. The body carries {@code internetUse}, an object
 * of conf key name to value, and the names allowed are exactly the conf keys of {@link OutboundCalls#ALL}. A switch
 * takes a JSON boolean. {@code INTEL_PACK_URL} (the rulebook fallback address) is no longer an Internet use key in
 * 1.0; it is set in watchtower.conf only. The older top-level {@code updateCheck}, {@code modrinthLookup} and
 * {@code rulebookUpdates} are Internet use keys too: {@link #changes} sees them, so the owner-only rule covers a change to them.
 */
final class OutboundSettings {

    /** The body field that carries the switches. */
    static final String FIELD = "internetUse";

    private static final int MAX_ADDRESS = 2048;

    private OutboundSettings() {
    }

    /** The conf keys the list may change, in the order {@link OutboundCalls#ALL} declares them. */
    static Map<String, OutboundCall> allowed() {
        Map<String, OutboundCall> out = new LinkedHashMap<>();
        for (OutboundCall call : OutboundCalls.ALL) {
            out.putIfAbsent(call.confKey().name(), call);
        }
        return out;
    }

    /** The conf key behind each older top-level body field. */
    private static final Map<String, String> TOP_LEVEL_KEYS = Map.of(
            "updateCheck", ConfKeys.UPDATE_CHECK.name(),
            "modrinthLookup", ConfKeys.MODRINTH_LOOKUP.name(),
            "rulebookUpdates", ConfKeys.RULEBOOK_UPDATES.name());

    /**
     * True when the body would change an Internet use key from what the conf holds now, so only the owner may send
     * it. The Desk posts the whole form, so a value equal to the current one is a no-op and passes for any role.
     * An unknown name or a wrong kind of value counts as a change: the owner then gets the plain 400.
     */
    static boolean changes(JsonObject json, WatchtowerConf conf) {
        Map<String, OutboundCall> allowed = allowed();
        for (Map.Entry<String, String> top : TOP_LEVEL_KEYS.entrySet()) {
            if (!json.has(top.getKey()) || json.get(top.getKey()).isJsonNull()) {
                continue;
            }
            OutboundCall call = allowed.get(top.getValue());
            if (call == null || differs(call, conf, json.get(top.getKey()))) {
                return true;
            }
        }
        if (!json.has(FIELD)) {
            return false;
        }
        JsonElement el = json.get(FIELD);
        if (!el.isJsonObject()) {
            return true;
        }
        for (Map.Entry<String, JsonElement> entry : el.getAsJsonObject().entrySet()) {
            OutboundCall call = allowed.get(entry.getKey());
            if (call == null || differs(call, conf, entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    private static boolean differs(OutboundCall call, WatchtowerConf conf, JsonElement value) {
        if (call.gate() == OutboundCall.Gate.NON_BLANK) {
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                return true;
            }
            return !value.getAsString().strip().equals(conf.string(call.confKey()).strip());
        }
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            return true;
        }
        return value.getAsBoolean() != call.isOn(conf);
    }

    /**
     * Writes the {@code internetUse} entries into the conf text. Refuses a name outside the list, a wrong kind of
     * value and a bad address with a {@link SettingsRoutes.SettingRefused}; nothing is written then, because the
     * conf store applies the edit only when this returns.
     */
    static String apply(String text, JsonObject json) {
        if (!json.has(FIELD)) {
            return text;
        }
        JsonElement el = json.get(FIELD);
        if (!el.isJsonObject()) {
            throw new SettingsRoutes.SettingRefused(
                    RulebookText.say("text.outbound.settings_not_object", RulebookText.values()));
        }
        Map<String, OutboundCall> allowed = allowed();
        Map<String, String> writes = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : el.getAsJsonObject().entrySet()) {
            String name = entry.getKey();
            OutboundCall call = allowed.get(name);
            if (call == null) {
                throw new SettingsRoutes.SettingRefused(RulebookText.say("text.outbound.settings_unknown",
                        RulebookText.values("name", name.length() > 64 ? name.substring(0, 64) : name)));
            }
            writes.put(name, valueFor(call, entry.getValue()));
        }
        String out = text;
        for (Map.Entry<String, String> w : writes.entrySet()) {
            out = WatchtowerConfWriter.upsertLine(out, w.getKey(), w.getValue());
        }
        return out;
    }

    private static String valueFor(OutboundCall call, JsonElement value) {
        String name = call.confKey().name();
        switch (call.gate()) {
            case BOOL:
                return bool(name, value) ? "true" : "false";
            case ON_WORD:
                return bool(name, value) ? "on" : "off";
            default:
                return address(name, value);
        }
    }

    private static boolean bool(String name, JsonElement value) {
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()) {
            return value.getAsBoolean();
        }
        throw new SettingsRoutes.SettingRefused(
                RulebookText.say("text.outbound.settings_needs_switch", RulebookText.values("name", name)));
    }

    private static String address(String name, JsonElement value) {
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            String text = value.getAsString().strip();
            if (text.isEmpty()) {
                return "";
            }
            String lower = text.toLowerCase(Locale.ROOT);
            if (text.length() <= MAX_ADDRESS && (lower.startsWith("https://") || lower.startsWith("file:"))) {
                return text;
            }
        }
        throw new SettingsRoutes.SettingRefused(
                RulebookText.say("text.outbound.settings_needs_address", RulebookText.values("name", name)));
    }

    /**
     * What the audit row compares: the lower-case conf key name to the state of each Internet use key in this conf.
     * A pack address is only "set" or "blank", so the address (which can carry a token) never reaches the audit log.
     */
    static JsonObject snapshot(WatchtowerConf conf) {
        JsonObject out = new JsonObject();
        for (Map.Entry<String, OutboundCall> entry : allowed().entrySet()) {
            OutboundCall call = entry.getValue();
            ConfKey key = call.confKey();
            String name = key.name().toLowerCase(Locale.ROOT);
            if (call.gate() == OutboundCall.Gate.NON_BLANK) {
                out.addProperty(name, conf.string(key).isBlank() ? "blank" : "set");
            } else {
                out.addProperty(name, call.isOn(conf));
            }
        }
        return out;
    }
}
