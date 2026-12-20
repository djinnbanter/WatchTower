package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.fs.BrowseRoots;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** If the boot read of the file-browser roots fails, the roots are the server folder alone until restart. */
class BrowseRootsBootFailureTest {

    @TempDir
    Path temp;

    @Test
    void failedBootReadFixesTheRootsToTheServerFolder() throws Exception {
        Path server = Files.createDirectories(temp.resolve("server"));
        Path backups = Files.createDirectories(temp.resolve("backups"));
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Path conf = WatchtowerPaths.confPath(ctx);
        Files.createDirectories(conf.getParent());
        // Bytes that are not valid UTF-8 make the conf read fail.
        Files.write(conf, new byte[] {'B', 'A', 'C', 'K', 'U', 'P', '_', 'D', 'I', 'R', 'S', '=', (byte) 0xC3, (byte) 0x28});

        BrowseRoots roots = DashboardHttpServer.takeBrowseRootsAtBoot(ctx);
        assertEquals(1, roots.rootsPayload().getAsJsonArray("roots").size());
        assertTrue(roots.list(server.toString()).has("path"));

        // The conf is repaired and now names a backup folder. The roots do not read it again.
        Files.writeString(conf, "BACKUP_DIRS=" + backups + "\n");
        assertEquals(1, roots.rootsPayload().getAsJsonArray("roots").size());
        assertThrows(IOException.class, () -> roots.list(backups.toString()));
    }

    @Test
    void goodBootReadStillTakesTheBackupFolders() throws Exception {
        Path server = Files.createDirectories(temp.resolve("server"));
        Path backups = Files.createDirectories(temp.resolve("backups"));
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Path conf = WatchtowerPaths.confPath(ctx);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "BACKUP_DIRS=" + backups + "\n");
        BrowseRoots roots = DashboardHttpServer.takeBrowseRootsAtBoot(ctx);
        assertTrue(roots.list(backups.toString()).has("path"));
    }
}
