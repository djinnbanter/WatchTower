package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.fs.BrowseRoots;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R41 rule 5: the allowed host names and the file-browser roots are read once, when the dashboard binds. A later
 * write of the same keys changes neither the running filter nor the running roots.
 */
class ConfBootOnlyTest {

    @TempDir
    Path temp;

    @Test
    void hostFilterIgnoresAWriteOfAllowedHostsAfterBind() throws Exception {
        Path server = Files.createDirectories(temp.resolve("server"));
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        WatchtowerConfStore store = WatchtowerConfStore.forServerDir(server);
        store.write(Map.of(ConfKeys.DASHBOARD_ALLOWED_HOSTS, "first.example"));

        HostAllowFilter filter = DashboardHttpServer.buildHostAllow("127.0.0.1", ctx);
        assertTrue(filter.allows("first.example"));
        assertFalse(filter.allows("second.example"));

        store.write(Map.of(ConfKeys.DASHBOARD_ALLOWED_HOSTS, "second.example"));
        assertTrue(store.current().list(ConfKeys.DASHBOARD_ALLOWED_HOSTS).contains("second.example"));
        assertTrue(filter.allows("first.example"), "the running filter keeps the names it bound with");
        assertFalse(filter.allows("second.example"), "a later write needs a restart");
    }

    @Test
    void browseRootsIgnoreAWriteOfBackupDirsAfterBoot() throws Exception {
        Path server = Files.createDirectories(temp.resolve("server"));
        Path first = Files.createDirectories(temp.resolve("first"));
        Path second = Files.createDirectories(temp.resolve("second"));
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        WatchtowerConfStore store = WatchtowerConfStore.forServerDir(server);
        store.write(Map.of(ConfKeys.BACKUP_DIRS, first.toString()));

        BrowseRoots roots = DashboardHttpServer.takeBrowseRootsAtBoot(ctx);
        assertTrue(roots.list(first.toString()).has("path"));
        assertThrows(IOException.class, () -> roots.list(second.toString()));

        store.write(Map.of(ConfKeys.BACKUP_DIRS, second.toString()));
        assertTrue(roots.list(first.toString()).has("path"), "the roots keep the folders they booted with");
        assertThrows(IOException.class, () -> roots.list(second.toString()));
    }

    @Test
    void dashboardServerRegistersNoConfListener() throws IOException {
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java");
        String text = Files.readString(src, StandardCharsets.UTF_8);
        assertFalse(text.contains(".onChange("), "no listener may rebuild the host filter or the browse roots");
    }
}
