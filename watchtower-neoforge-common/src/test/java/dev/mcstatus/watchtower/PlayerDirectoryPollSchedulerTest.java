package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerDirectoryPollSchedulerTest {

    @TempDir
    Path serverDir;

    @AfterEach
    void tearDown() {
        PlayerDirectoryPollScheduler.firstTickDelay = Duration.ofSeconds(5);
        PlayerDirectoryPollScheduler.afterScanForTest = null;
        PlayerDirectoryPollScheduler.get().unbind();
        PlayerRosterService.clearForTest();
    }

    @Test
    void tickPublishesToTheRoster() throws Exception {
        Files.writeString(serverDir.resolve("usercache.json"),
                "[{\"name\":\"Alice\",\"uuid\":\"00000000-0000-0000-0000-000000000001\",\"expiresOn\":\"2099-01-01 00:00:00 +0000\"},"
                        + "{\"name\":\"Bob\",\"uuid\":\"00000000-0000-0000-0000-000000000002\",\"expiresOn\":\"2099-01-01 00:00:00 +0000\"}]");
        FakeServerContext server = new FakeServerContext(serverDir);
        PlayerRosterService.clearForTest();
        assertEquals(0, PlayerRosterService.get().getRoster(server).getAsJsonArray("players").size(),
                "before a poll the caller scans nothing");

        PlayerDirectoryPollScheduler scheduler = PlayerDirectoryPollScheduler.get();
        scheduler.bind(server);
        scheduler.tick();

        assertEquals(2, PlayerRosterService.get().getRoster(server).getAsJsonArray("players").size());
        JsonObject cache = StorageHandles.opsStoreForServer(serverDir).readDocument();
        assertTrue(cache.has("player_directory"), "the poll writes player_directory to the ops cache");
        assertEquals(2, cache.getAsJsonObject("player_directory").getAsJsonArray("players").size());
    }

    private void usercache() throws Exception {
        Files.writeString(serverDir.resolve("usercache.json"),
                "[{\"name\":\"Alice\",\"uuid\":\"00000000-0000-0000-0000-000000000001\",\"expiresOn\":\"2099-01-01 00:00:00 +0000\"}]");
    }

    @Test
    void bindFillsThePlayersWithoutATickByHand() throws Exception {
        usercache();
        PlayerDirectoryPollScheduler.firstTickDelay = Duration.ofMillis(50);
        FakeServerContext server = new FakeServerContext(serverDir);
        PlayerRosterService.clearForTest();
        PlayerDirectoryPollScheduler.get().bind(server);
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline
                && PlayerRosterService.get().getRoster(server).getAsJsonArray("players").size() == 0) {
            Thread.sleep(25);
        }
        assertEquals(1, PlayerRosterService.get().getRoster(server).getAsJsonArray("players").size());
    }

    @Test
    void tickStillRunningAtStopDoesNotPublish() throws Exception {
        usercache();
        FakeServerContext server = new FakeServerContext(serverDir);
        PlayerRosterService.clearForTest();
        PlayerDirectoryPollScheduler scheduler = PlayerDirectoryPollScheduler.get();
        scheduler.bind(server);
        PlayerDirectoryPollScheduler.afterScanForTest = scheduler::unbind;
        scheduler.tick();
        assertEquals(0, PlayerRosterService.get().getRoster(server).getAsJsonArray("players").size());
    }
}
