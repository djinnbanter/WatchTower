package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R15b task 7b (D1, D55): the "could not tell" line reads {@code text.brief.java_unknown}, bytes unchanged. */
class DrCliLivenessWordsTest {

    private static final String ID = "text.brief.java_unknown";
    private static final String WORDS = "Could not tell whether the server is running.";

    @AfterEach
    void reset() {
        RulebookText.install(null);
    }

    @Test
    void unknownLineIsTheBookText() {
        assertEquals(WORDS, RulebookService.builtinBook().text().get(ID));
        assertEquals(WORDS, DrCliMain.livenessLine(ServerLiveness.Liveness.UNKNOWN));
        assertEquals("Server running: yes", DrCliMain.livenessLine(ServerLiveness.Liveness.RUNNING));
        assertEquals("Server running: no", DrCliMain.livenessLine(ServerLiveness.Liveness.STOPPED));
    }

    @Test
    void unknownLineFollowsADifferentBookText() {
        Map<String, String> text = new HashMap<>(RulebookService.builtinBook().text());
        text.put(ID, "Changed words for the probe.");
        RulebookText.install(new Rulebook("t", "1", List.of(), Map.of(), Map.of(), text, Set.of()));
        assertEquals("Changed words for the probe.", DrCliMain.livenessLine(ServerLiveness.Liveness.UNKNOWN));
    }

    @Test
    void sourceHasNoCopyOfTheSentence() throws IOException {
        Path src = Path.of("src/main/java/dev/mcstatus/watchtower/cli/DrCliMain.java");
        String java = Files.readString(src, StandardCharsets.UTF_8);
        assertFalse(java.contains("\"" + WORDS + "\""), "the sentence is still a literal");
        assertTrue(java.contains("\"" + ID + "\""), "the line reads its text id");
    }
}
