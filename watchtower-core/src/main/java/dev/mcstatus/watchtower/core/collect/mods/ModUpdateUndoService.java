package dev.mcstatus.watchtower.core.collect.mods;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.ModJarPaths;
import dev.mcstatus.watchtower.core.collect.ModJarSwap;
import dev.mcstatus.watchtower.core.mods.Mutations;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lists and restores whole WatchTower mod-update batches from {@code watchtower/mod-backups/index.json}
 * so an owner can recover offline from the CLI when a server will not start.
 */
public final class ModUpdateUndoService {

    public record UpdateBatch(
            String id,
            String createdAt,
            String actorName,
            List<ModMutateBackupStore.BackupRecord> records) {
    }

    public record RestoredEntry(
            String modId,
            String removedJar,
            String restoredJar,
            String fromVersion,
            String toVersion,
            String backupId) {
    }

    public record UndoResult(
            boolean ok,
            String updateId,
            List<RestoredEntry> restored,
            List<String> mismatches,
            String error) {
        public static UndoResult success(String updateId, List<RestoredEntry> restored) {
            return new UndoResult(true, updateId, List.copyOf(restored), List.of(), null);
        }

        public static UndoResult fail(String updateId, List<String> mismatches, String error) {
            return new UndoResult(false, updateId, List.of(),
                    mismatches != null ? List.copyOf(mismatches) : List.of(), error);
        }
    }

    private ModUpdateUndoService() {
    }

    /** Returns recorded WatchTower updates for {@code serverDir}, newest first. */
    public static List<UpdateBatch> listUpdates(Path serverDir) {
        if (serverDir == null) {
            return List.of();
        }
        Path backupsDir = WatchtowerFiles.modBackupsDir(serverDir);
        ModMutateBackupStore store = new ModMutateBackupStore(backupsDir);
        List<ModMutateBackupStore.BackupRecord> all = store.listBackups(null);
        if (all.isEmpty()) {
            return List.of();
        }

        Map<String, List<ModMutateBackupStore.BackupRecord>> byId = new LinkedHashMap<>();
        for (ModMutateBackupStore.BackupRecord r : all) {
            if (r == null) {
                continue;
            }
            if (r.kind != null && !r.kind.isBlank()
                    && !"swap".equalsIgnoreCase(r.kind)
                    && !"batch_swap".equalsIgnoreCase(r.kind)) {
                continue;
            }
            String id = (r.job_id != null && !r.job_id.isBlank()) ? r.job_id : r.backup_id;
            if (id == null || id.isBlank()) {
                continue;
            }
            byId.computeIfAbsent(id, k -> new ArrayList<>()).add(r);
        }

        List<UpdateBatch> batches = new ArrayList<>();
        for (var e : byId.entrySet()) {
            List<ModMutateBackupStore.BackupRecord> recs = List.copyOf(e.getValue());
            String newestAt = recs.stream()
                    .map(r -> r.created_at != null ? r.created_at : "")
                    .max(Comparator.naturalOrder())
                    .orElse("");
            String actor = recs.stream()
                    .map(r -> r.actor_name)
                    .filter(a -> a != null && !a.isBlank())
                    .findFirst()
                    .orElse(null);
            batches.add(new UpdateBatch(e.getKey(), newestAt, actor, recs));
        }

        batches.sort(Comparator.comparing(UpdateBatch::createdAt, Comparator.reverseOrder()));
        return List.copyOf(batches);
    }

    public static UndoResult undoLast(Path serverDir, boolean force) {
        List<UpdateBatch> updates = listUpdates(serverDir);
        if (updates.isEmpty()) {
            return UndoResult.fail(null, List.of(), "No WatchTower updates found in mod backups.");
        }
        return undoBatch(serverDir, updates.get(0), force);
    }

    public static UndoResult undoUpdate(Path serverDir, String updateId, boolean force) {
        if (updateId == null || updateId.isBlank()) {
            return UndoResult.fail(null, List.of(), "Update id is required.");
        }
        String wanted = updateId.trim();
        for (UpdateBatch batch : listUpdates(serverDir)) {
            if (wanted.equals(batch.id())) {
                return undoBatch(serverDir, batch, force);
            }
        }
        return UndoResult.fail(wanted, List.of(), "No WatchTower update found with id: " + wanted);
    }

