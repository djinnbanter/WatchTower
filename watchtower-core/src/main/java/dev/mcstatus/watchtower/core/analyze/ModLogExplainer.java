package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.KnownModIds;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The mod error explainer (beta.3). Each row of {@code mod_log_errors} gets one reason, a verdict and a short sentence,
 * so the Startup page, Mods, the digest and Issues all say the same thing about a mod.
 *
 * <p>Reason kinds ({@code reason_kind}):
 * <ul>
 *   <li>{@code extras_missing_mod}: an installed mod ships files for a mod the server does not have. The game skips them.</li>
 *   <li>{@code leftover_files}: files of an installed mod name an item that mod no longer has.</li>
 *   <li>{@code broken_recipe}: a recipe or loot table that could not load, with no missing item to blame.</li>
 *   <li>{@code version_mismatch}: one installed mod names something another installed mod does not have.</li>
 *   <li>{@code jar_packaging}: a mod lists a file (an access transformer) that its jar does not hold.</li>
 *   <li>{@code pack_missing_mod}: a data pack or script of the owner names a mod that is not installed.</li>
 *   <li>{@code real_problem}: any other error line.</li>
 *   <li>{@code client_code}: client-only code loaded on the dedicated server.</li>
 * </ul>
 * Verdicts ({@code verdict}): {@code nothing_to_do}, {@code tell_author}, {@code fix_this}.
 *
 * <p>A row keeps the true count per reason in {@code reason_counts} (lines, summed when rows merge) and, per reason, how
 * many lines name each other mod in {@code reason_groups}. {@link #stamp} turns those into the fields a page reads.
 * The words are in {@code rulebook/text/explainer.yaml}; the table of compat mods is {@code list.mods.compat_namespaces}.
 */
public final class ModLogExplainer {

    public static final String EXTRAS_MISSING_MOD = "extras_missing_mod";
    public static final String LEFTOVER_FILES = "leftover_files";
    public static final String BROKEN_RECIPE = "broken_recipe";
    public static final String VERSION_MISMATCH = "version_mismatch";
    public static final String JAR_PACKAGING = "jar_packaging";
    public static final String PACK_MISSING_MOD = "pack_missing_mod";
    public static final String REAL_PROBLEM = "real_problem";
    public static final String CLIENT_CODE = "client_code";

    public static final String NOTHING_TO_DO = "nothing_to_do";
    public static final String TELL_AUTHOR = "tell_author";
    public static final String FIX_THIS = "fix_this";

    /** The list of the rulebook that names compat mods: items are {@code namespace|name}. */
    public static final String COMPAT_LIST = "list.mods.compat_namespaces";

    /** Most mod names in a sentence. */
    private static final int MAX_NAMES = 4;

    private static final String TEXT = "text.explainer.";

    private static final Pattern UNKNOWN_THING = Pattern.compile(
            "Unknown (?:block|item|entity|fluid|biome)\\b[^a-z0-9_]*([a-z0-9_.-]+):[a-z0-9_/.-]+", Pattern.CASE_INSENSITIVE);

    /** What the explainer says about one line. A null kind: the line is no problem now and is not counted. */
    public record Reason(String kind, String group) {
        static final Reason STALE = new Reason(null, null);
    }

    /** The server's own item registry, when the platform gives one. True: the id exists. Null: not known. */
    public interface ItemRegistry {
        Boolean has(String id);
    }

    private static final AtomicReference<ItemRegistry> REGISTRY = new AtomicReference<>();

    private ModLogExplainer() {
    }

    /** Installs the server's item registry (the loader module does this once the server has started). Null removes it. */
    public static void setItemRegistry(ItemRegistry registry) {
        REGISTRY.set(registry);
    }

    // ---------------------------------------------------------------- the compat table

    private record Compat(Map<String, String> names, List<String> byLength) {
    }

    private record CachedCompat(Rulebook book, Compat table) {
    }

    private static final AtomicReference<CachedCompat> COMPAT = new AtomicReference<>();

    private static Compat compat() {
        Rulebook book = RulebookHolder.current().current();
        CachedCompat c = COMPAT.get();
        if (c != null && c.book() == book) {
            return c.table();
        }
        Map<String, String> names = new LinkedHashMap<>();
        List<String> items = book.lists().get(COMPAT_LIST);
        if (items != null) {
            for (String item : items) {
                int bar = item == null ? -1 : item.indexOf('|');
                if (bar > 0) {
                    names.put(item.substring(0, bar).strip().toLowerCase(Locale.ROOT), item.substring(bar + 1).strip());
                }
            }
        }
        List<String> order = new ArrayList<>(names.keySet());
        order.sort(Comparator.comparingInt(String::length).reversed());
        Compat built = new Compat(Map.copyOf(names), List.copyOf(order));
        COMPAT.set(new CachedCompat(book, built));
        return built;
    }

    /** The name the rulebook gives a compat namespace, or null. */
    public static String compatName(String namespace) {
        return namespace == null ? null : compat().names().get(namespace.toLowerCase(Locale.ROOT));
    }

    /**
     * The compat namespace that an id names inside its path, as whole words: {@code track_byg_embur} names {@code byg},
     * {@code track_natures_spirit_willow} names {@code natures_spirit}. Null when none. The namespace of the id itself is
     * skipped: a mod does not ship compat files for itself.
     */
    static String compatIn(String id) {
        if (id == null) {
            return null;
        }
        int at = id.indexOf(':');
        String own = at < 0 ? "" : id.substring(0, at).toLowerCase(Locale.ROOT);
        String path = "_" + (at < 0 ? id : id.substring(at + 1)).toLowerCase(Locale.ROOT).replace('/', '_').replace('.', '_') + "_";
        for (String key : compat().byLength()) {
            if (!key.equals(own) && path.contains("_" + key + "_")) {
                return key;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- one line

    /**
     * What one error line is. {@code cause} is what {@link ModLogCause#read} found (null for a line that is no data
     * file). {@code partner} is the other mod a mismatch line names, or null.
     */
    public static Reason ofLine(ModErrorCategory category, JsonObject cause, String line, String modId, String partner,
                                KnownModIds known) {
        if (category == null) {
            return new Reason(REAL_PROBLEM, null);
        }
        if (category == ModErrorCategory.CLIENT_ON_SERVER) {
            return new Reason(CLIENT_CODE, null);
        }
        if (ModLogCause.isDataCategory(category.id())) {
            return ofData(category, cause, known);
        }
        if (category == ModErrorCategory.MOD_VERSION_MISMATCH) {
            if (line != null && line.toLowerCase(Locale.ROOT).contains("access transformer")) {
                return new Reason(JAR_PACKAGING, null);
            }
            return new Reason(VERSION_MISMATCH, partner == null || partner.isBlank() ? null : partner.toLowerCase(Locale.ROOT));
        }
        if (category == ModErrorCategory.LOGGER_ERROR && line != null) {
            Matcher m = UNKNOWN_THING.matcher(line);
            if (m.find()) {
                String ns = m.group(1).toLowerCase(Locale.ROOT);
                boolean other = !ns.equals(modId == null ? "" : modId.toLowerCase(Locale.ROOT));
                if (other && !ModErrorCategory.isVanillaNamespace(ns) && Boolean.TRUE.equals(known == null ? null : known.has(ns))) {
                    return new Reason(VERSION_MISMATCH, ns);
                }
            }
        }
        return new Reason(REAL_PROBLEM, null);
    }

    private static Reason ofData(ModErrorCategory category, JsonObject cause, KnownModIds known) {
        String missing = cause == null ? null : Json.str(cause, "missing", null);
        if (missing == null || missing.isBlank()) {
            return new Reason(BROKEN_RECIPE, null);
        }
        String ns = namespaceOf(missing);
        ItemRegistry registry = REGISTRY.get();
        if (registry != null && "item".equals(Json.str(cause, "missing_kind", "")) && Boolean.TRUE.equals(registry.has(missing))) {
            return Reason.STALE;
        }
        String fileNs = namespaceOf(Json.str(cause, "file", ""));
        // The file is not a mod's when the scan checked its namespace and found no mod, or a script made it.
        boolean ownPack = ModLogCause.isScriptNamespace(fileNs) || (cause.has("file_mod") && !Json.bool(cause, "file_mod", false));
        if (ModErrorCategory.isVanillaNamespace(ns)) {
            return new Reason(category == ModErrorCategory.LOOT_PARSE ? LEFTOVER_FILES : BROKEN_RECIPE, null);
        }
        Boolean installed = cause.has("missing_mod") ? Boolean.valueOf(Json.bool(cause, "missing_mod", false))
                : (known == null ? null : known.has(ns));
        if (ownPack) {
            // The owner's own data pack or a script. Install the mod, or fix the file.
            return Boolean.FALSE.equals(installed) ? new Reason(PACK_MISSING_MOD, ns) : new Reason(BROKEN_RECIPE, null);
        }
        if (Boolean.FALSE.equals(installed)) {
            return new Reason(EXTRAS_MISSING_MOD, ns);
        }
        String compat = compatIn(missing);
        if (compat != null && !Boolean.TRUE.equals(known == null ? null : known.has(compat))) {
            return new Reason(EXTRAS_MISSING_MOD, compat);
        }
        return new Reason(LEFTOVER_FILES, null);
    }

    // ---------------------------------------------------------------- counts on a row

    /** Counts one line on a row (a mod-log row while it is built). */
    public static void count(JsonObject row, Reason reason) {
        if (row == null || reason == null) {
            return;
        }
        // A stale line adds no count, but it still marks the row as built by beta.3 (an empty object), so stamp
        // never reads it as an old row.
        JsonObject counts = object(row, "reason_counts");
        if (reason.kind() == null) {
            return;
        }
        counts.addProperty(reason.kind(), intOf(counts, reason.kind(), 0) + 1);
        if (reason.group() != null) {
            JsonObject groups = object(object(row, "reason_groups"), reason.kind());
            groups.addProperty(reason.group(), intOf(groups, reason.group(), 0) + 1);
        }
    }

    /** Adds the counts of one row to another (the cache merges a scanned row into the kept row of the same mod). */
    public static void merge(JsonObject kept, JsonObject row) {
        if (row.has("reason_counts") && row.get("reason_counts").isJsonObject()) {
            JsonObject counts = object(kept, "reason_counts");
            row.getAsJsonObject("reason_counts").entrySet().forEach(e -> counts.addProperty(e.getKey(),
                    intOf(counts, e.getKey(), 0) + e.getValue().getAsInt()));
        }
        if (row.has("reason_groups") && row.get("reason_groups").isJsonObject()) {
            JsonObject groups = object(kept, "reason_groups");
            for (Map.Entry<String, JsonElement> kind : row.getAsJsonObject("reason_groups").entrySet()) {
                JsonObject into = object(groups, kind.getKey());
                kind.getValue().getAsJsonObject().entrySet().forEach(e -> into.addProperty(e.getKey(),
                        intOf(into, e.getKey(), 0) + e.getValue().getAsInt()));
            }
        }
    }

    private static int intOf(JsonObject o, String key, int dflt) {
        return o != null && o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsInt() : dflt;
    }

    private static JsonObject object(JsonObject parent, String key) {
        if (!parent.has(key) || !parent.get(key).isJsonObject()) {
            parent.add(key, new JsonObject());
        }
        return parent.getAsJsonObject(key);
    }

    // ---------------------------------------------------------------- the fields a page reads

    /** The verdict of a reason kind. */
    public static String verdictOf(String kind) {
        return switch (kind) {
            case EXTRAS_MISSING_MOD, LEFTOVER_FILES, JAR_PACKAGING, CLIENT_CODE -> NOTHING_TO_DO;
            case BROKEN_RECIPE, VERSION_MISMATCH -> TELL_AUTHOR;
            default -> FIX_THIS;
        };
    }

    private static int rank(String verdict) {
        return switch (verdict) {
            case FIX_THIS -> 2;
            case TELL_AUTHOR -> 1;
            default -> 0;
        };
    }

    /**
     * Writes the explainer fields on a row: {@code reason_kind}, {@code reason_title}, {@code reason}, {@code verdict},
     * {@code verdict_label} (the leading reason), {@code reasons} (every reason with its count and the mods it names)
     * and {@code display_name} (when names knows the mod). Safe to run again: it only reads {@code reason_counts} and
     * {@code reason_groups}; a row from before beta.3 has them made from its stored data files and categories.
     *
     * @param known the mods of the server, or null
     * @param names mod id to the name the owner knows it by, or null
     */
    public static void stamp(JsonObject row, KnownModIds known, Function<String, String> names) {
        if (row == null) {
            return;
        }
        String modId = Json.str(row, "mod_id", "");
        JsonObject counts = row.has("reason_counts") && row.get("reason_counts").isJsonObject()
                ? row.getAsJsonObject("reason_counts") : null;
        JsonObject groups = row.has("reason_groups") && row.get("reason_groups").isJsonObject()
                ? row.getAsJsonObject("reason_groups") : new JsonObject();
        if (counts == null) {
            JsonObject[] made = legacy(row, known);
            counts = made[0];
            groups = made[1];
            if (counts.size() > 0) {
                // Kept on the row, so a later merge adds to what the row already had.
                row.add("reason_counts", counts);
                if (groups.size() > 0) {
                    row.add("reason_groups", groups);
                }
            }
        }
        if (counts.size() == 0) {
            return;
        }
        String mod = displayName(modId, row, names);
        List<JsonObject> reasons = new ArrayList<>();
        for (Map.Entry<String, JsonElement> e : counts.entrySet()) {
            int n = e.getValue().getAsInt();
            if (n <= 0) {
                continue;
            }
            String kind = e.getKey();
            JsonObject r = new JsonObject();
            r.addProperty("reason_kind", kind);
            r.addProperty("reason_title", text("title." + kind));
            r.addProperty("count", n);
            r.addProperty("verdict", verdictOf(kind));
            r.addProperty("verdict_label", text("verdict." + verdictOf(kind)));
            List<JsonObject> with = with(groups.has(kind) && groups.get(kind).isJsonObject() ? groups.getAsJsonObject(kind) : null, names);
            if (!with.isEmpty()) {
                JsonArray arr = new JsonArray();
                with.forEach(arr::add);
                r.add("with", arr);
            }
            r.addProperty("reason", sentence(kind, mod, n, with));
            reasons.add(r);
        }
        if (reasons.isEmpty()) {
            return;
        }
        reasons.sort(Comparator.<JsonObject>comparingInt(r -> rank(Json.str(r, "verdict", NOTHING_TO_DO))).reversed()
                .thenComparing(Comparator.<JsonObject>comparingInt(r -> intOf(r, "count", 0)).reversed()));
        JsonObject lead = reasons.get(0);
        row.addProperty("reason_kind", Json.str(lead, "reason_kind", REAL_PROBLEM));
        row.addProperty("reason_title", Json.str(lead, "reason_title", ""));
        row.addProperty("reason", Json.str(lead, "reason", ""));
        row.addProperty("verdict", Json.str(lead, "verdict", NOTHING_TO_DO));
        row.addProperty("verdict_label", Json.str(lead, "verdict_label", ""));
        JsonArray all = new JsonArray();
        reasons.forEach(all::add);
        row.add("reasons", all);
        if (names != null && !row.has("display_name")) {
            String name = clean(names.apply(modId));
            if (name != null && !name.isBlank()) {
                row.addProperty("display_name", name);
            }
        }
    }

    private static final Pattern MC_SUFFIX = Pattern.compile("\\s+1\\.\\d{2}(?:\\.\\d+)?$");

    /** A mod list may name a mod with its Minecraft version ("... Rails 1.21.1"). The owner knows it without. */
    static String clean(String name) {
        return name == null ? null : MC_SUFFIX.matcher(name.strip()).replaceFirst("");
    }

    private static String displayName(String modId, JsonObject row, Function<String, String> names) {
        String name = names == null ? null : clean(names.apply(modId));
        if (name != null && !name.isBlank()) {
            return name;
        }
        String own = Json.str(row, "display_name", null);
        return own != null && !own.isBlank() ? own : modId;
    }

    private static List<JsonObject> with(JsonObject groups, Function<String, String> names) {
        List<JsonObject> out = new ArrayList<>();
        if (groups == null) {
            return out;
        }
        for (Map.Entry<String, JsonElement> e : groups.entrySet()) {
            JsonObject g = new JsonObject();
            g.addProperty("namespace", e.getKey());
            String name = compatName(e.getKey());
            if (name == null && names != null) {
                name = clean(names.apply(e.getKey()));
            }
            g.addProperty("name", name == null || name.isBlank() ? e.getKey() : name);
            g.addProperty("count", e.getValue().getAsInt());
            out.add(g);
        }
        out.sort(Comparator.<JsonObject>comparingInt(g -> intOf(g, "count", 0)).reversed()
                .thenComparing(g -> Json.str(g, "name", "")));
        return out;
    }

    private static String sentence(String kind, String mod, int count, List<JsonObject> with) {
        String names = joinNames(with);
        boolean named = !with.isEmpty();
        String id = switch (kind) {
            case EXTRAS_MISSING_MOD -> named ? "extras_missing_mod" : "extras_missing_mod_any";
            case VERSION_MISMATCH -> named ? "version_mismatch" : "version_mismatch_any";
            case PACK_MISSING_MOD -> named ? "pack_missing_mod" : "real_problem";
            default -> kind;
        };
        return RulebookText.say(TEXT + "reason." + id, RulebookText.values("mod", mod, "count", count, "names", names));
    }

    private static String joinNames(List<JsonObject> with) {
        List<String> shown = new ArrayList<>();
        for (int i = 0; i < with.size() && i < MAX_NAMES; i++) {
            shown.add(Json.str(with.get(i), "name", ""));
        }
        String joined = shown.size() <= 1 ? String.join("", shown)
                : String.join(", ", shown.subList(0, shown.size() - 1)) + " and " + shown.get(shown.size() - 1);
        int more = with.size() - shown.size();
        return more > 0 ? RulebookText.say(TEXT + "names_more", RulebookText.values("names", String.join(", ", shown), "more", more)) : joined;
    }

    // text-ids: text.explainer.title.extras_missing_mod, text.explainer.title.leftover_files, text.explainer.title.broken_recipe
    // text-ids: text.explainer.title.version_mismatch, text.explainer.title.jar_packaging, text.explainer.title.pack_missing_mod
    // text-ids: text.explainer.title.real_problem, text.explainer.title.client_code, text.explainer.verdict.nothing_to_do
    // text-ids: text.explainer.verdict.tell_author, text.explainer.verdict.fix_this, text.explainer.reason.extras_missing_mod
    // text-ids: text.explainer.reason.extras_missing_mod_any, text.explainer.reason.leftover_files, text.explainer.reason.broken_recipe
    // text-ids: text.explainer.reason.version_mismatch, text.explainer.reason.version_mismatch_any, text.explainer.reason.jar_packaging
    // text-ids: text.explainer.reason.pack_missing_mod, text.explainer.reason.real_problem, text.explainer.reason.client_code
    // text-ids: text.explainer.names_more
    private static String text(String name) {
        return RulebookText.say(TEXT + name, RulebookText.values());
    }

    // ---------------------------------------------------------------- rows from before beta.3

    /**
     * The counts of a row that has none: its stored data files, and its other categories line by line. The data files
     * are a capped sample, so lines beyond them take the reason most of the stored ones have.
     */
    private static JsonObject[] legacy(JsonObject row, KnownModIds known) {
        JsonObject counts = new JsonObject();
        JsonObject groups = new JsonObject();
        JsonObject cats = ModLogCause.provenCounts(row);
        int dataLines = 0;
        for (Map.Entry<String, JsonElement> e : cats.entrySet()) {
            if (ModLogCause.isDataCategory(e.getKey())) {
                dataLines += e.getValue().getAsInt();
            }
        }
        Map<String, Integer> byKind = new LinkedHashMap<>();
        int stored = 0;
        if (row.has("data_files") && row.get("data_files").isJsonArray()) {
            for (JsonElement el : row.getAsJsonArray("data_files")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                Reason r = ofData(ModErrorCategory.LOOT_PARSE, el.getAsJsonObject(), known);
                if (r.kind() == null) {
                    continue;
                }
                stored++;
                byKind.merge(r.kind(), 1, Integer::sum);
                if (r.group() != null) {
                    JsonObject g = object(groups, r.kind());
                    g.addProperty(r.group(), intOf(g, r.group(), 0) + 1);
                }
            }
        }
        if (stored > 0) {
            String top = byKind.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
            int extra = Math.max(0, dataLines - stored);
            if (extra > 0) {
                byKind.merge(top, extra, Integer::sum);
                if (groups.has(top)) {
                    JsonObject g = groups.getAsJsonObject(top);
                    String lead = g.entrySet().stream().max(Comparator.comparingInt(e -> e.getValue().getAsInt())).get().getKey();
                    g.addProperty(lead, g.get(lead).getAsInt() + extra);
                }
            }
        } else if (dataLines > 0) {
            byKind.merge(BROKEN_RECIPE, dataLines, Integer::sum);
        }
        for (Map.Entry<String, JsonElement> e : cats.entrySet()) {
            String cat = e.getKey();
            int n = e.getValue().getAsInt();
            if (ModLogCause.isDataCategory(cat)) {
                continue;
            }
            String kind = ModErrorCategory.CLIENT_ON_SERVER.id().equals(cat) ? CLIENT_CODE
                    : ModErrorCategory.MOD_VERSION_MISMATCH.id().equals(cat) ? JAR_PACKAGING : REAL_PROBLEM;
            byKind.merge(kind, n, Integer::sum);
        }
        byKind.forEach(counts::addProperty);
        return new JsonObject[]{counts, groups};
    }

    // ---------------------------------------------------------------- the whole block

    /** How many mods need what, over the rows that carry a verdict. Written as {@code mod_log_errors.summary}. */
    public static JsonObject summarize(JsonArray rows) {
        int mods = 0;
        int lines = 0;
        int fix = 0;
        int tell = 0;
        int safe = 0;
        if (rows != null) {
            for (JsonElement el : rows) {
                if (!el.isJsonObject() || !el.getAsJsonObject().has("verdict")) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject();
                mods++;
                lines += intOf(row, "total", 0);
                switch (Json.str(row, "verdict", NOTHING_TO_DO)) {
                    case FIX_THIS -> fix++;
                    case TELL_AUTHOR -> tell++;
                    default -> safe++;
                }
            }
        }
        JsonObject out = new JsonObject();
        out.addProperty("mods", mods);
        out.addProperty("lines", lines);
        out.addProperty("needs_action", fix);
        out.addProperty("worth_a_look", tell);
        out.addProperty("safe_to_ignore", safe);
        return out;
    }

    private static String namespaceOf(String id) {
        int at = id.indexOf(':');
        return at < 0 ? "" : id.substring(0, at).toLowerCase(Locale.ROOT);
    }
}
