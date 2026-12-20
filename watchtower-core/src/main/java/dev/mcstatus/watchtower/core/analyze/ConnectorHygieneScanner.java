package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

/**
 * Warn when Sinytra Connector is loaded — Fabric mods can be unstable.
 * Non-blocking vs crash Fix (G-05).
 */
public final class ConnectorHygieneScanner {

    private ConnectorHygieneScanner() {
    }

    public static JsonArray scan(JsonArray mods, LimitResolver limits) {
        JsonArray out = new JsonArray();
        ModListGate gate = ModListGate.fromMods(mods, limits);
        if (!gate.hasConnector()) {
            return out;
        }
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", preferredConnectorId(gate));
        row.addProperty("kind", "connector_present");
        row.addProperty("severity", "info");
        row.addProperty("boot_only", true);
        row.addProperty("blocking", false);
        row.addProperty("message", RulebookText.say("text.advice.connector.sinytra_loaded", RulebookText.values()));
        out.add(row);
        return out;
    }

    /** Returns {@code { scanned_at, entries }} when Sinytra Connector warnings exist, else {@code null}. */
    public static JsonObject buildBlock(JsonArray mods, LimitResolver limits, String scannedAt) {
        JsonArray entries = scan(mods, limits);
        if (entries.isEmpty()) {
            return null;
        }
        JsonObject block = new JsonObject();
        block.addProperty("scanned_at", scannedAt);
        block.add("entries", entries);
        return block;
    }

    private static String preferredConnectorId(ModListGate gate) {
        if (gate.requiresMod("connectormod")) {
            return "connectormod";
        }
        return "connector";
    }
}
