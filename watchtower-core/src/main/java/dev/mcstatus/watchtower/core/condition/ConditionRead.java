package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonObject;

public final class ConditionRead {
    private ConditionRead() {
    }

    public static String str(JsonObject o, String k) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) {
            return "";
        }
        try {
            return o.get(k).getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean bool(JsonObject o, String k) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) {
            return false;
        }
        try {
            return o.get(k).getAsBoolean();
        } catch (Exception e) {
            return false;
        }
    }
}
