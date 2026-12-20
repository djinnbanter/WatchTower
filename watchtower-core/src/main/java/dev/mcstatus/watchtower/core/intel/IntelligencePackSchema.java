package dev.mcstatus.watchtower.core.intel;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

public final class IntelligencePackSchema {

    private static final Gson GSON = new Gson();
    private static final int MAX_RULES = 64;

    public record Rule(
            String id,
            String kind,
            String enabledKey,
            String type,
            String summary,
            List<String> fixSteps) {}

    public record LoadResult(String packId, String version, List<Rule> rules, List<String> warnings) {}

    /** The check for rules the rulebook cannot carry. A seam so a test can make it fail. */
    static volatile java.util.function.BiFunction<String, List<Rule>, List<String>> droppedCheck =
            LegacyIntelPackConverter::droppedRuleWarnings;

    private IntelligencePackSchema() {}

    public static LoadResult parse(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("pack JSON is empty");
        }
        JsonElement rootEl = GSON.fromJson(json, JsonElement.class);
        if (rootEl == null || !rootEl.isJsonObject()) {
            throw new IllegalArgumentException("pack root must be an object");
        }
        JsonObject root = rootEl.getAsJsonObject();

        String packId = requireString(root, "pack_id");
        String version = requireString(root, "version");
        JsonArray rulesArray = requireArray(root, "rules");

        if (rulesArray.size() > MAX_RULES) {
            throw new IllegalArgumentException("rules exceed maximum of " + MAX_RULES);
        }

        List<String> warnings = new ArrayList<>();
        List<Rule> rules = new ArrayList<>(rulesArray.size());
        for (JsonElement ruleEl : rulesArray) {
            rules.add(parseRule(ruleEl, warnings));
        }
        try {
            warnings.addAll(droppedCheck.apply(packId, rules));
        } catch (RuntimeException e) {
            // A converter bug must never stop a pack from loading. The parse result stays as it was.
            warnings.add("Could not check pack " + packId + " for rules the rulebook cannot carry ("
                    + e.getClass().getSimpleName() + "). The pack loaded as it is.");
        }
        return new LoadResult(packId, version, rules, warnings);
    }

    private static Rule parseRule(JsonElement ruleEl, List<String> warnings) {
        if (ruleEl == null || !ruleEl.isJsonObject()) {
            throw new IllegalArgumentException("each rule must be an object");
        }
        JsonObject rule = ruleEl.getAsJsonObject();
        rejectForbiddenKeys(rule);

        String id = requireString(rule, "id");
        String kind = requireString(rule, "kind");
        if (!"issue".equals(kind) && !"crash".equals(kind)) {
            throw new IllegalArgumentException("unsupported rule kind: " + kind);
        }
        String enabledKey = requireString(rule, "enabled_key");
        if (!IntelligencePackFields.KNOWN_SWITCHES.contains(enabledKey)) {
            warnings.add("unknown enabled_key: " + enabledKey);
        }

        JsonObject when = requireObject(rule, "when");
        String field = requireString(when, "field");
        if (!IntelligencePackFields.COLLECTED.contains(field)) {
            throw new IllegalArgumentException("when.field is not collected: " + field);
        }

        JsonObject emit = requireObject(rule, "emit");
        String type = requireString(emit, "type");
        String summary = requireString(emit, "summary");
        List<String> fixSteps = requireStringList(emit, "fix_steps");

        return new Rule(id, kind, enabledKey, type, summary, fixSteps);
    }

    private static void rejectForbiddenKeys(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            for (String key : obj.keySet()) {
                if ("exec".equals(key)) {
                    throw new IllegalArgumentException("rule contains forbidden key: exec");
                }
                if ("http".equals(key)) {
                    throw new IllegalArgumentException("rule contains forbidden key: http");
                }
                rejectForbiddenKeys(obj.get(key));
            }
        } else if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                rejectForbiddenKeys(child);
            }
        }
    }

    private static String requireString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            throw new IllegalArgumentException("missing required field: " + key);
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("field must be a string: " + key);
        }
        return el.getAsString();
    }

    private static JsonObject requireObject(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            throw new IllegalArgumentException("missing required field: " + key);
        }
        if (!el.isJsonObject()) {
            throw new IllegalArgumentException("field must be an object: " + key);
        }
        return el.getAsJsonObject();
    }

    private static JsonArray requireArray(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            throw new IllegalArgumentException("missing required field: " + key);
        }
        if (!el.isJsonArray()) {
            throw new IllegalArgumentException("field must be an array: " + key);
        }
        return el.getAsJsonArray();
    }

    private static List<String> requireStringList(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            throw new IllegalArgumentException("missing required field: " + key);
        }
        if (!el.isJsonArray()) {
            throw new IllegalArgumentException("field must be an array: " + key);
        }
        JsonArray array = el.getAsJsonArray();
        List<String> out = new ArrayList<>(array.size());
        for (JsonElement item : array) {
            if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("fix_steps entries must be strings");
            }
            out.add(item.getAsString());
        }
        return out;
    }
}
