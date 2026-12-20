package dev.mcstatus.watchtower.core.intel;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns an intelligence pack (the downloaded JSON wording file) into rules for the rulebook engine.
 * Each pack rule becomes one wording-only rule: it says which issue type or crash kind it is about and
 * carries the words. It never decides anything, so it has no severity, details, suspect or fingerprint.
 *
 * <p>A pack is a downloaded file, so this reader never throws. An odd shape, an unknown key or a wrong
 * type becomes a NOTICE and the rest of the file still loads. A rule that tries to use a forbidden key
 * ({@code exec} or {@code http}) is skipped with a NOTICE, as the pack check would have refused it.
 */
public final class LegacyIntelPackConverter {

    /** Result key that marks a rule as coming from an intelligence pack. Holds the pack id. */
    static final String MARK_PACK = "intel_pack";
    static final String MARK_RULE_ID = "intel_rule_id";
    static final String MARK_KIND = "intel_kind";
    static final String MARK_ENABLED_KEY = "intel_enabled_key";
    static final String MARK_TYPE = "intel_type";

    private static final String FACT_ISSUE = "issue.id";
    private static final String FACT_CRASH_KIND = "crash.failure_kind";
    private static final int MAX_RULES = 64;
    private static final int MAX_DEPTH = 64;
    private static final int MAX_NAME_SHOWN = 80;

    private static final Set<String> PACK_KEYS = Set.of("pack_id", "version", "rules");
    private static final Set<String> RULE_KEYS = Set.of("id", "kind", "enabled_key", "when", "emit");
    private static final Set<String> WHEN_KEYS = Set.of("field");
    private static final Set<String> EMIT_KEYS = Set.of("type", "summary", "fix_steps");

    private LegacyIntelPackConverter() {}

    /** Converts a pack that is still raw JSON. Never throws. */
    public static LoadResult convert(JsonObject pack) {
        List<String> notices = new ArrayList<>();
        String packId = "unknown";
        String version = "";
        List<IntelligencePackSchema.Rule> rules = new ArrayList<>();
        try {
            if (pack == null) {
                notices.add("The pack is empty.");
            } else {
                for (String key : pack.keySet()) {
                    if (!PACK_KEYS.contains(key)) {
                        notices.add("The pack has a key WatchTower does not use: " + shown(key) + ".");
                    }
                }
                String id = text(pack.get("pack_id"));
                if (id == null || id.isBlank()) {
                    notices.add("The pack has no readable pack_id.");
                } else {
                    packId = id;
                }
                String v = text(pack.get("version"));
                if (v == null) {
                    notices.add("The pack has no readable version.");
                } else {
                    version = v;
                }
                readRules(pack.get("rules"), rules, notices);
            }
        } catch (RuntimeException | StackOverflowError e) {
            notices.add("The pack could not be read in full: " + e.getClass().getSimpleName() + ".");
        }
        return build(packId, version, rules, notices);
    }

    /** Converts a pack the pack check has already accepted. Its warnings become NOTICEs. */
    public static LoadResult convert(IntelligencePackSchema.LoadResult pack) {
        if (pack == null) {
            return build("unknown", "", List.of(), new ArrayList<>(List.of("The pack is empty.")));
        }
        List<String> notices = new ArrayList<>();
        if (pack.warnings() != null) {
            notices.addAll(pack.warnings());
        }
        return build(pack.packId() == null ? "unknown" : pack.packId(),
                pack.version() == null ? "" : pack.version(),
                pack.rules() == null ? List.of() : pack.rules(), notices);
    }

    /**
     * One plain sentence for every rule the rulebook loader refused (for example a rule whose text is
     * too long). Names the pack and the rule. Empty when every rule loaded.
     */
    static List<String> droppedRuleWarnings(String packId, List<IntelligencePackSchema.Rule> rules) {
        List<String> out = new ArrayList<>();
        String pack = packId == null ? "unknown" : packId;
        List<IntelligencePackSchema.Rule> in = rules == null ? List.of() : rules;
        LoadResult loaded = build(pack, "", in, new ArrayList<>());
        Set<String> kept = new HashSet<>();
        loaded.book().rules().forEach(r -> kept.add(r.id()));
        String reason = "";
        for (Diagnostic d : loaded.diagnostics()) {
            if (d.level() == Diagnostic.Level.ERROR) {
                reason = d.message();
                break;
            }
        }
        Set<String> used = new HashSet<>();
        for (IntelligencePackSchema.Rule rule : in) {
            if (rule == null) {
                continue;
            }
            if (!kept.contains(uniqueId(pack, rule.id(), used))) {
                out.add("Pack " + shown(pack) + ": rule " + shown(rule.id()) + " was left out and its wording is not used"
                        + (reason.isEmpty() ? "." : " (" + reason + ")"));
            }
        }
        return out;
    }

