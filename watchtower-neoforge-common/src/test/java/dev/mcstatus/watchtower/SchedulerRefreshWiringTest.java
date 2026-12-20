package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class SchedulerRefreshWiringTest {

    @TempDir
    Path temp;

    @Test
    void scheduleRefreshOnConfChangeOnly() throws Exception {
        Path server = Files.createDirectories(temp.resolve("server"));
        ModMutateRunnerTest.FakeServer ctx = new ModMutateRunnerTest.FakeServer(server);
        ModRuntime.set(ctx, null);
        dev.mcstatus.watchtower.runtime.JobHandle started = null;
        try {
            DashboardAuthServices.init(ctx);
            DashboardAuthRecord owner = DashboardAuthServices.store().ownerAccount();
            DashboardAuthServices.sessions().createSession(
                    owner.id, owner.username, AccountRole.OWNER, false, false, true,
                    SessionManager.DEFAULT_TTL_SECONDS);
            OpsPollScheduler.get().bind(ctx);
            assertFalse(OpsPollScheduler.get().isPollActive(), "bind alone does not start the poll");
            WatchtowerConfStore.forServerDir(server).write(Map.of(ConfKeys.OPS_POLL_SEC, "45"));
            assertTrue(OpsPollScheduler.get().isPollActive(),
                    "a conf write runs refreshSchedule and starts the poll");
            started = pollFuture();
            WatchtowerConfStore.forServerDir(server).write(Map.of(ConfKeys.UPDATE_CHECK, "false"));
            assertSame(started, pollFuture(), "a conf change leaves the running poll in place");
        } finally {
            OpsPollScheduler.get().unbind();
            DashboardAuthServices.shutdown();
            ModRuntime.clear();
        }

        Path watchtower = source("src/main/java/dev/mcstatus/watchtower/OpsPollScheduler.java").getParent();
        try (Stream<Path> walk = Files.walk(watchtower)) {
            for (Path route : walk.filter(p -> p.getFileName().toString().endsWith("Routes.java")).toList()) {
                String text = Files.readString(route, StandardCharsets.UTF_8);
                assertFalse(text.contains("refreshScheduleAfterAuth"),
                        route.getFileName() + " still refreshes the ops poll from the request");
            }
        }
        String http = Files.readString(
                source("src/main/java/dev/mcstatus/watchtower/DashboardHttpServer.java"), StandardCharsets.UTF_8);
        assertFalse(http.contains(".onChange("), "DashboardHttpServer does not register a conf listener");
        String scheduler = Files.readString(
                source("src/main/java/dev/mcstatus/watchtower/OpsPollScheduler.java"), StandardCharsets.UTF_8);
        int bindAt = scheduler.indexOf("public void bind(");
        int unbindAt = scheduler.indexOf("public void unbind(");
        assertTrue(bindAt >= 0 && unbindAt > bindAt, "bind and unbind stay in that order");
        assertTrue(scheduler.substring(bindAt, unbindAt).contains(".onChange("),
                "OpsPollScheduler.bind registers the conf listener");
    }

    /** R49 T4a: named rewrite. The poll is now a Jobs handle, not a ScheduledFuture; same identity check. */
    @SuppressWarnings("unchecked")
    private static dev.mcstatus.watchtower.runtime.JobHandle pollFuture() throws Exception {
        var field = OpsPollScheduler.class.getDeclaredField("future");
        field.setAccessible(true);
        return ((AtomicReference<dev.mcstatus.watchtower.runtime.JobHandle>) field.get(OpsPollScheduler.get())).get();
    }

    @Test
    void handleSettingsSourceRefreshesAlwaysOnOpsLogSchedule() throws Exception {
        Path settings = source("src/main/java/dev/mcstatus/watchtower/http/routes/SettingsRoutes.java");
        String settingsText = Files.readString(settings, StandardCharsets.UTF_8);
        assertTrue(settingsText.contains("opsLogScanSec"), "settings POST must handle opsLogScanSec");
        assertTrue(
                settingsText.contains("AlwaysOnOpsLogScheduler.get().refreshSchedule()"),
                "After OPS_LOG_SCAN_SEC save, AlwaysOnOpsLogScheduler.refreshSchedule must be called");

        Path backups = source("src/main/java/dev/mcstatus/watchtower/http/routes/BackupRoutes.java");
        String backupsText = Files.readString(backups, StandardCharsets.UTF_8);
        assertTrue(
                backupsText.contains("BackupPollScheduler.get().refreshSchedule()"),
                "After backup dirs save, BackupPollScheduler.refreshSchedule must be called");
    }

    private static Path source(String relative) {
        Path src = Path.of(relative);
        if (!Files.isRegularFile(src)) {
            src = Path.of("../watchtower-neoforge-common").resolve(relative);
        }
        if (!Files.isRegularFile(src)) {
            src = Path.of("watchtower-neoforge-common").resolve(relative);
        }
        assertTrue(Files.isRegularFile(src), relative + " must be readable for wiring assert");
        return src;
    }
}
