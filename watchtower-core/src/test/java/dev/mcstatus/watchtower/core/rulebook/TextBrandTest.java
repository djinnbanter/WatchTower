package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Map;
import org.junit.jupiter.api.Test;

class TextBrandTest {

    @Test
    void noOldBrandInText() {
        for (Map.Entry<String, String> e : RulebookService.builtin().current().text().entrySet()) {
            assertFalse(e.getValue().contains("Watchtower"),
                    "Text " + e.getKey() + " uses the old brand spelling 'Watchtower'. Write 'WatchTower'.");
        }
    }
}
