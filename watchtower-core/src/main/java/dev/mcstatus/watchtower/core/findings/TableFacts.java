package dev.mcstatus.watchtower.core.findings;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.FactType;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import java.util.Map;

/** Reads a fact-name to JSON-path table into a {@link Facts.Builder}. Shared by the issue, insight and advice producers. */
final class TableFacts {

    static final String OPEN_COUNT = "issues.open_count";

    private TableFacts() {
    }

    static void fill(Map<String, String> table, JsonObject root, Facts.Builder out) {
        if (root == null) {
            return;
        }
        FactCatalogue catalogue = out.catalogue();
        for (Map.Entry<String, String> e : table.entrySet()) {
            String name = e.getKey();
            JsonElement el = walk(root, e.getValue());
            if (el == null) {
                continue;
            }
            Object value = OPEN_COUNT.equals(name) ? openCount(el) : convert(catalogue, name, el);
            if (value != null) {
                out.put(name, value);
            }
        }
    }

    private static JsonElement walk(JsonObject root, String path) {
        JsonElement cur = root;
        for (String part : path.split("\\.")) {
            if (cur == null || !cur.isJsonObject() || !cur.getAsJsonObject().has(part)) {
                return null;
            }
            cur = cur.getAsJsonObject().get(part);
        }
        return cur == null || cur.isJsonNull() ? null : cur;
    }

    private static Long openCount(JsonElement el) {
        if (!el.isJsonArray()) {
            return null;
        }
        JsonArray rows = el.getAsJsonArray();
        long open = 0;
        for (JsonElement row : rows) {
            if (row.isJsonObject() && row.getAsJsonObject().has("status")
                    && row.getAsJsonObject().get("status").isJsonPrimitive()
                    && dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle.isOpenStatus(
                            row.getAsJsonObject().get("status").getAsString())) {
                open++;
            }
        }
        return open;
    }

    /** Value in the type the catalogue wants, or null when the JSON value does not fit. */
    private static Object convert(FactCatalogue catalogue, String name, JsonElement el) {
        if (!el.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        FactType type = catalogue.get(name).orElseThrow().type();
        switch (type) {
            case NUMBER:
                if (!p.isNumber()) {
                    return null;
                }
                double d = p.getAsDouble();
                return Double.isFinite(d) ? (Object) d : null;
            case YES_NO:
                return p.isBoolean() ? (Object) p.getAsBoolean() : null;
            case TEXT:
            case VERSION:
                return p.isString() ? p.getAsString() : null;
            default:
                return null;
        }
    }
}
