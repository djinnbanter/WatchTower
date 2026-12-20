package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.report.ReportRef;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public final class FactsCache {

    private static final Gson GSON = new Gson();
    private static final Object LOCK = new Object();
    private static final Map<Path, Cached> ENTRIES = new ConcurrentHashMap<>();
    private static int parses;

    private FactsCache() {
    }

    public static Optional<JsonObject> latest(Path reportDir) throws IOException {
        JsonObject stored = document(reportDir);
        return stored == null ? Optional.empty() : Optional.of(stored.deepCopy());
    }

    /** A mutable copy, or null when {@link #latest} is empty. */
    public static JsonObject deepCopy(Path reportDir) throws IOException {
        JsonObject stored = document(reportDir);
        return stored == null ? null : stored.deepCopy();
    }

    static int parseCount() {
        synchronized (LOCK) {
            return parses;
        }
    }

    static void resetForTests() {
        synchronized (LOCK) {
            ENTRIES.clear();
            parses = 0;
        }
    }

    private static JsonObject document(Path reportDir) throws IOException {
        Objects.requireNonNull(reportDir, "reportDir");
        Path dir = reportDir.toAbsolutePath().normalize();
        ReportRef ref = DashboardHttpServer.latestReportRef(dir);
        if (ref == null) {
            return null;
        }
        Path factsPath = dir.resolve(ReportNames.factsName(ref.id()));
        Key key;
        String body = null;
        if (Files.isRegularFile(factsPath)) {
            key = Key.file(dir, Files.size(factsPath), Files.getLastModifiedTime(factsPath).toMillis());
        } else {
            body = StorageHandles.reportStore(dir).factsJson(ref.id());
            if (body == null) {
                return null;
            }
            key = Key.stored(dir, ref.id(), body.length(), ref.modifiedAtMs());
        }
        synchronized (LOCK) {
            Cached cached = ENTRIES.get(dir);
            if (cached != null && cached.key.equals(key)) {
                return cached.document;
            }
        }
        if (body == null) {
            body = StorageHandles.reportStore(dir).factsJson(ref.id());
            if (body == null) {
                return null;
            }
        }
        JsonObject parsed = GSON.fromJson(body, JsonObject.class);
        if (parsed == null) {
            return null;
        }
        synchronized (LOCK) {
            Cached raced = ENTRIES.get(dir);
            if (raced != null && raced.key.equals(key)) {
                return raced.document;
            }
            parses++;
            ENTRIES.put(dir, new Cached(key, parsed));
            return parsed;
        }
    }

    /** A file is keyed by size and mtime; stored text with no file is keyed by id, length, and modifiedAtMs. The directory is on both so two folders do not share a document. */
    private record Key(
            Path dir, boolean fromFile, long size, long mtime, String id, int length, long modifiedAtMs) {

        static Key file(Path dir, long size, long mtime) {
            return new Key(dir, true, size, mtime, null, 0, 0L);
        }

        static Key stored(Path dir, String id, int length, long modifiedAtMs) {
            return new Key(dir, false, -1L, -1L, id, length, modifiedAtMs);
        }
    }

    private record Cached(Key key, JsonObject document) {
    }
}
