package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A long field is searched as a head window and a tail window, apart. Text between the two windows is
 * never joined to make a match, and the two windows spend one time budget.
 */
class RegexWindowTest {

    @TempDir
    Path root;

    private static final LongSupplier ZERO = () -> 0L;

    private Rulebook regexBook(String regex) throws IOException {
        String yaml = "id: issue.run.window\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: log.latest_excerpt, regex: '" + regex + "' }\n"
                + "result: { severity: warning }\n"
                + "text: { title: T, summary: S }\n";
        Path p = root.resolve("rules/issue/run/window.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, yaml, StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root, Source.OFFICIAL, RulebookLoader.TestHook.NONE);
        assertEquals(List.of(), r.diagnostics());
        return new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead());
    }

    private static Facts facts(String text) {
        return Facts.builder(FactCatalogue.builtin()).put("log.latest_excerpt", text)
                .scope(new ServerScope("1.21.1", "neoforge")).build();
    }

    private int findings(String regex, String text, int maxInputBytes) throws IOException {
        RunLimits limits = new RunLimits(Duration.ofMillis(100), Duration.ofSeconds(5), maxInputBytes);
        return RuleRunner.run(regexBook(regex), facts(text), limits, ZERO).findings().size();
    }

    @Test
    void aMatchAcrossTheJoinOfHeadAndTailIsNotFound() throws Exception {
        // 100 characters are kept: the first 50 end in "A", the last 50 start with "B". Joined they read "AB".
        String text = "x".repeat(49) + "A" + "y".repeat(200) + "B" + "x".repeat(49);
        assertEquals(0, findings("AB", text, 100));
        assertEquals(1, findings("A", text, 100));
        assertEquals(1, findings("B", text, 100));
        assertEquals(0, findings("y", text, 100));
    }

    @Test
    void textAtTheLimitIsSearchedWhole() throws Exception {
        String text = "x".repeat(40) + "AB" + "x".repeat(58);
        assertEquals(100, text.length());
        assertEquals(1, findings("AB", text, 100));
    }

    @Test
    void headAndTailShareOnePerRegexBudget() {
        SafeRegex re = SafeRegex.compile("q[a-z]*z");
        int one = 10_000;
        AtomicLong calls = new AtomicLong();
        re.find("a".repeat(one), Duration.ofNanos(1_000_000), () -> calls.incrementAndGet(), 1_000_000);
        long perWindow = calls.get();
        Duration budget = Duration.ofNanos(perWindow + perWindow / 2);

        assertEquals(SafeRegex.MatchOutcome.NO_MATCH, re.find("a".repeat(one), budget, steppingClock(), 1_000_000));
        // 30,000 characters with a 20,000 limit: two windows of 10,000, together twice the work of one.
        assertEquals(SafeRegex.MatchOutcome.TIMEOUT, re.find("a".repeat(30_000), budget, steppingClock(), 20_000));
    }

    private static LongSupplier steppingClock() {
        AtomicLong now = new AtomicLong();
        return now::incrementAndGet;
    }
}
