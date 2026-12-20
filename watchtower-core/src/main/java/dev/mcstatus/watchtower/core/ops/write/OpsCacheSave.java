package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsChange;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.ReviewedEpisode;
import dev.mcstatus.watchtower.core.status.StatusStamp;

import java.io.IOException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.function.Consumer;

import static dev.mcstatus.watchtower.core.ops.write.CacheBlocks.ISO;

/**
 * The one place the ops-cache writers in this package save. Every writer here calls {@link #save}; the
 * mutate and the evaluate-then-swap loop are moved from OpsCacheWriter without changes (R65 task 18).
 * Not the one place in the repo: RuleFindingsSink, RulebookUpdate, RuleIdMigration, IssueIdMigration and
 * IssueKeyMigration call {@code StatusStamp.save} directly, as they did before the split.
 */
public final class OpsCacheSave {

    /** How many times a pass is run outside the lock before it runs inside it. */
    public static final int EVAL_ATTEMPTS = 3;

    private OpsCacheSave() {
    }

    /** One save on the store: load, change, stamp, write. */
    public static JsonObject save(OpsStore store, OpsChange body) throws IOException {
        return StatusStamp.save(store, body);
    }

    /**
     * Load → mutate → write as one save on the store (prevents clobber from concurrent schedulers).
     */
    public static JsonObject mutate(OpsStore store, Consumer<JsonObject> mutator) throws IOException {
        return save(store, save -> {
            JsonObject cache = save.document();
            if (mutator != null) {
                mutator.accept(cache);
            }
            String now = ZonedDateTime.now(ZoneId.systemDefault()).format(ISO);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now);
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject mutate(Path opsCachePath, Consumer<JsonObject> mutator) throws IOException {
        if (opsCachePath == null) {
            return OpsCacheReader.empty();
        }
        return mutate(new JsonOpsStore(opsCachePath, null), mutator);
    }

    /**
     * Runs {@code evaluation} on a copy of the document, outside the store's lock (R49 T5, spec 3.3). The lock only
     * swaps the result in, and only while nothing else was saved meanwhile; otherwise the pass runs again on the new
     * document. After {@link #EVAL_ATTEMPTS} misses it runs under the lock, as before, so a busy ledger still
     * refreshes. That loop is the one retry; a failed save is not retried.
     */
    public static JsonObject evaluateThenSwap(OpsStore store, Consumer<JsonObject> evaluation) throws IOException {
        for (int attempt = 0; attempt < EVAL_ATTEMPTS; attempt++) {
            JsonObject base = store.readDocument();
            JsonObject evaluated = base.deepCopy();
            evaluation.accept(evaluated);
            boolean[] swapped = {false};
            JsonObject saved = save(store, save -> {
                JsonObject cache = save.document();
                if (!cache.equals(base)) {
                    save.skipWrite();
                    return;
                }
                replaceContents(cache, evaluated);
                if (save.sequenced()) {
                    cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
                }
                swapped[0] = true;
            });
            if (swapped[0]) {
                ReviewedEpisode.dropAcks(store, base, evaluated);
                return saved;
            }
        }
        JsonObject[] before = new JsonObject[1];
        JsonObject out = save(store, save -> {
            JsonObject cache = save.document();
            before[0] = cache.deepCopy();
            evaluation.accept(cache);
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
        ReviewedEpisode.dropAcks(store, before[0], out);
        return out;
    }

    public static void replaceContents(JsonObject target, JsonObject source) {
        java.util.List<String> keys = new java.util.ArrayList<>(target.keySet());
        for (String k : keys) {
            target.remove(k);
        }
        for (java.util.Map.Entry<String, com.google.gson.JsonElement> e : source.entrySet()) {
            target.add(e.getKey(), e.getValue());
        }
    }
}
