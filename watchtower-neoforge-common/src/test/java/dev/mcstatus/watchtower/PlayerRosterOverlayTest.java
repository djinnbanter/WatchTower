package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.world.PlayerDirectoryCollector.OnlinePlayer;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlayerRosterOverlayTest {

    private static JsonObject row(String name, String uuid) {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("uuid", uuid);
        return o;
    }

    private static JsonObject roster(JsonObject... rows) {
        JsonArray arr = new JsonArray();
        for (JsonObject r : rows) {
            arr.add(r);
        }
        JsonObject root = new JsonObject();
        root.add("players", arr);
        return root;
    }

    @Test
    void dashedLiveMatchesStoredHex() {
        JsonObject out = PlayerRosterService.overlayOnline(
                roster(row("OldName", "3f2a9c1e4b6d4e8a9c0d112233445566")),
                List.of(new OnlinePlayer("NewName", "3f2a9c1e-4b6d-4e8a-9c0d-112233445566", 40, "minecraft:overworld")));
        JsonArray players = out.getAsJsonArray("players");
        assertEquals(1, players.size());
        JsonObject p = players.get(0).getAsJsonObject();
        assertTrue(p.get("online").getAsBoolean());
        assertEquals("NewName", p.get("name").getAsString());
        assertEquals("3f2a9c1e4b6d4e8a9c0d112233445566", p.get("uuid").getAsString());
    }

    @Test
    void sameNameStillMatchesWithoutUuid() {
        JsonObject out = PlayerRosterService.overlayOnline(
                roster(row("PackTester", "aaaaaaaabbbb4cccaddeeeeeeeeeeee0")),
                List.of(new OnlinePlayer("PackTester", null, 25, null)));
        JsonArray players = out.getAsJsonArray("players");
        assertEquals(1, players.size());
        assertTrue(players.get(0).getAsJsonObject().get("online").getAsBoolean());
    }

    @Test
    void newPlayerStoredUndashed() {
        JsonObject out = PlayerRosterService.overlayOnline(
                roster(),
                List.of(new OnlinePlayer("FridayGuest", "aaaaaaaa-bbbb-4ccc-adde-eeeeeeeeeee0", 60, null)));
        JsonArray players = out.getAsJsonArray("players");
        assertEquals(1, players.size());
        assertEquals("aaaaaaaabbbb4cccaddeeeeeeeeeeee0",
                players.get(0).getAsJsonObject().get("uuid").getAsString());
    }

    @Test
    void legacyDashedStoredUuidMatchesLiveId() {
        JsonObject out = PlayerRosterService.overlayOnline(
                roster(row("OldName", "3f2a9c1e-4b6d-4e8a-9c0d-112233445566")),
                List.of(new OnlinePlayer("NewName", "3f2a9c1e4b6d4e8a9c0d112233445566", 40, null)));
        JsonArray players = out.getAsJsonArray("players");
        assertEquals(1, players.size());
        JsonObject p = players.get(0).getAsJsonObject();
        assertTrue(p.get("online").getAsBoolean());
        assertEquals("NewName", p.get("name").getAsString());
    }

    @Test
    void placeholderRowStaysSeparateFromLaterRealUuid() {
        JsonObject out = PlayerRosterService.overlayOnline(
                roster(row("GhostName", "online:ghostname")),
                List.of(new OnlinePlayer("RealName", "3f2a9c1e-4b6d-4e8a-9c0d-112233445566", 40, null)));
        JsonArray players = out.getAsJsonArray("players");
        assertEquals(2, players.size());
        JsonObject ghost = players.get(0).getAsJsonObject();
        assertEquals("online:ghostname", ghost.get("uuid").getAsString());
        assertEquals(false, ghost.get("online").getAsBoolean());
        JsonObject real = players.get(1).getAsJsonObject();
        assertEquals("3f2a9c1e4b6d4e8a9c0d112233445566", real.get("uuid").getAsString());
        assertTrue(real.get("online").getAsBoolean());
    }

    @Test
    void nonHexStoredUuidIsSkippedForIdMatch() {
        JsonObject out = PlayerRosterService.overlayOnline(
                roster(row("Odd", "not-a-uuid")),
                List.of(new OnlinePlayer("Other", "3f2a9c1e-4b6d-4e8a-9c0d-112233445566", 40, null)));
        JsonArray players = out.getAsJsonArray("players");
        assertEquals(2, players.size());
        assertEquals(false, players.get(0).getAsJsonObject().get("online").getAsBoolean());
        assertTrue(players.get(1).getAsJsonObject().get("online").getAsBoolean());
    }

    @Test
    void renamedRowDoesNotCaptureSecondPlayerWithOldName() {
        JsonObject out = PlayerRosterService.overlayOnline(
                roster(row("OldName", "3f2a9c1e4b6d4e8a9c0d112233445566")),
                List.of(
                        new OnlinePlayer("NewName", "3f2a9c1e-4b6d-4e8a-9c0d-112233445566", 40, null),
                        new OnlinePlayer("OldName", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", 50, null)));
        JsonArray players = out.getAsJsonArray("players");
        assertEquals(2, players.size());
        assertEquals("NewName", players.get(0).getAsJsonObject().get("name").getAsString());
        assertEquals("OldName", players.get(1).getAsJsonObject().get("name").getAsString());
        assertEquals("aaaaaaaabbbbccccddddeeeeeeeeeeee", players.get(1).getAsJsonObject().get("uuid").getAsString());
    }

    @org.junit.jupiter.api.io.TempDir
    java.nio.file.Path serverDir;

    private void userCache() throws Exception {
        java.nio.file.Files.writeString(serverDir.resolve("usercache.json"),
                "[{\"name\":\"Alice\",\"uuid\":\"00000000-0000-0000-0000-000000000001\",\"expiresOn\":\"2099-01-01 00:00:00 +0000\"},"
                        + "{\"name\":\"Bob\",\"uuid\":\"00000000-0000-0000-0000-000000000002\",\"expiresOn\":\"2099-01-01 00:00:00 +0000\"}]");
    }

    @org.junit.jupiter.api.AfterEach
    void forget() {
        PlayerRosterService.clearForTest();
    }

    @Test
    void emptyCacheDoesNotScanOnTheCaller() throws Exception {
        userCache();
        PlayerRosterService.resetForStop();
        JsonObject out = PlayerRosterService.get().getRoster(new FakeServerContext(serverDir));
        assertEquals(0, out.getAsJsonArray("players").size());
    }

    @Test
    void emptyRosterIsAnAnswer() throws Exception {
        userCache();
        PlayerRosterService.get().publish(roster());
        FakeServerContext server = new FakeServerContext(serverDir);
        for (int i = 0; i < 10; i++) {
            assertEquals(0, PlayerRosterService.get().getRoster(server).getAsJsonArray("players").size());
        }
    }

    @Test
    void publishedDirectoryIsServedWithOnlineOverlay() {
        PlayerRosterService.get().publish(roster(row("Alice", "00000000000000000000000000000001")));
        FakeServerContext server = new FakeServerContext(serverDir) {
            @Override
            public java.util.List<dev.mcstatus.watchtower.runtime.OnlinePlayerView> onlinePlayers() {
                return java.util.List.of(new dev.mcstatus.watchtower.runtime.OnlinePlayerView(
                        "Alice", "00000000-0000-0000-0000-000000000001", 12, "overworld"));
            }
        };
        dev.mcstatus.watchtower.core.util.ServerThread.bind(Thread.currentThread());
        try {
            PlayerRosterService.recordOnline(server);
        } finally {
            dev.mcstatus.watchtower.core.util.ServerThread.unbind();
        }
        JsonObject p = PlayerRosterService.get().getRoster(server).getAsJsonArray("players").get(0).getAsJsonObject();
        assertTrue(p.get("online").getAsBoolean());
    }

    @Test
    void playerRecordedOnlineBeforeAnyTickSurvivesLeavingTheServer() {
        FakeServerContext joined = new FakeServerContext(serverDir) {
            @Override
            public java.util.List<dev.mcstatus.watchtower.runtime.OnlinePlayerView> onlinePlayers() {
                return java.util.List.of(new dev.mcstatus.watchtower.runtime.OnlinePlayerView(
                        "Quick", "00000000-0000-0000-0000-0000000000aa", 9, "overworld"));
            }
        };
        FakeServerContext left = new FakeServerContext(serverDir);
        dev.mcstatus.watchtower.core.util.ServerThread.bind(Thread.currentThread());
        try {
            PlayerRosterService.recordOnline(joined);
            PlayerRosterService.recordOnline(left);
        } finally {
            dev.mcstatus.watchtower.core.util.ServerThread.unbind();
        }
        JsonObject roster = PlayerRosterService.get().getRoster(left);
        assertEquals(1, roster.getAsJsonArray("players").size());
        JsonObject p = roster.getAsJsonArray("players").get(0).getAsJsonObject();
        assertEquals("Quick", p.get("name").getAsString());
        assertEquals(dev.mcstatus.watchtower.core.collect.world.PlayerDirectoryCollector.normalizeUuid("00000000-0000-0000-0000-0000000000aa"), p.get("uuid").getAsString());
        assertEquals(false, p.get("online").getAsBoolean());
        assertEquals(false, p.has("ping"));
        assertEquals(1, roster.get("known_count").getAsInt());
    }

    @Test
    void emptyAnswerKeepsTheScanHeaderFields() {
        JsonObject r = PlayerRosterService.get().getRoster(new FakeServerContext(serverDir));
        assertTrue(r.has("scanned_at"));
        assertTrue(r.has("world_name"));
    }

    @Test
    void resetForStopClearsDirectory() {
        PlayerRosterService.get().publish(roster(row("Alice", "00000000000000000000000000000001")));
        PlayerRosterService.resetForStop();
        assertEquals(0, PlayerRosterService.get().getRoster(new FakeServerContext(serverDir))
                .getAsJsonArray("players").size());
    }

    /** R65 final review M1: the usual tick (everyone online is already listed) must copy nothing. */
    @Test
    void mergeNewlySeenReturnsTheSameObjectWhenEveryoneIsKnown() {
        JsonObject base = roster(row("Known", "3f2a9c1e4b6d4e8a9c0d112233445566"));
        JsonObject out = PlayerRosterService.mergeNewlySeen(base,
                List.of(new OnlinePlayer("known", "3f2a9c1e-4b6d-4e8a-9c0d-112233445566", 40, null)));
        assertTrue(out == base, "no new player: the published object is returned as it was");
    }

    @Test
    void mergeNewlySeenLeavesTheBaseAloneWhenSomeoneIsNew() {
        JsonObject base = roster(row("Known", "3f2a9c1e4b6d4e8a9c0d112233445566"));
        JsonObject out = PlayerRosterService.mergeNewlySeen(base,
                List.of(new OnlinePlayer("Fresh", "aaaaaaaa-bbbb-4ccc-adde-eeeeeeeeeee0", 10, null)));
        assertEquals(1, base.getAsJsonArray("players").size(), "the published object is never edited in place");
        assertEquals(2, out.getAsJsonArray("players").size());
        assertEquals(2, out.get("known_count").getAsInt());
    }
}
