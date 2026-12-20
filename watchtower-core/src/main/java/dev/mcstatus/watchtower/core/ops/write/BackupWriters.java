package dev.mcstatus.watchtower.core.ops.write;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.BackupVerifyAttacher;
import java.io.IOException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import dev.mcstatus.watchtower.core.ops.*;
import static dev.mcstatus.watchtower.core.ops.write.ScanWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ModWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.IssueWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.DiskWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReviewWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.LagWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.ReconcileWriters.*;
import static dev.mcstatus.watchtower.core.ops.write.CacheBlocks.*;
import static dev.mcstatus.watchtower.core.ops.write.OpsCacheSave.*;

/** Writers for the live backup block, the verify result and external backups. Moved from OpsCacheWriter without changes (R65 task 18). */
public final class BackupWriters {

    private BackupWriters() {
    }


    public static JsonObject applyBackupsLive(
            OpsStore store,
            JsonObject lastBackup,
            JsonElement backupInventory
    ) throws IOException {
        return applyBackupsLive(store, lastBackup, backupInventory, Double.NaN);
    }

    /** Same, and also writes {@code stale_hours} (the server's own limit) so the Desk never reads a raw setting. */
    public static JsonObject applyBackupsLive(
            OpsStore store,
            JsonObject lastBackup,
            JsonElement backupInventory,
            double staleHours
    ) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            JsonObject block = new JsonObject();
            block.addProperty(OpsCacheSchema.BACKUPS_LIVE_UPDATED_AT, now.format(ISO));
            if (Double.isFinite(staleHours)) {
                block.addProperty("stale_hours", staleHours);
            }
            if (lastBackup != null) {
                JsonObject lb = lastBackup.deepCopy();
                // Ensure live consumers always have age_hours
                if (!lb.has("age_hours") || lb.get("age_hours").isJsonNull()) {
                    if (lb.has("age_days") && !lb.get("age_days").isJsonNull()) {
                        lb.addProperty("age_hours",
                                Math.round(lb.get("age_days").getAsDouble() * 24.0 * 10.0) / 10.0);
                    }
                }
                block.add("last_backup", lb);
                // Mirror status for older consumers that read backups_live.status
                if (lb.has("status") && lb.get("status").isJsonPrimitive()) {
                    block.addProperty("status", lb.get("status").getAsString());
                }
            }
            if (backupInventory != null && backupInventory.isJsonArray()) {
                JsonObject previous = cache.has(OpsCacheSchema.BACKUPS_LIVE)
                        && cache.get(OpsCacheSchema.BACKUPS_LIVE).isJsonObject()
                        ? cache.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE)
                        : null;
                JsonArray inv = BackupVerifyAttacher.mergePreserving(
                        backupInventory.getAsJsonArray(), previous);
                block.add("inventory", inv);
                // The collector says when its 15-file cap cut the list. The flag lives beside the list, not on the row.
                boolean truncated = lastBackup != null && lastBackup.has("inventory_truncated")
                        && lastBackup.get("inventory_truncated").isJsonPrimitive()
                        && lastBackup.get("inventory_truncated").getAsBoolean();
                if (truncated) {
                    block.addProperty("inventory_truncated", true); // left out when the list is whole
                }
                if (block.has("last_backup") && block.get("last_backup").isJsonObject()) {
                    block.getAsJsonObject("last_backup").remove("inventory_truncated");
                }
                double totalGb = 0;
                for (JsonElement el : inv) {
                    if (el.isJsonObject() && el.getAsJsonObject().has("size_gb")
                            && !el.getAsJsonObject().get("size_gb").isJsonNull()) {
                        totalGb += el.getAsJsonObject().get("size_gb").getAsDouble();
                    }
                }
                JsonObject summary = new JsonObject();
                summary.addProperty("file_count", inv.size());
                summary.addProperty("total_gb", Math.round(totalGb * 10.0) / 10.0);
                block.add("inventory_summary", summary);
            } else if (backupInventory != null && backupInventory.isJsonObject()) {
                // One shape for inventory_summary (R45 spec 3.5): only {file_count, total_gb}, as on the list path.
                JsonObject given = backupInventory.getAsJsonObject();
                if (isNumber(given, "file_count") && isNumber(given, "total_gb")) {
                    JsonObject summary = new JsonObject();
                    summary.addProperty("file_count", given.get("file_count").getAsInt());
                    summary.addProperty("total_gb", Math.round(given.get("total_gb").getAsDouble() * 10.0) / 10.0);
                    block.add("inventory_summary", summary);
                }
            }
            cache.add(OpsCacheSchema.BACKUPS_LIVE, block);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyBackupsLive(
            Path opsCachePath,
            Path statePath,
            JsonObject lastBackup,
            JsonElement backupInventory
    ) throws IOException {
        return applyBackupsLive(new JsonOpsStore(opsCachePath, statePath), lastBackup, backupInventory);
    }

    /** Update {@code verify} on a single inventory row by absolute path. */
    public static JsonObject applyBackupVerify(
            OpsStore store,
            String backupPath,
            JsonObject verify
    ) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            if (!cache.has(OpsCacheSchema.BACKUPS_LIVE) || !cache.get(OpsCacheSchema.BACKUPS_LIVE).isJsonObject()) {
                save.skipWrite();
                return;
            }
            JsonObject block = cache.getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE).deepCopy();
            if (block.has("inventory") && block.get("inventory").isJsonArray() && verify != null) {
                String key = BackupVerifyAttacher.normalizePath(backupPath);
                for (JsonElement el : block.getAsJsonArray("inventory")) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject item = el.getAsJsonObject();
                    if (key.equals(BackupVerifyAttacher.pathKey(item))) {
                        JsonObject v = verify.deepCopy();
                        // The first-sight count (R29) rides in with the verify but lives on the row.
                        if (v.has(BackupVerifyAttacher.COUNT_FILES) && v.has(BackupVerifyAttacher.COUNT_SIZE)) {
                            item.add(BackupVerifyAttacher.COUNT_FILES, v.remove(BackupVerifyAttacher.COUNT_FILES));
                            item.add(BackupVerifyAttacher.COUNT_SIZE, v.remove(BackupVerifyAttacher.COUNT_SIZE));
                        }
                        item.add("verify", v);
                    }
                }
            }
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            cache.add(OpsCacheSchema.BACKUPS_LIVE, block);
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyBackupVerify(
            Path opsCachePath,
            Path statePath,
            String backupPath,
            JsonObject verify
    ) throws IOException {
        return applyBackupVerify(new JsonOpsStore(opsCachePath, statePath), backupPath, verify);
    }

    public static JsonObject applyBackupExternal(
            OpsStore store,
            JsonObject backupExternal
    ) throws IOException {
        return OpsCacheSave.save(store, save -> {
            JsonObject cache = save.document();
            ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
            if (backupExternal != null) {
                cache.add(OpsCacheSchema.BACKUP_EXTERNAL, backupExternal.deepCopy());
            }
            cache.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cache.addProperty(OpsCacheSchema.UPDATED_AT, now.format(ISO));
            if (save.sequenced()) {
                cache.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static JsonObject applyBackupExternal(
            Path opsCachePath,
            Path statePath,
            JsonObject backupExternal
    ) throws IOException {
        return applyBackupExternal(new JsonOpsStore(opsCachePath, statePath), backupExternal);
    }
}
