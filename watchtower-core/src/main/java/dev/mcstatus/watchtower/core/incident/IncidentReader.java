package dev.mcstatus.watchtower.core.incident;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Lists and loads L2 incident files.
 */
public final class IncidentReader {

    private static final Logger LOG = Logger.getLogger(IncidentReader.class.getName());

    private IncidentReader() {
    }

    public static List<JsonObject> listSummaries(Path incidentsDir, int limit) throws IOException {
        if (limit <= 0 || !Files.isDirectory(incidentsDir)) {
            return List.of();
        }
        List<JsonObject> out = new ArrayList<>();
        try (Stream<Path> stream = Files.list(incidentsDir)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing(IncidentReader::mtime).thenComparing(p -> idOf(p)).reversed())
                    .limit(limit)
                    .forEach(p -> {
                        try {
                            JsonObject full = load(p);
                            JsonObject summary = summarize(full);
                            if (!summary.has("id")) {
                                warnSkipped(p);
                                return;
                            }
                            out.add(summary);
                        } catch (IOException ignored) {
                        } catch (RuntimeException e) {
                            warnSkipped(p);
                        }
                    });
        }
        return out;
    }

    static JsonObject summarize(JsonObject full) {
        JsonObject summary = new JsonObject();
        copyIfPresent(full, summary, "id");
        copyIfPresent(full, summary, "pinned_at");
        copyIfPresent(full, summary, "source");
        copyIfPresent(full, summary, "trigger");
        copyIfPresent(full, summary, "severity");
        copyIfPresent(full, summary, "note");
        copyIfPresent(full, summary, "tps");
        copyIfPresent(full, summary, "mspt");
        copyIfPresent(full, summary, "players_online");
        copyIfPresent(full, summary, "narrative");
        return summary;
    }

    public static JsonObject loadById(Path incidentsDir, String id) throws IOException {
        if (id == null || id.isBlank()) {
            return null;
        }
        Path p = incidentsDir.resolve(safeId(id) + ".json");
        if (!Files.isRegularFile(p)) {
            return null;
        }
        try {
            return load(p);
        } catch (RuntimeException e) {
            warnSkipped(p);
            return null;
        }
    }

    private static void warnSkipped(Path file) {
        LOG.log(Level.WARNING, "WatchTower skipped the incident file \"{0}\" because it could not be read."
                + " The file is still on disk.", String.valueOf(file.getFileName()));
    }

    private static String safeId(String id) {
        return id.replaceAll("[^a-zA-Z0-9._-]", "");
    }

    public static JsonObject load(Path path) throws IOException {
        return JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    public static JsonArray toJsonArray(List<JsonObject> items) {
        JsonArray arr = new JsonArray();
        items.forEach(arr::add);
        return arr;
    }

    private static void copyIfPresent(JsonObject from, JsonObject to, String key) {
        if (from.has(key) && !from.get(key).isJsonNull()) {
            to.add(key, from.get(key));
        }
    }

    /** The incident id from the file name, so ties break the way the id column does in the database. */
    static String idOf(Path p) {
        String name = p.getFileName().toString();
        return name.endsWith(".json") ? name.substring(0, name.length() - 5) : name;
    }

    private static long mtime(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }
}
