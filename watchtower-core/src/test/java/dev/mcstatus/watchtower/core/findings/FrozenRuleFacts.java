package dev.mcstatus.watchtower.core.findings;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.FactType;
import dev.mcstatus.watchtower.core.rulebook.Facts;

import java.util.Map;

/**
 * A frozen copy of {@code RuleFacts} as it was at commit 6d73626, before the fact producers existed. It is the
 * reference the producers are compared with, so it must never call a producer or the live {@code RuleFacts}.
 * Do not edit the tables or the walk, count and convert logic; if a producer should behave differently, the
 * test that compares them has to say so on purpose.
 *
 * Facts for the issue, insight and advice runs. Each builder reads only the JSON object it is given
 * and puts only catalogue facts. A path that is absent, or holds the wrong kind of value, puts nothing,
 * so a rule that reads that fact is skipped.
 */
final class FrozenRuleFacts {

    /** Fact name to JSON path (dots walk into objects). {@code issues.open_count} is counted, not read. */
    private static final Map<String, String> ISSUE_TABLE = Map.of(
            "system.disk_use_pct", "disk_jump.disk_use_pct",
            "scorecard.performance.low_tps_minutes_24h", "scorecard.low_tps_minutes_24h",
            "scorecard.performance.mspt_p95_24h", "scorecard.mspt_p95_24h",
            "external_kill.subtype", "external_kill.subtype",
            "issues.open_count", "issues_live");

    private static final Map<String, String> INSIGHT_TABLE = Map.of(
            "insights.sufficient_data", "sufficient_data",
            "insights.generated_at", "generated_at");

    private static final Map<String, String> ADVICE_TABLE = Map.of(
            "safe_restart.verdict", "safe_restart.verdict");

    private static final String OPEN_COUNT = "issues.open_count";

    private FrozenRuleFacts() {
    }

    public static Facts forIssues(JsonObject opsCache, FactCatalogue catalogue) {
        return build(opsCache, catalogue, ISSUE_TABLE);
    }

    public static Facts forInsights(JsonObject analysis, FactCatalogue catalogue) {
        return build(analysis, catalogue, INSIGHT_TABLE);
    }

    public static Facts forAdvice(JsonObject overviewMeta, FactCatalogue catalogue) {
        return build(overviewMeta, catalogue, ADVICE_TABLE);
    }

    private static Facts build(JsonObject root, FactCatalogue catalogue, Map<String, String> table) {
        Facts.Builder b = Facts.builder(catalogue);
        if (root == null) {
            return b.build();
        }
        for (Map.Entry<String, String> e : table.entrySet()) {
            String name = e.getKey();
            JsonElement el = walk(root, e.getValue());
            if (el == null) {
                continue;
            }
            Object value = OPEN_COUNT.equals(name) ? openCount(el) : convert(catalogue, name, el);
            if (value != null) {
                b.put(name, value);
            }
        }
        return b.build();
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
                    && "open".equals(row.getAsJsonObject().get("status").getAsString())) {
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
