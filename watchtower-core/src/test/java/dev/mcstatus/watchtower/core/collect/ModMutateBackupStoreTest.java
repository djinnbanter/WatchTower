package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.collect.mods.ModMutateBackupStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModMutateBackupStoreTest {

    @TempDir
    Path temp;

    @Test
    void createAndRestoreRoundTrip() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("foo-1.0.jar"), "original-bytes");

        ModMutateBackupStore store = new ModMutateBackupStore(backups);
        var created = store.createBackup(mods, "foo", "foo-1.0.jar",
                "1.0", "1.1", "mut_1", "acc_1", "owner", "swap");
        assertTrue(created.ok(), created.message());
        assertTrue(Files.exists(backups.resolve("index.json")));

        Files.writeString(mods.resolve("foo-1.0.jar"), "replaced");
        var restored = store.restore(mods, created.record().backup_id);
        assertTrue(restored.ok(), restored.message());
        assertEquals("original-bytes", Files.readString(mods.resolve("foo-1.0.jar")));
    }

    @Test
    void pruneKeepsLastFivePerMod() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("foo-1.0.jar"), "v0");

        ModMutateBackupStore store = new ModMutateBackupStore(backups);
        for (int i = 0; i < 7; i++) {
            Files.writeString(mods.resolve("foo-1.0.jar"), "v" + i);
            // distinct created_at via sleep-free: mutate file content; createBackup uses Instant.now
            // Ensure ordering by sleeping briefly when Instant resolution is coarse on Windows
            Thread.sleep(5);
            var r = store.createBackup(mods, "foo", "foo-1.0.jar",
                    "v" + i, "v" + (i + 1), "mut_" + i, "acc", "a", "swap");
            assertTrue(r.ok(), r.message());
        }
        assertEquals(5, store.listBackups("foo").size());
    }

    @Test
    void pruneNeverRemovesProtectedBackup() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("foo-1.0.jar"), "x");

        ModMutateBackupStore store = new ModMutateBackupStore(backups);
        String firstId = null;
        for (int i = 0; i < 6; i++) {
            Thread.sleep(5);
            Set<String> protect = firstId != null ? Set.of(firstId) : Set.of();
            var r = store.createBackup(mods, "foo", "foo-1.0.jar",
                    "a", "b", "mut_" + i, "acc", "a", "swap", protect);
            assertTrue(r.ok(), r.message());
            if (i == 0) {
                firstId = r.record().backup_id;
            }
        }
        final String protectId = firstId;
        // Newest 5 + protected oldest that fell outside the window
        assertTrue(store.listBackups("foo").size() >= 5);
        assertTrue(store.listBackups("foo").stream().anyMatch(b -> protectId.equals(b.backup_id)));
    }

    private static String sha256Hex(Path p) throws Exception {
        return java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
    }

    private static Path backupJar(ModMutateBackupStore store, ModMutateBackupStore.BackupRecord r) {
        return store.backupsDir().resolve(r.relative_dir).resolve(r.jar_basename);
    }

    private static java.util.List<String> names(Path dir) throws Exception {
        try (java.util.stream.Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private ModMutateBackupStore.BackupRecord makeBackup(ModMutateBackupStore store, Path mods) throws Exception {
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("foo-1.0.jar"), "original-bytes");
        var created = store.createBackup(mods, "foo", "foo-1.0.jar",
                "1.0", "1.1", "mut_1", "acc_1", "owner", "swap");
        assertTrue(created.ok(), created.message());
        return created.record();
    }

    @Test
    void backupWritesHashFile() throws Exception {
        ModMutateBackupStore store = new ModMutateBackupStore(temp.resolve("mod-backups"));
        var rec = makeBackup(store, temp.resolve("mods"));
        Path jar = backupJar(store, rec);
        Path hashFile = jar.resolveSibling(jar.getFileName() + ".sha256");
        assertTrue(Files.isRegularFile(hashFile));
        assertEquals(sha256Hex(jar), Files.readString(hashFile).trim());
    }

    @Test
    void restoreChecksHash() throws Exception {
        Path mods = temp.resolve("mods");
        ModMutateBackupStore store = new ModMutateBackupStore(temp.resolve("mod-backups"));
        var rec = makeBackup(store, mods);
        Path jar = backupJar(store, rec);
        byte[] bytes = Files.readAllBytes(jar);
        bytes[0] ^= 0x01;
        Files.write(jar, bytes);
        Files.writeString(mods.resolve("foo-1.0.jar"), "live-bytes");

        var restored = store.restore(mods, rec.backup_id);
        assertFalse(restored.ok());
        assertEquals("hash_mismatch", restored.errorCode());
        assertEquals("live-bytes", Files.readString(mods.resolve("foo-1.0.jar")));
        assertEquals(java.util.List.of("foo-1.0.jar"), names(mods));
    }

    @Test
    void restoreIsAtomic() throws Exception {
        Path mods = temp.resolve("mods");
        ModMutateBackupStore store = new ModMutateBackupStore(temp.resolve("mod-backups"));
        var rec = makeBackup(store, mods);
        Files.writeString(mods.resolve("foo-1.0.jar"), "live-bytes");

        var restored = store.restore(mods, rec.backup_id, (from, to) -> {
            throw new java.io.IOException("disk gone");
        });
        assertFalse(restored.ok());
        assertEquals("live-bytes", Files.readString(mods.resolve("foo-1.0.jar")));
        assertEquals(java.util.List.of("foo-1.0.jar"), names(mods));
    }

    @Test
    void restoreWithoutHashStillWorks() throws Exception {
        Path mods = temp.resolve("mods");
        ModMutateBackupStore store = new ModMutateBackupStore(temp.resolve("mod-backups"));
        var rec = makeBackup(store, mods);
        Path jar = backupJar(store, rec);
        Files.deleteIfExists(jar.resolveSibling(jar.getFileName() + ".sha256"));
        Files.writeString(mods.resolve("foo-1.0.jar"), "live-bytes");

        var restored = store.restore(mods, rec.backup_id);
        assertTrue(restored.ok(), restored.message());
        assertEquals("original-bytes", Files.readString(mods.resolve("foo-1.0.jar")));
    }

    @Test
    void pathEscapeFails() {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        ModMutateBackupStore store = new ModMutateBackupStore(backups);
        var r = store.createBackup(mods, "foo", "../secrets.jar",
                "a", "b", "mut", "acc", "a", "swap");
        assertFalse(r.ok());
        assertEquals("invalid_jar", r.errorCode());

        var badMod = store.createBackup(mods, "../evil", "foo.jar",
                "a", "b", "mut", "acc", "a", "swap");
        assertFalse(badMod.ok());
        assertEquals("invalid_mod_id", badMod.errorCode());
    }

    @Test
    void restoreRefusesWatchtowerJar() throws Exception {
        Path mods = temp.resolve("mods");
        Files.createDirectories(mods);
        Path own = Files.writeString(mods.resolve("watchtower-neoforge-1.2.0.jar"), "the-real-watchtower");
        ModMutateBackupStore store = new ModMutateBackupStore(temp.resolve("mod-backups"));
        var created = store.createBackup(mods, "watchtower", "watchtower-neoforge-1.2.0.jar", "1", "2",
                "j", "acc", "owner", "swap");
        assertTrue(created.ok(), created.message());
        Files.writeString(own, "changed-since");

        var r = store.restore(mods, created.record().backup_id);
        assertFalse(r.ok());
        assertEquals("not_allowed", r.errorCode());
        assertEquals("changed-since", Files.readString(own), "the live jar was not replaced");
        try (var s = Files.list(mods)) {
            assertEquals(1, s.count(), "no temp file left in mods/");
        }
    }

    @Test
    void unreadableIndexIsNeverOverwritten() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Files.createDirectories(mods);
        Files.createDirectories(backups);
        Files.writeString(mods.resolve("foo-1.0.jar"), "bytes");
        String broken = "[{\"backup_id\": \"keep-me\", ";
        Files.writeString(backups.resolve("index.json"), broken);

        ModMutateBackupStore store = new ModMutateBackupStore(backups);
        var created = store.createBackup(mods, "foo", "foo-1.0.jar",
                "1.0", "1.1", "mut_1", "acc", "a", "swap");
        assertFalse(created.ok(), "a bad index must stop the backup, not start a new one");
        assertEquals(broken, Files.readString(backups.resolve("index.json")), "bad index left as found");

        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class, () -> store.prune(Set.of()));
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> store.markSwappedIn("keep-me", "x.jar"));
        assertEquals(broken, Files.readString(backups.resolve("index.json")));
        assertTrue(store.listBackups(null).isEmpty(), "reads stay empty, no throw");
    }

    @Test
    void brokenIndexMessageIsPlainAndHasARecoveryHint() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Files.createDirectories(mods);
        Files.createDirectories(backups);
        Files.writeString(mods.resolve("foo-1.0.jar"), "bytes");
        Files.writeString(backups.resolve("index.json"), "[{\"backup_id\": \"keep-me\", ");

        var created = new ModMutateBackupStore(backups).createBackup(mods, "foo", "foo-1.0.jar",
                "1.0", "1.1", "mut_1", "acc", "a", "swap");
        assertFalse(created.ok());
        String msg = created.message();
        assertFalse(msg.contains("com.google") || msg.contains("JsonSyntax") || msg.contains("line 1")
                || msg.contains("column") || msg.contains("Expected"), "no parser text: " + msg);
        assertTrue(msg.contains("index.json"), "names the file to move: " + msg);
        assertTrue(msg.contains("try again"), "says what to do next: " + msg);
    }

    @Test
    void missingIndexStillStartsEmpty() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("foo-1.0.jar"), "bytes");
        ModMutateBackupStore store = new ModMutateBackupStore(backups);
        assertTrue(store.listBackups(null).isEmpty());
        var created = store.createBackup(mods, "foo", "foo-1.0.jar",
                "1.0", "1.1", "mut_1", "acc", "a", "swap");
        assertTrue(created.ok(), created.message());
        assertEquals(1, store.listBackups(null).size());
    }

    /** An index that exists but cannot be read must stop the backup; it used to come back empty and get saved over. */
    @Test
    void indexThatCannotBeReadIsNeverWiped() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Files.createDirectories(mods);
        Files.createDirectories(backups);
        Files.writeString(mods.resolve("foo-1.0.jar"), "bytes");
        Path index = backups.resolve("index.json");
        String original = "[{\"backup_id\": \"keep-me\"}]";
        Files.writeString(index, original);

        org.junit.jupiter.api.Assumptions.assumeTrue(
                index.getFileSystem().supportedFileAttributeViews().contains("posix"), "POSIX modes only");
        Files.setPosixFilePermissions(index, java.util.Set.of());
        try {
            boolean readFails;
            try {
                Files.readString(index);
                readFails = false;
            } catch (java.io.IOException e) {
                readFails = true;
            }
            org.junit.jupiter.api.Assumptions.assumeTrue(readFails, "this user can read a mode 000 file (root?)");

            var created = new ModMutateBackupStore(backups).createBackup(mods, "foo", "foo-1.0.jar",
                    "1.0", "1.1", "mut_1", "acc", "a", "swap");
            assertFalse(created.ok(), "an unreadable index must stop the backup");
        } finally {
            Files.setPosixFilePermissions(index, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
        }
        assertEquals(original, Files.readString(index), "index left as found");
    }
}
