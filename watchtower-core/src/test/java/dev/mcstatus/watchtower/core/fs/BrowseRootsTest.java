package dev.mcstatus.watchtower.core.fs;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.TestLinks;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BrowseRootsTest {

    @TempDir
    Path temp;

    @Test
    void browseListsBootRoots() throws Exception {
        Path server = Files.createDirectories(temp.resolve("server"));
        Path backups = Files.createDirectories(temp.resolve("backups"));
        Files.writeString(backups.resolve("a.zip"), "x");
        ReportConfig boot = ReportConfig.builder().serverDir(server.toString()).backupDir(backups.toString()).build();
        BrowseRoots roots = BrowseRoots.atBoot(server.toString(), boot);
        JsonObject listing = roots.list(backups.toString());
        assertEquals(backups.toRealPath().toString(), listing.get("path").getAsString());
        assertTrue(roots.rootsPayload().getAsJsonArray("roots").size() >= 2);
    }

    @Test
    void browseRefusesNewBackupDirUntilRestart() throws Exception {
        Path server = Files.createDirectories(temp.resolve("server"));
        Path oldDir = Files.createDirectories(temp.resolve("old-backups"));
        Path newDir = Files.createDirectories(temp.resolve("new-backups"));
        ReportConfig boot = ReportConfig.builder().serverDir(server.toString()).backupDirs(oldDir.toString()).build();
        BrowseRoots atBoot = BrowseRoots.atBoot(server.toString(), boot);

        // BACKUP_DIRS now also names newDir. The roots taken at boot do not change.
        ReportConfig later = ReportConfig.builder().serverDir(server.toString())
                .backupDirs(oldDir.toString(), newDir.toString()).build();
        assertEquals(1, BrowseRoots.atBoot(server.toString(), later).rootsPayload().getAsJsonArray("roots").size()
                - atBoot.rootsPayload().getAsJsonArray("roots").size());
        IOException refused = assertThrows(IOException.class, () -> atBoot.list(newDir.toString()));
        assertTrue(refused.getMessage().contains("outside"), refused.getMessage());

        // After a restart the new roots are taken again and the folder opens.
        BrowseRoots afterRestart = BrowseRoots.atBoot(server.toString(), later);
        assertEquals(newDir.toRealPath().toString(), afterRestart.list(newDir.toString()).get("path").getAsString());
    }

    @Test
    void browseRefusesSymlinkOut() throws Exception {
        Path server = Files.createDirectories(temp.resolve("server"));
        Path backups = Files.createDirectories(temp.resolve("backups"));
        Path secret = Files.createDirectories(temp.resolve("secret"));
        Files.writeString(secret.resolve("passwords.txt"), "x");
        Path link = TestLinks.dirLink(backups.resolve("escape"), secret);
        ReportConfig boot = ReportConfig.builder().serverDir(server.toString()).backupDir(backups.toString()).build();
        BrowseRoots roots = BrowseRoots.atBoot(server.toString(), boot);
        try {
            assertThrows(IOException.class, () -> roots.list(link.toString()));
            assertThrows(IOException.class, () -> roots.list(link.resolve("passwords.txt").toString()));
        } finally {
            Files.deleteIfExists(link);
        }
    }

    @Test
    void browseRefusesSiblingWithSamePrefix() throws Exception {
        Path server = Files.createDirectories(temp.resolve("server"));
        Path sibling = Files.createDirectories(temp.resolve("server2"));
        Files.writeString(sibling.resolve("world.txt"), "x");
        ReportConfig boot = ReportConfig.builder().serverDir(server.toString()).build();
        BrowseRoots roots = BrowseRoots.atBoot(server.toString(), boot);
        assertThrows(IOException.class, () -> roots.list(sibling.toString()));
        assertEquals(server.toRealPath().toString(), roots.list(server.toString()).get("path").getAsString());
    }
}
