package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RulebookTextTest {

    private static final String ID = "text.test.sample";

    private static Rulebook book(String bookId, Map<String, String> text) {
        return new Rulebook(bookId, "1", List.of(), Map.of(), Map.of(), text, Set.of());
    }

    @AfterEach
    void reset() {
        RulebookText.install(RulebookService.builtin().current());
    }

    @Test
    void defaultIsBuiltin() {
        RulebookText.install(null);
        Rulebook builtin = RulebookService.builtin().current();
        for (String id : builtin.text().keySet()) {
            assertEquals(builtin.text().get(id), RulebookText.template(id));
        }
        assertNull(RulebookText.template(ID));
    }

    @Test
    void swapReachesSay() {
        RulebookService service = new RulebookService(book("a", Map.of(ID, "A {n:int}")), true);
        service.swap(book("b", Map.of(ID, "B {n:int}")));
        assertEquals("B 3", RulebookText.say(ID, Map.of("n", 3)));
    }

    @Test
    void installReachesSay() {
        RulebookText.install(book("a", Map.of(ID, "A {n:int}")));
        assertEquals("A 4", RulebookText.say(ID, Map.of("n", 4)));
        assertEquals("A {n:int}", RulebookText.template(ID));
    }

    @Test
    void unknownIdReturnsId() {
        assertEquals("text.common.nope", RulebookText.say("text.common.nope", Map.of()));
    }

    @Test
    void mapMatchesFacts() {
        String t = "{mc.tps.overworld.mspt:1dp} and {mc.tps.overworld.tps:1dp}";
        Facts facts = Facts.builder(FactCatalogue.builtin()).put("mc.tps.overworld.mspt", 50.5).build();
        Map<String, Object> m = new HashMap<>();
        m.put("mc.tps.overworld.mspt", 50.5);
        m.put("mc.tps.overworld.tps", null);
        assertEquals(TextFormatter.format(t, facts, Locale.US), TextFormatter.format(t, m, Locale.US));
        assertEquals("50.5 and unknown", TextFormatter.format(t, m, Locale.US));
        assertEquals("50.5 and unknown", TextFormatter.format(t, Map.of("mc.tps.overworld.mspt", 50.5), Locale.US));
    }

    @Test
    void builtinDoesNotReplaceInstalledText() {
        RulebookText.install(book("installed", Map.of(ID, "Installed {n:int}")));
        RulebookService.builtin();
        RulebookService.loadBuiltin(() -> null);
        new RulebookService(book("other", Map.of(ID, "Other")));
        RulebookService.builtinBook();
        assertEquals("Installed 5", RulebookText.say(ID, Map.of("n", 5)));
    }

    @Test
    void nonLiveSwapDoesNotChangeText() {
        RulebookText.install(book("live", Map.of(ID, "Live {n:int}")));
        new RulebookService(book("a", Map.of())).swap(book("b", Map.of(ID, "Other {n:int}")));
        assertEquals("Live 1", RulebookText.say(ID, Map.of("n", 1)));
    }

    @Test
    void markLiveInstallsAndLaterSwapsFollow() {
        RulebookService service = new RulebookService(book("a", Map.of(ID, "A {n:int}")));
        service.markLive();
        assertEquals("A 2", RulebookText.say(ID, Map.of("n", 2)));
        service.swap(book("b", Map.of(ID, "B {n:int}")));
        assertEquals("B 2", RulebookText.say(ID, Map.of("n", 2)));
    }

    @Test
    void valuesKeepsOrderAndAllowsNull() {
        Map<String, Object> m = RulebookText.values("b", 1, "a", null, "c", "x");
        assertEquals(List.of("b", "a", "c"), new ArrayList<>(m.keySet()));
        assertEquals(1, m.get("b"));
        assertNull(m.get("a"));
        assertEquals(true, m.containsKey("a"));
        assertEquals(0, RulebookText.values().size());
    }

    @Test
    void valuesRejectsOddCountAndNonStringNames() {
        assertThrows(IllegalArgumentException.class, () -> RulebookText.values("a"));
        assertThrows(IllegalArgumentException.class, () -> RulebookText.values("a", 1, "b"));
        assertThrows(IllegalArgumentException.class, () -> RulebookText.values(1, "a"));
        assertThrows(IllegalArgumentException.class, () -> RulebookText.values((Object) null, "a"));
    }

    @Test
    void valuesFeedsSayWithNull() {
        RulebookText.install(book("a", Map.of(ID, "{a} and {b}")));
        assertEquals("1 and unknown", RulebookText.say(ID, RulebookText.values("a", 1, "b", null)));
    }
}
