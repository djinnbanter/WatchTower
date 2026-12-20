package dev.mcstatus.watchtower.core.collect;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import dev.mcstatus.watchtower.core.collect.mods.ModMutateBackupStore;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.mods.Mutations;
import java.util.Objects;
import java.util.Set;

/**
 * Path-safe jar swap / undo / quarantine under {@code mods/} with backups in
 * {@code watchtower/mod-backups/}. Caller verifies Modrinth hashes before apply.
 */
public final class ModJarSwap {
    private ModJarSwap() {
    }

    public record Result(
            boolean ok,
            String backupId,
            String jarBasename,
            String errorCode,
            String message) {
        public static Result success(String backupId, String jarBasename) {
            return new Result(true, backupId, jarBasename, null, null);
        }

        public static Result fail(String code, String message) {
            return new Result(false, null, null, code, message);
        }
    }

    public record SwapMeta(
            String fromVersion,
            String toVersion,
            String jobId,
            String actorId,
            String actorName,
            String stagingFilename) {
    }

    /**
     * Backup the live jar, then write {@code stagingFile} under the new jar name from the meta
     * (refused as {@code bad_name} when it is missing or unusable) and remove the old jar from mods/.
     */
    public static Result applySwap(
            Path modsDir,
            Path backupsDir,
            Path stagingFile,
            String modId,
            String liveBasename,
            SwapMeta meta) {
        Objects.requireNonNull(modsDir, "modsDir");
        Objects.requireNonNull(backupsDir, "backupsDir");
        if (stagingFile == null || !Files.isRegularFile(stagingFile)) {
            return Result.fail("staging_missing", "Staging jar not found");
        }
        Path live = ModJarPaths.resolveTopLevelJar(modsDir, liveBasename);
        if (live == null) {
            return Result.fail("invalid_jar", "Jar must be a top-level file under mods/");
        }
        var liveOk = Mutations.allowed(live, modsDir);
        if (!liveOk.ok()) {
            return Result.fail("not_allowed", liveOk.message());
        }
        if (!Files.isRegularFile(live)) {
            return Result.fail("not_found", "Live jar not found: " + liveBasename);
        }

        // Every refusal happens before the backup, so a refused swap leaves nothing behind.
        String newName = meta != null ? meta.stagingFilename() : null;
        Path target = null;
        if (newName != null && newName.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
            target = ModJarPaths.resolveTopLevelJar(modsDir, newName);
        }
        if (target == null) {
            return Result.fail("bad_name", "The new jar has no usable file name, so nothing was changed");
        }
        var targetOk = Mutations.allowed(target, modsDir);
        if (!targetOk.ok()) {
            return Result.fail("not_allowed", targetOk.message());
        }
        boolean renamed = !target.equals(live);
        if (renamed && Files.exists(target)) {
            return Result.fail("name_taken", "A jar named " + target.getFileName() + " is already in mods/");
        }

        ModMutateBackupStore store = new ModMutateBackupStore(backupsDir);
        SwapMeta m = meta != null ? meta : new SwapMeta(null, null, null, null, null, null);
        ModMutateBackupStore.Result backup = store.createBackup(
                modsDir,
                modId,
                live.getFileName().toString(),
                m.fromVersion(),
                m.toVersion(),
                m.jobId(),
                m.actorId(),
                m.actorName(),
                ModMutateJob.KIND_SWAP);
        if (!backup.ok()) {
            return Result.fail(backup.errorCode(), backup.message());
        }

        try {
            // D-60: temp copy beside the target, fsync, safe move; the jar bytes are unchanged.
            SafeFiles.copy(stagingFile, target);
            String swappedSha256 = ModMutateBackupStore.sha256Hex(target);
            if (renamed) {
                Files.delete(live);
            }
            store.markSwappedIn(backup.record().backup_id, target.getFileName().toString(), swappedSha256);
            return Result.success(backup.record().backup_id, target.getFileName().toString());
        } catch (IOException e) {
            if (renamed) {
                try {
                    Files.deleteIfExists(target);
                } catch (IOException ignored) {
                }
            }
            // Attempt restore from the backup we just wrote
            ModMutateBackupStore.Result restored = store.restore(modsDir, backup.record().backup_id);
            String msg = dev.mcstatus.watchtower.core.mods.Mutations.ioReason(e);
            if (!restored.ok()) {
                return Result.fail("needs_manual_repair",
                        msg + "; restore also failed: " + restored.message());
            }
            return Result.fail("io_error", msg);
        }
    }