    /** True for a rule this converter made. */
    public static boolean isPackRule(Rule rule) {
        return rule != null && rule.legacy() && rule.resultSpec().containsKey(MARK_PACK);
    }

    /** The words of the pack rules in a rulebook, in pack order, as the wording code reads them. */
    public static List<IntelligencePackSchema.Rule> wordsOf(Rulebook book) {
        List<IntelligencePackSchema.Rule> out = new ArrayList<>();
        if (book == null) {
            return out;
        }
        for (Rule r : book.rules()) {
            if (!isPackRule(r)) {
                continue;
            }
            Map<String, Object> res = r.resultSpec();
            List<String> steps = new ArrayList<>();
            if (r.textSpec().get("fix_steps") instanceof List<?> l) {
                for (Object s : l) {
                    steps.add(String.valueOf(s));
                }
            }
            Object summary = r.textSpec().get("summary");
            out.add(new IntelligencePackSchema.Rule(
                    asString(res.get(MARK_RULE_ID)),
                    asString(res.get(MARK_KIND)),
                    asString(res.get(MARK_ENABLED_KEY)),
                    asString(res.get(MARK_TYPE)),
                    asString(summary),
                    steps));
        }
        return out;
    }

    // ------------------------------------------------------------------ reading raw JSON

    private static void readRules(JsonElement rulesEl, List<IntelligencePackSchema.Rule> out, List<String> notices) {
        if (rulesEl == null || rulesEl.isJsonNull()) {
            notices.add("The pack has no rules list.");
            return;
        }
        if (!rulesEl.isJsonArray()) {
            notices.add("The pack's rules must be a list.");
            return;
        }
        JsonArray arr = rulesEl.getAsJsonArray();
        int index = 0;
        for (JsonElement el : arr) {
            index++;
            if (out.size() >= MAX_RULES) {
                notices.add("The pack has more than " + MAX_RULES + " rules. The rest were left out.");
                return;
            }
            IntelligencePackSchema.Rule rule = readRule(el, index, notices);
            if (rule != null) {
                out.add(rule);
            }
        }
    }

    private static IntelligencePackSchema.Rule readRule(JsonElement el, int index, List<String> notices) {
        String where = "Rule " + index;
        if (el == null || !el.isJsonObject()) {
            notices.add(where + " is not an object. It was skipped.");
            return null;
        }
        JsonObject rule = el.getAsJsonObject();
        if (hasForbiddenKey(rule, 0)) {
            notices.add(where + " uses a key that is not allowed in a pack (exec or http). It was skipped.");
            return null;
        }
        for (String key : rule.keySet()) {
            if (!RULE_KEYS.contains(key)) {
                notices.add(where + " has a key WatchTower does not use: " + shown(key) + ".");
            }
        }
        String id = text(rule.get("id"));
        if (id == null || id.isBlank()) {
            notices.add(where + " has no readable id. It was skipped.");
            return null;
        }
        where = "Rule " + shown(id);
        String kind = text(rule.get("kind"));
        if (!"issue".equals(kind) && !"crash".equals(kind)) {
            notices.add(where + " has a kind WatchTower does not know. It was skipped.");
            return null;
        }
        String enabledKey = text(rule.get("enabled_key"));
        if (enabledKey == null) {
            notices.add(where + " has no readable enabled_key.");
            enabledKey = "";
        } else if (!IntelligencePackFields.KNOWN_SWITCHES.contains(enabledKey)) {
            notices.add(where + " names an unknown switch: " + shown(enabledKey) + ".");
        }
        JsonElement whenEl = rule.get("when");
        if (whenEl == null || !whenEl.isJsonObject()) {
            notices.add(where + " has no readable when block.");
        } else {
            JsonObject when = whenEl.getAsJsonObject();
            for (String key : when.keySet()) {
                if (!WHEN_KEYS.contains(key)) {
                    notices.add(where + " has a when key WatchTower does not use: " + shown(key) + ".");
                }
            }
            String field = text(when.get("field"));
            if (field == null || !IntelligencePackFields.COLLECTED.contains(field)) {
                notices.add(where + " reads a field WatchTower does not collect"
                        + (field == null ? "." : ": " + shown(field) + "."));
            }
        }
        JsonElement emitEl = rule.get("emit");
        if (emitEl == null || !emitEl.isJsonObject()) {
            notices.add(where + " has no readable emit block. It was skipped.");
            return null;
        }
        JsonObject emit = emitEl.getAsJsonObject();
        for (String key : emit.keySet()) {
            if (!EMIT_KEYS.contains(key)) {
                notices.add(where + " has an emit key WatchTower does not use: " + shown(key) + ".");
            }
        }
        String type = text(emit.get("type"));
        String summary = text(emit.get("summary"));
        if (type == null || summary == null) {
            notices.add(where + " needs a text type and a text summary. It was skipped.");
            return null;
        }
        List<String> steps = new ArrayList<>();
        JsonElement stepsEl = emit.get("fix_steps");
        if (stepsEl == null || !stepsEl.isJsonArray()) {
            notices.add(where + " has no readable fix_steps list.");
        } else {
            for (JsonElement s : stepsEl.getAsJsonArray()) {
                String step = text(s);
                if (step == null) {
                    notices.add(where + " has a fix step that is not text. It was left out.");
                } else {
                    steps.add(step);
                }
            }
        }
        return new IntelligencePackSchema.Rule(id, kind, enabledKey, type, summary, steps);
    }

