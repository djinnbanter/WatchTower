package dev.mcstatus.watchtower.core.ops;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Keeps the ops data in {@code watchtower/ops-cache.json}. This is the existing file code, moved behind
 * {@link OpsStore}: same lock, same loader, same temp-file-and-atomic-move writer.
 */
public final class JsonOpsStore implements OpsStore {

    /** Pretty printing, and no serializeNulls: null members stay out of the file. */
    static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** The CLI and the server both write this file: one process at a time reads, changes and writes it (D15). */
    private static final Duration LOCK_WAIT = Duration.ofSeconds(10);

    private final Path opsCachePath;
    private final Path statePath;

    public JsonOpsStore(Path opsCachePath, Path statePath) {
        this.opsCachePath = opsCachePath;
        this.statePath = statePath;
    }

    @Override
    public JsonObject readDocument() throws IOException {
        return OpsCacheReader.load(opsCachePath);
    }

    @Override
    public Path statePath() {
        return statePath;
    }

    @Override
    public JsonElement readSection(String section) throws IOException {
        return readDocument().get(section);
    }

    @Override
    public JsonObject save(OpsChange change) throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(opsCachePath)) {
            try (SafeFiles.Lock ignored = opsCachePath == null ? null : SafeFiles.lock(opsCachePath, LOCK_WAIT)) {
                JsonObject cache = OpsCacheReader.loadForWrite(opsCachePath);
                OpsCacheReader.checkWritable(opsCachePath);
                Save save = new Save(cache);
                change.apply(save);
                if (!save.skipped) {
                    writeUnlocked(opsCachePath, cache);
                }
                return cache;
            }
        }
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
    }

    /** Writes the whole cache document in the JSON engine's format. Used when records move back to JSON and to stage an export, so it takes no lock (a lock file would land in the staging folder). */
    public static void writeDocument(Path opsCachePath, JsonObject doc) throws IOException {
        writeRaw(opsCachePath, doc);
    }

    /** The caller holds the path lock and {@link SafeFiles#lock}. Ops cache stays {@link Durability#SYNC} (D-62, D17). */
    static void writeUnlocked(Path opsCachePath, JsonObject doc) throws IOException {
        OpsCacheReader.checkWritable(opsCachePath);
        writeRaw(opsCachePath, doc);
    }

    private static void writeRaw(Path opsCachePath, JsonObject doc) throws IOException {
        if (opsCachePath == null) {
            return;
        }
        SafeFiles.writeString(opsCachePath, GSON.toJson(doc) + System.lineSeparator(), Durability.SYNC);
    }

    private final class Save implements OpsSave {
        private final JsonObject document;
        private boolean bumped;
        private boolean skipped;

        Save(JsonObject document) {
            this.document = document;
        }

        @Override
        public JsonObject document() {
            return document;
        }

        @Override
        public boolean sequenced() {
            return statePath != null;
        }

        @Override
        public int bumpSeq() throws IOException {
            if (statePath == null) {
                throw new IllegalStateException("bumpSeq on a store without a counter");
            }
            if (bumped) {
                throw new IllegalStateException("bumpSeq called twice in one save");
            }
            if (skipped) {
                throw new IllegalStateException("bumpSeq after skipWrite");
            }
            int next = StateManager.incrementOpsCacheSeq(statePath);
            bumped = true;
            return next;
        }

        @Override
        public void skipWrite() {
            if (bumped) {
                throw new IllegalStateException("skipWrite after bumpSeq");
            }
            skipped = true;
        }
    }
}
