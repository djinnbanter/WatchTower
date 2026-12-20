package dev.mcstatus.watchtower.core.config;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/** Prints {@link ConfKeys#ALL} as JSON on stdout. Run by tools/gen-conf-keys.mjs through :watchtower-core:printConfKeys. */
public final class ConfKeysJson {

    private ConfKeysJson() {
    }

    public static JsonArray toJson() {
        JsonArray out = new JsonArray();
        for (ConfKey k : ConfKeys.ALL) {
            JsonObject o = new JsonObject();
            o.addProperty("name", k.name());
            o.addProperty("type", k.type().name());
            o.addProperty("default", k.defaultValue());
            if (k.min() != null) {
                o.addProperty("min", k.min());
            }
            if (k.max() != null) {
                o.addProperty("max", k.max());
            }
            o.addProperty("clampOnRead", k.clampOnRead());
            o.addProperty("pattern", k.pattern());
            o.addProperty("sentence", k.sentence());
            if (k.note() != null) {
                o.addProperty("note", k.note());
            }
            out.add(o);
        }
        return out;
    }

    public static void main(String[] args) {
        PrintStream ps = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        ps.println(new GsonBuilder().create().toJson(toJson()));
    }
}
