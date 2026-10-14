package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;

/**
 * Holds the ops data in memory with its own counter. For tests. What it keeps after a save is exactly what
 * {@link JsonOpsStore} would read back from its file.
 */
public final class InMemoryOpsStore implements OpsStore {

    /** Only ever replaced by {@link #save}, never edited after it is published, so reads need no lock. */
    private volatile JsonObject document = OpsCacheReader.empty();
    private volatile int seq;

    public InMemoryOpsStore() {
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
    public synchronized JsonObject save(OpsChange change) throws IOException {
        JsonObject working = document.deepCopy();
        Save save = new Save(working);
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
            return true;
        }

        @Override
        public int bumpSeq() {
            if (bumped) {
                throw new IllegalStateException("bumpSeq called twice in one save");
            }
            if (skipped) {
                throw new IllegalStateException("bumpSeq after skipWrite");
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
