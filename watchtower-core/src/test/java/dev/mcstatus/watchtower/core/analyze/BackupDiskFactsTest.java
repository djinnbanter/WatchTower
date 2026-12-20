package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.HostMetricsCollector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B22: where the disk space goes. The mount label, a backup folder inside the server folder, backup size. */
class BackupDiskFactsTest {

    @Test
    void mountLabelIsALetterOrARootNeverAFullPath(@TempDir Path dir) throws Exception {
        Path server = Files.createDirectories(dir.resolve("my-secret-server"));
        String label = HostMetricsCollector.diskMountLabel(server.toString());
        assertNotNull(label);
        assertFalse(label.isBlank());
        assertFalse(label.contains("my-secret-server"), "no folder name in the label: " + label);
        assertTrue(label.matches("^[A-Za-z]:$") || label.startsWith("/"), "a drive letter or a mount root: " + label);
    }

    @Test
    void mountLabelOfAMissingFolderIsStillTheVolume(@TempDir Path dir) {
        String label = HostMetricsCollector.diskMountLabel(dir.resolve("not-made-yet/deeper").toString());
        assertNotNull(label, "the nearest folder that exists decides the volume");
    }

    @Test
    void mountLabelIsNullWithNoPath() {
        assertNull(HostMetricsCollector.diskMountLabel(null));
        assertNull(HostMetricsCollector.diskMountLabel(" "));
    }

    @Test
    void backupFolderInsideTheServerFolderIsFlagged(@TempDir Path dir) {
        Path server = dir.resolve("server");
        assertTrue(BackupDiskFacts.insideServerDir(server, List.of(server.resolve("backups"))));
        assertTrue(BackupDiskFacts.insideServerDir(server, List.of(dir.resolve("elsewhere"), server.resolve("a/b"))));
    }

    @Test
    void backupFolderBesideTheServerFolderIsNot(@TempDir Path dir) {
        Path server = dir.resolve("server");
        assertFalse(BackupDiskFacts.insideServerDir(server, List.of(dir.resolve("backups"))));
        assertFalse(BackupDiskFacts.insideServerDir(server, List.of(dir.resolve("server-backups"))),
                "a folder that only starts with the same letters is not inside");
        assertFalse(BackupDiskFacts.insideServerDir(server, List.of()));
    }

    @Test
    void backupsGbComesFromTheInventoryTotal() {
        JsonObject live = JsonParser.parseString("{\"inventory_summary\":{\"file_count\":14,\"total_gb\":31.4}}")
                .getAsJsonObject();
        assertEquals(31.4, BackupDiskFacts.backupsGb(live), 0.0001);
        assertNull(BackupDiskFacts.backupsGb(null));
        assertNull(BackupDiskFacts.backupsGb(new JsonObject()));
    }

    @Test
    void applyAddsBothFieldsWhenKnownAndNothingWhenNot(@TempDir Path dir) {
        Path server = dir.resolve("server");
        JsonObject live = JsonParser.parseString("{\"inventory_summary\":{\"file_count\":2,\"total_gb\":4.5}}")
                .getAsJsonObject();
        JsonObject storage = new JsonObject();
        BackupDiskFacts.apply(storage, server, List.of(server.resolve("backups")), live);
        assertTrue(storage.get("backups_inside_server_dir").getAsBoolean());
        assertEquals(4.5, storage.get("backups_gb").getAsDouble(), 0.0001);

        JsonObject none = new JsonObject();
        BackupDiskFacts.apply(none, server, List.of(), null);
        assertFalse(none.has("backups_inside_server_dir"), "no backup folder known, so no claim either way");
        assertFalse(none.has("backups_gb"));
    }
}