    private static UndoResult undoBatch(Path serverDir, UpdateBatch batch, boolean force) {
        Path modsDir = serverDir.resolve("mods");
        Path backupsDir = WatchtowerFiles.modBackupsDir(serverDir);

        List<String> problems = new ArrayList<>();
        for (ModMutateBackupStore.BackupRecord r : batch.records()) {
            validateBackupFile(backupsDir, r, problems);
            if (!force) {
                validateLiveJar(modsDir, r, problems);
            }
        }
        if (!problems.isEmpty()) {
            return UndoResult.fail(batch.id(), problems, String.join(System.lineSeparator(), problems));
        }

        List<RestoredEntry> restored = new ArrayList<>();
        for (ModMutateBackupStore.BackupRecord r : batch.records()) {
            String removedJar = (r.swapped_in_basename != null && !r.swapped_in_basename.isBlank())
                    ? r.swapped_in_basename
                    : r.jar_basename;
            ModJarSwap.Result res = ModJarSwap.undo(modsDir, backupsDir, r.backup_id);
            if (!res.ok()) {
                return UndoResult.fail(batch.id(), List.of(res.message()),
                        "Undo stopped on " + r.mod_id + ": " + res.message());
            }
            restored.add(new RestoredEntry(
                    r.mod_id,
                    removedJar,
                    r.jar_basename,
                    r.from_version,
                    r.to_version,
                    r.backup_id));
        }
        CliUndoNote.write(serverDir, batch.id(), java.time.Instant.now(), restored);
        return UndoResult.success(batch.id(), restored);
    }

    private static void validateBackupFile(
            Path backupsDir,
            ModMutateBackupStore.BackupRecord r,
            List<String> problems) {
        if (r.relative_dir == null || r.jar_basename == null) {
            problems.add("Backup record " + r.backup_id + " is incomplete.");
            return;
        }
        String rel = r.relative_dir.replace('\\', '/');
        if (rel.contains("..") || rel.startsWith("/")) {
            problems.add("Backup path for " + r.mod_id + " is invalid.");
            return;
        }
        Path dir = backupsDir.resolve(rel).normalize();
        Path backupJar = dir.startsWith(backupsDir) ? ModJarPaths.resolveTopLevelJar(dir, r.jar_basename) : null;
        if (backupJar == null || !Files.isRegularFile(backupJar)) {
            problems.add("Backup jar missing on disk: " + r.jar_basename);
            return;
        }
        Path hashFile = backupJar.resolveSibling(backupJar.getFileName().toString() + ".sha256");
        if (Files.isRegularFile(hashFile)) {
            try {
                String expected = Files.readString(hashFile, StandardCharsets.UTF_8).trim();
                String actual = ModMutateBackupStore.sha256Hex(backupJar);
                if (!expected.equalsIgnoreCase(actual)) {
                    problems.add("Saved backup jar " + r.jar_basename + " does not match its checksum.");
                }
            } catch (IOException e) {
                problems.add("Could not read backup jar " + r.jar_basename + ": " + e.getMessage());
            }
        }
    }

    private static void validateLiveJar(
            Path modsDir,
            ModMutateBackupStore.BackupRecord r,
            List<String> problems) {
        String expectedJar = (r.swapped_in_basename != null && !r.swapped_in_basename.isBlank())
                ? r.swapped_in_basename
                : r.jar_basename;
        Path currentPath = ModJarPaths.resolveTopLevelJar(modsDir, expectedJar);
        if (currentPath == null || !Mutations.allowed(currentPath, modsDir).ok()) {
            problems.add("Invalid jar path for " + expectedJar);
            return;
        }
        if (!Files.isRegularFile(currentPath)) {
            problems.add("Expected jar is missing from mods/: " + expectedJar + " (changed or removed by hand)");
            return;
        }
        if (r.swapped_in_sha256 != null && !r.swapped_in_sha256.isBlank()) {
            try {
                String actual = ModMutateBackupStore.sha256Hex(currentPath);
                if (!r.swapped_in_sha256.equalsIgnoreCase(actual)) {
                    problems.add("Jar in mods/ was changed by hand after WatchTower updated it: " + expectedJar);
                    return;
                }
            } catch (IOException e) {
                problems.add("Could not read jar in mods/: " + expectedJar);
                return;
            }
        }
        if (r.jar_basename != null && !r.jar_basename.equals(expectedJar)) {
            Path restoreTarget = ModJarPaths.resolveTopLevelJar(modsDir, r.jar_basename);
            if (restoreTarget != null && Files.exists(restoreTarget)) {
                problems.add("Original jar name already exists in mods/: " + r.jar_basename);
            }
        }
    }
}
