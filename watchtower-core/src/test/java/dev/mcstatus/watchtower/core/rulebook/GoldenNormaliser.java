package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns a golden answer into one stable text form, and compares two answers.
 * Masked keys become a placeholder, keys are sorted, line endings are LF.
 * Numbers are compared within a tolerance by {@link #sameWithin}.
 */
public final class GoldenNormaliser {

    public static final String MASK = "<masked>";

    private static final Gson PRETTY = new GsonBuilder()
            .setPrettyPrinting()
            .serializeNulls()
            .disableHtmlEscaping()
            .create();

    private GoldenNormaliser() {
    }

    public static String normalise(JsonElement answer, List<String> masks) {
        Set<String> maskSet = masks == null ? Set.of() : Set.copyOf(masks);
        return PRETTY.toJson(canonical(answer, maskSet));
    }

    public static boolean sameWithin(JsonElement a, JsonElement b, double tol) {
        if (a == null || a.isJsonNull()) {
            return b == null || b.isJsonNull();
        }
        if (b == null || b.isJsonNull()) {
            return false;
        }
        if (a.isJsonObject()) {
            if (!b.isJsonObject()) {
                return false;
            }
            JsonObject oa = a.getAsJsonObject();
            JsonObject ob = b.getAsJsonObject();
            if (!oa.keySet().equals(ob.keySet())) {
                return false;
            }
            for (String k : oa.keySet()) {
                if (!sameWithin(oa.get(k), ob.get(k), tol)) {
                    return false;
                }
            }
            return true;
        }
        if (a.isJsonArray()) {
            if (!b.isJsonArray() || a.getAsJsonArray().size() != b.getAsJsonArray().size()) {
                return false;
            }
            for (int i = 0; i < a.getAsJsonArray().size(); i++) {
                if (!sameWithin(a.getAsJsonArray().get(i), b.getAsJsonArray().get(i), tol)) {
                    return false;
                }
            }
            return true;
        }
        if (!b.isJsonPrimitive()) {
            return false;
        }
        JsonPrimitive pa = a.getAsJsonPrimitive();
        JsonPrimitive pb = b.getAsJsonPrimitive();
        if (pa.isNumber() && pb.isNumber()) {
            return Math.abs(pa.getAsDouble() - pb.getAsDouble()) <= tol;
        }
        if (pa.isString() && pb.isString()) {
            return lf(pa.getAsString()).equals(lf(pb.getAsString()));
        }
        return pa.equals(pb);
    }

    private static JsonElement canonical(JsonElement e, Set<String> masks) {
        if (e == null || e.isJsonNull()) {
            return JsonNull.INSTANCE;
        }
        if (e.isJsonObject()) {
            JsonObject out = new JsonObject();
            List<String> keys = new ArrayList<>();
            for (Map.Entry<String, JsonElement> en : e.getAsJsonObject().entrySet()) {
                keys.add(en.getKey());
            }
            Collections.sort(keys);
            for (String k : keys) {
                if (masks.contains(k)) {
                    out.addProperty(k, MASK);
                } else {
                    out.add(k, canonical(e.getAsJsonObject().get(k), masks));
                }
            }
            return out;
        }
        if (e.isJsonArray()) {
            JsonArray out = new JsonArray();
            for (JsonElement item : e.getAsJsonArray()) {
                out.add(canonical(item, masks));
            }
            return out;
        }
        JsonPrimitive p = e.getAsJsonPrimitive();
        if (p.isString()) {
            return new JsonPrimitive(lf(p.getAsString()));
        }
        return p;
    }

    private static String lf(String s) {
        return s.replace("\r\n", "\n");
    }

}
