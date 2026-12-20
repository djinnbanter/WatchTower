package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Pins the crash narrator's words for every flat {@code rulebook/samples/crash-*.json} file.
 * The recording keeps the row and mod list it built from each sample, so the Disaster Recovery
 * narrator ({@code tools/test-crash-narrator-parity.mjs}) reads the same input and must give the same words.
 * {@code record} rewrites {@code samples/rulebook-conformance/narrator-expected.json} and runs only with
 * {@code -Drulebook.narrator.write=true}.
 */
class CrashNarratorParityTest {
    static final String WRITE_PROP = "rulebook.narrator.write";
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create();

    @Test
    void record() throws Exception {
        assumeTrue("true".equals(System.getProperty(WRITE_PROP)), "set -D" + WRITE_PROP + "=true to record");
        Files.writeString(recordingPath(), PRETTY.toJson(fresh()) + "\n", StandardCharsets.UTF_8);
    }

    @Test
    void twoMapModsGiveTheSameStallModEveryRun() throws Exception {
        // The list order is squaremap, bluemap, chunky, dynmap, journeymap, distanthorizons, the same as the DR
        // classifier. A Server thread stack that names two of them gets the earlier one, not whichever a hash set hands out first.
        JsonObject row = JsonParser.parseString("{\"description\":\"Watching Server: journeymap tile writer and dynmap "
                + "render thread blocked the tick\",\"exception\":\"ServerHangWatchdog\",\"file\":\"crash-sample.txt\","
                + "\"light_stack\":\"Threads: \\\"Server thread\\\" Id=30 RUNNABLE\\n\\tat journeymap.TileWriter.run(T.java:1)\\n"
                + "\\tat dynmap.Render.run(R.java:2)\\n\"}")
                .getAsJsonObject();
        JsonArray mods = new JsonArray();
        CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(
                mods, MixinConfigIndex.fromMods(mods), false, null);
        assertEquals("dynmap", CrashClassifier.sense(row, ctx).stall());
        var field = CrashClassifier.class.getDeclaredField("PREGEN_STALL_MODS");
        assertTrue(java.util.List.class.isAssignableFrom(field.getType()), "stall mods must be an ordered list");
        field.setAccessible(true);
        assertEquals(java.util.List.of("squaremap", "bluemap", "chunky", "dynmap", "journeymap", "distanthorizons"),
                field.get(null));
    }

    @Test
    void recordingIsCurrent() throws Exception {
        Path p = recordingPath();
        if (!Files.exists(p)) {
            fail("narrator-expected.json is missing; run with -D" + WRITE_PROP + "=true");
        }
        JsonObject recorded = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject fresh = fresh();
        assertEquals(fresh.keySet(), recorded.keySet(), "sample file set changed");
        assertTrue(fresh.size() > 30, "expected the crash samples");
        for (String name : fresh.keySet()) {
            assertEquals(fresh.get(name), recorded.get(name), name);
        }
    }

