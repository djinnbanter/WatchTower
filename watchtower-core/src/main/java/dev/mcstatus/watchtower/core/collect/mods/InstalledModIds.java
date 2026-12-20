package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;

/**
 * The mod ids installed in a server's mods folder, for the crash-report scanners. The jars are read through
 * {@link ModJarMetadataReader#listModsFromDir}; the answer is kept per server folder and reused until a mod jar in
 * the folder is added, removed, renamed or changes size or time. The jar filter is the reader's own
 * ({@link ModJarMetadataReader#isModJarFile}), so a disabled jar changes the cache token, but its id is left out of
 * the answer. A missing folder gives an empty list. If a jar
 * cannot be opened during a refresh the list is returned but not kept, so the next scan reads again.
 */
public final class InstalledModIds {

    private record Entry(String token, List<String> ids, JsonArray rows, KnownModIds known) {
        static final Entry NONE = new Entry("", List.of(), new JsonArray(), KnownModIds.NONE);
    }

    private static final int MAX_FOLDERS = 16;
    private static final Map<String, Entry> CACHE = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
                    return size() > MAX_FOLDERS;
                }
            });

    private InstalledModIds() {
    }

    public static List<String> forServer(String serverDir) {
        return entry(serverDir).ids();
    }

    /** The mod rows of the same reading, as the report lists them, for the crash rules. Read only: the array is kept. */
    public static JsonArray rowsForServer(String serverDir) {
        return entry(serverDir).rows();
    }

    /**
     * The ids of the jars and of the mods inside them. It is complete only when every jar could be read and none is a
     * Fabric jar, whose other names are not read.
     */
    public static KnownModIds knownForServer(String serverDir) {
        return entry(serverDir).known();
    }

    /** The ids and the known set of one reading of the mods folder. */
    public record Reading(List<String> ids, KnownModIds known) {
    }

    /** {@link #forServer} and {@link #knownForServer} from one reading, so a caller lists the folder once. */
    public static Reading readingForServer(String serverDir) {
        Entry e = entry(serverDir);
        return new Reading(e.ids(), e.known());
    }

    private static Entry entry(String serverDir) {
        if (serverDir == null || serverDir.isBlank()) {
            return Entry.NONE;
        }
        try {
            String key = Path.of(serverDir).toAbsolutePath().normalize().toString();
            Path mods = Path.of(key, "mods");
            String token = token(mods);
            if (token.isEmpty()) {
                CACHE.remove(key);
                return Entry.NONE;
            }
            Entry hit = CACHE.get(key);
            if (hit != null && hit.token().equals(token)) {
                return hit;
            }
            JsonArray rows = ModJarMetadataReader.listModsFromDir(key);
            boolean readAll = allJarsOpen(mods);
            Entry fresh = new Entry(token, idsOf(rows), rows == null ? new JsonArray() : rows, knownOf(rows, readAll));
            if (readAll) {
                CACHE.put(key, fresh);
            }
            return fresh;
        } catch (RuntimeException e) {
            return Entry.NONE;
        }
    }

    /** Drops the kept answers (tests). */
    public static void clearForTests() {
        CACHE.clear();
    }

    /** Name, size and time of every file the reader would list; empty when there are none. */
    private static String token(Path mods) {
        if (!Files.isDirectory(mods)) {
            return "";
        }
        List<Path> jars = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(mods, ModJarMetadataReader::isModJarFile)) {
            for (Path p : stream) {
                jars.add(p);
            }
        } catch (IOException e) {
            return "";
        }
        jars.sort(Path::compareTo);
        StringBuilder sb = new StringBuilder();
        for (Path p : jars) {
            try {
                sb.append(p.getFileName()).append('\n').append(Files.size(p)).append('\n')
                        .append(Files.getLastModifiedTime(p).toMillis()).append('\n');
            } catch (IOException ignored) {
                sb.append(p.getFileName()).append("\n?\n?\n");
            }
        }
        return sb.toString();
    }

    private static boolean allJarsOpen(Path mods) {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(mods, ModJarMetadataReader::isModJarFile)) {
            for (Path p : stream) {
                String lower = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (!lower.endsWith(".jar") && !lower.endsWith(".disabled")) {
                    continue;
                }
                try (ZipFile ignored = new ZipFile(p.toFile())) {
                    // opens
                } catch (IOException e) {
                    return false;
                }
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static KnownModIds knownOf(JsonArray rows, boolean readAll) {
        Set<String> ids = new HashSet<>();
        Set<String> unsure = new HashSet<>();
        boolean complete = readAll && rows != null;
        if (rows != null) {
            for (JsonElement el : rows) {
                if (!el.isJsonObject()) {
                    continue;
                }
                var row = el.getAsJsonObject();
                if (row.has("disabled") && row.get("disabled").isJsonPrimitive() && row.get("disabled").getAsBoolean()) {
                    continue;
                }
                complete &= !row.has("loader_hint");
                note(row, ids, unsure);
                if (row.has("jar_in_jar") && row.get("jar_in_jar").isJsonArray()) {
                    for (JsonElement inner : row.getAsJsonArray("jar_in_jar")) {
                        note(inner.getAsJsonObject(), ids, unsure);
                    }
                }
            }
        }
        return new KnownModIds(ids, unsure, complete);
    }

    /** An id with no version can be read from the name of a file, so it proves nothing. */
    private static void note(com.google.gson.JsonObject row, Set<String> ids, Set<String> unsure) {
        if (!row.has("id") || row.get("id").isJsonNull()) {
            return;
        }
        boolean named = row.has("version") && !row.get("version").isJsonNull() && !"?".equals(row.get("version").getAsString());
        (named ? ids : unsure).add(row.get("id").getAsString().toLowerCase(Locale.ROOT));
    }

    private static List<String> idsOf(JsonArray mods) {
        Set<String> ids = new HashSet<>();
        if (mods != null) {
            for (JsonElement el : mods) {
                if (el.isJsonObject() && el.getAsJsonObject().has("disabled")
                        && el.getAsJsonObject().get("disabled").isJsonPrimitive()
                        && el.getAsJsonObject().get("disabled").getAsBoolean()) {
                    continue;
                }
                if (el.isJsonObject() && el.getAsJsonObject().has("id")
                        && !el.getAsJsonObject().get("id").isJsonNull()) {
                    ids.add(el.getAsJsonObject().get("id").getAsString());
                }
            }
        }
        return List.copyOf(new ArrayList<>(ids));
    }
}
