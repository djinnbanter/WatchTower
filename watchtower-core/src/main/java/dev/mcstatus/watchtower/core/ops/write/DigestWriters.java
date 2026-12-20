package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;

import java.io.IOException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/** The weekly digest history in the ops cache. */
public final class DigestWriters {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private DigestWriters() {
    }

    /**
     * Prepend a weekly digest entry and cap history to {@code historyMax} (newest-first).
     */
    public static JsonObject applyWeeklyDigest(
            OpsStore store,
            JsonObject entry,
            int historyMax
    ) throws IOException {
        return applyWeeklyDigest(store, entry, historyMax, false);
    }

    /** As above. With {@code replaceNewest} the entry takes the place of the newest one instead of being added. */
    public static JsonObject applyWeeklyDigest(
            OpsStore store,
            JsonObject entry,
            int historyMax,
            boolean replaceNewest
    ) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            JsonObject block = cache.has(OpsCacheSchema.WEEKLY_DIGEST)
                    && cache.get(OpsCacheSchema.WEEKLY_DIGEST).isJsonObject()
                    ? cache.getAsJsonObject(OpsCacheSchema.WEEKLY_DIGEST)
                    : new JsonObject();
            JsonArray history = block.has(OpsCacheSchema.WEEKLY_DIGEST_HISTORY)
                    && block.get(OpsCacheSchema.WEEKLY_DIGEST_HISTORY).isJsonArray()
                    ? block.getAsJsonArray(OpsCacheSchema.WEEKLY_DIGEST_HISTORY)
                    : new JsonArray();
            JsonArray next = new JsonArray();
            if (entry != null) {
                next.add(entry);
            }
            boolean skipped = false;
            for (JsonElement el : history) {
                if (replaceNewest && entry != null && !skipped) {
                    skipped = true;
                    continue;
                }
                next.add(el);
            }
            int cap = Math.max(1, historyMax);
            while (next.size() > cap) {
                next.remove(next.size() - 1);
            }
            block.add(OpsCacheSchema.WEEKLY_DIGEST_HISTORY, next);
            block.addProperty(OpsCacheSchema.UPDATED_AT, ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            cache.add(OpsCacheSchema.WEEKLY_DIGEST, block);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }
}
