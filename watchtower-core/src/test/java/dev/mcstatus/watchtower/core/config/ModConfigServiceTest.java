package dev.mcstatus.watchtower.core.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.TestLinks;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.AccessDeniedException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModConfigServiceTest {

    @TempDir
    Path temp;

    private Path serverWithConfig(String rel, String body) throws Exception {
        Path server = temp.resolve("server");
        Path file = server.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, body);
        return server;
    }

    @Test
    void listFindsConfigToml() throws Exception {
        Path server = serverWithConfig("config/a.toml", "x = 1\n");
        List<JsonObject> list = ModConfigService.list(server);
        assertEquals(1, list.size());
        assertEquals("config/a.toml", list.get(0).get("path").getAsString());
    }

    @Test
    void resolveRejectsEscapeAndMods() {
        Path server = temp.resolve("server");
        assertThrows(IllegalArgumentException.class,
                () -> ModConfigService.resolveConfigFile(server, "../secrets.txt"));
        assertThrows(IllegalArgumentException.class,
                () -> ModConfigService.resolveConfigFile(server, "mods/x.jar"));
        assertThrows(IllegalArgumentException.class,
                () -> ModConfigService.resolveConfigFile(server, "config/../../etc/passwd"));
    }

    @Test
    void secretHintDetectsPasswordKey() throws Exception {
        Path server = serverWithConfig("config/secret.toml", "password = \"hunter2\"\n");
        List<JsonObject> list = ModConfigService.list(server);
        assertTrue(list.get(0).get("secret_hint").getAsBoolean());
        assertTrue(ModConfigService.secretHint("api_key = \"x\""));
        assertFalse(ModConfigService.secretHint("enabled = true"));
    }

    @Test
    void readReturnsContentAndWarnings() throws Exception {
        Path server = serverWithConfig("config/bad.json", "{not-json");
        JsonObject r = ModConfigService.read(server, "config/bad.json");
        assertEquals("{not-json", r.get("content").getAsString());
        assertTrue(r.getAsJsonArray("parse_warnings").size() >= 1);
    }

    @Test
    void saveBackupAndUndoRestoresBytes() throws Exception {
        Path server = serverWithConfig("config/a.toml", "x = 1\n");
        Path wt = temp.resolve("watchtower");
        Files.createDirectories(wt);
        JsonObject before = ModConfigService.read(server, "config/a.toml");
        long mtime = before.get("mtime").getAsLong();

        JsonObject saved = ModConfigService.save(server, wt, "config/a.toml", "x = 2\n", mtime);
        assertEquals("x = 2\n", Files.readString(server.resolve("config/a.toml")));
        assertTrue(saved.has("backup_path"));

        JsonObject undone = ModConfigService.undo(server, wt, "config/a.toml");
        assertEquals("x = 1\n", Files.readString(server.resolve("config/a.toml")));
        assertEquals("config/a.toml", undone.get("path").getAsString());
    }

    @Test
    void saveStaleMtimeConflicts() throws Exception {
        Path server = serverWithConfig("config/a.toml", "x = 1\n");
        Path wt = temp.resolve("watchtower");
        Files.createDirectories(wt);
        assertThrows(ModConfigService.ConflictException.class,
                () -> ModConfigService.save(server, wt, "config/a.toml", "x = 2\n", 1L));
    }

    @Test
    void saveOversizeRefused() throws Exception {
        Path server = serverWithConfig("config/a.toml", "x = 1\n");
        Path wt = temp.resolve("watchtower");
        Files.createDirectories(wt);
        long mtime = Files.getLastModifiedTime(server.resolve("config/a.toml")).toInstant().getEpochSecond();
        String huge = "a".repeat(ModConfigService.MAX_CONTENT_BYTES + 1);
        assertThrows(ModConfigService.OversizeException.class,
                () -> ModConfigService.save(server, wt, "config/a.toml", huge, mtime));
    }

    @Test
    void readTomlOffersFormEditor() throws Exception {
        Path server = serverWithConfig("config/a.toml", "[recipes]\nbulkPressing = false\n");
        JsonObject r = ModConfigService.read(server, "config/a.toml");
        assertEquals("form", r.get("editor").getAsString());
        assertTrue(r.has("fields"));
        assertTrue(r.getAsJsonArray("fields").size() >= 1);
        assertTrue(r.has("content"));
    }

    @Test
    void readJsonStaysRawWithoutFields() throws Exception {
        Path server = serverWithConfig("config/a.json", "{\"x\":1}\n");
        JsonObject r = ModConfigService.read(server, "config/a.json");
        assertEquals("raw", r.get("editor").getAsString());
        assertFalse(r.has("fields"));
    }

    @Test
    void readBadTomlFallsBackToRaw() throws Exception {
        Path server = serverWithConfig("config/bad.toml", "not = = toml\n");
        JsonObject r = ModConfigService.read(server, "config/bad.toml");
        assertEquals("raw", r.get("editor").getAsString());
        assertFalse(r.has("fields"));
    }

    @Test
    void saveFieldsWritesAndBacksUp() throws Exception {
        Path server = serverWithConfig("config/a.toml", "# keep\nx = 1\n");
        Path wt = temp.resolve("watchtower");
        Files.createDirectories(wt);
        JsonObject before = ModConfigService.read(server, "config/a.toml");
        long mtime = before.get("mtime").getAsLong();
        JsonArray fields = before.getAsJsonArray("fields");

        // Flip the root integer
        for (int i = 0; i < fields.size(); i++) {
            JsonObject f = fields.get(i).getAsJsonObject();
            if ("x".equals(f.get("key").getAsString()) && "integer".equals(f.get("kind").getAsString())) {
                f.addProperty("value", 99);
            }
        }

        JsonObject saved = ModConfigService.saveFields(server, wt, "config/a.toml", fields, mtime);
        assertTrue(saved.has("backup_path"));
        String written = Files.readString(server.resolve("config/a.toml"));
        assertTrue(written.startsWith("# keep"));
        assertTrue(written.contains("x = 99"));
        assertFalse(written.contains("WatchTower form rewrite"));
        assertTrue(TomlFormModel.parse(written).formOk());
    }

    @Test
    void saveFieldsRejectsInvalidTree() throws Exception {
        Path server = serverWithConfig("config/a.toml", "x = 1\n");
        Path wt = temp.resolve("watchtower");
        Files.createDirectories(wt);
        long mtime = Files.getLastModifiedTime(server.resolve("config/a.toml")).toInstant().getEpochSecond();
        JsonArray bad = new JsonArray();
        JsonObject leaf = new JsonObject();
        leaf.addProperty("kind", "nope");
        leaf.addProperty("key", "x");
        leaf.addProperty("path", "x");
        leaf.addProperty("section", "");
        leaf.addProperty("value", 1);
        bad.add(leaf);
        assertThrows(IllegalArgumentException.class,
                () -> ModConfigService.saveFields(server, wt, "config/a.toml", bad, mtime));
    }

    @Test
    void modConfigRefusesSymlinkOut() throws Exception {
        Path server = serverWithConfig("config/a.toml", "x = 1\n");
        Path outside = Files.createDirectories(temp.resolve("outside"));
        Files.writeString(outside.resolve("secret.toml"), "token = \"abc\"\n");
        Path link = TestLinks.dirLink(server.resolve("config").resolve("escape"), outside);
        try {
            assertThrows(IllegalArgumentException.class,
                    () -> ModConfigService.resolveConfigFile(server, "config/escape/secret.toml"));
            assertThrows(IllegalArgumentException.class,
                    () -> ModConfigService.read(server, "config/escape/secret.toml"));
            assertThrows(IllegalArgumentException.class,
                    () -> ModConfigService.save(server, temp.resolve("wt"), "config/escape/new.toml", "x = 2\n", 0L));
            assertFalse(Files.exists(outside.resolve("new.toml")));
            // A real file inside config/ still resolves.
            assertTrue(ModConfigService.resolveConfigFile(server, "config/a.toml").endsWith("a.toml"));
        } finally {
            Files.deleteIfExists(link);
        }
    }

    private static long mtimeOf(Path file) throws Exception {
        return Files.getLastModifiedTime(file).toInstant().getEpochSecond();
    }

    private static boolean posix() {
        return java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    }

    /** R50 final review I3a: a config that is a link to a real file inside config/ stays a link after a save. */
    @Test
    void saveWritesThroughASymlinkedFile() throws Exception {
        Path server = serverWithConfig("config/real/a.toml", "x = 1\n");
        Path wt = Files.createDirectories(temp.resolve("watchtower"));
        Path link = server.resolve("config/linked.toml");
        try {
            Files.createSymbolicLink(link, server.resolve("config/real/a.toml"));
        } catch (java.io.IOException | UnsupportedOperationException e) {
            Assumptions.abort("SKIPPED: cannot create a symlink here (" + e + ")");
        }
        ModConfigService.save(server, wt, "config/linked.toml", "x = 2\n", mtimeOf(link));
        assertTrue(Files.isSymbolicLink(link), "the link is still a link");
        assertEquals("x = 2\n", Files.readString(server.resolve("config/real/a.toml")), "the real file got the text");
        ModConfigService.undo(server, wt, "config/linked.toml");
        assertTrue(Files.isSymbolicLink(link), "undo keeps the link too");
        assertEquals("x = 1\n", Files.readString(server.resolve("config/real/a.toml")));
    }

    /** R50 final review I3c: a config the admin made read-only is refused, as before the safe-write move. */
    @Test
    void saveAndUndoRefuseAReadOnlyConfig() throws Exception {
        Path server = serverWithConfig("config/a.toml", "x = 1\n");
        Path wt = Files.createDirectories(temp.resolve("watchtower"));
        Path file = server.resolve("config/a.toml");
        ModConfigService.save(server, wt, "config/a.toml", "x = 2\n", mtimeOf(file));
        Assumptions.assumeTrue(file.toFile().setReadOnly(), "cannot mark the file read-only here");
        try {
            Assumptions.assumeFalse(Files.isWritable(file), "this user can write a read-only file (root?)");
            long mtime = mtimeOf(file);
            assertThrows(AccessDeniedException.class,
                    () -> ModConfigService.save(server, wt, "config/a.toml", "x = 3\n", mtime));
            assertThrows(AccessDeniedException.class, () -> ModConfigService.undo(server, wt, "config/a.toml"));
            assertEquals("x = 2\n", Files.readString(file), "the protected file is untouched");
        } finally {
            file.toFile().setWritable(true);
        }
    }

    /** R50 final review I3b (POSIX only; the VM proves it): the mode of the old file survives a save and an undo. */
    @Test
    void saveAndUndoKeepTheFileMode() throws Exception {
        Assumptions.assumeTrue(posix(), "POSIX modes only");
        Path server = serverWithConfig("config/a.toml", "x = 1\n");
        Path wt = Files.createDirectories(temp.resolve("watchtower"));
        Path file = server.resolve("config/a.toml");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-rw-r--"));
        ModConfigService.save(server, wt, "config/a.toml", "x = 2\n", mtimeOf(file));
        assertEquals("rw-rw-r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r-----"));
        ModConfigService.undo(server, wt, "config/a.toml");
        assertEquals("rw-r-----", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        assertEquals("x = 1\n", Files.readString(file));
    }

    @Test
    void newestBackupIsPickedByCounterNotByName() throws Exception {
        Path server = serverWithConfig("config/a.toml", "live\n");
        Path wt = temp.resolve("watchtower");
        Path dir = ModConfigService.backupDirFor(wt, "config/a.toml");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("20260101-000000.bak"), "first\n");
        Files.writeString(dir.resolve("20260101-000000-1.bak"), "second\n");
        Files.writeString(dir.resolve("20260101-000000-2.bak"), "third\n");
        Files.writeString(dir.resolve("20260101-000000-10.bak"), "eleventh\n");

        ModConfigService.undo(server, wt, "config/a.toml");
        assertEquals("eleventh\n", Files.readString(server.resolve("config/a.toml")));
    }

    @Test
    void undoBacksUpTheCurrentFileFirstSoUndoCanBeUndone() throws Exception {
        Path server = serverWithConfig("config/a.toml", "x = 1\n");
        Path wt = temp.resolve("watchtower");
        Files.createDirectories(wt);
        long mtime = ModConfigService.read(server, "config/a.toml").get("mtime").getAsLong();
        ModConfigService.save(server, wt, "config/a.toml", "x = 2\n", mtime);

        ModConfigService.undo(server, wt, "config/a.toml");
        assertEquals("x = 1\n", Files.readString(server.resolve("config/a.toml")));
        ModConfigService.undo(server, wt, "config/a.toml");
        assertEquals("x = 2\n", Files.readString(server.resolve("config/a.toml")),
                "the second undo brings back what the first one replaced");
    }

    private static List<String> bakNames(Path dir) throws Exception {
        try (var s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    /** A failed Undo must not leave its own pre-undo copy as the newest backup, or the next Undo restores nothing. */
    @Test
    void aFailedUndoLeavesNoExtraBackupAndTheNextUndoStillRestores() throws Exception {
        Path server = serverWithConfig("config/a.toml", "x = 1\n");
        Path wt = Files.createDirectories(temp.resolve("watchtower"));
        Path file = server.resolve("config/a.toml");
        ModConfigService.save(server, wt, "config/a.toml", "x = 2\n", mtimeOf(file));
        Path dir = ModConfigService.backupDirFor(wt, "config/a.toml");
        List<String> before = bakNames(dir);
        Assumptions.assumeTrue(file.toFile().setReadOnly(), "cannot mark the file read-only here");
        try {
            Assumptions.assumeFalse(Files.isWritable(file), "this user can write a read-only file (root?)");
            assertThrows(AccessDeniedException.class, () -> ModConfigService.undo(server, wt, "config/a.toml"));
            assertEquals(before, bakNames(dir), "the failed undo left no backup behind");
        } finally {
            file.toFile().setWritable(true);
        }
        ModConfigService.undo(server, wt, "config/a.toml");
        assertEquals("x = 1\n", Files.readString(file), "the next undo restores the saved copy, not the live file");
    }

    @Test
    void moreThanTwentySavesInOneSecondKeepDistinctNames() throws Exception {
        Path server = serverWithConfig("config/a.toml", "v0\n");
        Path wt = Files.createDirectories(temp.resolve("watchtower"));
        Path file = server.resolve("config/a.toml");
        for (int i = 1; i <= 25; i++) {
            Files.writeString(file, "v" + i + "\n");
            ModConfigService.writeBackup(wt, "config/a.toml", file, "20260101-000000");
        }
        Path dir = ModConfigService.backupDirFor(wt, "config/a.toml");
        assertEquals(25, bakNames(dir).size(), "every backup kept its own file");
        Files.writeString(file, "live\n");
        ModConfigService.undo(server, wt, "config/a.toml");
        assertEquals("v25\n", Files.readString(file), "the newest of the 25 comes back first");
    }

    @Test
    void pruneKeepsTheNewestTenAndDropsTheOldest() throws Exception {
        Path server = serverWithConfig("config/a.toml", "x = 1\n");
        Path wt = Files.createDirectories(temp.resolve("watchtower"));
        Path dir = ModConfigService.backupDirFor(wt, "config/a.toml");
        Files.createDirectories(dir);
        for (int i = 1; i <= 12; i++) {
            Files.writeString(dir.resolve(String.format("20260101-0000%02d.bak", i)), "old" + i);
        }
        Path file = server.resolve("config/a.toml");
        ModConfigService.save(server, wt, "config/a.toml", "x = 2\n", mtimeOf(file));

        List<String> left = bakNames(dir);
        assertEquals(ModConfigService.MAX_BACKUPS_PER_FILE, left.size());
        assertFalse(left.contains("20260101-000001.bak"));
        assertFalse(left.contains("20260101-000002.bak"));
        assertFalse(left.contains("20260101-000003.bak"));
        assertTrue(left.contains("20260101-000012.bak"), "newer old ones stay");
    }

    @Test
    void legacyNamesWithoutACounterStillWork() throws Exception {
        Path server = serverWithConfig("config/a.toml", "live\n");
        Path wt = temp.resolve("watchtower");
        Path dir = ModConfigService.backupDirFor(wt, "config/a.toml");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("20251231-235959.bak"), "older\n");
        Files.writeString(dir.resolve("20260101-000000.bak"), "newer\n");

        ModConfigService.undo(server, wt, "config/a.toml");
        assertEquals("newer\n", Files.readString(server.resolve("config/a.toml")));
    }

    /** Two names that sort the same (a legacy name next to a plain one) fall back to the file time. */
    @Test
    void sameStampAndCounterFallBackToTheFileTime() throws Exception {
        Path server = serverWithConfig("config/a.toml", "live\n");
        Path wt = temp.resolve("watchtower");
        Path dir = ModConfigService.backupDirFor(wt, "config/a.toml");
        Files.createDirectories(dir);
        Path plain = dir.resolve("20260101-000000.bak");
        Path odd = dir.resolve("20260101-000000-old.bak");
        Files.writeString(plain, "plain\n");
        Files.writeString(odd, "odd\n");
        Files.setLastModifiedTime(plain, java.nio.file.attribute.FileTime.fromMillis(2_000_000_000_000L));
        Files.setLastModifiedTime(odd, java.nio.file.attribute.FileTime.fromMillis(1_000_000_000_000L));
        ModConfigService.undo(server, wt, "config/a.toml");
        assertEquals("plain\n", Files.readString(server.resolve("config/a.toml")));

        // The other way round, on a second file so the first undo's own backup is not in the way.
        Path other = server.resolve("config/b.toml");
        Files.writeString(other, "live\n");
        Path dirB = ModConfigService.backupDirFor(wt, "config/b.toml");
        Files.createDirectories(dirB);
        Path plainB = dirB.resolve("20260101-000000.bak");
        Path oddB = dirB.resolve("20260101-000000-old.bak");
        Files.writeString(plainB, "plain\n");
        Files.writeString(oddB, "odd\n");
        Files.setLastModifiedTime(plainB, java.nio.file.attribute.FileTime.fromMillis(1_000_000_000_000L));
        Files.setLastModifiedTime(oddB, java.nio.file.attribute.FileTime.fromMillis(2_000_000_000_000L));
        ModConfigService.undo(server, wt, "config/b.toml");
        assertEquals("odd\n", Files.readString(other));
    }

    @Test
    void undoAndSaveWaitForTheSameFileLock() throws Exception {
        Path server = serverWithConfig("config/a.toml", "live\n");
        Path wt = temp.resolve("watchtower");
        Path file = ModConfigService.resolveConfigFile(server, "config/a.toml");
        Path dir = ModConfigService.backupDirFor(wt, "config/a.toml");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("20260101-000000.bak"), "old\n");
        long mtime = Files.getLastModifiedTime(file).toInstant().getEpochSecond();

        java.util.concurrent.atomic.AtomicBoolean undoDone = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicBoolean saveDone = new java.util.concurrent.atomic.AtomicBoolean();
        Thread undo;
        Thread save;
        synchronized (ModConfigService.lockFor(file)) {
            undo = new Thread(() -> {
                try {
                    ModConfigService.undo(server, wt, "config/a.toml");
                } catch (Exception ignored) {
                }
                undoDone.set(true);
            });
            save = new Thread(() -> {
                try {
                    ModConfigService.save(server, wt, "config/a.toml", "new\n", mtime);
                } catch (Exception ignored) {
                }
                saveDone.set(true);
            });
            undo.start();
            save.start();
            Thread.sleep(400);
            assertFalse(undoDone.get(), "Undo ran while another change held the file");
            assertFalse(saveDone.get(), "a save ran while another change held the file");
        }
        undo.join(10_000);
        save.join(10_000);
        assertTrue(undoDone.get() && saveDone.get());
    }

    @Test
    void sameStampCounterAndFileTimeFallBackToTheName() throws Exception {
        Path server = serverWithConfig("config/a.toml", "live\n");
        Path wt = temp.resolve("watchtower");
        Path dir = ModConfigService.backupDirFor(wt, "config/a.toml");
        Files.createDirectories(dir);
        Path one = dir.resolve("20260101-000000-1.bak");
        Path zeroOne = dir.resolve("20260101-000000-01.bak");
        Files.writeString(one, "one\n");
        Files.writeString(zeroOne, "zero-one\n");
        java.nio.file.attribute.FileTime same = java.nio.file.attribute.FileTime.fromMillis(1_000_000_000_000L);
        Files.setLastModifiedTime(one, same);
        Files.setLastModifiedTime(zeroOne, same);
        ModConfigService.undo(server, wt, "config/a.toml");
        // Stamp, counter (1 and 01 both 1) and time tie: the name decides, "-1.bak" sorts after "-01.bak".
        assertEquals("one\n", Files.readString(server.resolve("config/a.toml")));
    }
}
