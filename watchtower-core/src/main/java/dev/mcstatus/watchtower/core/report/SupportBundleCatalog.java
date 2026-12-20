package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.support.SupportBundlePackager;
import dev.mcstatus.watchtower.core.report.support.SupportComposeOptions;
import dev.mcstatus.watchtower.core.report.support.SupportComposer;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import dev.mcstatus.watchtower.core.live.LiveHistoryStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Lists available evidence for the Support Bundle Builder catalog API.
 */
public final class SupportBundleCatalog {

    public record Request(
            Path serverDir,
            SupportSources sources,
            Path sparkUploadDir,
            JsonObject opsDocument
    ) {
        /** The catalog reads the ops document itself. */
        public Request(Path serverDir, SupportSources sources, Path sparkUploadDir) {
            this(serverDir, sources, sparkUploadDir, null);
        }

        /** The ops document the caller already read, so it is not read again. */
        JsonObject ops() throws IOException {
            if (opsDocument != null) {
                return opsDocument;
            }
            return sources != null ? sources.ops().readDocument() : OpsCacheReader.empty();
        }
    }

    private SupportBundleCatalog() {
    }

    public static JsonObject build(Request req) throws IOException {
        return build(req, false, null);
    }

    /**
     * When {@code rollupsKnown} is true, {@code rollupsText} (null for none) is used as the rollups text, so a
     * compose that already built it does not build it again.
     */
    public static JsonObject build(Request req, boolean rollupsKnown, String rollupsText) throws IOException {
        JsonObject out = new JsonObject();
        out.addProperty("bundle_version", SupportBundlePackager.BUNDLE_VERSION);
        out.addProperty("soft_budget_bytes", SupportComposeOptions.SOFT_BUDGET_BYTES);
        out.addProperty("hard_budget_bytes", SupportComposeOptions.HARD_BUDGET_BYTES);
        out.add("presets", presetDefaults());
        out.add("logs", listLogs(req.serverDir()));
        out.add("crashes", listCrashes(req.serverDir(), req));
        out.add("spark", listSpark(req.sparkUploadDir()));
        out.add("hangs", listHangs(req.serverDir()));
        out.add("rulebook", listRulebook(req.serverDir()));
        out.add("stores", listStores(req, rollupsKnown, rollupsText));
        return out;
    }

    private static JsonArray presetDefaults() {
        JsonArray arr = new JsonArray();
        for (SupportComposeOptions.Preset p : SupportComposeOptions.Preset.values()) {
            if (p == SupportComposeOptions.Preset.CUSTOM) {
                continue;
            }
            JsonObject row = new JsonObject();
            row.addProperty("id", p.name());
            row.add("options", SupportComposeOptions.forPreset(p).toJson());
            arr.add(row);
        }
        return arr;
    }

