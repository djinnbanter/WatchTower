package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashFingerprintGrouper;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.status.CrashReviewProjection;
import java.util.ArrayList;
import java.util.List;

/** Writes the crash review flags on a crashes block, so every writer that builds or edits the block agrees. */
public final class CrashAckStamp {

    private CrashAckStamp() {
    }

    /**
     * The one place that writes the review flags on a crashes block: {@code acknowledged} on every row, the
     * {@code unreviewed} count, {@code latest_unreviewed} and the copy in {@code latest}. The scan write, the
     * ack write and the report reconcile all agree on {@link CrashReviewProjection}.
     */
    public static void stamp(JsonObject crashes, JsonObject acks) {
        if (!crashes.has(OpsCacheSchema.CRASHES_ENTRIES)
                || !crashes.get(OpsCacheSchema.CRASHES_ENTRIES).isJsonArray()) {
            return;
        }
        JsonArray entries = crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES);
        List<String> entryFiles = new ArrayList<>();
        JsonObject latestUnreviewed = null;
        for (JsonElement el : entries) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String file = row.has(OpsCacheSchema.ENTRY_FILE)
                    ? row.get(OpsCacheSchema.ENTRY_FILE).getAsString() : "";
            boolean acked = CrashReviewProjection.reviewed(acks, file);
            row.addProperty("acknowledged", acked);
            if (!file.isBlank()) {
                entryFiles.add(file);
            }
            if (!acked && !file.isBlank()
                    && (latestUnreviewed == null || mtimeOf(row) > mtimeOf(latestUnreviewed))) {
                latestUnreviewed = row;
            }
        }
        crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED,
                CrashReviewProjection.unreviewedFiles(entryFiles, acks));
        // Crashes with the same cause count once, as the Crashes page groups them; the nav and the issue card read this.
        crashes.addProperty("unreviewed_groups",
                CrashFingerprintGrouper.group(entries, acks).get("unreviewed_groups").getAsInt());
        if (latestUnreviewed != null) {
            crashes.add("latest_unreviewed", latestUnreviewed.deepCopy());
        } else {
            crashes.remove("latest_unreviewed");
        }
        // "latest" is a copy of the first row (the newest, see CrashAckSync.sortNewestFirst); keep its flag in step.
        if (crashes.has(OpsCacheSchema.CRASHES_LATEST) && crashes.get(OpsCacheSchema.CRASHES_LATEST).isJsonObject()
                && !entries.isEmpty() && entries.get(0).isJsonObject()) {
            crashes.add(OpsCacheSchema.CRASHES_LATEST, entries.get(0).deepCopy());
        }
    }

    static long mtimeOf(JsonObject row) {
        return row.has(OpsCacheSchema.ENTRY_MTIME) && row.get(OpsCacheSchema.ENTRY_MTIME).isJsonPrimitive()
                ? row.get(OpsCacheSchema.ENTRY_MTIME).getAsLong() : 0L;
    }
}
