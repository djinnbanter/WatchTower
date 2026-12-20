package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RulebookRuntimeTest {

    @AfterEach
    void forget() {
        RulebookRuntime.clearForTest();
    }

    @Test
    void installThenService() {
        RulebookRuntime.clearForTest();
        assertThrows(IllegalStateException.class, RulebookRuntime::service);
        RulebookService s = RulebookService.builtin();
        RulebookRuntime.install(s);
        assertSame(s, RulebookRuntime.service());
    }

    @Test
    void installRefusesNull() {
        assertThrows(IllegalArgumentException.class, () -> RulebookRuntime.install(null));
    }

    private static dev.mcstatus.watchtower.core.rulebook.Rulebook book(String words) {
        return new dev.mcstatus.watchtower.core.rulebook.Rulebook("t", "1", java.util.List.of(), java.util.Map.of(),
                java.util.Map.of(), java.util.Map.of("text.test.live", words), java.util.Set.of());
    }

    @Test
    void installMakesTheLiveBookSayAndASwapUpdatesIt() {
        RulebookService s = new RulebookService(book("first"));
        RulebookRuntime.install(s);
        assertEquals("first", RulebookText.say("text.test.live", RulebookText.values()));
        s.swap(book("second"));
        assertEquals("second", RulebookText.say("text.test.live", RulebookText.values()));
    }

    @Test
    void anOlderServiceNoLongerChangesTheWords() {
        RulebookService older = new RulebookService(book("older"));
        RulebookService newer = new RulebookService(book("newer"));
        RulebookRuntime.install(older);
        RulebookRuntime.install(newer);
        older.swap(book("late"));
        assertEquals("newer", RulebookText.say("text.test.live", RulebookText.values()));
    }

    @Test
    void clearForTestClearsTheText() {
        RulebookRuntime.install(new RulebookService(book("stuck")));
        RulebookRuntime.clearForTest();
        assertEquals("text.test.live", RulebookText.say("text.test.live", RulebookText.values()));
    }
}