    private static JsonArray listLogs(Path serverDir) throws IOException {
        JsonArray arr = new JsonArray();
        if (serverDir == null) {
            return arr;
        }
        Path logs = serverDir.resolve("logs");
        if (!Files.isDirectory(logs)) {
            return arr;
        }
        List<Path> files = new ArrayList<>();
        for (String name : List.of("latest.log", "debug.log", "stderr.log", "stderr_stream.log")) {
            Path p = logs.resolve(name);
            if (Files.isRegularFile(p)) {
                files.add(p);
            }
        }
        try (var stream = Files.list(logs)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".log.gz"))
                    .forEach(files::add);
        }
        files.sort(Comparator.comparingLong(SupportBundleCatalog::mtime).reversed());
        for (Path p : files) {
            JsonObject row = new JsonObject();
            row.addProperty("name", p.getFileName().toString());
            row.addProperty("size", Files.size(p));
            row.addProperty("mtime", mtime(p) / 1000L);
            row.addProperty("gz", p.getFileName().toString().endsWith(".gz"));
            arr.add(row);
        }
        return arr;
    }

    private static JsonArray listCrashes(Path serverDir, Request req) throws IOException {
        JsonArray arr = new JsonArray();
        JsonObject ops = req.ops();
        if (ops.has(OpsCacheSchema.CRASHES) && ops.get(OpsCacheSchema.CRASHES).isJsonObject()) {
            JsonObject crashes = ops.getAsJsonObject(OpsCacheSchema.CRASHES);
            if (crashes.has(OpsCacheSchema.CRASHES_ENTRIES)) {
                for (JsonElement el : crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject entry = el.getAsJsonObject();
                    JsonObject row = new JsonObject();
                    String file = entry.has(OpsCacheSchema.ENTRY_FILE)
                            ? entry.get(OpsCacheSchema.ENTRY_FILE).getAsString()
                            : "";
                    row.addProperty("file", file);
                    if (entry.has(OpsCacheSchema.ENTRY_DISPLAY_LABEL)) {
                        row.addProperty("label", entry.get(OpsCacheSchema.ENTRY_DISPLAY_LABEL).getAsString());
                    }
                    if (entry.has("mtime")) {
                        row.addProperty("mtime", entry.get("mtime").getAsLong());
                    }
                    if (serverDir != null && !file.isBlank()) {
                        String bare = file.startsWith("crash-reports/")
                                ? file.substring("crash-reports/".length()) : file;
                        Path path = SupportSafePaths.resolveBasename(serverDir.resolve("crash-reports"), bare);
                        if (path != null && Files.isRegularFile(path)) {
                            row.addProperty("size", Files.size(path));
                        }
                    }
                    arr.add(row);
                }
            }
        }
        return arr;
    }

    private static JsonArray listSpark(Path sparkDir) throws IOException {
        JsonArray arr = new JsonArray();
        if (sparkDir == null || !Files.isDirectory(sparkDir)) {
            return arr;
        }
        try (var stream = Files.list(sparkDir)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".sparkprofile"))
                    .sorted(Comparator.comparingLong(SupportBundleCatalog::mtime).reversed())
                    .forEach(p -> {
                        try {
                            JsonObject row = new JsonObject();
                            row.addProperty("name", p.getFileName().toString());
                            row.addProperty("source_path", "watchtower/spark-upload/" + p.getFileName());
                            row.addProperty("size", Files.size(p));
                            row.addProperty("mtime", mtime(p) / 1000L);
                            arr.add(row);
                        } catch (IOException ignored) {
                        }
                    });
        }
        return arr;
    }

    /** The official rulebook copy and its signature, listed under the names they get inside a pack. */
    private static JsonArray listRulebook(Path serverDir) throws IOException {
        JsonArray arr = new JsonArray();
        if (serverDir == null) {
            return arr;
        }
        addRulebookRow(arr, RulebookPackEntries.ZIP_COPY, RulebookSources.officialCopy(serverDir));
        addRulebookRow(arr, RulebookPackEntries.ZIP_SIGNATURE, RulebookSources.officialSignature(serverDir));
        return arr;
    }

    private static void addRulebookRow(JsonArray arr, String zipName, Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        JsonObject row = new JsonObject();
        row.addProperty("name", zipName.substring(zipName.lastIndexOf('/') + 1));
        row.addProperty("path", zipName);
        row.addProperty("size", Files.size(file));
        row.addProperty("mtime", mtime(file) / 1000L);
        arr.add(row);
    }

    private static JsonArray listHangs(Path serverDir) throws IOException {
        JsonArray arr = new JsonArray();
        if (serverDir == null) {
            return arr;
        }
        Path hangs = WatchtowerFiles.hangsDir(serverDir);
        if (!Files.isDirectory(hangs)) {
            return arr;
        }
        try (var stream = Files.list(hangs)) {
            stream.filter(p -> {
                        String n = p.getFileName().toString();
                        return Files.isRegularFile(p) && (n.endsWith(".txt") || n.endsWith(".log"));
                    })
                    .sorted(Comparator.comparingLong(SupportBundleCatalog::mtime).reversed())
                    .forEach(p -> {
                        try {
                            JsonObject row = new JsonObject();
                            row.addProperty("name", p.getFileName().toString());
                            row.addProperty("path", "watchtower/hangs/" + p.getFileName());
                            row.addProperty("size", Files.size(p));
                            row.addProperty("mtime", mtime(p) / 1000L);
                            arr.add(row);
                        } catch (IOException ignored) {
                        }
                    });
        }
        return arr;
    }

    private static JsonObject listStores(Request req, boolean rollupsKnown, String rollupsText) throws IOException {
        JsonObject stores = new JsonObject();
        SupportSources src = req.sources();
        if (src != null) {
            JsonObject ops = req.ops();
            addTextStore(stores, "ops_cache",
                    SupportSources.opsHasContent(ops) ? SupportComposer.opsPackText(ops) : null);
            String rollups = rollupsText;
            if (!rollupsKnown) {
                boolean hasRollups = !src.rollups().rollupsForHours(SupportSources.ROLLUP_RETENTION_DAYS * 24).isEmpty();
                rollups = hasRollups ? src.rollups().rollupsDocumentText(SupportSources.ROLLUP_RETENTION_DAYS) : null;
            }
            addTextStore(stores, "performance_rollups", rollups);
            LiveHistoryStore.FlushSnapshot liveSnap = null;
            try {
                liveSnap = src.liveSnapshot();
            } catch (RuntimeException e) {
                // A history that cannot be read is listed as not present.
            }
            addLiveHistoryStore(stores, liveSnap);
            String snapshot = src.snapshots().read("snapshot");
            addTextStore(stores, "snapshot", snapshot == null ? null : SupportComposer.snapshotPackText(snapshot));
        }
        if (req.serverDir() != null) {
            addStore(stores, "watchtower_conf", WatchtowerFiles.conf(req.serverDir()));
            addStore(stores, "server_toml", req.serverDir().resolve("config").resolve("watchtower-server.toml"));
            if (src != null) {
                JsonObject state = src.state().read();
                addTextStore(stores, "state", state != null && !state.keySet().isEmpty() ? SupportComposer.statePackText(state) : null);
            }
            addStore(stores, "server_properties", req.serverDir().resolve("server.properties"));
        }
        return stores;
    }

    private static void addStore(JsonObject stores, String key, Path path) throws IOException {
        JsonObject row = new JsonObject();
        boolean present = path != null && Files.isRegularFile(path);
        row.addProperty("present", present);
        if (present) {
            row.addProperty("size", Files.size(path));
            row.addProperty("mtime", mtime(path) / 1000L);
        }
        stores.add(key, row);
    }

    /** A record kept in a store: present when it has text, sized by that text in UTF-8 bytes. */
    private static void addTextStore(JsonObject stores, String key, String text) {
        JsonObject row = new JsonObject();
        row.addProperty("present", text != null);
        if (text != null) {
            row.addProperty("size", text.getBytes(StandardCharsets.UTF_8).length);
        }
        stores.add(key, row);
    }

    /** The chart history, sized by the text it would be written as. Counts bytes without holding the text. */
    private static void addLiveHistoryStore(JsonObject stores, LiveHistoryStore.FlushSnapshot snap) {
        JsonObject row = new JsonObject();
        row.addProperty("present", snap != null);
        if (snap != null) {
            try {
                CountingWriter counter = new CountingWriter();
                LiveHistoryStore.writeTo(counter, snap);
                row.addProperty("size", counter.bytes);
            } catch (IOException | RuntimeException e) {
                row.addProperty("size", 0L);
            }
        }
        stores.add("live_history", row);
    }

    /** Counts the UTF-8 bytes written and keeps none of them. */
    private static final class CountingWriter extends Writer {
        long bytes;

        @Override
        public void write(char[] cbuf, int off, int len) {
            bytes += new String(cbuf, off, len).getBytes(StandardCharsets.UTF_8).length;
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    private static long mtime(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }
}