    private static JsonObject fresh() throws IOException {
        JsonObject out = new JsonObject();
        for (Path f : sampleFiles()) {
            JsonObject sample = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject facts = sample.getAsJsonObject("facts");
            JsonObject row = rowFrom(facts);
            JsonArray mods = modsFrom(facts);
            boolean bootFailed = facts.has("crash.boot_failed") && facts.get("crash.boot_failed").getAsBoolean();
            CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(mods, null, bootFailed, null);
            CrashNarrator.Narrative n = CrashNarrator.narrate(row.deepCopy(), mods, ctx);
            CrashClassifier.ClassifyContext senseCtx = ctx.mixinIndex() == null
                    ? new CrashClassifier.ClassifyContext(mods, MixinConfigIndex.fromMods(mods), bootFailed, null) : ctx;
            CrashClassifier.Sensed sensed = CrashClassifier.sense(row.deepCopy(), senseCtx);
            JsonObject e = new JsonObject();
            e.add("row", row);
            e.add("mods", mods);
            e.addProperty("boot_failed", bootFailed);
            e.add("sensed", sensedJson(sensed));
            addKind(e, CrashClassifier.classifyFull(row.deepCopy(), senseCtx));
            e.addProperty("plain_english", n.plainEnglish());
            e.addProperty("likely_cause", n.likelyCause());
            e.addProperty("confidence", n.confidence());
            out.add(f.getFileName().toString(), e);
        }
        for (var extra : extraRows().entrySet()) {
            JsonObject row = extra.getValue().getAsJsonObject("row");
            JsonArray mods = extra.getValue().getAsJsonArray("mods");
            boolean bootFailed = extra.getValue().get("boot_failed").getAsBoolean();
            CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(
                    mods, MixinConfigIndex.fromMods(mods), bootFailed, null);
            CrashNarrator.Narrative n = CrashNarrator.narrate(row.deepCopy(), mods, ctx);
            JsonObject e = extra.getValue().deepCopy();
            e.add("sensed", sensedJson(CrashClassifier.sense(row.deepCopy(), ctx)));
            addKind(e, CrashClassifier.classifyFull(row.deepCopy(), ctx));
            e.addProperty("plain_english", n.plainEnglish());
            e.addProperty("likely_cause", n.likelyCause());
            e.addProperty("confidence", n.confidence());
            out.add(extra.getKey(), e);
        }
        return out;
    }

    /** The kind the built-in rules gave, so the DR side must decide the same category, kind and rule. */
    private static void addKind(JsonObject e, CrashClassifier.Classified c) {
        e.addProperty("category", c.classification().category());
        e.addProperty("failure_kind", c.classification().failureKind());
        e.add("rule_id", c.ruleId() == null ? com.google.gson.JsonNull.INSTANCE
                : new com.google.gson.JsonPrimitive(c.ruleId()));
    }

    /**
     * Rows the flat samples do not cover: a stalling map mod found four ways, a mod found from the parsed
     * field and from a transformer line, and a failed boot. They keep the stall, primary and boot checks honest.
     */
    private static java.util.Map<String, JsonObject> extraRows() {
        java.util.Map<String, JsonObject> out = new java.util.LinkedHashMap<>();
        out.put("extra-stall-field", extra("{\"description\":\"Watching Server\",\"exception\":\"ServerHangWatchdog\","
                + "\"stall_mod_id\":\"chunky\",\"watchdog_tick_ms\":60000,\"failure_kind\":\"watchdog_pregen\"}", false));
        out.put("extra-stall-text", extra("{\"description\":\"Watching Server: dynmap render thread blocked the tick\","
                + "\"exception\":\"ServerHangWatchdog\",\"watchdog_tick_ms\":45000}", false));
        out.put("extra-stall-distanthorizons", extra("{\"description\":\"Watching Server: distanthorizons LOD builder\","
                + "\"exception\":\"ServerHangWatchdog\"}", false));
        out.put("extra-stall-two-map-mods", extra("{\"description\":\"Watching Server: journeymap tile writer and dynmap render "
                + "thread blocked the tick\",\"exception\":\"ServerHangWatchdog\"}", false));
        out.put("extra-stall-light-stack", extra("{\"description\":\"Watching Server\",\"exception\":\"ServerHangWatchdog\","
                + "\"light_stack\":\"at squaremap.Worker.run\"}", false));
        out.put("extra-stall-prehint", extra("{\"description\":\"Watching Server\",\"exception\":\"ServerHangWatchdog\","
                + "\"pre_crash\":{\"chunk_gen\":{\"source\":\"BlueMap render\"}}}", false));
        out.put("extra-primary-field", extra("{\"description\":\"Ticking entity\",\"primary_mod_id\":\"create\","
                + "\"exception\":\"java.lang.NullPointerException\"}", false));
        out.put("extra-primary-transformer", extra("{\"description\":\"Exception in server tick loop\","
                + "\"light_stack\":\"at TRANSFORMER/examplemod@1.2.0/com.example.Thing.tick\"}", false));
        out.put("extra-primary-transformer-vanilla", extra("{\"description\":\"Exception in server tick loop\","
                + "\"light_stack\":\"at TRANSFORMER/minecraft@1.21.1/net.minecraft.Foo.bar TRANSFORMER/othermod@2.0/x.Y.z\"}", false));
        out.put("extra-boot-failed-mod-load", extra("{\"description\":\"Failed to load mod examplemod\","
                + "\"exception\":\"net.neoforged.fml.ModLoadingException\"}", true));
        return out;
    }

