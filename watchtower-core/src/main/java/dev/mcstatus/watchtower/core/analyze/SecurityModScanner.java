package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;

/**
 * Denylist scan for known malicious / backdoor mods (CA IrlandaCore).
 * Emits optional.security_flags[] and is always critical (parallel to crash Fix).
 */
public final class SecurityModScanner {

    private SecurityModScanner() {
    }

    public static JsonArray scan(JsonArray mods, LimitResolver limits) {
        JsonArray out = new JsonArray();
        ModListGate gate = ModListGate.fromMods(mods, limits);
        for (String id : limits.list("list.mods.security_denylist")) {
            if (!gate.requiresMod(id)) {
                continue;
            }
            JsonObject row = new JsonObject();
            row.addProperty("mod_id", id);
            row.addProperty("flag", "SECURITY_BACKDOOR_MOD");
            row.addProperty("severity", "critical");
            row.addProperty("message",
                    "Mod '" + id + "' is a known creative-mode backdoor — remove it from mods/ immediately.");
            out.add(row);
        }
        return out;
    }
}
