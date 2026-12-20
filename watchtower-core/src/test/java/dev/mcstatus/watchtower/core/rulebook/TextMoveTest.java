package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Locale;
import org.junit.jupiter.api.Test;

class TextMoveTest {

    @Test
    void rootLocale() {
        Facts facts = Facts.builder(FactCatalogue.builtin()).put("mc.tps.overworld.mspt", 50.5).build();
        assertEquals("Current MSPT is 50.5 ms",
                TextFormatter.format("Current MSPT is {mc.tps.overworld.mspt:1dp} ms", facts, Locale.GERMANY));
    }

    @Test
    void rootLocaleThroughMapOverload() {
        assertEquals("Current MSPT is 50.5 ms",
                TextFormatter.format("Current MSPT is {mspt:1dp} ms", java.util.Map.of("mspt", 50.5), Locale.GERMANY));
    }
}
