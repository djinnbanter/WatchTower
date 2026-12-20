package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A book swap drops the pause state of the rules it replaces (ruling D5), so the Rulebook page never shows a
 * pause for a rule that is no longer loaded. Strikes and reads use one clock base (ruling D2).
 */
class RulebookServiceSwapPauseTest {

    @TempDir
    Path root;

    private static final long T0 = 7_000_000_000_000L;

    private Rule rule(String name) throws IOException {
        String y = "id: issue.swap." + name + "\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: mc.tps.overworld.mspt, above: 50 }\n"
                + "result: { severity: warning }\n"
                + "text: { title: T, summary: S }\n";
        Path p = root.resolve(name).resolve("rules").resolve("issue/swap/" + name + ".yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, y, StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root.resolve(name), Source.OFFICIAL, RulebookLoader.TestHook.NONE);
        assertEquals(List.of(), r.diagnostics());
        return r.book().rules().get(0);
    }

    private static Rulebook book(Rule... rules) {
        java.util.Set<String> facts = new java.util.LinkedHashSet<>();
        for (Rule r : rules) {
            facts.addAll(r.factsRead());
        }
        return new Rulebook("b", "1", List.of(rules), Map.of(), Map.of(), Map.of(), facts);
    }

    private static void pause(Rule r) {
        for (int i = 0; i < RuleRunner.MAX_TIMEOUTS; i++) {
            RuleStrikes.hit(r, T0);
        }
        assertTrue(RuleStrikes.paused(r, T0), "set-up: " + r.id() + " is paused");
    }

    @Test
    void swapForgetsOldPauses() throws IOException {
        Rule old = rule("old");
        Rule kept = rule("kept");
        RulebookService service = new RulebookService(book(old, kept));
        pause(old);
        pause(kept);
        try {
            service.swap(book(kept, rule("fresh")));

            assertFalse(RuleStrikes.view().containsKey(old), "the replaced rule's state is dropped at once");
            assertFalse(RuleStrikes.paused(old, T0), "the replaced rule is no longer paused");
            assertEquals(0, RuleStrikes.pausedMinutesLeft(old, T0));
            assertTrue(RuleStrikes.paused(kept, T0), "a rule object the next book still holds keeps its pause");
        } finally {
            RuleStrikes.forget(List.of(old, kept));
        }
    }
}
