package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.MappingNode;

/** Load-time tests run on the live rule and must leave its strikes and pause as they found them. */
class RuleTestHookTest {

    @TempDir
    Path root;

    private static final String YAML = "id: issue.hook.slow\n"
            + "shows_on: issues\n"
            + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
            + "priority: 50\n"
            + "when: { fact: crash.text.combined, regex: \"(a+)+$\" }\n"
            + "result: { severity: warning }\n"
            + "text: { title: T, summary: S }\n"
            + "tests:\n  - must_match: [one, two, three, four]\n";

    private static final String SAMPLE = "{ \"facts\": { \"crash.text.combined\": \"" + "a".repeat(5000) + "!\" } }";

    private Rulebook book() throws IOException {
        Path p = root.resolve("rules").resolve("issue/hook/slow.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, YAML, StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root, Source.OFFICIAL, RulebookLoader.TestHook.NONE);
        assertEquals(List.of(), r.diagnostics());
        return new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead());
    }

    /** Every sample times out: the four test runs strike the rule three times, which pauses it. */
    private static List<String> runTests(Rulebook b, AtomicLong now) {
        RuleTestHook hook = RuleTestHook.reading(name -> SAMPLE,
                new RunLimits(Duration.ofMillis(1), Duration.ofSeconds(5), 262_144),
                () -> now.getAndAdd(1_000_000L));
        MappingNode node = (MappingNode) new Yaml().compose(new StringReader(YAML));
        return hook.failures(b.rules().get(0), node, b);
    }

    @Test
    void loadTestsLeaveNoPause() throws Exception {
        Rulebook b = book();
        Rule live = b.rules().get(0);
        AtomicLong now = new AtomicLong(System.nanoTime());
        List<String> failures = runTests(b, now);
        assertEquals(4, failures.size(), failures.toString());
        assertTrue(failures.get(2).contains("The rule is paused for 60 minutes."), failures.get(2));
        assertFalse(RuleStrikes.paused(live, now.get()), "the rule's own tests must not pause it");
        assertEquals(0, live.timeouts().get());
        assertEquals(0, RuleStrikes.pausedMinutesLeft(live, now.get()));
    }

    @Test
    void loadTestsKeepAnEarlierPause() throws Exception {
        Rulebook b = book();
        Rule live = b.rules().get(0);
        AtomicLong now = new AtomicLong(System.nanoTime());
        long t = now.get();
        RuleStrikes.hit(live, t);
        RuleStrikes.hit(live, t);
        RuleStrikes.hit(live, t);
        RuleStrikes.hit(live, t + TimeUnit.MINUTES.toNanos(60));
        // Paused for 120 minutes from t + 60 m, at pause level 2.
        java.util.concurrent.atomic.AtomicInteger counter = live.timeouts();
        List<String> failures = runTests(b, now);
        // The samples ran on a clean state: a paused rule would skip them and give no (TIMEOUT) note.
        assertEquals(4, failures.size(), failures.toString());
        for (int i = 0; i < 3; i++) {
            assertTrue(failures.get(i).contains("(TIMEOUT), time-out " + (i + 1) + " of 3"), failures.get(i));
        }
        assertSame(counter, live.timeouts());
        assertEquals(3, live.timeouts().get());
        assertEquals(180, RuleStrikes.pausedMinutesLeft(live, t), "the earlier pause end is kept");
        long end = t + TimeUnit.MINUTES.toNanos(180);
        assertEquals(240, RuleStrikes.hit(live, end).pausedMinutes(), "the earlier pause level is kept");
    }

    @Test
    void loadTestsKeepEarlierStrikes() throws Exception {
        Rulebook b = book();
        Rule live = b.rules().get(0);
        AtomicLong now = new AtomicLong(System.nanoTime());
        RuleStrikes.hit(live, now.get());
        RuleStrikes.hit(live, now.get());
        runTests(b, now);
        assertEquals(2, live.timeouts().get());
        assertFalse(RuleStrikes.paused(live, now.get()));
        assertEquals(60, RuleStrikes.hit(live, now.get()).pausedMinutes(), "the third real strike still pauses");
    }

    // ---- must_not_match_rule ----

    private static String namedYaml(String id, String regex, String tests) {
        return "id: " + id + "\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: { fact: crash.text.combined, regex: \"" + regex + "\" }\n"
                + "result: { severity: warning }\n"
                + "text: { title: T, summary: S }\n"
                + tests;
    }

