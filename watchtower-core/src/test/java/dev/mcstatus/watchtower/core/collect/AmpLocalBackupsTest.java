package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.panel.CraftyCollector;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AmpLocalBackupsTest {

    @TempDir
    Path temp;

    private Path ampServer(String backupsName) throws Exception {
        Path inst = temp.resolve("home/amp/.ampdata/instances/Minecraft02");
        Path server = inst.resolve("Minecraft");
        Files.createDirectories(server);
        if (backupsName != null) {
            Path backups = inst.resolve(backupsName);
            Files.createDirectories(backups);
            Path a = backups.resolve("a.zip");
            Path b = backups.resolve("b.zip");
            Files.writeString(a, "old");
            Files.writeString(b, "newer");
            Files.writeString(backups.resolve("backups.json"), "[]");
            Files.setLastModifiedTime(a, FileTime.fromMillis(System.currentTimeMillis() - 86_400_000L));
            Files.setLastModifiedTime(b, FileTime.fromMillis(System.currentTimeMillis() - 3_600_000L));
        }
        return server;
    }

    private JsonObject scan(Path server, ReportConfig.Builder builder) {
        JsonObject staging = new JsonObject();
        staging.add("optional", new JsonObject());
        ReportConfig config = builder.serverDir(server.toString()).lookbackHours(24 * 30).build();
        CraftyCollector.scanBackups(staging, server.toString(), 0, config);
        return staging.getAsJsonObject("optional");
    }

    @Test
    void ampSiblingBackupsFolderIsFound() throws Exception {
        Path server = ampServer("Backups");
        JsonObject optional = scan(server, ReportConfig.builder());
        JsonObject last = optional.getAsJsonObject("last_backup");
        assertEquals("success", last.get("status").getAsString());
        assertEquals("b.zip", last.get("path").getAsString());
        assertEquals(2, last.get("inventory_count").getAsInt());
        assertEquals(1, last.get("searched_dirs").getAsInt());
        assertTrue(last.getAsJsonArray("search_dirs").get(0).getAsString().endsWith("Backups"));
    }

    @Test
    void lowercaseBackupsFolderIsFound() throws Exception {
        Path server = ampServer("backups");
        JsonObject last = scan(server, ReportConfig.builder()).getAsJsonObject("last_backup");
        assertEquals("success", last.get("status").getAsString());
        assertEquals(2, last.get("inventory_count").getAsInt());
    }

    @Test
    void ownerBackupDirWinsOverAmpFolder() throws Exception {
        Path server = ampServer("Backups");
        Path own = temp.resolve("own");
        Files.createDirectories(own);
        Files.writeString(own.resolve("Minecraft-own.zip"), "x");
        JsonObject last = scan(server, ReportConfig.builder().backupDir(own.toString()))
                .getAsJsonObject("last_backup");
        List<String> dirs = last.getAsJsonArray("search_dirs").asList().stream()
                .map(e -> e.getAsString()).toList();
        assertTrue(dirs.stream().noneMatch(d -> d.endsWith("Backups")), dirs.toString());
    }

    @Test
    void ownerBackupDirsAlsoWin() throws Exception {
        Path server = ampServer("Backups");
        Path own = temp.resolve("own2");
        Files.createDirectories(own);
        JsonObject last = scan(server, ReportConfig.builder().backupDirs(own.toString()))
                .getAsJsonObject("last_backup");
        assertTrue(last.getAsJsonArray("search_dirs").asList().stream()
                .noneMatch(e -> e.getAsString().endsWith("Backups")));
    }

    @Test
    void missingBackupsFolderChangesNothing() throws Exception {
        Path server = ampServer(null);
        JsonObject last = scan(server, ReportConfig.builder()).getAsJsonObject("last_backup");
        assertEquals("unconfigured", last.get("status").getAsString());
    }

    @Test
    void notAmpMeansNoSiblingProbe() throws Exception {
        Path inst = temp.resolve("plain/inst");
        Path server = inst.resolve("Minecraft");
        Files.createDirectories(server);
        Files.createDirectories(inst.resolve("Backups"));
        Files.writeString(inst.resolve("Backups/a.zip"), "x");
        JsonObject last = scan(server, ReportConfig.builder()).getAsJsonObject("last_backup");
        assertEquals("unconfigured", last.get("status").getAsString());
    }
}
