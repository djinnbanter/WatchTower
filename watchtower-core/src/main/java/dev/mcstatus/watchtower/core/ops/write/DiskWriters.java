package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import dev.mcstatus.watchtower.core.ops.*;
import static dev.mcstatus.watchtower.core.ops.write.ScanWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ModWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.IssueWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.BackupWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReviewWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.LagWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReconcileWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.CacheBlocks.*;
import static dev.mcstatus.watchtower.core.ops.write.OpsCacheSave.*;

/** Writers for disk, lag streak, world pressure, soft hangs and the weekly digest. Moved from OpsCacheWriter without changes (R65 task 18). */
public final class DiskWriters {

    private DiskWriters() {
    }


    public static JsonObject applyDiskJump(
            OpsStore store,
            JsonObject block
    ) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            cache.add(OpsCacheSchema.DISK_JUMP, block);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyDiskJump(
            Path opsCachePath,
            Path statePath,
            JsonObject block
    ) throws IOException {
        return applyDiskJump(new JsonOpsStore(opsCachePath, statePath), block);
    }

    /**
     * Keeps {@code lag_issues.streak_seconds} at the live lag streak. A server that never lagged keeps no
     * lag_issues block; an unchanged value writes nothing.
     */
    public static JsonObject applyLagStreak(OpsStore store, int seconds) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            JsonObject block = cache.has(OpsCacheSchema.LAG_ISSUES) && cache.get(OpsCacheSchema.LAG_ISSUES).isJsonObject()
                    ? cache.getAsJsonObject(OpsCacheSchema.LAG_ISSUES) : null;
            if (block == null && seconds <= 0) {
                save.skipWrite();
                return;
            }
            if (block != null && block.has(OpsCacheSchema.LAG_ISSUES_STREAK_SECONDS)
                    && block.get(OpsCacheSchema.LAG_ISSUES_STREAK_SECONDS).isJsonPrimitive()
                    && block.get(OpsCacheSchema.LAG_ISSUES_STREAK_SECONDS).getAsInt() == seconds) {
                save.skipWrite();
                return;
            }
            if (block == null) {
                block = new JsonObject();
                cache.add(OpsCacheSchema.LAG_ISSUES, block);
            }
            block.addProperty(OpsCacheSchema.LAG_ISSUES_STREAK_SECONDS, seconds);
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    public static JsonObject applyDiskProjection(
            OpsStore store,
            JsonObject block
    ) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            cache.add(OpsCacheSchema.DISK_PROJECTION, block);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyDiskProjection(
            Path opsCachePath,
            Path statePath,
            JsonObject block
    ) throws IOException {
        return applyDiskProjection(new JsonOpsStore(opsCachePath, statePath), block);
    }

    /**
     * Persist world-pressure analysis, carrying forward streaks and classifier first_seen.
     */
    public static JsonObject applyWorldPressure(
            OpsStore store,
            JsonObject block
    ) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            String now = ZonedDateTime.now(ZoneId.systemDefault()).format(ISO);
            JsonObject prev = cache.has(OpsCacheSchema.WORLD_PRESSURE)
                    && cache.get(OpsCacheSchema.WORLD_PRESSURE).isJsonObject()
                    ? cache.getAsJsonObject(OpsCacheSchema.WORLD_PRESSURE) : null;

            JsonObject next = block != null ? block.deepCopy() : new JsonObject();
            next.remove(OpsCacheSchema.OLD_SCANNED_AT);
            next.addProperty(OpsCacheSchema.WORLD_PRESSURE_UPDATED_AT, now);

            // Carry first_seen from previous classifiers of the same kind:dimension
            Map<String, String> prevFirstSeen = new LinkedHashMap<>();
            if (prev != null && prev.has(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS)
                    && prev.get(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS).isJsonArray()) {
                for (JsonElement el : prev.getAsJsonArray(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject c = el.getAsJsonObject();
                    String kind = c.has("kind") ? c.get("kind").getAsString() : "";
                    String dim = c.has("dimension") ? c.get("dimension").getAsString() : "";
                    if (kind.isBlank() || dim.isBlank()) {
                        continue;
                    }
                    if (c.has("first_seen") && !c.get("first_seen").isJsonNull()) {
                        prevFirstSeen.put(kind + ":" + dim, c.get("first_seen").getAsString());
                    }
                }
            }
            if (next.has(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS)
                    && next.get(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS).isJsonArray()) {
                for (JsonElement el : next.getAsJsonArray(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject c = el.getAsJsonObject();
                    String kind = c.has("kind") ? c.get("kind").getAsString() : "";
                    String dim = c.has("dimension") ? c.get("dimension").getAsString() : "";
                    String key = kind + ":" + dim;
                    String first = prevFirstSeen.getOrDefault(key, now);
                    c.addProperty("first_seen", first);
                    c.addProperty("last_seen", now);
                }
            }

            // Prefer analyzer streaks; fall back to previous if missing
            if (!next.has(OpsCacheSchema.WORLD_PRESSURE_STREAKS)
                    || !next.get(OpsCacheSchema.WORLD_PRESSURE_STREAKS).isJsonObject()) {
                if (prev != null && prev.has(OpsCacheSchema.WORLD_PRESSURE_STREAKS)
                        && prev.get(OpsCacheSchema.WORLD_PRESSURE_STREAKS).isJsonObject()) {
                    next.add(OpsCacheSchema.WORLD_PRESSURE_STREAKS,
                            prev.getAsJsonObject(OpsCacheSchema.WORLD_PRESSURE_STREAKS).deepCopy());
                } else {
                    next.add(OpsCacheSchema.WORLD_PRESSURE_STREAKS, new JsonObject());
                }
            }

            cache.add(OpsCacheSchema.WORLD_PRESSURE, next);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now);
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyWorldPressure(
            Path opsCachePath,
            Path statePath,
            JsonObject block
    ) throws IOException {
        return applyWorldPressure(new JsonOpsStore(opsCachePath, statePath), block);
    }

    /**
     * Persist soft-hang / freeze peek for Issues live.
     */
    public static JsonObject applySoftHang(OpsStore store, JsonObject softHang) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            String now = ZonedDateTime.now(ZoneId.systemDefault()).format(ISO);
            if (softHang != null) {
                cache.add(OpsCacheSchema.SOFT_HANG, softHang.deepCopy());
            } else {
                cache.remove(OpsCacheSchema.SOFT_HANG);
            }
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now);
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applySoftHang(Path opsCachePath, JsonObject softHang) throws IOException {
        return applySoftHang(new JsonOpsStore(opsCachePath, null), softHang);
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applySoftHang(Path opsCachePath, Path statePath, JsonObject softHang) throws IOException {
        return applySoftHang(new JsonOpsStore(opsCachePath, statePath), softHang);
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyWeeklyDigest(
            Path opsCachePath,
            Path statePath,
            JsonObject entry,
            int historyMax
    ) throws IOException {
        return DigestWriters.applyWeeklyDigest(new JsonOpsStore(opsCachePath, statePath), entry, historyMax);
    }

    static boolean isNumber(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() && o.get(key).getAsJsonPrimitive().isNumber();
    }
}
