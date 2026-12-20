package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookGoldenRecorder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The server inputs the facts assembly is proven on: every staging file of the golden corpus under
 * {@code samples/}, plus two staging documents that point at a real server folder, so the file reads
 * in the gather step are used for real.
 */
final class FactsAssemblyCases {

    static final Instant NOW = Instant.parse("2026-11-07T12:00:00Z");
    private static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();

    record Case(String id, JsonObject staging) {
    }

    private FactsAssemblyCases() {
    }

    static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    /** Fresh copies each call; the server folders are rebuilt from scratch. */
    static List<Case> all(Path serverRoot) throws IOException {
        List<Case> out = new ArrayList<>();
        Path fx = RulebookGoldenRecorder.fixturesRoot();
        for (RulebookGoldenRecorder.GoldenCase c : RulebookGoldenRecorder.loadManifest(fx)) {
            if (!"staging".equals(c.kind())) {
                continue;
            }
            JsonObject staging = JsonParser.parseString(
                    Files.readString(fx.resolve(c.inputs().get(0)), StandardCharsets.UTF_8)).getAsJsonObject();
            out.add(new Case(c.id(), staging));
        }
        out.add(new Case("server-folder-crashes", serverStaging(serverRoot.resolve("crashes"), true)));
        out.add(new Case("server-folder-quiet", serverStaging(serverRoot.resolve("quiet"), false)));
        return out;
    }

