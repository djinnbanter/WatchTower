package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.LogKnownIssues;
import dev.mcstatus.watchtower.core.collect.LogLineCap;
import dev.mcstatus.watchtower.core.collect.mods.KnownModIds;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LL4 task 14: what a mod-log row says. A recipe or loot table error names the file and often the id that the server
 * does not have. Only those ids are kept ({@code data_files}), never the text of the line. The patterns are places of
 * {@code list.log.mod_errors}. DR twin: web/dr-viewer/analyze/modLogCause.js.
 */
public final class ModLogCause {

    /** The fields of a mod-log row this class writes and reads. */
    public static final List<String> FIELDS =
            List.of("data_files", "data_files_over", "config_file", "mod_loaded", "unproven");

    /**
     * Most files kept per row. It caps the sample only: the true number is the files kept plus
     * {@code data_files_over_count}, and every sentence counts that way.
     */
    static final int MAX_FILES = 40;

    /** Scratch list on a row while it is built: hashes of the files beyond the cap seen so far. Never stored. */
    public static final String OVER_SEEN = "data_files_over_seen";

    private static final int MAX_OVER_SEEN = 2000;

    /** Most file names in a sentence. */
    private static final int MAX_NAMES = 3;

    private static final Set<ModErrorCategory> DATA = Set.of(ModErrorCategory.RECIPE_FORMAT,
            ModErrorCategory.RECIPE_COMPAT, ModErrorCategory.RECIPE_MISSING_ITEM, ModErrorCategory.LOOT_PARSE);

    /** True for a namespace whose ids come from scripts (KubeJS, CraftTweaker). */
    public static boolean isScriptNamespace(String ns) {
        return ns != null && SCRIPTS.contains(ns.toLowerCase(Locale.ROOT));
    }

    /** True for the categories that are about broken data files: recipes and loot tables. */
    public static boolean isDataCategory(String categoryId) {
        for (ModErrorCategory c : DATA) {
            if (c.id().equals(categoryId)) {
                return true;
            }
        }
        return false;
    }

    /** Categories whose sentence states a fact, so the line must be a record of the game or the loader. */
    private static final Set<ModErrorCategory> STATED = Set.of(ModErrorCategory.MOD_LOAD_FAILED,
            ModErrorCategory.MOD_CORRUPT, ModErrorCategory.MOD_VERSION_MISMATCH, ModErrorCategory.SERVER_CONFIG_CORRUPT);

    /** Namespaces whose ids come from scripts. */
    private static final Set<String> SCRIPTS = Set.of("kubejs", "crafttweaker");

    private static final Pattern JSON_ERROR = Pattern.compile("^(?:[\\w$]+\\.)*Json\\w*(?:Exception|Error): ?");

    /** The day at the start of a record: [01Dec2026 10:00:00.000]. */
    private static final Pattern DAY = Pattern.compile("^\\[(\\d{2})([A-Z][a-z]{2})(\\d{4}) ");
    private static final List<String> MONTHS = List.of("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec");

    private static final String TEXT = "text.dradvice.";
    private static final String COMMON = "text.common.";

    private ModLogCause() {
    }

    public static boolean statesAFact(ModErrorCategory category) {
        return category != null && STATED.contains(category);
    }

    /** True when the advice row and the issue row say the words of this class. A client-class row has its own words. */
    public static boolean tells(ModErrorCategory category) {
        return category != null && category != ModErrorCategory.CLIENT_ON_SERVER;
    }

    /** True for an error record of the game, the loader or Mixin, and for a line that starts no record (an exception line). */
    public static boolean isProven(String rawLine) {
        String line = LogLineCap.cap(rawLine);
        if (!LogKnownIssues.isRecordStart(line)) {
            return true;
        }
        ModErrorPatterns p = ModErrorPatterns.active();
        // The record must start with the words itself: the game also logs what a player or a mod said.
        String message = gameMessage(line);
        return message != null && (p.found(ModErrorCategory.LOGGER_ERROR, 7, message) || p.found(ModErrorCategory.LOGGER_ERROR, 8, message));
    }

    /** What an error record of the game, the loader or Mixin says, or null when the line is no such record. */
    public static String gameMessage(String line) {
        ModErrorPatterns p = ModErrorPatterns.active();
        Matcher head = p.match(ModErrorCategory.LOGGER_ERROR, 5, line);
        if (head == null) {
            head = p.match(ModErrorCategory.LOGGER_ERROR, 6, line);
        }
        return head == null ? null : line.substring(head.end());
    }