    /** Looks for exec or http as a key anywhere inside the element. Too deep counts as found. */
    private static boolean hasForbiddenKey(JsonElement el, int depth) {
        if (el == null || el.isJsonNull() || el.isJsonPrimitive()) {
            return false;
        }
        if (depth > MAX_DEPTH) {
            return true;
        }
        if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                if ("exec".equals(e.getKey()) || "http".equals(e.getKey()) || hasForbiddenKey(e.getValue(), depth + 1)) {
                    return true;
                }
            }
        } else if (el.isJsonArray()) {
            for (JsonElement c : el.getAsJsonArray()) {
                if (hasForbiddenKey(c, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The string inside a JSON string value, or null for anything else (number, null, object, list). */
    private static String text(JsonElement el) {
        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return el.getAsString();
        }
        return null;
    }

    private static String shown(String s) {
        if (s == null) {
            return "";
        }
        String clean = s.replaceAll("\\p{Cntrl}", " ");
        return clean.length() > MAX_NAME_SHOWN ? clean.substring(0, MAX_NAME_SHOWN) + "..." : clean;
    }

    private static String asString(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    // ------------------------------------------------------------------ building the book

    private static LoadResult build(String packId, String version, List<IntelligencePackSchema.Rule> rules,
                                    List<String> notices) {
        String file = "intel pack " + shown(packId);
        List<Diagnostic> diagnostics = new ArrayList<>();
        for (String n : notices) {
            diagnostics.add(new Diagnostic(Diagnostic.Level.NOTICE, file, 0, null, n));
        }
        List<RulebookLoader.LegacyEntry> entries = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (IntelligencePackSchema.Rule rule : rules) {
            if (rule == null) {
                continue;
            }
            String id = uniqueId(packId, rule.id(), used);
            entries.add(new RulebookLoader.LegacyEntry(id, 0, 0, dump(document(id, packId, rule))));
        }
        LoadResult loaded = RulebookLoader.loadLegacy(packId, file, entries);
        diagnostics.addAll(loaded.diagnostics());
        Rulebook b = loaded.book();
        Rulebook book = new Rulebook(b.id(), version, b.rules(), b.limits(), b.lists(), b.text(), b.factsRead());
        return new LoadResult(book, diagnostics);
    }

    /** The engine id of a pack rule: intel/pack/rule, made unique when a pack repeats an id. */
    private static String uniqueId(String packId, String ruleId, Set<String> used) {
        String base = "intel/" + packId + "/" + (ruleId == null ? "" : ruleId);
        String id = base;
        for (int n = 2; !used.add(id); n++) {
            id = base + "#" + n;
        }
        return id;
    }

    private static Map<String, Object> document(String id, String packId, IntelligencePackSchema.Rule rule) {
        boolean crash = "crash".equals(rule.kind());
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", id);
        doc.put("shows_on", crash ? "crashes" : "issues");
        doc.put("priority", 0);
        doc.put("legacy_rank", 0);
        Map<String, Object> applies = new LinkedHashMap<>();
        applies.put("minecraft", List.of("all versions"));
        applies.put("loader", List.of("all loaders"));
        doc.put("applies_to", applies);
        if (rule.type() == null) {
            doc.put("when", Map.of("any", List.of()));
        } else {
            Map<String, Object> when = new LinkedHashMap<>();
            when.put("fact", crash ? FACT_CRASH_KIND : FACT_ISSUE);
            when.put("equals", rule.type());
            doc.put("when", when);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put(MARK_PACK, packId);
        putIfSet(result, MARK_RULE_ID, rule.id());
        putIfSet(result, MARK_KIND, rule.kind());
        putIfSet(result, MARK_ENABLED_KEY, rule.enabledKey());
        putIfSet(result, MARK_TYPE, rule.type());
        doc.put("result", result);
        Map<String, Object> text = new LinkedHashMap<>();
        putIfSet(text, "summary", rule.summary());
        List<String> steps = new ArrayList<>();
        if (rule.fixSteps() != null) {
            for (String s : rule.fixSteps()) {
                steps.add(s == null ? "" : s);
            }
        }
        text.put("fix_steps", steps);
        doc.put("text", text);
        return doc;
    }

    private static void putIfSet(Map<String, Object> m, String key, String value) {
        if (value != null) {
            m.put(key, value);
        }
    }

    private static String dump(Map<String, Object> doc) {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setWidth(Integer.MAX_VALUE);
        return new Yaml(options).dump(doc);
    }
}
