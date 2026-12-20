package dev.mcstatus.watchtower.neoforge;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Replies to players and the console spell the product WatchTower, like the rest of the UI. */
class CommandReplyBrandTest {

    @Test
    void commandRepliesUseTheProductSpelling() throws Exception {
        Path rel = Path.of("src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerCommands.java");
        Path file = Files.exists(rel) ? rel : Path.of("mods/neoforge-1.21").resolve(rel);
        String source = Files.readAllLines(file).stream()
                .filter(l -> !l.contains("LOGGER"))
                .collect(java.util.stream.Collectors.joining(" "));
        assertFalse(source.contains("\"[Watchtower]"), "a reply still starts with [Watchtower]");
        assertTrue(source.contains("\"[WatchTower] "), "replies should start with [WatchTower]");
    }
}
