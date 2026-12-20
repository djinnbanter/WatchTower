package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.PreCrashContextBuilder;
import dev.mcstatus.watchtower.core.collect.log.JoinRejectionSignatures;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R53 T4b: a player is the player, never the log level or the class that wrote the line.
 * Fixture: samples/collect/player-vs-logger.
 */
class PlayerVsLoggerTest {

    private static final Path FIX = Path.of("..", "samples", "collect", "player-vs-logger", "latest.log");

    private static List<String> lines() throws Exception {
        return Files.readAllLines(FIX);
    }

    @Test
    void joinRejectionNamesThePlayer() throws Exception {
        List<String> l = lines();
        assertEquals("RealPlayer", JoinRejectionSignatures.match(l.get(0)).player());
    }

    @Test
    void joinRejectionDoesNotReturnTheLoggerClass() throws Exception {
        List<String> l = lines();
        assertEquals("", JoinRejectionSignatures.match(l.get(1)).player(),
                "a class name in front of 'lost connection' is not a player");
    }

    @Test
    void joinRejectionReadsNameFromGameProfileText() throws Exception {
        List<String> l = lines();
        assertEquals("ProfilePlayer", JoinRejectionSignatures.match(l.get(2)).player());
    }

    @Test
    void bedrockPrefixKept() throws Exception {
        List<String> l = lines();
        assertEquals(".BedrockPlayer", JoinRejectionSignatures.match(l.get(3)).player());
    }

    @Test
    void extractPlayerNotLogger() throws Exception {
        long crash = LocalDateTime.of(2026, 11, 16, 10, 10, 0).atZone(ZoneId.systemDefault()).toEpochSecond();
        JsonObject pre = PreCrashContextBuilder.buildFromLines(crash, 15, null, lines(), new JsonObject(), new JsonArray());
        JsonArray cmds = pre.getAsJsonArray("commands");
        assertEquals(3, cmds.size(), cmds.toString());
        JsonObject first = null;
        JsonObject old = null;
        JsonObject console = null;
        for (var el : cmds) {
            JsonObject c = el.getAsJsonObject();
            String cmd = c.get("command").getAsString();
            if (cmd.startsWith("/gamemode")) {
                first = c;
            } else if (cmd.startsWith("/stop")) {
                old = c;
            } else {
                console = c;
            }
        }
        assertEquals("RealPlayer", first.get("player").getAsString());
        assertEquals("OldStylePlayer", old.get("player").getAsString(), "never the level word INFO");
        assertTrue(console == null || !console.has("player") || console.get("player").isJsonNull());
    }
}
