package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** The {@code insights} array of a performance analysis. Created only when a card is added. */
public final class InsightsOut {

    private final JsonObject analysis;

    public InsightsOut(JsonObject analysis) {
        this.analysis = analysis;
    }

    public JsonArray cards() {
        JsonElement el = analysis.get("insights");
        if (el != null && el.isJsonArray()) {
            return el.getAsJsonArray();
        }
        JsonArray created = new JsonArray();
        analysis.add("insights", created);
        return created;
    }
}
