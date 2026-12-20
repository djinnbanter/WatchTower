package dev.mcstatus.watchtower.core.collect.mods;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.ModJarSwap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModUpdateUndoServiceTest {

    @TempDir
    Path temp;

    @Test
    void undoLastRestoresThreeJarBatchByteForByte() throws Exception {
        Path serverDir = temp.resolve("srv-3");
        Path mods = Files.createDirectories(serverDir.resolve("mods"));
        Path backups = WatchtowerFiles.modBackupsDir(serverDir);
        Path staging = Files.createDirectories(temp.resolve("staging"));

        byte[] oldA = "old-a-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] oldB = "old-b-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] oldC = "old-c-bytes".getBytes(StandardCharsets.UTF_8);
        Files.write(mods.resolve("a-1.0.jar"), oldA);
        Files.write(mods.resolve("b-1.0.jar"), oldB);
        Files.write(mods.resolve("c-1.0.jar"), oldC);

        Files.writeString(staging.resolve("a-2.0.jar"), "new-a-bytes");
        Files.writeString(staging.resolve("b-2.0.jar"), "new-b-bytes");
        Files.writeString(staging.resolve("c-2.0.jar"), "new-c-bytes");

        assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve("a-2.0.jar"), "a", "a-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_batch_1", "acc_1", "ella", "a-2.0.jar")).ok());
        assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve("b-2.0.jar"), "b", "b-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_batch_1", "acc_1", "ella", "b-2.0.jar")).ok());
        assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve("c-2.0.jar"), "c", "c-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_batch_1", "acc_1", "ella", "c-2.0.jar")).ok());

        List<ModUpdateUndoService.UpdateBatch> updates = ModUpdateUndoService.listUpdates(serverDir);
        assertEquals(1, updates.size());
        assertEquals("mut_batch_1", updates.get(0).id());
        assertEquals(3, updates.get(0).records().size());

        var res = ModUpdateUndoService.undoLast(serverDir, false);
        assertTrue(res.ok(), res.error());
        assertEquals("mut_batch_1", res.updateId());
        assertEquals(3, res.restored().size());
        assertArrayEquals(oldA, Files.readAllBytes(mods.resolve("a-1.0.jar")));
        assertArrayEquals(oldB, Files.readAllBytes(mods.resolve("b-1.0.jar")));
        assertArrayEquals(oldC, Files.readAllBytes(mods.resolve("c-1.0.jar")));
        assertFalse(Files.exists(mods.resolve("a-2.0.jar")));
        assertFalse(Files.exists(mods.resolve("b-2.0.jar")));
        assertFalse(Files.exists(mods.resolve("c-2.0.jar")));
    }

    @Test
    void handChangedJarStopsUndoUnlessForce() throws Exception {
        Path serverDir = temp.resolve("srv-hand");
        Path mods = Files.createDirectories(serverDir.resolve("mods"));
        Path backups = WatchtowerFiles.modBackupsDir(serverDir);
        Path staging = Files.createDirectories(temp.resolve("staging-hand"));

        byte[] oldA = "old-a".getBytes(StandardCharsets.UTF_8);
        byte[] oldB = "old-b".getBytes(StandardCharsets.UTF_8);
        Files.write(mods.resolve("a-1.0.jar"), oldA);
        Files.write(mods.resolve("b-1.0.jar"), oldB);
        Files.writeString(staging.resolve("a-2.0.jar"), "new-a");
        Files.writeString(staging.resolve("b-2.0.jar"), "new-b");

        assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve("a-2.0.jar"), "a", "a-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_hand", "acc_1", "ella", "a-2.0.jar")).ok());
        assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve("b-2.0.jar"), "b", "b-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_hand", "acc_1", "ella", "b-2.0.jar")).ok());

        // Hand-edit b-2.0.jar
        Files.writeString(mods.resolve("b-2.0.jar"), "edited-by-hand");

        var refused = ModUpdateUndoService.undoLast(serverDir, false);
        assertFalse(refused.ok());
        assertFalse(refused.mismatches().isEmpty());
        // Neither jar was touched!
        assertTrue(Files.exists(mods.resolve("a-2.0.jar")));
        assertEquals("edited-by-hand", Files.readString(mods.resolve("b-2.0.jar")));
        assertFalse(Files.exists(mods.resolve("a-1.0.jar")));

        // --force goes ahead
        var forced = ModUpdateUndoService.undoLast(serverDir, true);
        assertTrue(forced.ok(), forced.error());
        assertArrayEquals(oldA, Files.readAllBytes(mods.resolve("a-1.0.jar")));
        assertArrayEquals(oldB, Files.readAllBytes(mods.resolve("b-1.0.jar")));
        assertFalse(Files.exists(mods.resolve("a-2.0.jar")));
        assertFalse(Files.exists(mods.resolve("b-2.0.jar")));
    }

    @Test
    void listUpdatesIsNewestFirstAndUndoUpdateTargetsSpecificId() throws Exception {
        Path serverDir = temp.resolve("srv-multi");
        Path mods = Files.createDirectories(serverDir.resolve("mods"));
        Path backups = WatchtowerFiles.modBackupsDir(serverDir);
        Path staging = Files.createDirectories(temp.resolve("staging-multi"));

        Files.writeString(mods.resolve("a-1.0.jar"), "old-a");
        Files.writeString(mods.resolve("b-1.0.jar"), "old-b");
        Files.writeString(staging.resolve("a-2.0.jar"), "new-a");
        Files.writeString(staging.resolve("b-2.0.jar"), "new-b");

        assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve("a-2.0.jar"), "a", "a-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_first", "acc_1", "ella", "a-2.0.jar")).ok());
        Thread.sleep(15);
        assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve("b-2.0.jar"), "b", "b-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_second", "acc_1", "ella", "b-2.0.jar")).ok());

        var updates = ModUpdateUndoService.listUpdates(serverDir);
        assertEquals(2, updates.size());
        assertEquals("mut_second", updates.get(0).id());
        assertEquals("mut_first", updates.get(1).id());

        var res = ModUpdateUndoService.undoUpdate(serverDir, "mut_first", false);
        assertTrue(res.ok(), res.error());
        assertEquals("old-a", Files.readString(mods.resolve("a-1.0.jar")));
        assertTrue(Files.exists(mods.resolve("b-2.0.jar")), "second update left untouched");
    }
}
