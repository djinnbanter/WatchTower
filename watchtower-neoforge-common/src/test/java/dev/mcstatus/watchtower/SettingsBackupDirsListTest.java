package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RC A5 (L328): the settings JSON sends BACKUP_DIRS as a list split the way the jar stores it, so a folder whose name
 * holds a comma reaches the Backups screen as one item. The old {@code backup_dirs} text stays as it was.
 */
class SettingsBackupDirsListTest {

    @TempDir
    Path server;

    @AfterEach
    void unbind() {
        dev.mcstatus.watchtower.runtime.ModRuntime.clear();
    }

    private JsonObject settings(String confText) throws Exception {
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        Path conf = WatchtowerPaths.confPath(ctx);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, confText, StandardCharsets.UTF_8);
        WatchtowerConfStore.forServerDir(server).currentFresh();
        dev.mcstatus.watchtower.runtime.ModRuntime.bindServices(null, new WatchtowerScheduler());
        DashboardHttpServer dashboard = new DashboardHttpServer();
        dashboard.bindServerContextForTest(ctx);
        return dashboard.buildSettingsJson();
    }

    private static List<String> list(JsonObject json) {
        assertTrue(json.has("backup_dirs_list") && json.get("backup_dirs_list").isJsonArray(),
                "backup_dirs_list must be a JSON array: " + json.get("backup_dirs_list"));
        JsonArray arr = json.getAsJsonArray("backup_dirs_list");
        List<String> out = new ArrayList<>();
        arr.forEach(el -> out.add(el.getAsString()));
        return out;
    }

    @Test
    void aQuotedFolderWithACommaIsOneItem() throws Exception {
        JsonObject json = settings("BACKUP_DIRS=\"D:\\a, b\",E:\\c\n");
        assertEquals(List.of("D:\\a, b", "E:\\c"), list(json));
        assertEquals("\"D:\\a, b\",E:\\c", json.get("backup_dirs").getAsString(), "the old text is unchanged");
    }

    @Test
    void aSingleQuotedFolderWithACommaIsOneItem() throws Exception {
        assertEquals(List.of("D:\\a, b"), list(settings("BACKUP_DIRS=\"D:\\a, b\"\n")));
    }

    @Test
    void plainFoldersSplitOnCommasAsBefore() throws Exception {
        assertEquals(List.of("/srv/backups/minecraft", "/mnt/nas/mc-backups"),
                list(settings("BACKUP_DIRS=/srv/backups/minecraft, /mnt/nas/mc-backups\n")));
    }

    @Test
    void noFoldersIsAnEmptyList() throws Exception {
        JsonObject json = settings("LOOKBACK_HOURS=6\n");
        assertEquals(List.of(), list(json));
        assertEquals("", json.get("backup_dirs").getAsString());
    }

    @Test
    void settingsSendsBackupPollMin() throws Exception {
        JsonObject json = settings("BACKUP_POLL_MIN=15\n");
        assertTrue(json.has("backup_poll_min"), "the settings body carries the minutes the poll uses");
        assertEquals(15, json.get("backup_poll_min").getAsInt());
        assertEquals(0, settings("LOOKBACK_HOURS=6\n").get("backup_poll_min").getAsInt(), "off by default, as the scheduler reads it");
    }
}