    /** Builds a small server folder and the staging document that points at it. */
    static JsonObject serverStaging(Path dir, boolean withCrashes) throws IOException {
        deleteTree(dir);
        Files.createDirectories(dir.resolve("mods"));
        Files.createDirectories(dir.resolve("logs"));
        Files.createDirectories(dir.resolve("crash-reports"));
        Files.createDirectories(dir.resolve("config"));
        Files.write(dir.resolve("mods/create-1.21.1-6.0.jar"), new byte[] {'P', 'K', 3, 4, 0, 0});
        Files.write(dir.resolve("mods/broken.jar"), new byte[0]);
        Files.writeString(dir.resolve("logs/latest.log"), String.join("\n",
                "[07Nov2026 09:50:01.100] [Server thread/INFO] [minecraft/MinecraftServer]: Starting minecraft server version 1.21.1",
                "[07Nov2026 09:55:02.200] [Server thread/INFO] [minecraft/MinecraftServer]: Done (31.5s)! For help, type \"help\"",
                "[07Nov2026 09:58:30.300] [Server thread/WARN] [minecraft/MinecraftServer]: Cannot keep up! Is the server overloaded? Running 2200ms or 44 ticks behind",
                "[07Nov2026 09:59:10.400] [Server thread/INFO] [minecraft/DedicatedServer]: <Alex> /tp Steve",
                "[07Nov2026 09:59:50.500] [Server thread/ERROR] [minecraft/MinecraftServer]: Encountered an unexpected exception",
                ""), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("logs/stderr.log"), "java.lang.OutOfMemoryError: Java heap space\n",
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("server.properties"),
                "view-distance=16\nsimulation-distance=12\nmax-players=40\nonline-mode=true\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("config/broken.toml"), "key = [unterminated\n", StandardCharsets.UTF_8);
        Path crash = dir.resolve("crash-reports/crash-2026-11-07_10.00.00-server.txt");
        Files.writeString(crash, "---- Minecraft Crash Report ----\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(crash, FileTime.from(Instant.parse("2026-11-07T10:00:00Z")));

        JsonObject staging = new JsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", dir.toString());
        meta.addProperty("hostname", "fixture-host");
        meta.addProperty("mod_forensics_scan", true);
        meta.addProperty("forensics_corrupt_jar_walk", true);
        staging.add("meta", meta);
        JsonObject flags = new JsonObject();
        flags.addProperty("java_running", true);
        staging.add("flags", flags);
        JsonObject mc = new JsonObject();
        mc.addProperty("version", "1.21.1");
        mc.addProperty("cant_keep_up_count", 3);
        mc.addProperty("log_had_activity_in_window", true);
        if (withCrashes) {
            JsonArray crashes = new JsonArray();
            JsonObject withTime = new JsonObject();
            withTime.addProperty("file", "crash-2026-11-07_09.00.00-server.txt");
            withTime.addProperty("time", "2026-11-07T09:00:00Z");
            withTime.addProperty("summary", "Ticking entity");
            withTime.addProperty("exception", "java.lang.NullPointerException: create.contraption");
            crashes.add(withTime);
            JsonObject noTime = new JsonObject();
            noTime.addProperty("file", "crash-2026-11-07_10.00.00-server.txt");
            noTime.addProperty("summary", "Exception in server tick loop");
            noTime.addProperty("exception", "java.lang.OutOfMemoryError: Java heap space");
            crashes.add(noTime);
            mc.add("new_crash_reports", crashes);
        }
        staging.add("minecraft", mc);
        JsonObject system = new JsonObject();
        system.addProperty("java_xmx_gb", 8.0);
        staging.add("system", system);
        JsonObject optional = new JsonObject();
        JsonArray mods = new JsonArray();
        JsonObject create = new JsonObject();
        create.addProperty("id", "create");
        create.addProperty("name", "Create");
        create.addProperty("version", "6.0");
        create.addProperty("jar_file", "create-1.21.1-6.0.jar");
        mods.add(create);
        optional.add("mods", mods);
        // A fixed JVM sample: the live sample would change on every run.
        JsonObject sample = new JsonObject();
        sample.add("heap", new JsonObject());
        sample.addProperty("current_flags", "-Xms8G -Xmx8G");
        sample.addProperty("sampled_at", "2026-11-07T11:59:00Z");
        optional.add("jvm_health_sample", sample);
        staging.add("optional", optional);
        staging.add("events", new JsonArray());
        return staging;
    }

    static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }

    // Two digests per case: one in document order (what the file on disk looks like), one with keys sorted.

    static String digest(JsonObject facts, Path serverRoot) {
        return sha(scrub(COMPACT.toJson(withoutClock(facts)), serverRoot));
    }

    static String sortedDigest(JsonObject facts, Path serverRoot) {
        return sha(scrub(COMPACT.toJson(sorted(withoutClock(facts))), serverRoot));
    }

    /** The config audit stamps the wall clock into updated_at; that one field cannot be byte-compared. */
    private static JsonObject withoutClock(JsonObject facts) {
        JsonObject copy = facts.deepCopy();
        JsonObject optional = copy.has("optional") && copy.get("optional").isJsonObject() ? copy.getAsJsonObject("optional") : null;
        if (optional != null && optional.has("config_launch_audit") && optional.get("config_launch_audit").isJsonObject()) {
            optional.getAsJsonObject("config_launch_audit").remove("updated_at");
        }
        return copy;
    }

    private static String scrub(String json, Path serverRoot) {
        String raw = serverRoot.toString();
        String escaped = COMPACT.toJson(raw);
        escaped = escaped.substring(1, escaped.length() - 1);
        String out = json.replace(escaped, "<SERVER>").replace(raw.replace('\\', '/'), "<SERVER>");
        // The recorded digests come from a Windows run, where a path under the root reads <SERVER>\\name in JSON.
        // Write that same form on every host so a Linux run, which gives <SERVER>/name, compares equal.
        // Only the digest form of the <SERVER> tail is normalised. That would also hide a product change that
        // started to emit / paths on Windows.
        Matcher m = Pattern.compile("<SERVER>(/[^\"/\\\\]+)+").matcher(out);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group().replace("/", "\\\\")));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    static JsonElement sorted(JsonElement in) {
        if (in.isJsonObject()) {
            TreeMap<String, JsonElement> keys = new TreeMap<>();
            in.getAsJsonObject().entrySet().forEach(e -> keys.put(e.getKey(), sorted(e.getValue())));
            JsonObject out = new JsonObject();
            keys.forEach(out::add);
            return out;
        }
        if (in.isJsonArray()) {
            JsonArray out = new JsonArray();
            in.getAsJsonArray().forEach(e -> out.add(sorted(e)));
            return out;
        }
        return in;
    }

    private static String sha(String text) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
