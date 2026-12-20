package dev.mcstatus.watchtower;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.JsonReportStore;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.report.ReportRef;
import dev.mcstatus.watchtower.core.report.ReportStore;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.SwappableStores;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class ReportIndex {

    private static final Gson GSON = new Gson();
    private static final Object LOCK = new Object();
    private static final Map<Path, Cached> INDEXES = new HashMap<>();
    private static int rebuilds;

    private ReportIndex() {
    }

    public static List<Entry> entries(Path reportDir) throws IOException {
        Objects.requireNonNull(reportDir, "reportDir");
        Path dir = reportDir.toAbsolutePath().normalize();
        synchronized (LOCK) {
            Cached cached = INDEXES.get(dir);
            if (cached != null && unchanged(dir, cached)) {
                return new ArrayList<>(cached.entries);
            }
            Cached built = build(dir);
            rebuilds++;
            INDEXES.put(dir, built);
            return new ArrayList<>(built.entries);
        }
    }

    static int rebuildCount() {
        synchronized (LOCK) {
            return rebuilds;
        }
    }

    static void resetForTests() {
        synchronized (LOCK) {
            INDEXES.clear();
            rebuilds = 0;
        }
    }

    // Folder mtime can stay put when a facts file is added, so the name set is compared too.
    // Same names, sizes, and mtimes are not a rebuild. A bound store is keyed from listEveryFactsFile.
    private static boolean unchanged(Path dir, Cached cached) throws IOException {
        ReportStore store = StorageHandles.reportStore(dir);
        boolean fileStore = readsFiles(dir, store);
        if (fileStore != cached.fileStore) {
            return false;
        }
        if (!fileStore) {
            return signatureMatches(store, cached);
        }
        if (!sameFactsNames(store, cached.stamps)) {
            return false;
        }
        return filesMatch(dir, cached.stamps);
    }

    /**
     * Whether this folder's records are the JSON files. The engine kind of the handle that owns the folder says so
     * (D30); the store is a stable view that is never a {@code JsonReportStore}. With no handle, it is the store.
     */
    private static boolean readsFiles(Path dir, ReportStore store) {
        StorageHandle owner = StorageHandles.owner(SwappableStores.Kind.REPORTS, dir);
        if (owner != null) {
            return owner.engine() == StorageHandle.Engine.JSON;
        }
        return store instanceof JsonReportStore;
    }

    private static boolean sameFactsNames(ReportStore store, List<Stamp> stamps) throws IOException {
        List<ReportRef> refs = store.listEveryFactsFile();
        if (refs.size() != stamps.size()) {
            return false;
        }
        Set<String> listed = new HashSet<>();
        for (ReportRef ref : refs) {
            listed.add(ReportNames.factsName(ref.id()));
        }
        if (listed.size() != stamps.size()) {
            return false;
        }
        for (Stamp stamp : stamps) {
            if (!listed.contains(stamp.factsName)) {
                return false;
            }
        }
        return true;
    }

    private static boolean filesMatch(Path dir, List<Stamp> stamps) throws IOException {
        for (Stamp stamp : stamps) {
            Path facts = dir.resolve(stamp.factsName);
            if (!Files.isRegularFile(facts)) {
                return false;
            }
            if (Files.size(facts) != stamp.size) {
                return false;
            }
            if (!Files.getLastModifiedTime(facts).equals(stamp.mtime)) {
                return false;
            }
        }
        return true;
    }

    private static boolean signatureMatches(ReportStore store, Cached cached) throws IOException {
        List<ReportRef> refs = store.listEveryFactsFile();
        if (refs.size() != cached.signature.size()) {
            return false;
        }
        for (int i = 0; i < refs.size(); i++) {
            ReportRef ref = refs.get(i);
            if (!signature(store, ref).equals(cached.signature.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static Cached build(Path dir) throws IOException {
        ReportStore store = StorageHandles.reportStore(dir);
        boolean fileStore = readsFiles(dir, store);
        List<ReportRef> refs = store.listEveryFactsFile();
        List<Entry> entries = new ArrayList<>(refs.size());
        List<Stamp> stamps = new ArrayList<>(refs.size());
        List<RefSig> signature = new ArrayList<>(refs.size());
        for (ReportRef ref : refs) {
            String factsName = ReportNames.factsName(ref.id());
            long size;
            long modifiedAtMs;
            String body;
            if (fileStore) {
                Path factsPath = dir.resolve(factsName);
                FileTime mtime = Files.getLastModifiedTime(factsPath);
                size = Files.size(factsPath);
                modifiedAtMs = mtime.toMillis();
                stamps.add(new Stamp(factsName, size, mtime));
                body = store.factsJson(ref.id());
            } else {
                body = store.factsJson(ref.id());
                size = body == null ? 0L : body.length();
                modifiedAtMs = ref.modifiedAtMs();
                signature.add(new RefSig(ref.id(), modifiedAtMs, ref.briefName(), body == null ? -1 : body.length()));
            }
            Headlines headlines = headlines(body);
            entries.add(new Entry(
                    factsName,
                    ref.id(),
                    ref.briefName(),
                    modifiedAtMs,
                    size,
                    headlines.generated,
                    headlines.windowStart,
                    headlines.lookbackHours));
        }
        return new Cached(
                fileStore,
                List.copyOf(stamps),
                List.copyOf(entries),
                List.copyOf(signature));
    }

    private static RefSig signature(ReportStore store, ReportRef ref) throws IOException {
        String body = store.factsJson(ref.id());
        int length = body == null ? -1 : body.length();
        return new RefSig(ref.id(), ref.modifiedAtMs(), ref.briefName(), length);
    }

    private static Headlines headlines(String factsJson) {
        if (factsJson == null) {
            return Headlines.NONE;
        }
        try {
            JsonObject root = GSON.fromJson(factsJson, JsonObject.class);
            if (root == null || !root.has("meta") || !root.get("meta").isJsonObject()) {
                return Headlines.NONE;
            }
            JsonObject meta = root.getAsJsonObject("meta");
            String generated = primitiveString(meta, "generated");
            String windowStart = primitiveString(meta, "window_start");
            Integer lookback = null;
            if (meta.has("lookback_hours") && !meta.get("lookback_hours").isJsonNull()) {
                try {
                    lookback = meta.get("lookback_hours").getAsInt();
                } catch (RuntimeException ignored) {
                    lookback = null;
                }
            }
            return new Headlines(generated, windowStart, lookback);
        } catch (RuntimeException ignored) {
            return Headlines.NONE;
        }
    }

    private static String primitiveString(JsonObject meta, String key) {
        if (meta.has(key) && meta.get(key).isJsonPrimitive()) {
            return meta.get(key).getAsString();
        }
        return null;
    }

    /** Null generated, windowStart, or lookbackHours was absent from facts meta. */
    public record Entry(
            String factsName,
            String id,
            String briefName,
            long modifiedAtMs,
            long size,
            String generated,
            String windowStart,
            Integer lookbackHours) {
    }

    private record Stamp(String factsName, long size, FileTime mtime) {
    }

    private record RefSig(String id, long modifiedAtMs, String briefName, int factsLength) {
    }

    private record Headlines(String generated, String windowStart, Integer lookbackHours) {
        static final Headlines NONE = new Headlines(null, null, null);
    }

    private record Cached(
            boolean fileStore,
            List<Stamp> stamps,
            List<Entry> entries,
            List<RefSig> signature) {
    }
}
