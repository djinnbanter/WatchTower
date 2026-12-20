package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import java.io.IOException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import static dev.mcstatus.watchtower.core.ops.write.CacheBlocks.*;
import static dev.mcstatus.watchtower.core.ops.write.OpsCacheSave.*;

/** Writer for the known-issue rows a full log scan reads from latest.log. */
public final class KnownIssueWriters {

    private KnownIssueWriters() {
    }

    /**
     * Adds the known-issue rows a full log scan read from {@code latest.log}. They merge into the silent-fail rows
     * by the same key the live tail uses, so a line seen by both is one row. Nothing is written when there are none.
     */
    public static void applyFullScanSilentFails(OpsStore store, List<JsonObject> rows) throws IOException {
        OpsCacheSave.save(store, save -> {
            if (rows == null || rows.isEmpty()) {
                save.skipWrite();
                return;
            }
            JsonObject cache = save.document();
            JsonArray merged = ModWriters.mergeSilentFails(cache, rows, true);
            JsonObject block = new JsonObject();
            block.addProperty(OpsCacheSchema.SILENT_FAILS_SCANNED_AT,
                    ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            block.addProperty(OpsCacheSchema.SILENT_FAILS_NEW_COUNT, rows.size());
            block.add(OpsCacheSchema.SILENT_FAILS_ENTRIES, merged);
            cache.add(OpsCacheSchema.SILENT_FAILS, block);
        });
    }
}
