package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Writes the preview lookup {@code preview-knowledge.json}: the server-made words for every crash row and
 * settings row the Desk preview can show. Run by Gradle task {@code :watchtower-core:previewKnowledge}.
 * Arguments: the preview data folder, the output file.
 *
 * <p>Crash rows come from {@code optional.crash_summaries} in {@code facts.base.json} and {@code facts.json}
 * (the five words are stripped first, so a merged file gives the same answer as a seed). They are keyed by
 * {@code file}. Settings rows come from {@code ServerPropertiesAdvisor.attachToProfile} on the preview Spark
 * profile ({@code optional.spark_profile}), keyed by {@code key}.
 *
 * <p>External-kill rows are not in the facts files. The server builds them from {@code ops-cache.json}
 * {@code external_kill} (and its {@code recent} list), so they are read from there, given the row shape of
 * {@code DashboardHttpServer.externalKillToCrashRow}, and keyed by {@code subtype} (the {@code killed_at} key
 * moves with every regeneration; the words do not).
 */
public final class PreviewKnowledgeWriter {

    /** The crash fields {@link CrashFixWords#fill} owns. */
    public static final List<String> CRASH_FIELDS =
            List.of("title", "fix_headline", "fix_headline_first", "fix_steps", "confidence_label");

    private PreviewKnowledgeWriter() {}

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            throw new IllegalArgumentException("usage: PreviewKnowledgeWriter <data dir> <out file>");
        }
        Path data = Path.of(args[0]);
        JsonObject out = build(data);
        Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
        Path outFile = Path.of(args[1]);
        if (outFile.getParent() != null) {
            Files.createDirectories(outFile.getParent());
        }
        Files.writeString(outFile, gson.toJson(out) + "\n", StandardCharsets.UTF_8);
    }

    public static JsonObject build(Path dataDir) throws IOException {
        JsonObject crash = new JsonObject();
        JsonObject settings = new JsonObject();
        JsonObject externalKill = new JsonObject();
        for (String name : List.of("facts.base.json", "facts.json")) {
            JsonObject facts = read(dataDir.resolve(name));
            JsonObject optional = obj(facts, "optional");
            collectCrash(optional, crash, name);
            collectSettings(optional, settings, name);
        }
        collectExternalKill(dataDir.resolve("ops-cache.json"), externalKill);
        JsonObject out = new JsonObject();
        out.addProperty("schema", 1);
        out.add("crash_summaries", crash);
        out.add("external_kill", externalKill);
        out.add("settings_advice", settings);
        return out;
    }

    private static void collectCrash(JsonObject optional, JsonObject into, String source) {
        JsonElement rows = optional.get("crash_summaries");
        if (rows == null || !rows.isJsonArray()) {
            return;
        }
        for (JsonElement el : rows.getAsJsonArray()) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject().deepCopy();
            JsonElement file = row.get("file");
            if (file == null || !file.isJsonPrimitive()) {
                throw new IllegalStateException(source + ": a crash row has no file key");
            }
            for (String f : CRASH_FIELDS) {
                row.remove(f);
            }
            CrashFixWords.fill(row);
            JsonObject words = new JsonObject();
            for (String f : CRASH_FIELDS) {
                if (row.has(f)) {
                    words.add(f, row.get(f));
                }
            }
            String key = file.getAsString();
            JsonElement prev = into.get(key);
            if (prev != null && !prev.equals(words)) {
                throw new IllegalStateException(source + ": crash row " + key + " gets different words than in the other facts file");
            }
            into.add(key, words);
        }
    }

    /** The row the jar builds for one external kill, with the words {@link CrashFixWords#fill} gives it. */
    public static JsonObject externalKillRow(JsonObject ek) {
        String killedAt = str(ek, "killed_at");
        if (killedAt.isBlank()) {
            killedAt = str(ek, "detected_at");
        }
        if (killedAt.isBlank()) {
            return null;
        }
        String subtype = str(ek, "subtype");
        JsonObject row = new JsonObject();
        row.addProperty("file", "external-kill-" + killedAt);
        row.addProperty("size", 0);
        row.addProperty("source", "external_kill");
        row.addProperty("failure_kind", "external_kill");
        for (String k : List.of("display_label", "plain_english", "likely_cause", "confidence")) {
            if (ek.has(k) && !ek.get(k).isJsonNull()) {
                row.add(k, ek.get(k));
            }
        }
        if (ek.has("fix_hints") && ek.get("fix_hints").isJsonArray()) {
            row.add("fix_hints", ek.get("fix_hints").deepCopy());
        }
        JsonObject details = new JsonObject();
        if (!subtype.isBlank()) {
            details.addProperty("external_kill_subtype", subtype);
            row.addProperty("subtype", subtype);
        }
        if (ek.has("kernel_log_readable") && !ek.get("kernel_log_readable").isJsonNull()) {
            details.add("kernel_log_readable", ek.get("kernel_log_readable"));
        }
        row.add("details", details);
        CrashFixWords.fill(row);
        return row;
    }

    private static void collectExternalKill(Path opsCache, JsonObject into) throws IOException {
        if (!Files.isRegularFile(opsCache)) {
            return;
        }
        JsonElement ekEl = read(opsCache).get("external_kill");
        if (ekEl == null || !ekEl.isJsonObject()) {
            return;
        }
        JsonObject ek = ekEl.getAsJsonObject();
        List<JsonObject> sources = new java.util.ArrayList<>();
        sources.add(ek);
        JsonElement recent = ek.get("recent");
        if (recent != null && recent.isJsonArray()) {
            for (JsonElement r : recent.getAsJsonArray()) {
                if (r.isJsonObject()) {
                    sources.add(r.getAsJsonObject());
                }
            }
        }
        for (JsonObject src : sources) {
            JsonObject row = externalKillRow(src);
            if (row == null) {
                continue;
            }
            JsonObject words = new JsonObject();
            for (String f : CRASH_FIELDS) {
                if (row.has(f)) {
                    words.add(f, row.get(f));
                }
            }
            String key = str(src, "subtype");
            JsonElement prev = into.get(key);
            if (prev != null && !prev.equals(words)) {
                throw new IllegalStateException("ops-cache.json: external kill subtype '" + key + "' gets two different sets of words");
            }
            into.add(key, words);
        }
    }

    private static String str(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
    }

    private static void collectSettings(JsonObject optional, JsonObject into, String source) {
        JsonElement el = optional.get("spark_profile");
        if (el == null || !el.isJsonObject()) {
            return;
        }
        JsonObject profile = el.getAsJsonObject().deepCopy();
        profile.remove("settings_advice");
        ServerPropertiesAdvisor.attachToProfile(profile);
        JsonElement rows = profile.get("settings_advice");
        if (rows == null || !rows.isJsonArray()) {
            return;
        }
        JsonArray arr = rows.getAsJsonArray();
        for (JsonElement r : arr) {
            JsonObject row = r.getAsJsonObject();
            String key = row.get("key").getAsString();
            JsonElement prev = into.get(key);
            if (prev != null && !prev.equals(row)) {
                throw new IllegalStateException(source + ": settings row " + key + " differs from the other facts file");
            }
            into.add(key, row);
        }
    }

    private static JsonObject read(Path p) throws IOException {
        return JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static JsonObject obj(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
    }
}