    private Rulebook twoRules(String aYaml, String bYaml) throws IOException {
        for (String[] f : new String[][] {{"issue/hook/aaa.yaml", aYaml}, {"issue/hook/bbb.yaml", bYaml}}) {
            Path p = root.resolve("rules").resolve(f[0]);
            Files.createDirectories(p.getParent());
            Files.writeString(p, f[1], StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(root, Source.OFFICIAL, RulebookLoader.TestHook.NONE);
        assertEquals(List.of(), r.diagnostics());
        return new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead());
    }

    private static List<String> namedFailures(Rulebook b, String aYaml) {
        RuleTestHook hook = RuleTestHook.reading(name -> "{ \"facts\": { \"crash.text.combined\": \"beta boom\" } }");
        MappingNode node = (MappingNode) new Yaml().compose(new StringReader(aYaml));
        Rule a = b.rules().stream().filter(r -> r.id().equals("issue.hook.aaa")).findFirst().orElseThrow();
        return hook.failures(a, node, b);
    }

    private static final String NAMED_TESTS = "tests:\n  - must_not_match_rule:\n"
            + "      - { sample: beta-sample, rule: issue.hook.bbb }\n";

    @Test
    void namedRuleMustNotMatchFailsWhenItMatches() throws Exception {
        String a = namedYaml("issue.hook.aaa", "alpha", NAMED_TESTS);
        Rulebook b = twoRules(a, namedYaml("issue.hook.bbb", "beta boom", ""));
        List<String> failures = namedFailures(b, a);
        assertEquals(1, failures.size(), failures.toString());
        assertTrue(failures.get(0).contains("beta-sample") && failures.get(0).contains("issue.hook.bbb"),
                failures.get(0));
    }

    @Test
    void namedRuleMustNotMatchPasses() throws Exception {
        String a = namedYaml("issue.hook.aaa", "alpha", NAMED_TESTS);
        Rulebook b = twoRules(a, namedYaml("issue.hook.bbb", "gamma only", ""));
        assertEquals(List.of(), namedFailures(b, a));
    }

    @Test
    void unknownRuleIdInFormFails() throws Exception {
        String a = namedYaml("issue.hook.aaa", "alpha",
                "tests:\n  - must_not_match_rule:\n      - { sample: beta-sample, rule: issue.hook.nope }\n");
        Rulebook b = twoRules(a, namedYaml("issue.hook.bbb", "beta boom", ""));
        List<String> failures = namedFailures(b, a);
        assertEquals(1, failures.size(), failures.toString());
        assertTrue(failures.get(0).contains("issue.hook.nope"), failures.get(0));
    }

    // MN1 B2 item 4

    @Test
    void namedRuleSampleThatCannotBeReadFails() throws Exception {
        String a = namedYaml("issue.hook.aaa", "alpha", NAMED_TESTS);
        Rulebook b = twoRules(a, namedYaml("issue.hook.bbb", "beta boom", ""));
        RuleTestHook hook = RuleTestHook.reading(name -> "not json at all");
        MappingNode node = (MappingNode) new Yaml().compose(new StringReader(a));
        Rule ra = b.rules().stream().filter(r -> r.id().equals("issue.hook.aaa")).findFirst().orElseThrow();
        List<String> failures = hook.failures(ra, node, b);
        assertEquals(1, failures.size(), failures.toString());
        assertTrue(failures.get(0).contains("beta-sample") && failures.get(0).contains("could not be read"),
                failures.get(0));
    }

    /** The one method the rulebook check and the load-time hook both use to run a rule alone on a sample. */
    @Test
    void runAloneRunsOnlyTheNamedRule() throws Exception {
        Rulebook b = twoRules(namedYaml("issue.hook.aaa", "alpha", ""), namedYaml("issue.hook.bbb", "beta", ""));
        Facts facts = Facts.builder(FactCatalogue.builtin()).put("crash.text.combined", "alpha and beta").build();
        Rule bbb = b.rules().stream().filter(r -> r.id().equals("issue.hook.bbb")).findFirst().orElseThrow();
        RunResult r = RuleRunner.runAlone(b, bbb, facts, new RunLimits(Duration.ofMillis(100), Duration.ofSeconds(5), 262_144),
                System::nanoTime, RegexClock.live());
        assertEquals(1, r.findings().size(), r.findings().toString());
        assertEquals("issue.hook.bbb", r.findings().get(0).ruleId());
    }

    @Test
    void malformedNamedRuleEntryFailsWithAClearMessage() throws Exception {
        // The loader rejects such a rule, so the book is built from a good copy and the hook gets the bad text.
        String bad = namedYaml("issue.hook.aaa", "alpha",
                "tests:\n  - must_not_match_rule:\n      - { sample: beta-sample }\n      - just-a-word\n");
        Rulebook b = twoRules(namedYaml("issue.hook.aaa", "alpha", NAMED_TESTS),
                namedYaml("issue.hook.bbb", "beta boom", ""));
        List<String> failures = namedFailures(b, bad);
        assertEquals(2, failures.size(), failures.toString());
        for (String f : failures) {
            assertTrue(f.contains("must_not_match_rule") && f.contains("sample") && f.contains("rule")
                    && !f.contains("does not exist"), f);
        }
    }
}
