package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Holds the ops data in memory. For tests and for degraded mode. What it keeps after a save is exactly what
 * {@link JsonOpsStore} would read back from its file.
 */
public final class InMemoryOpsStore implements OpsStore, CounterSwitchable, dev.mcstatus.watchtower.core.storage.MemoryBacked {

    /** Only ever replaced by {@link #save}, never edited after it is published, so reads need no lock. */
    private volatile JsonObject document = OpsCacheReader.empty();
    private volatile int seq;
    /** Non-null when the counter lives in the state document, as it does for the SQLite and JSON stores. */
    private final Path statePath;

    public InMemoryOpsStore() {
        this.statePath = null;
    }

    /** Starts from {@code seed} and counts through {@code StateManager.incrementOpsCacheSeq(statePath)}. */
    InMemoryOpsStore(JsonObject seed, Path statePath) {
        this.document = JsonParser.parseString(JsonOpsStore.GSON.toJson(seed)).getAsJsonObject();
        this.statePath = statePath;
    }

    /** The seeded constructor behind a name the main-code architecture test allows. */
    public static InMemoryOpsStore seeded(JsonObject seed, Path statePath) {
        return new InMemoryOpsStore(seed, statePath);
    }

    /** A view on the same document whose saves have no counter; this store itself when it keeps none. */
    @Override
    public OpsStore withoutCounter() {
        return countsThroughState() ? new NoCounter() : this;
    }

    @Override
    public Path statePath() {
        return statePath;
    }

    boolean countsThroughState() {
        return statePath != null;
    }

    /** The counter, for tests. */
    public int seq() {
        return seq;
    }

    @Override
    public JsonObject readDocument() {
        return document.deepCopy();
    }

    @Override
    public JsonElement readSection(String section) {
        JsonElement found = document.get(section);
        return found == null ? null : found.deepCopy();
    }

    @Override
    public JsonObject save(OpsChange change) throws IOException {
        return save(change, true);
    }

    private synchronized JsonObject save(OpsChange change, boolean counted) throws IOException {
        JsonObject working = document.deepCopy();
        Save save = new Save(working, counted);
        change.apply(save);
        if (!save.skipped) {
            document = JsonParser.parseString(JsonOpsStore.GSON.toJson(working)).getAsJsonObject();
        }
        return working;
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
    }

    private final class NoCounter implements OpsStore {
        @Override
        public JsonObject readDocument() {
            return InMemoryOpsStore.this.readDocument();
        }

        @Override
        public JsonElement readSection(String section) {
            return InMemoryOpsStore.this.readSection(section);
        }

        @Override
        public JsonObject save(OpsChange change) throws IOException {
            return InMemoryOpsStore.this.save(change, false);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    private final class Save implements OpsSave {
        private final JsonObject document;
        private final boolean counted;
        private boolean bumped;
        private boolean skipped;

        Save(JsonObject document, boolean counted) {
            this.document = document;
            this.counted = counted;
        }

        @Override
        public JsonObject document() {
            return document;
        }

        @Override
        public boolean sequenced() {
            return counted;
        }

        @Override
        public int bumpSeq() throws IOException {
            if (!counted) {
                throw new IllegalStateException("bumpSeq on a store without a counter");
            }
            if (bumped) {
                throw new IllegalStateException("bumpSeq called twice in one save");
            }
            if (skipped) {
                throw new IllegalStateException("bumpSeq after skipWrite");
            }
            if (statePath != null) {
                int fromState = StateManager.incrementOpsCacheSeq(statePath);
                bumped = true;
                return fromState;
            }
            bumped = true;
            int next = seq + 1;
            seq = next;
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
