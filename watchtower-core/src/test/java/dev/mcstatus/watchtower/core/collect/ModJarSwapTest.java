package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.collect.mods.ModMutateBackupStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModJarSwapTest {

    @TempDir
    Path temp;

    @Test
    void applySwapReplacesLiveUnderNewName() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Path staging = temp.resolve("staging");
        Files.createDirectories(mods);
        Files.createDirectories(staging);
        Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");
        Files.writeString(staging.resolve("new.jar"), "new-bytes");

        var r = ModJarSwap.applySwap(
                mods, backups, staging.resolve("new.jar"),
                "foo", "foo-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_1", "acc", "owner", "new.jar"));
        assertTrue(r.ok(), r.message());
        // spec 3.4: the new jar keeps its own name and the old jar leaves mods/
        assertEquals("new-bytes", Files.readString(mods.resolve("new.jar")));
        assertFalse(Files.exists(mods.resolve("foo-1.0.jar")));
        assertEquals("new.jar", r.jarBasename());
        assertTrue(Files.exists(backups.resolve("index.json")));
        assertTrue(r.backupId() != null && !r.backupId().isBlank());
    }

    @Test
    void swapUsesNewName() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Path staging = temp.resolve("staging");
        Files.createDirectories(mods);
        Files.createDirectories(staging);
        Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");
        Files.writeString(staging.resolve("dl.tmp"), "new-bytes");

        var r = ModJarSwap.applySwap(
                mods, backups, staging.resolve("dl.tmp"),
                "foo", "foo-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "1.1", "mut_1", "acc", "owner", "foo-1.1.jar"));
        assertTrue(r.ok(), r.message());
        try (var s = Files.list(mods)) {
            assertEquals(java.util.List.of("foo-1.1.jar"), s.map(p -> p.getFileName().toString()).toList());
        }
        assertEquals("new-bytes", Files.readString(mods.resolve("foo-1.1.jar")));
        assertEquals("foo-1.1.jar", r.jarBasename());
        var rec = new ModMutateBackupStore(backups).findById(r.backupId());
        assertEquals("foo-1.0.jar", rec.jar_basename);
        assertEquals("old-bytes", Files.readString(
                backups.resolve(rec.relative_dir).resolve("foo-1.0.jar")));
    }

    @Test
    void undoOfRenamedSwapRestoresOldNameAndLeavesOneJar() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Path staging = temp.resolve("staging");
        Files.createDirectories(mods);
        Files.createDirectories(staging);
        Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");
        Files.writeString(staging.resolve("dl.tmp"), "new-bytes");
        var swap = ModJarSwap.applySwap(
                mods, backups, staging.resolve("dl.tmp"),
                "foo", "foo-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "1.1", "mut_1", "acc", "owner", "foo-1.1.jar"));
        assertTrue(swap.ok(), swap.message());

        var undo = ModJarSwap.undo(mods, backups, swap.backupId());
        assertTrue(undo.ok(), undo.message());
        try (var s = Files.list(mods)) {
            assertEquals(java.util.List.of("foo-1.0.jar"), s.map(p -> p.getFileName().toString()).toList());
        }
        assertEquals("old-bytes", Files.readString(mods.resolve("foo-1.0.jar")));
    }

    private static java.util.Map<String, String> snapshot(Path root) throws Exception {
        java.util.Map<String, String> m = new java.util.TreeMap<>();
        if (!Files.exists(root)) {
            return m;
        }
        try (var w = Files.walk(root)) {
            for (Path p : (Iterable<Path>) w::iterator) {
                m.put(root.relativize(p).toString(), Files.isDirectory(p) ? "<dir>" : Files.readString(p));
            }
        }
        return m;
    }

    @Test
    void swapRefusesNameTakenWithoutTouchingAnything() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Path staging = temp.resolve("staging");
        Files.createDirectories(mods);
        Files.createDirectories(backups);
        Files.createDirectories(staging);
        Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");
        Files.writeString(mods.resolve("foo-1.1.jar"), "already-here");
        Files.writeString(backups.resolve("index.json"), "[]");
        Files.writeString(staging.resolve("dl.tmp"), "new-bytes");
        var modsBefore = snapshot(mods);
        var backupsBefore = snapshot(backups);

        var r = ModJarSwap.applySwap(
                mods, backups, staging.resolve("dl.tmp"),
                "foo", "foo-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "1.1", "mut_1", "acc", "owner", "foo-1.1.jar"));
        assertFalse(r.ok());
        assertEquals("name_taken", r.errorCode());
        assertEquals(modsBefore, snapshot(mods));
        assertEquals(backupsBefore, snapshot(backups));
    }

    @Test
    void swapRefusesBadOrMissingNameWithoutTouchingAnything() throws Exception {
        for (String bad : new String[] {null, "", "  ", "foo-1.1.zip", "../evil.jar", "sub/foo-1.1.jar"}) {
            Path root = temp.resolve("case-" + Math.abs(String.valueOf(bad).hashCode()));
            Path mods = root.resolve("mods");
            Path backups = root.resolve("mod-backups");
            Path staging = root.resolve("staging");
            Files.createDirectories(mods);
            Files.createDirectories(backups);
            Files.createDirectories(staging);
            Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");
            Files.writeString(backups.resolve("index.json"), "[]");
            Files.writeString(staging.resolve("dl.tmp"), "new-bytes");
            var modsBefore = snapshot(mods);
            var backupsBefore = snapshot(backups);

            var r = ModJarSwap.applySwap(
                    mods, backups, staging.resolve("dl.tmp"),
                    "foo", "foo-1.0.jar",
                    new ModJarSwap.SwapMeta("1.0", "1.1", "mut_1", "acc", "owner", bad));
            assertFalse(r.ok(), "name: " + bad);
            assertEquals("bad_name", r.errorCode(), "name: " + bad);
            assertEquals(modsBefore, snapshot(mods), "name: " + bad);
            assertEquals(backupsBefore, snapshot(backups), "name: " + bad);
        }
    }

    @Test
    void swapWithNoMetaIsRefusedAsBadName() throws Exception {
        Path mods = temp.resolve("mods");
        Path staging = temp.resolve("staging");
        Files.createDirectories(mods);
        Files.createDirectories(staging);
        Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");
        Files.writeString(staging.resolve("dl.tmp"), "x");
        var r = ModJarSwap.applySwap(mods, temp.resolve("mod-backups"), staging.resolve("dl.tmp"),
                "foo", "foo-1.0.jar", null);
        assertEquals("bad_name", r.errorCode());
        assertEquals("old-bytes", Files.readString(mods.resolve("foo-1.0.jar")));
    }

    @Test
    void undoRoundTrip() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Path staging = temp.resolve("staging");
        Files.createDirectories(mods);
        Files.createDirectories(staging);
        Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");
        Files.writeString(staging.resolve("new.jar"), "new-bytes");

        var swap = ModJarSwap.applySwap(
                mods, backups, staging.resolve("new.jar"),
                "foo", "foo-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_1", "acc", "owner", "foo-2.0.jar"));
        assertTrue(swap.ok(), swap.message());

        var undo = ModJarSwap.undo(mods, backups, swap.backupId());
        assertTrue(undo.ok(), undo.message());
        assertEquals("old-bytes", Files.readString(mods.resolve("foo-1.0.jar")));
    }

    @Test
    void quarantineMovesJarOutOfMods() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("foo-1.0.jar"), "live");

        var r = ModJarSwap.quarantine(
                mods, backups, "foo", "foo-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", null, "mut_q", "acc", "owner", null));
        assertTrue(r.ok(), r.message());
        assertFalse(Files.exists(mods.resolve("foo-1.0.jar")));
        assertTrue(Files.exists(backups.resolve("index.json")));

        var undo = ModJarSwap.undo(mods, backups, r.backupId());
        assertTrue(undo.ok(), undo.message());
        assertEquals("live", Files.readString(mods.resolve("foo-1.0.jar")));
    }

    @Test
    void pathEscapeRejected() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Path staging = temp.resolve("staging");
        Files.createDirectories(mods);
        Files.createDirectories(staging);
        Files.writeString(staging.resolve("new.jar"), "x");
        var r = ModJarSwap.applySwap(
                mods, backups, staging.resolve("new.jar"),
                "foo", "../evil.jar", null);
        assertFalse(r.ok());
        assertEquals("invalid_jar", r.errorCode());
    }

    @Test
    void swapOntoWatchtowerJarNameRefused() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Path staging = temp.resolve("staging");
        Files.createDirectories(mods);
        Files.createDirectories(staging);
        Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");
        Files.writeString(staging.resolve("dl.tmp"), "new-bytes");

        var r = ModJarSwap.applySwap(
                mods, backups, staging.resolve("dl.tmp"),
                "foo", "foo-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "1.1", "mut_1", "acc", "owner", "watchtower-evil-1.1.jar"));
        assertFalse(r.ok());
        assertEquals("not_allowed", r.errorCode());
        assertEquals("old-bytes", Files.readString(mods.resolve("foo-1.0.jar")), "the live jar was not touched");
        assertFalse(Files.exists(mods.resolve("watchtower-evil-1.1.jar")), "nothing was written");
        assertFalse(Files.exists(backups.resolve("index.json")), "a refused swap leaves no backup behind");
    }

    @Test
    void undoWillNotRemoveWatchtowerJarNamedAsSwappedIn() throws Exception {
        Path mods = temp.resolve("mods");
        Path backups = temp.resolve("mod-backups");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");
        var store = new ModMutateBackupStore(backups);
        var created = store.createBackup(mods, "foo", "foo-1.0.jar", "1.0", "1.1", "mut_1", "acc", "owner", "swap");
        assertTrue(created.ok(), created.message());
        // the saved record claims the swap put WatchTower's own jar into mods/
        store.markSwappedIn(created.record().backup_id, "watchtower-neoforge-1.2.0.jar");
        Path own = Files.writeString(mods.resolve("watchtower-neoforge-1.2.0.jar"), "the-real-watchtower");

        var r = ModJarSwap.undo(mods, backups, created.record().backup_id);
        assertFalse(r.ok());
        assertEquals("not_allowed", r.errorCode());
        assertEquals("the-real-watchtower", Files.readString(own), "the extra jar was not deleted");
    }
}
