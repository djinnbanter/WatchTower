package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** The {@code rule_advice} array of the Overview meta. Created on the first add. */
public final class AdviceOut {

    private final JsonObject meta;

    public AdviceOut(JsonObject meta) {
        this.meta = meta;
    }

    public JsonArray cards() {
        JsonElement el = meta.get("rule_advice");
        if (el != null && el.isJsonArray()) {
            return el.getAsJsonArray();
        }
        JsonArray created = new JsonArray();
        meta.add("rule_advice", created);
        return created;
    }
}
