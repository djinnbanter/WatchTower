package dev.mcstatus.watchtower.core.collect.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PlayerDirectoryCollectorTest {

    @TempDir
    Path temp;

    @Test
    void collectsUsercacheStatsAndOnlineMerge() throws Exception {
        Path world = temp.resolve("world").resolve("stats");
        Files.createDirectories(world);
        String uuid = "550e8400e29b41d4a716446655440000";
        Files.writeString(temp.resolve("usercache.json"), """
                [{"name":"Steve","uuid":"550e8400-e29b-41d4-a716-446655440000","expiresOn":"2026-07-01T00:00:00Z"},
                 {"name":"Alex","uuid":"6ba7b810-9dad-11d1-80b4-00c04fd430c8","expiresOn":"2026-06-01T00:00:00Z"}]
                """);
        Files.writeString(world.resolve(uuid + ".json"), """
                {"stats":{"minecraft:custom":{"minecraft:play_time":72000}}}
                """);

        JsonObject roster = PlayerDirectoryCollector.collect(
                temp.toString(),
                List.of(new PlayerDirectoryCollector.OnlinePlayer(
                        "Steve", uuid, 42, "minecraft:overworld")));

        assertEquals(2, roster.get("known_count").getAsInt());
        assertEquals(1, roster.get("online_count").getAsInt());
        JsonArray players = roster.getAsJsonArray("players");
        JsonObject steve = players.get(0).getAsJsonObject();
        assertTrue(steve.get("online").getAsBoolean());
        assertEquals(42, steve.get("ping").getAsInt());
        assertEquals(1.0, steve.get("playtime_hours").getAsDouble(), 0.01);
        JsonObject alex = players.get(1).getAsJsonObject();
        assertFalse(alex.get("online").getAsBoolean());
    }

    @Test
    void resolvesWorldFromServerProperties() throws Exception {
        Files.writeString(temp.resolve("server.properties"), "level-name=myworld\n");
        assertEquals("myworld", PlayerDirectoryCollector.resolveWorldName(temp));
    }

    @Test
    void readPlaytimeTicksFromStatsFile() throws Exception {
        Path stats = temp.resolve("p.json");
        Files.writeString(stats, """
                {"stats":{"minecraft:custom":{"minecraft:play_time":1200}}}
                """);
        assertEquals(1200, PlayerDirectoryCollector.readPlaytimeTicks(stats));
    }

    @Test
    void userCacheGivesNoLastSeen() throws Exception {
        Files.writeString(temp.resolve("usercache.json"), """
                [{"name":"Steve","uuid":"550e8400-e29b-41d4-a716-446655440000","expiresOn":"2099-01-01T00:00:00Z"}]
                """);
        JsonObject roster = PlayerDirectoryCollector.collect(temp.toString(), List.of());
        JsonObject steve = roster.getAsJsonArray("players").get(0).getAsJsonObject();
        assertFalse(steve.has("last_seen"));
    }

    @Test
    void oldStatIsTicks() throws Exception {
        Path world = temp.resolve("world").resolve("stats");
        Files.createDirectories(world);
        String uuid = "550e8400e29b41d4a716446655440000";
        Files.writeString(temp.resolve("usercache.json"), """
                [{"name":"Steve","uuid":"550e8400-e29b-41d4-a716-446655440000","expiresOn":"2026-07-01T00:00:00Z"}]
                """);
        Files.writeString(world.resolve(uuid + ".json"),
                "{\"stats\":{\"minecraft:custom\":{\"minecraft:play_one_minute\":72000}}}");
        assertEquals(72000L, PlayerDirectoryCollector.readPlaytimeTicks(world.resolve(uuid + ".json")));
        JsonObject roster = PlayerDirectoryCollector.collect(temp.toString(), List.of());
        JsonObject steve = roster.getAsJsonArray("players").get(0).getAsJsonObject();
        assertEquals(1.0, steve.get("playtime_hours").getAsDouble(), 0.01);
    }

    @Test
    void newStatUnchanged() throws Exception {
        Path world = temp.resolve("world").resolve("stats");
        Files.createDirectories(world);
        String uuid = "550e8400e29b41d4a716446655440000";
        Files.writeString(temp.resolve("usercache.json"), """
                [{"name":"Steve","uuid":"550e8400-e29b-41d4-a716-446655440000","expiresOn":"2026-07-01T00:00:00Z"}]
                """);
        Files.writeString(world.resolve(uuid + ".json"),
                "{\"stats\":{\"minecraft:custom\":{\"minecraft:play_time\":72000}}}");
        assertEquals(72000L, PlayerDirectoryCollector.readPlaytimeTicks(world.resolve(uuid + ".json")));
        JsonObject roster = PlayerDirectoryCollector.collect(temp.toString(), List.of());
        JsonObject steve = roster.getAsJsonArray("players").get(0).getAsJsonObject();
        assertEquals(1.0, steve.get("playtime_hours").getAsDouble(), 0.01);
    }

    @Test
    void oldFormatCursorIsRecomputedOnce() throws Exception {
        Path world = temp.resolve("world").resolve("stats");
        Files.createDirectories(world);
        String uuid = "550e8400e29b41d4a716446655440000";
        Path file = world.resolve(uuid + ".json");
        Files.writeString(file, "{\"stats\":{\"minecraft:custom\":{\"minecraft:play_time\":72000}}}");
        long mtime = Files.getLastModifiedTime(file).toMillis();
        // an index written before the playtime fix: same mtime, inflated ticks, no version marker
        Path state = temp.resolve("state.json");
        Files.writeString(state, "{\"player_stats_index\":{\"" + uuid + "\":{\"mtime\":" + mtime
                + ",\"ticks\":1440000}}}");

        JsonObject roster = PlayerDirectoryCollector.collect(temp.toString(), List.of(), state);
        JsonObject steve = roster.getAsJsonArray("players").get(0).getAsJsonObject();
        assertEquals(1.0, steve.get("playtime_hours").getAsDouble(), 0.01);

        // the rewrite carries the version, so the next scan trusts the cache
        assertEquals(72000L, StateManager.getPlayerStatsIndex(state).get(uuid).ticks());
    }
}
