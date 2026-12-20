package dev.mcstatus.watchtower.core.collect.log;

import java.util.Locale;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Counts known noisy startup log patterns and collects ungrouped sample rows for the UI.
 */
public final class StartupWarnings {

    private static final int DEFAULT_SAMPLE_CAP = 24;
    private static final Pattern BRACKET_MOD = Pattern.compile("\\[([a-z0-9_:-]{2,64})/(?!(?:INFO|WARN|ERROR|FATAL|DEBUG|TRACE)\\])", Pattern.CASE_INSENSITIVE);
    private static final Pattern MOD_ID_TOKEN = Pattern.compile("\\bmod(?:id)?[=: ]([a-z0-9_.:-]{2,64})", Pattern.CASE_INSENSITIVE);

    private static final List<PatternDef> PATTERNS = List.of(
            new PatternDef("recipe_parse", "Parsing error loading recipe", "mods"),
            new PatternDef("registry_missing", "is not found from registry", "mods"),
            new PatternDef("loot_parse", "Couldn't parse element ResourceKey", "logs"),
            new PatternDef("postprocessing_spam", "Trying to mark a block for PostProcessing", "logs"),
            new PatternDef("client_on_server", "Attempted to load class net/minecraft/client", "mods")
    );

    private StartupWarnings() {
    }

