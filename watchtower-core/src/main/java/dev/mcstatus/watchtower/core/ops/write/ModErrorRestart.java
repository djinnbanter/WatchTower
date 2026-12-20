package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;

/**
 * A new server start rereads latest.log from its first line. The mod error counts then describe this start; they
 * are not added to the ones the last start left behind. The very first live scan keeps what the rotated-log catch-up
 * already added.
 */
final class ModErrorRestart {

    private ModErrorRestart() {
    }

    /** True when this scan read latest.log from its first byte and the live tail has run before. */
    static boolean isNewRun(JsonObject cache, OpsLogTailScanner.ScanResult scan) {
        if (scan.context() == null || !scan.context().has(OpsLogTailScanner.LOG_FROM_START)
                || !cache.has(OpsCacheSchema.MOD_LOG_ERRORS) || !cache.get(OpsCacheSchema.MOD_LOG_ERRORS).isJsonObject()) {
            return false;
        }
        return cache.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS).has(OpsCacheSchema.MOD_LOG_LIVE_SCANNED_AT);
    }

    /** The cache to merge new mod error rows into: the cache itself, or a copy with the old counts dropped. */
    static JsonObject base(JsonObject cache, OpsLogTailScanner.ScanResult scan) {
        if (!isNewRun(cache, scan)) {
            return cache;
        }
        JsonObject copy = cache.deepCopy();
        copy.remove(OpsCacheSchema.MOD_LOG_ERRORS);
        return copy;
    }
}
