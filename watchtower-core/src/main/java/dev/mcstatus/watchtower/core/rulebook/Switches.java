package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Per-rule on/off switches the admin set in Settings. true = on, false = off, absent = the rule's own
 * default. Stored in the state section {@code rulebook_switches}.
 */
public record Switches(Map<String, Boolean> byRuleId) {

    public Switches {
        byRuleId = byRuleId == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(byRuleId));
    }

    public static Switches none() {
        return new Switches(Map.of());
    }

    /** True only when the admin switched this rule off. */
    public boolean isOff(String ruleId) {
        return ruleId != null && Boolean.FALSE.equals(byRuleId.get(ruleId));
    }

    /**
     * One saved switch as the admin routes write it: {@code {"on": false, "at": "<iso time>", "by": "<user>"}}.
     * {@link #fromJson} reads this shape and the older plain true or false.
     */
    public static JsonObject entry(boolean on, String at, String by) {
        JsonObject o = new JsonObject();
        o.addProperty("on", on);
        o.addProperty("at", at == null ? "" : at);
        o.addProperty("by", by == null ? "" : by);
        return o;
    }

    /** Reads the state section. An entry is true or false, or an object with a true or false {@code on}. Others are ignored. */
    public static Switches fromJson(JsonObject section) {
        if (section == null) {
            return none();
        }
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : section.entrySet()) {
            if (e.getValue() instanceof JsonPrimitive p && p.isBoolean()) {
                out.put(e.getKey(), p.getAsBoolean());
            } else if (e.getValue() instanceof JsonObject o && o.get("on") instanceof JsonPrimitive on
                    && on.isBoolean()) {
                out.put(e.getKey(), on.getAsBoolean());
            }
        }
        return new Switches(out);
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        byRuleId.forEach(o::addProperty);
        return o;
    }
}
