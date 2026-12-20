package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.ModJarSwap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CliUpdateUndoTest {

    @TempDir
    Path temp;

    private record Captured(int exit, String out, String err) {
    }

    private static Captured runCaptured(String... args) {
        return runCaptured(dir -> ServerLiveness.Liveness.STOPPED, args);
    }

    private static Captured runCaptured(java.util.function.Function<Path, ServerLiveness.Liveness> probe, String... args) {
        PrintStream oldOut = System.out;
        PrintStream oldErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        int exit;
        try {
            exit = DrCliMain.run(args, probe);
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
        return new Captured(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @Test
    void listAndUndoLastThreeJarBatchRestoresAllAndPrintsChanges() throws Exception {
        Path serverDir = temp.resolve("srv-3");
        Path mods = Files.createDirectories(serverDir.resolve("mods"));
        Path backups = WatchtowerFiles.modBackupsDir(serverDir);
        Path staging = Files.createDirectories(temp.resolve("staging-3"));

        byte[] oldA = "old-a".getBytes(StandardCharsets.UTF_8);
        byte[] oldB = "old-b".getBytes(StandardCharsets.UTF_8);
        byte[] oldC = "old-c".getBytes(StandardCharsets.UTF_8);
        Files.write(mods.resolve("a-1.0.jar"), oldA);
        Files.write(mods.resolve("b-1.0.jar"), oldB);
        Files.write(mods.resolve("c-1.0.jar"), oldC);
        Files.writeString(staging.resolve("a-2.0.jar"), "new-a");
        Files.writeString(staging.resolve("b-2.0.jar"), "new-b");
        Files.writeString(staging.resolve("c-2.0.jar"), "new-c");

        assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve("a-2.0.jar"), "mod_a", "a-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_batch3", "acc_1", "ella", "a-2.0.jar")).ok());
        assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve("b-2.0.jar"), "mod_b", "b-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_batch3", "acc_1", "ella", "b-2.0.jar")).ok());
        assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve("c-2.0.jar"), "mod_c", "c-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_batch3", "acc_1", "ella", "c-2.0.jar")).ok());

        Captured list = runCaptured("list-updates", serverDir.toString());
        assertEquals(0, list.exit(), list.err());
        assertTrue(list.out().contains("mut_batch3"), list.out());
        assertTrue(list.out().contains("mod_a"), list.out());
        assertTrue(list.out().contains("mod_b"), list.out());
        assertTrue(list.out().contains("mod_c"), list.out());

        Captured undo = runCaptured("undo-last-update", serverDir.toString());
        assertEquals(0, undo.exit(), undo.err());
        assertTrue(undo.out().contains("a-2.0.jar") && undo.out().contains("a-1.0.jar"), undo.out());
        assertTrue(undo.out().contains("b-2.0.jar") && undo.out().contains("b-1.0.jar"), undo.out());
        assertTrue(undo.out().contains("c-2.0.jar") && undo.out().contains("c-1.0.jar"), undo.out());
        assertArrayEquals(oldA, Files.readAllBytes(mods.resolve("a-1.0.jar")));
        assertArrayEquals(oldB, Files.readAllBytes(mods.resolve("b-1.0.jar")));
        assertArrayEquals(oldC, Files.readAllBytes(mods.resolve("c-1.0.jar")));
        assertFalse(Files.exists(mods.resolve("a-2.0.jar")));
        assertFalse(Files.exists(mods.resolve("b-2.0.jar")));
        assertFalse(Files.exists(mods.resolve("c-2.0.jar")));
    }

    private void swapThree(Path serverDir, String batch) throws Exception {
        Path mods = Files.createDirectories(serverDir.resolve("mods"));
        Path backups = WatchtowerFiles.modBackupsDir(serverDir);
        Path staging = Files.createDirectories(temp.resolve("staging-" + batch));
        for (String m : new String[] {"a", "b", "c"}) {
            Files.writeString(mods.resolve(m + "-1.0.jar"), "old-" + m);
            Files.writeString(staging.resolve(m + "-2.0.jar"), "new-" + m);
            assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve(m + "-2.0.jar"), "mod_" + m,
                    m + "-1.0.jar", new ModJarSwap.SwapMeta("1.0", "2.0", batch, "acc_1", "ella", m + "-2.0.jar")).ok());
        }
    }

    @Test
    void listUpdatesPrintsBatchLineThenModTable() throws Exception {
        Path serverDir = temp.resolve("srv-list");
        swapThree(serverDir, "mut_list3");

        Captured list = runCaptured("list-updates", serverDir.toString());
        assertEquals(0, list.exit(), list.err());
        String[] lines = list.out().split("\\R");
        assertEquals("Recent WatchTower updates (newest first):", lines[0]);
        assertEquals("", lines[1]);
        assertTrue(lines[2].startsWith("mut_list3 \u00B7 ") && lines[2].endsWith(" \u00B7 3 mods"), lines[2]);
        assertFalse(lines[2].contains("undone"), list.out());
        assertTrue(lines[3].matches("  MOD {4}FROM  TO"), lines[3]);
        assertTrue(lines[4].matches("  -{5}  -{4}  -{3}"), lines[4]);
        assertEquals(8, lines.length, list.out());
        int fromCol = lines[3].indexOf("FROM");
        int toCol = lines[3].indexOf("TO");
        for (int i = 5; i < 8; i++) {
            assertTrue(lines[i].startsWith("  mod_"), lines[i]);
            assertEquals("1.0", lines[i].substring(fromCol, fromCol + 3), lines[i]);
            assertEquals("2.0", lines[i].substring(toCol), lines[i]);
        }

        assertEquals(0, runCaptured("undo-last-update", serverDir.toString()).exit());
        Captured after = runCaptured("list-updates", serverDir.toString());
        assertTrue(after.out().contains("\u00B7 3 mods (restored)"), after.out());
    }

    @Test
    void undoPrintsRestoredHeadingAndAlignedTable() throws Exception {
        Path serverDir = temp.resolve("srv-undo-table");
        swapThree(serverDir, "mut_tab3");

        Captured undo = runCaptured("undo-last-update", serverDir.toString());
        assertEquals(0, undo.exit(), undo.err());
        String[] lines = undo.out().split("\\R");
        assertEquals("Restored update mut_tab3", lines[0]);
        assertEquals("", lines[1]);
        assertTrue(lines[2].matches("  MOD {4}REMOVED {4}PUT BACK"), lines[2]);
        assertTrue(lines[3].matches("  -{5}  -{9}  -{9}"), lines[3]);
        assertEquals(7, lines.length, undo.out());
        int removedCol = lines[2].indexOf("REMOVED");
        int backCol = lines[2].indexOf("PUT BACK");
        for (int i = 4; i < 7; i++) {
            assertTrue(lines[i].startsWith("  mod_"), lines[i]);
            assertTrue(lines[i].substring(removedCol, backCol).trim().endsWith("-2.0.jar"), lines[i]);
            assertTrue(lines[i].substring(backCol).endsWith("-1.0.jar"), lines[i]);
        }
    }

    @Test
    void undoWritesPendingNoteForNextStart() throws Exception {
        Path serverDir = temp.resolve("srv-note");
        swapThree(serverDir, "mut_note3");

        Captured undo = runCaptured("undo-last-update", serverDir.toString());
        assertEquals(0, undo.exit(), undo.err());
        Path note = serverDir.resolve("watchtower").resolve("cli-undo-pending.json");
        assertTrue(Files.isRegularFile(note));
        String json = Files.readString(note, StandardCharsets.UTF_8);
        assertTrue(json.contains("mut_note3") && json.contains("a-1.0.jar") && json.contains("a-2.0.jar"), json);
    }

    @Test
    void handChangedJarRefusesUnlessForce() throws Exception {
        Path serverDir = temp.resolve("srv-hand");
        Path mods = Files.createDirectories(serverDir.resolve("mods"));
        Path backups = WatchtowerFiles.modBackupsDir(serverDir);
        Path staging = Files.createDirectories(temp.resolve("staging-hand"));

        Files.writeString(mods.resolve("a-1.0.jar"), "old-a");
        Files.writeString(staging.resolve("a-2.0.jar"), "new-a");
        assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve("a-2.0.jar"), "mod_a", "a-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_hand", "acc_1", "ella", "a-2.0.jar")).ok());

        Files.writeString(mods.resolve("a-2.0.jar"), "edited-by-hand");

        Captured refused = runCaptured("undo-last-update", serverDir.toString());
        assertEquals(CliExit.FAILED, refused.exit());
        assertTrue(refused.err().contains("changed by hand") || refused.err().contains("--force"), refused.err());
        assertEquals("edited-by-hand", Files.readString(mods.resolve("a-2.0.jar")));
        assertFalse(Files.exists(mods.resolve("a-1.0.jar")));

        Captured forced = runCaptured("undo-last-update", serverDir.toString(), "--force");
        assertEquals(0, forced.exit(), forced.err());
        assertEquals("old-a", Files.readString(mods.resolve("a-1.0.jar")));
        assertFalse(Files.exists(mods.resolve("a-2.0.jar")));
    }

    @Test
    void undoUpdateByIdAndRunningServerRefusal() throws Exception {
        Path serverDir = temp.resolve("srv-id");
        Path mods = Files.createDirectories(serverDir.resolve("mods"));
        Path backups = WatchtowerFiles.modBackupsDir(serverDir);
        Path staging = Files.createDirectories(temp.resolve("staging-id"));

        Files.writeString(mods.resolve("a-1.0.jar"), "old-a");
        Files.writeString(mods.resolve("b-1.0.jar"), "old-b");
        Files.writeString(staging.resolve("a-2.0.jar"), "new-a");
        Files.writeString(staging.resolve("b-2.0.jar"), "new-b");

        assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve("a-2.0.jar"), "mod_a", "a-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_one", "acc_1", "ella", "a-2.0.jar")).ok());
        Thread.sleep(15);
        assertTrue(ModJarSwap.applySwap(mods, backups, staging.resolve("b-2.0.jar"), "mod_b", "b-1.0.jar",
                new ModJarSwap.SwapMeta("1.0", "2.0", "mut_two", "acc_1", "ella", "b-2.0.jar")).ok());

        Captured running = runCaptured(dir -> ServerLiveness.Liveness.RUNNING,
                "undo-update", serverDir.toString(), "mut_one");
        assertEquals(CliExit.SERVER_STATE, running.exit());
        assertTrue(running.err().contains("running"), running.err());

        Captured ok = runCaptured("undo-update", serverDir.toString(), "mut_one");
        assertEquals(0, ok.exit(), ok.err());
        assertEquals("old-a", Files.readString(mods.resolve("a-1.0.jar")));
        assertTrue(Files.exists(mods.resolve("b-2.0.jar")));
    }

    @Test
    void cliHelpMentionsUndoCommands() {
        Captured help = runCaptured("--help");
        assertEquals(0, help.exit());
        assertTrue(help.out().contains("list-updates"), help.out());
        assertTrue(help.out().contains("undo-update"), help.out());
        assertTrue(help.out().contains("undo-last-update"), help.out());

        Captured undoHelp = runCaptured("undo-last-update", "--help");
        assertEquals(0, undoHelp.exit());
        assertTrue(undoHelp.out().contains("--force"), undoHelp.out());
    }
}