    public static Map<String, Integer> newCounter() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (PatternDef p : PATTERNS) {
            counts.put(p.id, 0);
        }
        return counts;
    }

    public static List<JsonObject> newSampleList() {
        return new ArrayList<>();
    }

    public static void countLine(String line, Map<String, Integer> counts) {
        noteLine(line, counts, null, 0);
    }

    /**
     * Count matching patterns and append an ungrouped sample row (capped).
     */
    public static void noteLine(String line, Map<String, Integer> counts, List<JsonObject> samples, int sampleCap) {
        noteLine(line, counts, samples, sampleCap, null, null, 0);
    }

    /** True when the line holds one of the known noisy patterns. */
    public static boolean matchesAny(String line) {
        if (line == null) {
            return false;
        }
        for (PatternDef p : PATTERNS) {
            if (line.contains(p.substring)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Same as the four-argument form, and each sample row also says where it was seen: the boot phase id (null when
     * no phase had opened yet), the log time as ISO text (null when the line has none) and the 1-based line number
     * (0 for unknown). Returns how many patterns the line matched, so the caller can count warnings per phase.
     */
    public static int noteLine(String line, Map<String, Integer> counts, List<JsonObject> samples, int sampleCap,
                               String phaseId, String at, int lineNo) {
        if (line == null || counts == null) {
            return 0;
        }
        int matched = 0;
        int cap = sampleCap > 0 ? sampleCap : DEFAULT_SAMPLE_CAP;
        for (PatternDef p : PATTERNS) {
            if (!line.contains(p.substring)) {
                continue;
            }
            counts.merge(p.id, 1, Integer::sum);
            matched++;
            if (samples != null && samples.size() < cap) {
                JsonObject row = new JsonObject();
                row.addProperty("id", p.id);
                row.addProperty("title", title(p.id));
                row.addProperty("detail", detail(p.id));
                row.addProperty("sample", truncate(line.trim(), 180));
                row.addProperty("link", p.link);
                String modId = guessModId(line);
                if (modId != null) {
                    row.addProperty("mod_id", modId);
                }
                if (phaseId != null) {
                    row.addProperty("phase_id", phaseId);
                }
                if (at != null) {
                    row.addProperty("at", at);
                }
                if (lineNo > 0) {
                    row.addProperty("line_no", lineNo);
                }
                samples.add(row);
            }
        }
        return matched;
    }

    /** The title of a known pattern, from the rulebook text {@code text.startup.warning.<id>.title}. */
    // text-ids: text.startup.warning.recipe_parse.title, text.startup.warning.registry_missing.title
    // text-ids: text.startup.warning.loot_parse.title, text.startup.warning.postprocessing_spam.title
    // text-ids: text.startup.warning.client_on_server.title
    static String title(String id) {
        return RulebookText.say("text.startup.warning." + id + ".title", RulebookText.values());
    }

    /** The detail of a known pattern, from the rulebook text {@code text.startup.warning.<id>.detail}. */
    // text-ids: text.startup.warning.recipe_parse.detail, text.startup.warning.registry_missing.detail
    // text-ids: text.startup.warning.loot_parse.detail, text.startup.warning.postprocessing_spam.detail
    // text-ids: text.startup.warning.client_on_server.detail
    static String detail(String id) {
        return RulebookText.say("text.startup.warning." + id + ".detail", RulebookText.values());
    }

    public static JsonArray toJsonArray(Map<String, Integer> counts) {
        JsonArray arr = new JsonArray();
        if (counts == null) {
            return arr;
        }
        for (PatternDef p : PATTERNS) {
            int c = counts.getOrDefault(p.id, 0);
            if (c <= 0) {
                continue;
            }
            JsonObject row = new JsonObject();
            row.addProperty("id", p.id);
            row.addProperty("pattern", p.substring);
            row.addProperty("count", c);
            row.addProperty("severity", "info");
            row.addProperty("title", title(p.id));
            row.addProperty("detail", detail(p.id));
            row.addProperty("link", p.link);
            arr.add(row);
        }
        return arr;
    }

    /** The ids of the known patterns a line holds. */
    static List<String> kindsOf(String line) {
        List<String> out = new ArrayList<>();
        for (PatternDef p : PATTERNS) {
            if (line != null && line.contains(p.substring)) {
                out.add(p.id);
            }
        }
        return out;
    }

    /**
     * The warnings per mod, most first: {@code mod_id}, {@code total} and {@code by_kind} (the pattern ids with their
     * counts). Complete for the boot, unlike the samples. At most 40 mods; the rest are in {@code warning_event_count}.
     */
    static JsonArray modsToJson(Map<String, Map<String, Integer>> byMod) {
        List<Map.Entry<String, Map<String, Integer>>> rows = new ArrayList<>(byMod.entrySet());
        rows.sort((a, b) -> Integer.compare(sum(b.getValue()), sum(a.getValue())));
        JsonArray arr = new JsonArray();
        for (int i = 0; i < rows.size() && i < 40; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("mod_id", rows.get(i).getKey());
            row.addProperty("total", sum(rows.get(i).getValue()));
            JsonObject kinds = new JsonObject();
            rows.get(i).getValue().forEach(kinds::addProperty);
            row.add("by_kind", kinds);
            arr.add(row);
        }
        return arr;
    }

    private static int sum(Map<String, Integer> m) {
        int n = 0;
        for (int v : m.values()) {
            n += v;
        }
        return n;
    }

    public static JsonArray samplesToJson(List<JsonObject> samples) {
        JsonArray arr = new JsonArray();
        if (samples == null) {
            return arr;
        }
        for (JsonObject s : samples) {
            arr.add(s);
        }
        return arr;
    }

    /**
     * The mod a startup warning line is about, for the per-mod totals: the mod its resource id or logger names, else the
     * first mod tag of the line. A client-class line with no mod is {@code client_noise}, as in the mod log; any other
     * line with none is {@code unknown}.
     */
    public static String modOf(String line) {
        if (line == null) {
            return "unknown";
        }
        dev.mcstatus.watchtower.core.analyze.ModErrorCategory.Hit hit = dev.mcstatus.watchtower.core.analyze.ModErrorCategory.classify(line);
        if (hit != null && hit.primaryMod() != null && !hit.primaryMod().isBlank() && !"unknown".equals(hit.primaryMod())) {
            return hit.primaryMod();
        }
        String kind = line.contains("Attempted to load class net/minecraft/client") ? "client_on_server" : "";
        String guess = guessModId(line);
        if (guess != null && !"client_on_server".equals(kind)) {
            return guess;
        }
        return "client_on_server".equals(kind) ? "client_noise" : "unknown";
    }

    static String guessModId(String line) {
        if (line == null || line.isBlank()) {
            return null;
        }
        Matcher m = BRACKET_MOD.matcher(line);
        while (m.find()) {
            String id = sanitizeModId(m.group(1));
            if (id != null) {
                return id;
            }
        }
        Matcher m2 = MOD_ID_TOKEN.matcher(line);
        if (m2.find()) {
            return sanitizeModId(m2.group(1));
        }
        return null;
    }

    private static String sanitizeModId(String raw) {
        if (raw == null) {
            return null;
        }
        String id = raw.trim().toLowerCase(Locale.ROOT);
        if (id.startsWith("minecraft:") || dev.mcstatus.watchtower.core.analyze.ModErrorCategory.isVanillaNamespace(id)
                || id.equals("system") || id.equals("main")
                || id.contains("server thread") || id.contains("worker")) {
            return null;
        }
        if (id.length() < 2 || id.length() > 64) {
            return null;
        }
        // A logger tail such as STDOUT or STDERR is the loader's own, never a mod (list.log.vanilla_loggers).
        if (dev.mcstatus.watchtower.core.analyze.ModErrorPatterns.active().isVanillaTail(id)) {
            return null;
        }
        return id;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        if (s.length() <= max) {
            return s;
        }
        return s.substring(0, Math.max(0, max - 1)) + "…";
    }

    private record PatternDef(String id, String substring, String link) {
    }
}