    /** The config file a config error line names, as a path from the config folder, or null. */
    public static String configFile(ModErrorCategory category, String line) {
        Matcher m = category != ModErrorCategory.SERVER_CONFIG_CORRUPT ? null
                : ModErrorPatterns.active().match(category, 3, LogLineCap.cap(line));
        return m == null ? null : m.group(1);
    }

    record Outside(String text, boolean open) {
    }

    /** The text without what stands in double quotes or braces: that is content of the file. open: it ended inside one. */
    static Outside outside(String text) {
        StringBuilder out = new StringBuilder();
        int depth = 0;
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '\\') {
                    i++;
                } else if (ch == '"') {
                    quoted = false;
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == '{') {
                depth++;
            } else if (ch == '}') {
                depth = Math.max(0, depth - 1);
            } else if (depth == 0) {
                out.append(ch);
            }
        }
        return new Outside(out.toString(), quoted || depth > 0);
    }

    /** The file of a data error record and what the record proves about it. Null when the line is no such record. */
    public static JsonObject read(ModErrorCategory category, String rawLine, KnownModIds known) {
        if (category == null || !DATA.contains(category) || rawLine == null) {
            return null;
        }
        String line = LogLineCap.cap(rawLine);
        ModErrorPatterns p = ModErrorPatterns.active();
        JsonObject out = new JsonObject();
        String rest;
        Matcher recipe = p.match(ModErrorCategory.RECIPE_FORMAT, 3, line);
        Matcher other = recipe == null ? p.match(ModErrorCategory.LOOT_PARSE, 3, line) : null;
        if (recipe != null) {
            rest = line.substring(recipe.end());
            Matcher id = p.match(ModErrorCategory.RECIPE_FORMAT, 4, rest);
            if (id == null) {
                return null;
            }
            out.addProperty("kind", "recipe");
            out.addProperty("file", id.group(1));
            rest = rest.substring(id.end());
        } else if (other != null) {
            rest = line.substring(other.end());
            Matcher id = p.match(ModErrorCategory.LOOT_PARSE, 4, rest);
            if (id == null) {
                return null;
            }
            out.addProperty("kind", words(id.group(1)));
            out.addProperty("file", id.group(2));
            rest = rest.substring(id.end());
        } else {
            return null;
        }
        String day = day(line);
        if (day != null) {
            out.addProperty("day", day);
        }
        Boolean own = known == null ? null : known.has(namespace(Json.str(out, "file", "")));
        if (own != null) {
            out.addProperty("file_mod", own);
        }
        Outside text = outside(JSON_ERROR.matcher(rest).replaceFirst(""));
        List<String> reasons = new ArrayList<>();
        for (String s : p.split(ModErrorCategory.RECIPE_FORMAT, 8, text.text())) {
            if (!s.isBlank()) {
                reasons.add(s.strip());
            }
        }
        // The end of a line that was cut proves nothing, unless the cut is inside the content of the file.
        if (LogLineCap.isCut(rawLine) && !text.open() && !reasons.isEmpty()) {
            reasons.remove(reasons.size() - 1);
        }
        for (String reason : reasons) {
            if (missing(p, reason, out, known)) {
                return out;
            }
        }
        Matcher part = reasons.size() == 1 ? p.match(ModErrorCategory.RECIPE_FORMAT, 5, reasons.get(0)) : null;
        if (part != null) {
            out.addProperty("part", part.group(1));
        } else if (reasons.stream().anyMatch(r -> p.found(ModErrorCategory.RECIPE_FORMAT, 7, r))) {
            out.addProperty("exception", true);
        } else if (!reasons.isEmpty() && reasons.stream().allMatch(r -> p.found(ModErrorCategory.RECIPE_FORMAT, 6, r))) {
            out.addProperty("form", true);
        }
        return out;
    }

    /** The day of a record as 2026-12-01, or null when the record has none. */
    private static String day(String line) {
        Matcher m = DAY.matcher(line);
        int month = m.find() ? MONTHS.indexOf(m.group(2)) + 1 : 0;
        return month == 0 ? null : m.group(3) + "-" + (month < 10 ? "0" : "") + month + "-" + m.group(1);
    }

    private static boolean missing(ModErrorPatterns p, String reason, JsonObject out, KnownModIds known) {
        String kind;
        String id;
        Matcher m = p.match(ModErrorCategory.RECIPE_MISSING_ITEM, 3, reason);
        if (m == null) {
            m = p.match(ModErrorCategory.RECIPE_MISSING_ITEM, 4, reason);
        }
        if (m == null) {
            m = p.match(ModErrorCategory.RECIPE_MISSING_ITEM, 5, reason);
        }
        if (m != null) {
            kind = "element".equals(m.group(1)) ? "entry" : m.group(1);
            id = m.group(2);
        } else {
            m = p.match(ModErrorCategory.RECIPE_MISSING_ITEM, 6, reason);
            if (m == null) {
                return false;
            }
            kind = "item";
            id = m.group(1);
        }
        while (id.endsWith(".")) {
            id = id.substring(0, id.length() - 1);
        }
        out.addProperty("missing_kind", words(kind));
        out.addProperty("missing", id);
        String ns = namespace(id);
        Boolean there = known == null || ModErrorCategory.isVanillaNamespace(ns) ? null : known.has(ns);
        if (there != null) {
            out.addProperty("missing_mod", there);
        }
        return true;
    }

    // ---------------------------------------------------------------- the files of one row

    /** Adds the cause of one line to the files of a row. One file stands once, with the reason that says most. */
    public static void add(JsonObject row, JsonObject cause) {
        add(row, cause, false);
    }

    private static void add(JsonObject row, JsonObject cause, boolean replace) {
        if (cause == null) {
            return;
        }
        if (!row.has("data_files") || !row.get("data_files").isJsonArray()) {
            row.add("data_files", new JsonArray());
        }
        JsonArray files = row.getAsJsonArray("data_files");
        for (int i = 0; i < files.size(); i++) {
            JsonObject f = files.get(i).getAsJsonObject();
            if (Json.str(f, "kind", "").equals(Json.str(cause, "kind", ""))
                    && Json.str(f, "file", "").equals(Json.str(cause, "file", ""))) {
                String day = newest(Json.str(f, "day", ""), Json.str(cause, "day", ""));
                if (replace || saysWhy(cause) > saysWhy(f)) {
                    files.set(i, cause.deepCopy());
                }
                if (!day.isEmpty()) {
                    files.get(i).getAsJsonObject().addProperty("day", day);
                }
                return;
            }
        }
        if (files.size() < MAX_FILES) {
            files.add(cause.deepCopy());
        } else {
            row.addProperty("data_files_over", true);
            // Count each file beyond the cap once, however many of its lines error: a short list of what was seen.
            JsonArray seen = row.has(OVER_SEEN) && row.get(OVER_SEEN).isJsonArray()
                    ? row.getAsJsonArray(OVER_SEEN) : new JsonArray();
            row.add(OVER_SEEN, seen);
            int key = (Json.str(cause, "kind", "") + "|" + Json.str(cause, "file", "")).hashCode();
            boolean known = false;
            for (JsonElement el : seen) {
                if (el.getAsInt() == key) {
                    known = true;
                    break;
                }
            }
            if (!known) {
                if (seen.size() < MAX_OVER_SEEN) {
                    seen.add(key);
                }
                row.addProperty("data_files_over_count", intOf(row, "data_files_over_count") + 1);
            }
        }
    }

    private static int intOf(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsInt() : 0;
    }

    /**
     * How many data files a row stands for: the files kept, the ones beyond the cap, and never fewer than the data
     * lines the row counts. A row from before beta.3 has no count of the ones beyond the cap.
     */
    static int fileCount(JsonObject row, int kept) {
        int data = 0;
        if (row != null) {
            for (Map.Entry<String, JsonElement> e : provenCounts(row).entrySet()) {
                if (isDataCategory(e.getKey())) {
                    data += e.getValue().getAsInt();
                }
            }
        }
        return Math.max(kept + (row == null ? 0 : intOf(row, "data_files_over_count")), data);
    }

    private static String newest(String a, String b) {
        return a.compareTo(b) >= 0 ? a : b;
    }

    /** A missing id says more than the other reasons, and any reason more than none. */
    private static int saysWhy(JsonObject cause) {
        return cause.has("missing") ? 3 : cause.has("part") || cause.has("form") ? 2 : cause.has("exception") ? 1 : 0;
    }

    /**
     * Merges a scanned row into the kept row of the same mod and category: the counts by category, the files, the
     * config file and what is not proven. newer: the scanned row has the newer line, so its reason for a file wins.
     */
    public static void merge(JsonObject kept, JsonObject row, boolean newer) {
        JsonObject cats = new JsonObject();
        for (JsonObject r : List.of(kept, row)) {
            counts(r).entrySet().forEach(e -> cats.addProperty(e.getKey(),
                    (cats.has(e.getKey()) ? cats.get(e.getKey()).getAsInt() : 0) + e.getValue().getAsInt()));
        }
        JsonArray unproven = new JsonArray();
        for (String id : cats.keySet()) {
            if (open(kept, id) && open(row, id)) {
                unproven.add(id);
            }
        }
        if (cats.size() > 0) {
            kept.add("by_category", cats);
        }
        kept.remove("unproven");
        if (!unproven.isEmpty()) {
            kept.add("unproven", unproven);
        }
        if (row.has("data_files") && row.get("data_files").isJsonArray()) {
            row.getAsJsonArray("data_files").forEach(f -> add(kept, f.getAsJsonObject(), newer));
        }
        kept.remove(OVER_SEEN);
        if (Json.bool(row, "data_files_over", false)) {
            kept.addProperty("data_files_over", true);
        }
        if (row.has("data_files_over_count")) {
            kept.addProperty("data_files_over_count", intOf(kept, "data_files_over_count") + intOf(row, "data_files_over_count"));
        }
        ModLogExplainer.merge(kept, row);
        mergePointsAt(kept, row, newer);
        mergeUniqueStrings(kept, row, "top_recipes", 5);
        mergeUniqueStrings(kept, row, "sample_lines", 10);
        if (!Json.bool(row, "boot_only", false)) {
            kept.remove("boot_only");
        }
        for (String key : List.of("config_file", "mod_loaded", "explanation", "worry_level", "action_needed")) {
            if (row.has(key) && !row.get(key).isJsonNull() && (newer || !kept.has(key))) {
                kept.add(key, row.get(key).deepCopy());
            }
        }
    }

    private static void mergeUniqueStrings(JsonObject kept, JsonObject row, String key, int max) {
        boolean hasAny = (kept.has(key) && kept.get(key).isJsonArray())
                || (row.has(key) && row.get(key).isJsonArray());
        if (!hasAny) {
            return;
        }
        java.util.Set<String> unique = new java.util.LinkedHashSet<>();
        for (JsonObject src : List.of(kept, row)) {
            if (!src.has(key) || !src.get(key).isJsonArray()) {
                continue;
            }
            for (JsonElement el : src.getAsJsonArray(key)) {
                if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                    String s = el.getAsString();
                    if (!s.isEmpty()) {
                        unique.add(s);
                        if (unique.size() >= max) {
                            break;
                        }
                    }
                }
            }
            if (unique.size() >= max) {
                break;
            }
        }
        JsonArray merged = new JsonArray();
        unique.forEach(merged::add);
        if ("sample_lines".equals(key) && merged.isEmpty()) {
            return;
        }
        kept.add(key, merged);
    }

    /** No line of the category is proven on this row: it lists the category, or it has none of its lines. */
    private static boolean open(JsonObject row, String categoryId) {
        return unproven(row, categoryId) || !counts(row).has(categoryId);
    }

    /** The counts of a row. Lines that an older version counted in the total only belong to the top category. */
    private static JsonObject counts(JsonObject row) {
        JsonObject cats = row.has("by_category") && row.get("by_category").isJsonObject()
                ? row.getAsJsonObject("by_category").deepCopy() : new JsonObject();
        String top = Json.str(row, "top_category", null);
        int total = row.has("total") ? row.get("total").getAsInt() : 1;
        int counted = 0;
        for (Map.Entry<String, JsonElement> e : cats.entrySet()) {
            counted += e.getValue().getAsInt();
        }
        if (top != null && total > counted) {
            cats.addProperty(top, total - counted + (cats.has(top) ? cats.get(top).getAsInt() : 0));
        }
        return cats;
    }

    /** True when a row has lines of the category and none is a record of the game or the loader. */
    public static boolean unproven(JsonObject row, String categoryId) {
        if (row == null || !row.has("unproven") || !row.get("unproven").isJsonArray()) {
            return false;
        }
        for (JsonElement e : row.getAsJsonArray("unproven")) {
            if (e.isJsonPrimitive() && e.getAsString().equals(categoryId)) {
                return true;
            }
        }
        return false;
    }

    /** The counts of a row without the categories that no line proves. */
    public static JsonObject provenCounts(JsonObject row) {
        JsonObject out = counts(row);
        for (String id : List.copyOf(out.keySet())) {
            if (unproven(row, id)) {
                out.remove(id);
            }
        }
        return out;
    }

    /**
     * The category a row is told with, in all places. What is proven goes first. A serious category leads, the most
     * serious one first. Else the one with the most lines leads. An access transformer line is serious only beside other errors,
     * so it leads by its lines. Null when the row counts no known category. Twin: leading in modIssueAdvisor.js.
     */
    public static ModErrorCategory leading(JsonObject row) {
        JsonObject cats = provenCounts(row);
        ModErrorCategory best = lead(cats);
        return best != null ? best : lead(counts(row));
    }

    private static ModErrorCategory lead(JsonObject cats) {
        ModErrorCategory best = null;
        int bestSerious = -1;
        int bestCount = 0;
        for (ModErrorCategory cat : ModErrorCategory.values()) {
            int count = cats.has(cat.id()) ? cats.get(cat.id()).getAsInt() : 0;
            if (count <= 0) {
                continue;
            }
            int serious = cat.severityRank() >= 4 && cat != ModErrorCategory.MOD_VERSION_MISMATCH ? cat.severityRank() : 0;
            if (best == null || serious > bestSerious || (serious == bestSerious
                    && (count > bestCount || (count == bestCount && cat.severityRank() > best.severityRank())))) {
                best = cat;
                bestSerious = serious;
                bestCount = count;
            }
        }
        return best;
    }

    /** The cache keeps a row per mod and category. Here a mod has one row. Client-class rows stay as they are. */
    public static List<JsonObject> oneRowPerMod(JsonArray rows) {
        Map<String, List<JsonObject>> byMod = new LinkedHashMap<>();
        for (JsonElement el : rows) {
            if (el.isJsonObject()) {
                JsonObject row = el.getAsJsonObject();
                String mod = Json.str(row, "mod_id", "");
                String key = mod.isBlank() || ModErrorCategory.isClientOnlyRow(row) ? "#" + byMod.size() : "m" + mod;
                byMod.computeIfAbsent(key, k -> new ArrayList<>()).add(row);
            }
        }
        return byMod.values().stream().map(list -> list.size() == 1 ? list.get(0) : oneRow(list)).toList();
    }

    private static JsonObject oneRow(List<JsonObject> rows) {
        List<JsonObject> order = new ArrayList<>(rows);
        order.sort(Comparator.comparingLong(ModLogCause::lastSeen));
        JsonObject out = order.get(0).deepCopy();
        for (JsonObject row : order.subList(1, order.size())) {
            merge(out, row, true);
            out.addProperty("total", total(out) + total(row));
            if (lastSeen(row) > lastSeen(out)) {
                out.add("last_seen_epoch", row.get("last_seen_epoch").deepCopy());
            }
            if (!Json.bool(row, "boot_only", false)) {
                out.remove("boot_only");
            }
        }
        ModLogExplainer.stamp(out, null, null);
        ModErrorCategory lead = leading(out);
        if (lead != null) {
            out.addProperty("top_category", lead.id());
            out.addProperty("category_label", lead.briefLabel());
            out.addProperty("category_title", lead.title());
            for (JsonObject row : order) {
                for (String key : List.of("sample_line", "sample_lines", "top_recipes")) {
                    if (lead == leading(row) && row.has(key)) {
                        out.add(key, row.get(key).deepCopy());
                    }
                }
            }
        }
        return out;
    }

    private static long lastSeen(JsonObject row) {
        return row.has("last_seen_epoch") ? row.get("last_seen_epoch").getAsLong() : 0L;
    }

    private static int total(JsonObject row) {
        return row.has("total") ? row.get("total").getAsInt() : 1;
    }

    /** True when a row counts lines of another category beside this one. */
    public static boolean hasOtherErrors(JsonObject byCategory, String categoryId) {
        if (byCategory != null) {
            for (Map.Entry<String, JsonElement> e : byCategory.entrySet()) {
                if (!e.getKey().equals(categoryId) && e.getValue().isJsonPrimitive() && e.getValue().getAsInt() > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- the words

    private static List<JsonObject> files(ModErrorCategory category, JsonObject row) {
        List<JsonObject> out = new ArrayList<>();
        if (category != null && DATA.contains(category) && row != null && row.has("data_files")
                && row.get("data_files").isJsonArray()) {
            for (JsonElement f : row.getAsJsonArray("data_files")) {
                if (f.isJsonObject() && f.getAsJsonObject().has("file")) {
                    out.add(f.getAsJsonObject());
                }
            }
        }
        return out;
    }

    private static String reason(JsonObject f) {
        return f.has("missing") ? "missing" : f.has("part") ? "part" : f.has("form") ? "form"
                : f.has("exception") ? "exception" : "none";
    }

    private static Map<String, Object> values(JsonObject f) {
        return RulebookText.values(
                "kind", Json.str(f, "kind", ""),
                "file", Json.str(f, "file", ""),
                "missing_kind", Json.str(f, "missing_kind", ""),
                "missing", Json.str(f, "missing", ""),
                "missing_mod", namespace(Json.str(f, "missing", "")),
                "part", Json.str(f, "part", ""),
                "file_mod", namespace(Json.str(f, "file", "")));
    }

    private record Words(String why, List<String> steps) {
    }

    private static boolean same(JsonObject a, JsonObject b, String field) {
        return Objects.equals(Json.str(a, field, null), Json.str(b, field, null));
    }

    /** The sentence with the day of its newest line, so it does not say that the file still fails. */
    private static String dated(String why, List<JsonObject> list, String name) {
        String day = list.stream().map(f -> Json.str(f, "day", "")).reduce("", ModLogCause::newest);
        return day.isEmpty() ? why : why + " " + say(name, RulebookText.values("day", day));
    }

    private static Words dataWords(List<JsonObject> list, boolean over, int total) {
        JsonObject first = list.get(0);
        Map<String, Object> v = values(first);
        String ns = namespace(Json.str(first, "file", ""));
        boolean vanilla = ModErrorCategory.isVanillaNamespace(ns);
        boolean loaded = Json.bool(first, "file_mod", false) && !vanilla && !SCRIPTS.contains(ns);
        String reason = reason(first);
        if (list.size() == 1 && !over) {
            String second = "missing".equals(reason) ? missingStep(first, v) : null;
            if (second == null) {
                second = say("missing".equals(reason) ? "data_step_game"
                        : loaded && ("form".equals(reason) || "part".equals(reason)) ? "data_step_form" : "data_step_line", v);
            }
            return new Words(dated(say("data_why_" + reason, v), list, "data_day"), List.of(say("data_step_ok", v), second,
                    say(vanilla ? "data_step_from_game" : SCRIPTS.contains(ns) ? "data_step_from_script"
                            : loaded ? "data_step_from" : "data_step_from_any", v)));
        }
        String shown = String.join(", ", list.stream().limit(MAX_NAMES).map(f -> Json.str(f, "file", "")).toList());
        int more = list.size() - MAX_NAMES;
        String names = more > 0 && !over
                ? say("data_names_more", RulebookText.values("names", shown, "more", more)) : shown;
        boolean same = !over && list.stream().allMatch(f -> reason(f).equals(reason)
                && same(f, first, "missing") && same(f, first, "missing_kind") && same(f, first, "part"));
        Map<String, Object> all = RulebookText.values("count", over ? Math.max(total, list.size()) : list.size(), "names", names,
                "missing_kind", v.get("missing_kind"), "missing", v.get("missing"), "part", v.get("part"));
        String second;
        if (same) {
            second = "missing".equals(reason) ? missingStep(first, v) : null;
            if (second == null) {
                second = say("data_step_lines", RulebookText.values());
            }
        } else {
            second = say("data_step_mixed", RulebookText.values());
        }
        boolean oneNamespace = loaded && list.stream().allMatch(f -> namespace(Json.str(f, "file", "")).equals(ns));
        return new Words(dated(say(over ? "data_many_over" : same ? "data_many_" + reason : "data_many_mixed", all), list, "data_day_many"),
                List.of(say("data_step_ok_many", RulebookText.values()), second,
                        say(oneNamespace ? "data_step_from_many" : "data_step_from_many_any", v)));
    }

    /** What to check about a missing id, or null for an id with a namespace of the game. */
    private static String missingStep(JsonObject f, Map<String, Object> v) {
        String ns = namespace(Json.str(f, "missing", ""));
        if (ModErrorCategory.isVanillaNamespace(ns)) {
            return null;
        }
        return say(SCRIPTS.contains(ns) ? "data_step_script" : !f.has("missing_mod") ? "data_step_check"
                : Json.bool(f, "missing_mod", false) ? "data_step_match" : "data_step_add", v);
    }

    /** The sentence of a mod-log row. It never holds text of the log line. */
    public static String issueWhy(String modId, ModErrorCategory category, JsonObject row, boolean quiet) {
        List<JsonObject> files = files(category, row);
        if (!files.isEmpty()) {
            return dataWords(files, Json.bool(row, "data_files_over", false), fileCount(row, files.size())).why();
        }
        String file = row == null ? null : Json.str(row, "config_file", null);
        Map<String, Object> v = RulebookText.values("mod", modId, "file", file == null ? "" : file);
        String group = group(category, row);
        if (quiet && "version".equals(group)) {
            return say("why_version_mismatch_alone", v);
        }
        if ("engine".equals(group)) {
            return RulebookText.say(COMMON + "engine_packaging_why", v);
        }
        return say("config".equals(group) && file != null ? "log_why_config_file" : "log_why_" + group, v);
    }

    /** Three steps of a mod-log row. */
    public static List<String> issueSteps(String modId, ModErrorCategory category, JsonObject row, boolean quiet) {
        List<JsonObject> files = files(category, row);
        if (!files.isEmpty()) {
            return dataWords(files, Json.bool(row, "data_files_over", false), fileCount(row, files.size())).steps();
        }
        String file = row == null ? null : Json.str(row, "config_file", null);
        Map<String, Object> v = RulebookText.values("mod", modId, "file", file == null ? "" : file);
        String group = group(category, row);
        if (quiet && "version".equals(group)) {
            return List.of(say("log_step_ok", v), say("log_step_keep", v), say("fix_version_mismatch_alone", v));
        }
        // The loader names the mod itself on these lines. Any other name can be the front of an id.
        boolean named = (row != null && Json.bool(row, "mod_loaded", false)) || "corrupt".equals(group)
                || "version".equals(group);
        String author = say(named ? "log_step_author" : "log_step_ask", v);
        String match = say(named ? "log_step_match" : "log_step_match_any", v);
        return switch (group) {
            case "load" -> List.of(say("log_step_load", v), match, author);
            case "version" -> List.of(say("log_step_look_backup", v), match, author);
            case "corrupt" -> List.of(say("log_step_corrupt", v), match, author);
            case "config" -> file != null
                    ? List.of(say("log_step_config", v), say("log_step_config_move", v), say("log_step_config_again", v))
                    : List.of(say("log_step_config_read", v), say("log_step_config_none", v), say("log_step_config_fix", v));
            case "engine" -> List.of(say("log_step_backup", v), say("mod_fix_engine_packaging", v), say("log_step_start", v));
            case "kubejs" -> List.of(say("log_step_look", v), say("log_step_kubejs", v), say("log_step_ok", v));
            default -> List.of(say("log_step_look", v), say("log_step_ok", v), author);
        };
    }

    /** Three steps of a critical entry that says no more than that. They never say that nothing has to be done. */
    public static List<String> criticalSteps() {
        Map<String, Object> v = RulebookText.values();
        return List.of(say("log_step_look_backup", v), say("log_step_match_any", v), say("log_step_ask", v));
    }

    private static String group(ModErrorCategory category, JsonObject row) {
        if (category == null || unproven(row, category.id())) {
            return category == null ? "error" : "line";
        }
        return switch (category) {
            case MOD_LOAD_FAILED -> "load";
            case MOD_VERSION_MISMATCH -> "version";
            case MOD_CORRUPT -> "corrupt";
            case SERVER_CONFIG_CORRUPT -> "config";
            case ENGINE_PACKAGING -> "engine";
            case KUBEJS_SCRIPT -> "kubejs";
            case LOGGER_ERROR -> "error";
            default -> "line";
        };
    }

    private static String say(String name, Map<String, Object> values) {
        // text-ids: text.dradvice.data_why_missing, text.dradvice.data_why_part, text.dradvice.data_why_form
        // text-ids: text.dradvice.data_why_exception, text.dradvice.data_why_none, text.dradvice.data_names_more
        // text-ids: text.dradvice.data_many_missing, text.dradvice.data_many_part, text.dradvice.data_many_form
        // text-ids: text.dradvice.data_many_exception, text.dradvice.data_many_none, text.dradvice.data_many_mixed
        // text-ids: text.dradvice.data_many_over, text.dradvice.data_each_missing, text.dradvice.data_each_part
        // text-ids: text.dradvice.data_each_form, text.dradvice.data_each_exception, text.dradvice.data_each_none
        // text-ids: text.dradvice.data_each_rest, text.dradvice.data_step_ok, text.dradvice.data_step_ok_many
        // text-ids: text.dradvice.data_step_add, text.dradvice.data_step_match, text.dradvice.data_step_check
        // text-ids: text.dradvice.data_step_script, text.dradvice.data_step_game, text.dradvice.data_step_form
        // text-ids: text.dradvice.data_step_line, text.dradvice.data_step_lines, text.dradvice.data_step_mixed, text.dradvice.data_step_from
        // text-ids: text.dradvice.data_step_from_any, text.dradvice.data_step_from_script, text.dradvice.data_step_from_game
        // text-ids: text.dradvice.data_step_from_many, text.dradvice.data_step_from_many_any, text.dradvice.log_why_error
        // text-ids: text.dradvice.log_why_line, text.dradvice.log_why_kubejs, text.dradvice.log_why_load
        // text-ids: text.dradvice.log_why_version, text.dradvice.log_why_corrupt, text.dradvice.log_why_config
        // text-ids: text.dradvice.log_why_config_file, text.common.engine_packaging_why, text.dradvice.log_step_look
        // text-ids: text.dradvice.log_step_look_backup, text.dradvice.log_step_ok, text.dradvice.log_step_author
        // text-ids: text.dradvice.log_step_ask, text.dradvice.log_step_kubejs, text.dradvice.log_step_load
        // text-ids: text.dradvice.log_step_match, text.dradvice.log_step_match_any, text.dradvice.log_step_corrupt
        // text-ids: text.dradvice.log_step_start, text.dradvice.log_step_config, text.dradvice.log_step_config_move
        // text-ids: text.dradvice.log_step_config_again, text.dradvice.log_step_config_read
        // text-ids: text.dradvice.log_step_config_none, text.dradvice.log_step_config_fix
        // text-ids: text.dradvice.log_step_backup, text.dradvice.log_step_keep, text.dradvice.data_day, text.dradvice.data_day_many
        return RulebookText.say(TEXT + name, values);
    }

    /** The namespace of an id, lower case, or "" when the id has none. */
    public static String namespaceOf(String id) {
        return id == null ? "" : namespace(id);
    }

    /** Rows of {@code points_at} at most; the rest is counted in {@code points_at_more}. */
    public static final int POINTS_AT_CAP = 50;

    /**
     * Writes {@code points_at} (mod_id, installed, lines; most lines first) and, past the cap, {@code points_at_more},
     * from lines per mod namespace. Nothing is written when no line names a mod.
     */
    public static void putPointsAt(JsonObject row, Map<String, Integer> lines, KnownModIds known) {
        row.remove("points_at");
        row.remove("points_at_more");
        List<Map.Entry<String, Integer>> sorted = lines.entrySet().stream().filter(e -> e.getValue() > 0)
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .toList();
        if (sorted.isEmpty()) {
            return;
        }
        JsonArray out = new JsonArray();
        int more = 0;
        for (int i = 0; i < sorted.size(); i++) {
            Map.Entry<String, Integer> e = sorted.get(i);
            if (i >= POINTS_AT_CAP) {
                more += e.getValue();
                continue;
            }
            JsonObject p = new JsonObject();
            p.addProperty("mod_id", e.getKey());
            p.addProperty("installed", known != null && Boolean.TRUE.equals(known.has(e.getKey())));
            p.addProperty("lines", e.getValue());
            out.add(p);
        }
        row.add("points_at", out);
        if (more > 0) {
            row.addProperty("points_at_more", more);
        }
    }

    /** Adds the {@code points_at} of {@code row} to {@code kept}; installed comes from the newer row. */
    private static void mergePointsAt(JsonObject kept, JsonObject row, boolean newer) {
        if (!row.has("points_at") || !row.get("points_at").isJsonArray()) {
            return;
        }
        Map<String, Integer> lines = new LinkedHashMap<>();
        Map<String, Boolean> installed = new HashMap<>();
        for (JsonObject r : newer ? List.of(kept, row) : List.of(row, kept)) {
            if (!r.has("points_at") || !r.get("points_at").isJsonArray()) {
                continue;
            }
            for (JsonElement el : r.getAsJsonArray("points_at")) {
                if (el.isJsonObject()) {
                    JsonObject p = el.getAsJsonObject();
                    String id = Json.str(p, "mod_id", "");
                    if (!id.isEmpty()) {
                        lines.merge(id, intOf(p, "lines"), Integer::sum);
                        installed.put(id, Json.bool(p, "installed", false));
                    }
                }
            }
        }
        int more = intOf(kept, "points_at_more") + intOf(row, "points_at_more");
        putPointsAt(kept, lines, null);
        // No line with a count (an empty list or only zeros): putPointsAt wrote no list.
        JsonArray merged = kept.has("points_at") && kept.get("points_at").isJsonArray() ? kept.getAsJsonArray("points_at") : new JsonArray();
        for (JsonElement el : merged) {
            JsonObject p = el.getAsJsonObject();
            p.addProperty("installed", installed.getOrDefault(Json.str(p, "mod_id", ""), false));
        }
        more += intOf(kept, "points_at_more");
        kept.remove("points_at_more");
        if (more > 0) {
            kept.addProperty("points_at_more", more);
        }
    }

    private static String namespace(String id) {
        int at = id.indexOf(':');
        return at < 0 ? "" : id.substring(0, at).toLowerCase(Locale.ROOT);
    }

    private static String words(String path) {
        return path.replace('_', ' ').replace('/', ' ');
    }
}