    private static JsonObject extra(String rowJson, boolean bootFailed) {
        JsonObject row = JsonParser.parseString(rowJson).getAsJsonObject();
        row.addProperty("file", "crash-sample.txt");
        JsonObject e = new JsonObject();
        e.add("row", row);
        e.add("mods", new JsonArray());
        e.addProperty("boot_failed", bootFailed);
        return e;
    }

    /** What the checks read off the crash. The DR producers for these facts must give the same values. */
    private static JsonObject sensedJson(CrashClassifier.Sensed sensed) {
        JsonObject o = new JsonObject();
        o.addProperty("primary", sensed.primary() != null ? sensed.primary() : "");
        o.addProperty("stall", sensed.stall() != null ? sensed.stall() : "");
        o.addProperty("oom", sensed.oom());
        o.addProperty("boot_failed", sensed.bootFailed());
        o.addProperty("mod_load", sensed.modLoad());
        o.addProperty("mod_file_id", sensed.modFileId());
        o.addProperty("scan", sensed.scan());
        JsonArray signals = new JsonArray();
        sensed.signals().forEach(signals::add);
        o.add("signals", signals);
        return o;
    }

    private static JsonObject rowFrom(JsonObject facts) {
        JsonObject row = new JsonObject();
        row.addProperty("file", "crash-sample.txt");
        String text = firstString(facts, "crash.text.description", "crash.text.report",
                "crash.text.scan", "crash.text.combined");
        if (text != null) {
            row.addProperty("description", text);
        }
        copy(facts, "crash.failure_message", row, "failure_message");
        copy(facts, "crash.exception", row, "exception");
        copy(facts, "crash.root_exception", row, "root_exception");
        copy(facts, "crash.mod_file_id", row, "mod_file");
        copy(facts, "crash.watchdog_tick_ms", row, "watchdog_tick_ms");
        copy(facts, "crash.failure_kind", row, "failure_kind");
        return row;
    }

    private static JsonArray modsFrom(JsonObject facts) {
        JsonArray mods = new JsonArray();
        JsonElement ids = facts.get("mods.installed_ids");
        if (ids != null && ids.isJsonArray()) {
            for (JsonElement id : ids.getAsJsonArray()) {
                JsonObject m = new JsonObject();
                m.addProperty("id", id.getAsString());
                mods.add(m);
            }
        }
        return mods;
    }

    private static String firstString(JsonObject o, String... keys) {
        for (String k : keys) {
            if (o.has(k) && o.get(k).isJsonPrimitive()) {
                return o.get(k).getAsString();
            }
            // crash.text.scan is a list of parts; a sample holds one part.
            if (o.has(k) && o.get(k).isJsonArray() && o.getAsJsonArray(k).size() == 1
                    && o.getAsJsonArray(k).get(0).isJsonPrimitive()) {
                return o.getAsJsonArray(k).get(0).getAsString();
            }
        }
        return null;
    }

    private static void copy(JsonObject from, String key, JsonObject to, String as) {
        if (from.has(key) && !from.get(key).isJsonNull()) {
            to.add(as, from.get(key));
        }
    }

    private static List<Path> sampleFiles() throws IOException {
        Path dir = rootDir().resolve("rulebook/samples");
        try (Stream<Path> s = Files.list(dir)) {
            List<Path> out = new ArrayList<>(s.filter(p -> {
                String n = p.getFileName().toString();
                return n.startsWith("crash-") && n.endsWith(".json");
            }).toList());
            out.sort(null);
            return out;
        }
    }

    private static Path recordingPath() {
        return rootDir().resolve("samples/rulebook-conformance/narrator-expected.json");
    }

    private static Path rootDir() {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 5 && dir != null; i++, dir = dir.getParent()) {
            if (Files.exists(dir.resolve("samples/rulebook-conformance"))) {
                return dir;
            }
        }
        fail("repo root not found");
        return null;
    }
}
