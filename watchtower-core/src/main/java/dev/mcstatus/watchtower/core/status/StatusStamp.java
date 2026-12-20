package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsChange;
import dev.mcstatus.watchtower.core.ops.OpsSave;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.issues.ToldIssues;

import java.io.IOException;
import java.time.Instant;
import java.util.function.Consumer;

/**
 * Keeps the ops cache's {@code status} block in step with the document it sits in. {@link #save} is the one way
 * the writers save: the block is worked out from the document as the save leaves it, inside the same save, so a
 * reader never sees a block that belongs to an older document. The work is in memory only (no file is read), so
 * it is safe under the store lock.
 *
 * <p>An old cache has no block. {@link #readOrCompute} then works one out for the reader and writes nothing.
 */
public final class StatusStamp {

    /** Runs after a stamped save has been written. One listener; see {@link #onSaved}. */
    private static volatile Consumer<JsonObject> listener;

    private StatusStamp() {
    }

    /**
     * Saves like {@link OpsStore#save}, then sets {@code status} on the saved document. A save that skips its
     * write is not stamped, and the stored block stays as it was. An issue whose error a crash row of the document tells is
     * resolved in the same save ({@link ToldIssues}).
     */
    public static JsonObject save(OpsStore store, OpsChange body) throws IOException {
        return save(store, body, StatusLimits.live());
    }

    public static JsonObject save(OpsStore store, OpsChange body, StatusLimits limits) throws IOException {
        boolean[] skipped = {false};
        JsonObject saved = store.save(save -> {
            body.apply(new Tracking(save, skipped));
            if (!skipped[0]) {
                ToldIssues.apply(save.document(), Instant.now());
                stamp(save.document(), limits, Instant.now());
            }
        });
        if (!skipped[0]) {
            Consumer<JsonObject> l = listener;
            if (l != null) {
                l.accept(saved);
            }
        }
        return saved;
    }

    /** Works out the block from the document and sets it as {@code status}. */
    public static void stamp(JsonObject doc, StatusLimits limits, Instant now) {
        doc.add(OpsCacheSchema.STATUS, compute(doc, null, limits, now).toJson());
    }

    /** The status of a document, from its own contents; {@code facts} may be null. */
    public static Status compute(JsonObject doc, JsonObject facts, StatusLimits limits, Instant now) {
        return StatusProjection.of(StatusInputs.from(doc, facts, limits, now));
    }

    /** The stored block when the document has one, otherwise a block computed now. Writes nothing. */
    public static JsonObject readOrCompute(JsonObject doc, JsonObject facts, StatusLimits limits, Instant now) {
        if (doc != null && doc.has(OpsCacheSchema.STATUS) && doc.get(OpsCacheSchema.STATUS).isJsonObject()) {
            return doc.getAsJsonObject(OpsCacheSchema.STATUS).deepCopy();
        }
        return compute(doc, facts, limits, now).toJson();
    }

    /**
     * Sets the one listener that hears about every stamped save, with the document that was saved. It runs on the
     * saving thread after the store's lock is released, so it must hand work off and return. Null clears it.
     */
    public static void onSaved(Consumer<JsonObject> next) {
        listener = next;
    }

    /** Passes everything to the real save and notes a skipped write. */
    private static final class Tracking implements OpsSave {
        private final OpsSave inner;
        private final boolean[] skipped;

        Tracking(OpsSave inner, boolean[] skipped) {
            this.inner = inner;
            this.skipped = skipped;
        }

        @Override
        public JsonObject document() {
            return inner.document();
        }

        @Override
        public boolean sequenced() {
            return inner.sequenced();
        }

        @Override
        public int bumpSeq() throws IOException {
            return inner.bumpSeq();
        }

        @Override
        public void skipWrite() {
            inner.skipWrite();
            skipped[0] = true;
        }
    }
}