    /** Restore a prior backup into {@code mods/}. */
    public static Result undo(Path modsDir, Path backupsDir, String backupId) {
        if (backupId == null || backupId.isBlank()) {
            return Result.fail("invalid_backup", "backup_id required");
        }
        ModMutateBackupStore store = new ModMutateBackupStore(backupsDir);
        ModMutateBackupStore.Result restored = store.restore(modsDir, backupId);
        if (!restored.ok()) {
            return Result.fail(restored.errorCode(), restored.message());
        }
        String swappedIn = restored.record().swapped_in_basename;
        if (swappedIn != null && !swappedIn.equals(restored.record().jar_basename)) {
            Path extra = ModJarPaths.resolveTopLevelJar(modsDir, swappedIn);
            if (extra != null) {
                var extraOk = Mutations.allowed(extra, modsDir);
                if (!extraOk.ok()) {
                    return Result.fail("not_allowed", extraOk.message());
                }
                try {
                    Files.deleteIfExists(extra);
                } catch (IOException e) {
                    return Result.fail("io_error", dev.mcstatus.watchtower.core.mods.Mutations.ioReason(e));
                }
            }
        }
        return Result.success(restored.record().backup_id, restored.record().jar_basename);
    }

    /**
     * Move the live jar into backups and remove it from {@code mods/}.
     */
    public static Result quarantine(
            Path modsDir,
            Path backupsDir,
            String modId,
            String liveBasename,
            SwapMeta meta) {
        Path live = ModJarPaths.resolveTopLevelJar(modsDir, liveBasename);
        if (live == null) {
            return Result.fail("invalid_jar", "Jar must be a top-level file under mods/");
        }
        var liveOk = Mutations.allowed(live, modsDir);
        if (!liveOk.ok()) {
            return Result.fail("not_allowed", liveOk.message());
        }
        if (!Files.isRegularFile(live)) {
            return Result.fail("not_found", "Live jar not found: " + liveBasename);
        }

        ModMutateBackupStore store = new ModMutateBackupStore(backupsDir);
        SwapMeta m = meta != null ? meta : new SwapMeta(null, null, null, null, null, null);
        ModMutateBackupStore.Result backup = store.createBackup(
                modsDir,
                modId,
                live.getFileName().toString(),
                m.fromVersion(),
                "quarantined",
                m.jobId(),
                m.actorId(),
                m.actorName(),
                ModMutateJob.KIND_QUARANTINE);
        if (!backup.ok()) {
            return Result.fail(backup.errorCode(), backup.message());
        }
        try {
            Files.deleteIfExists(live);
            return Result.success(backup.record().backup_id, live.getFileName().toString());
        } catch (IOException e) {
            return Result.fail("io_error", dev.mcstatus.watchtower.core.mods.Mutations.ioReason(e));
        }
    }

    /** Undo latest backup for a mod (convenience). */
    public static Result undoLatest(Path modsDir, Path backupsDir, String modId) {
        ModMutateBackupStore store = new ModMutateBackupStore(backupsDir);
        var list = store.listBackups(modId);
        if (list.isEmpty()) {
            return Result.fail("not_found", "No backups for mod");
        }
        // listBackups preserves index order; pick newest by created_at
        ModMutateBackupStore.BackupRecord newest = list.stream()
                .max((a, b) -> {
                    String ca = a.created_at != null ? a.created_at : "";
                    String cb = b.created_at != null ? b.created_at : "";
                    return ca.compareTo(cb);
                })
                .orElse(null);
        if (newest == null) {
            return Result.fail("not_found", "No backups for mod");
        }
        return undo(modsDir, backupsDir, newest.backup_id);
    }

    /** Expose protect-set prune helper for runners holding in-flight backup ids. */
    public static void pruneBackups(Path backupsDir, Set<String> protectBackupIds) throws IOException {
        new ModMutateBackupStore(backupsDir).prune(protectBackupIds);
    }
}
