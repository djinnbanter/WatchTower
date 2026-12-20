package dev.mcstatus.watchtower.core.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.Optional;
import java.util.OptionalDouble;

/**
 * One rule for reading JSON fields. A missing key, a JSON null and a value of the wrong type all read as empty (or the
 * default). A numeric string is not a number. Dotted paths walk objects only, never arrays.
 */
public final class Json {

    private Json() {
    }

    private static JsonElement at(JsonObject o, String path) {
        if (o == null || path == null || path.isEmpty()) {
            return null;
        }
        JsonObject cur = o;
        int start = 0;
        while (true) {
            int dot = path.indexOf('.', start);
            String key = dot < 0 ? path.substring(start) : path.substring(start, dot);
            JsonElement e = cur.get(key);
            if (e == null || e.isJsonNull()) {
                return null;
            }
            if (dot < 0) {
                return e;
            }
            if (!e.isJsonObject()) {
                return null;
            }
            cur = e.getAsJsonObject();
            start = dot + 1;
        }
    }

    public static Optional<String> str(JsonObject o, String path) {
        JsonElement e = at(o, path);
        return e != null && e.isJsonPrimitive() && ((JsonPrimitive) e).isString()
                ? Optional.of(e.getAsString()) : Optional.empty();
    }

    public static String str(JsonObject o, String path, String dflt) {
        return str(o, path).orElse(dflt);
    }

    public static OptionalDouble num(JsonObject o, String path) {
        JsonElement e = at(o, path);
        return e != null && e.isJsonPrimitive() && ((JsonPrimitive) e).isNumber()
                ? OptionalDouble.of(e.getAsDouble()) : OptionalDouble.empty();
    }

    public static double num(JsonObject o, String path, double dflt) {
        return num(o, path).orElse(dflt);
    }

    /** Same rule as {@link #num(JsonObject, String)}, as a boxed value for callers that test for null. */
    public static Double numOrNull(JsonObject o, String path) {
        OptionalDouble v = num(o, path);
        return v.isPresent() ? v.getAsDouble() : null;
    }

    /**
     * A field shown as text, not parsed as a string: a string reads as itself, a number or boolean as its JSON text,
     * an object or array as its JSON. Only missing and null give the default. Use it where a report line prints a
     * facts value whose type the writer does not pin, such as a count that may be written as a number or a string.
     */
    public static String text(JsonObject o, String path, String dflt) {
        JsonElement e = at(o, path);
        if (e == null) {
            return dflt;
        }
        return e.isJsonPrimitive() ? e.getAsString() : e.toString();
    }

    public static Optional<Boolean> bool(JsonObject o, String path) {
        JsonElement e = at(o, path);
        return e != null && e.isJsonPrimitive() && ((JsonPrimitive) e).isBoolean()
                ? Optional.of(e.getAsBoolean()) : Optional.empty();
    }

    public static boolean bool(JsonObject o, String path, boolean dflt) {
        return bool(o, path).orElse(dflt);
    }

    public static Optional<JsonArray> arr(JsonObject o, String path) {
        JsonElement e = at(o, path);
        return e != null && e.isJsonArray() ? Optional.of(e.getAsJsonArray()) : Optional.empty();
    }

    public static Optional<JsonObject> obj(JsonObject o, String path) {
        JsonElement e = at(o, path);
        return e != null && e.isJsonObject() ? Optional.of(e.getAsJsonObject()) : Optional.empty();
    }
}
