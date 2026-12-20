package dev.mcstatus.watchtower.core.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.rulebook.RegexClock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RulebookCheckTest {

    @TempDir
    Path tmp;

    private Path folder;
    private Path fixture;
    private Path shipped;
    private ByteArrayOutputStream captured;
    private int nextPriority;

    @BeforeEach
    void setUp() throws IOException {
        nextPriority = 100;
        folder = tmp.resolve("rulebook");
        Files.createDirectories(folder.resolve("rules"));
        Files.createDirectories(folder.resolve("samples"));
        Files.writeString(folder.resolve("rulebook.yaml"),
                "id: test-book\nversion: \"1\"\nlimits: {}\nlists: {}\ntext: {}\n", StandardCharsets.UTF_8);
        Files.createDirectories(folder.resolve("lists"));
        writeLagList("- name: list.log.lag_lines\n  items:\n    - \"both contains Can't keep up\"\n");
        writeFatalList("- name: list.log.fatal_lines\n  items:\n    - 'regex ModLoadingException'\n");
        writeModList("- name: list.log.mod_list_lines\n  items:\n    - '\\(([a-z0-9_]+)\\)$'\n");
        Files.writeString(folder.resolve("lists/frames-namespace.yaml"),
                "- name: list.frames.namespaces\n  items:\n    - 'okvendor okmod'\n", StandardCharsets.UTF_8);
        shipped = folder.resolve("shipped-ids.txt");
        Files.writeString(shipped, "", StandardCharsets.UTF_8);
        fixture = tmp.resolve("fixture.txt");
        // Long enough that a regex reads more than 1,024 characters, so the clock is looked at.
        Files.writeString(fixture, "a quiet line of log text without anything special\n".repeat(120),
                StandardCharsets.UTF_8);
        captured = new ByteArrayOutputStream();
    }

    private void writeLagList(String yaml) throws IOException {
        Files.writeString(folder.resolve("lists/log-lag-lines.yaml"), yaml, StandardCharsets.UTF_8);
    }

    private void writeModList(String yaml) throws IOException {
        Files.writeString(folder.resolve("lists/log-mod-list.yaml"), yaml, StandardCharsets.UTF_8);
    }

    private void writeFatalList(String yaml) throws IOException {
        Files.writeString(folder.resolve("lists/log-fatal-lines.yaml"), yaml, StandardCharsets.UTF_8);
    }

    private void sample(String name, String report) throws IOException {
        String json = "{\"scope\":{\"minecraft\":\"1.21.1\",\"loader\":\"neoforge\"},\"facts\":{\"crash.text.report\":\""
                + report + "\"}}";
        Files.writeString(folder.resolve("samples/" + name + ".json"), json, StandardCharsets.UTF_8);
    }

    private void rule(String id, String showsOn, String regex, String replaces, String appliesTo, String summary,
                      List<String> mustMatch, List<String> mustNotMatch) throws IOException {
        String[] p = id.split("\\.");
        Path file = folder.resolve("rules/" + p[0] + "/" + p[1] + "/" + p[2] + ".yaml");
        Files.createDirectories(file.getParent());
        StringBuilder y = new StringBuilder();
        y.append("id: ").append(id).append('\n');
        if (replaces != null) {
            y.append("replaces: ").append(replaces).append('\n');
        }
        y.append("shows_on: ").append(showsOn).append('\n');
        y.append("priority: ").append(nextPriority++).append('\n');
        y.append(appliesTo != null ? appliesTo
                : "applies_to:\n  minecraft: [all versions]\n  loader: [all loaders]\n");
        y.append("when:\n  fact: crash.text.report\n  regex: '").append(regex).append("'\n");
        y.append("crashes".equals(showsOn) ? "result:\n  type: mod_runtime\n  confidence: high\n"
                : "result:\n  severity: info\n");
        y.append("text:\n  title: A title\n  summary: ").append(summary).append('\n');
        y.append("tests:\n");
        y.append("  - must_match: [").append(String.join(", ", mustMatch)).append("]\n");
        y.append("  - must_not_match: [").append(String.join(", ", mustNotMatch)).append("]\n");
        Files.writeString(file, y.toString(), StandardCharsets.UTF_8);
    }

    private void simple(String id, String showsOn, String regex, String replaces, String match, String noMatch)
            throws IOException {
        rule(id, showsOn, regex, replaces, null, "Something went wrong.", List.of(match), List.of(noMatch));
    }

    private int run() {
        return RulebookCheck.run(folder, shipped, fixture, new PrintStream(captured, true, StandardCharsets.UTF_8),
                System::nanoTime);
    }

    private String out() {
        return captured.toString(StandardCharsets.UTF_8);
    }

    @Test
    void cleanFolderPasses() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        simple("crash.test.alpha", "crashes", "alpha boom", null, "a-yes", "a-no");
        assertEquals(0, run(), out());
    }

    @Test
    void builtinRuleOnPlannedFactFails() throws IOException {
        // crash.quote is in the catalogue but no producer sets it yet, so a published rule cannot read it.
        Files.writeString(folder.resolve("samples/p-yes.json"),
                "{\"scope\":{\"minecraft\":\"1.21.1\",\"loader\":\"neoforge\"},"
                        + "\"facts\":{\"crash.quote\":\"java.lang.Boom\"}}", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("samples/p-no.json"),
                "{\"scope\":{\"minecraft\":\"1.21.1\",\"loader\":\"neoforge\"},"
                        + "\"facts\":{\"crash.quote\":\"calm\"}}", StandardCharsets.UTF_8);
        Path file = folder.resolve("rules/crash/test/planned.yaml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                id: crash.test.planned
                shows_on: crashes
                priority: 100
                applies_to:
                  minecraft: [all versions]
                  loader: [all loaders]
                when:
                  fact: crash.quote
                  regex: 'Boom'
                result:
                  type: mod_runtime
                  confidence: high
                text:
                  title: A title
                  summary: Something went wrong.
                tests:
                  - must_match: [p-yes]
                  - must_not_match: [p-no]
                """, StandardCharsets.UTF_8);
        assertEquals(1, run(), out());
        assertTrue(out().contains("crash.test.planned"), out());
        assertTrue(out().contains("crash.quote"), out());
        assertTrue(out().contains("planned"), out());
    }

    @Test
    void theOverlapCheckKeepsTheWatchtowerVersionOfASample() throws IOException {
        String scope = "{\"scope\":{\"minecraft\":\"1.21.1\",\"loader\":\"neoforge\",\"watchtower\":\"2.0.0\"},"
                + "\"facts\":{\"crash.text.report\":\"";
        Files.writeString(folder.resolve("samples/a-yes.json"), scope + "alpha boom\"}}", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("samples/a-no.json"), scope + "calm\"}}", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("samples/b-yes.json"), scope + "beta boom\"}}", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("samples/b-no.json"), scope + "fine\"}}", StandardCharsets.UTF_8);
        rule("crash.test.alpha", "crashes", "boom", null,
                "applies_to:\n  minecraft: [all versions]\n  loader: [all loaders]\n  watchtower: \"2.x\"\n",
                "Something went wrong.", List.of("a-yes"), List.of("a-no"));
        simple("crash.test.beta", "crashes", "beta boom", null, "b-yes", "b-no");
        assertEquals(1, run(), out());
        assertTrue(out().contains("crash.test.alpha") && out().contains("crash.test.beta"), out());
    }

    @Test
    void crossMustNotMatchFails() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        sample("b-yes", "beta only boom");
        sample("b-no", "alpha boom");
        simple("crash.test.alpha", "crashes", "alpha boom", null, "a-yes", "a-no");
        simple("crash.test.beta", "crashes", "beta only boom", null, "b-yes", "b-no");
        assertEquals(1, run(), out());
        assertTrue(out().contains("crash.test.alpha"), out());
        assertTrue(out().contains("crash.test.beta"), out());
    }

    @Test
    void crossMustMatchSameShowsOnFails() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        sample("b-yes", "beta boom");
        sample("b-no", "fine");
        simple("crash.test.alpha", "crashes", "boom", null, "a-yes", "a-no");
        simple("crash.test.beta", "crashes", "beta boom", null, "b-yes", "b-no");
        assertEquals(1, run(), out());
        assertTrue(out().contains("crash.test.alpha") && out().contains("crash.test.beta"), out());
        assertTrue(out().contains("list the other under 'replaces' or under 'suppress_if_raised'."), out());
        assertFalse(out().contains("or list it under"), out());
    }

    @Test
    void crossMustMatchWithReplacesIsNotAFailure() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        sample("b-yes", "beta boom");
        sample("b-no", "fine");
        simple("crash.test.alpha", "crashes", "boom", "crash.test.beta", "a-yes", "a-no");
        simple("crash.test.beta", "crashes", "beta boom", null, "b-yes", "b-no");
        assertEquals(0, run(), out());
    }

    @Test
    void crossMustMatchOtherPageWarns() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        sample("b-yes", "beta boom");
        sample("b-no", "fine");
        simple("crash.test.alpha", "crashes", "boom", null, "a-yes", "a-no");
        simple("crash.test.beta", "insights", "beta boom", null, "b-yes", "b-no");
        assertEquals(0, run(), out());
        assertTrue(out().contains("overlap: crash.test.alpha matches a sample of crash.test.beta"), out());
    }

    @Test
    void slowRegexFails() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        simple("crash.test.alpha", "crashes", "alpha boom", null, "a-yes", "a-no");
        AtomicLong now = new AtomicLong();
        // Every look at the clock is one second later, so the 100 ms limit is spent at the first check.
        int code = RulebookCheck.run(folder, shipped, fixture, new PrintStream(captured, true, StandardCharsets.UTF_8),
                () -> now.addAndGet(1_000_000_000L));
        assertEquals(1, code, out());
        assertTrue(out().contains("crash.test.alpha") && out().toLowerCase().contains("time"), out());
    }

    /**
     * A clock pair with its own work and wall suppliers. The pair seam {@code RegexClock.fromBean} is
     * package-private in the rulebook package, so it is reached by reflection here.
     */
    private static RegexClock pair(LongSupplier work, LongSupplier wall) {
        ThreadMXBean bean = (ThreadMXBean) Proxy.newProxyInstance(ThreadMXBean.class.getClassLoader(),
                new Class<?>[] {ThreadMXBean.class},
                (p, m, a) -> switch (m.getName()) {
                    case "isCurrentThreadCpuTimeSupported", "isThreadCpuTimeEnabled" -> true;
                    case "getCurrentThreadCpuTime" -> work.getAsLong();
                    default -> throw new UnsupportedOperationException(m.getName());
                });
        try {
            Method m = RegexClock.class.getDeclaredMethod("fromBean", ThreadMXBean.class, LongSupplier.class,
                    Consumer.class);
            m.setAccessible(true);
            Consumer<String> quiet = s -> {};
            return (RegexClock) m.invoke(null, bean, wall, quiet);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private int run(LongSupplier wall, RegexClock regex) {
        return RulebookCheck.run(folder, shipped, fixture, new PrintStream(captured, true, StandardCharsets.UTF_8),
                wall, regex, true);
    }

    @Test
    void slowOnlyWhenAllThreeTimeOut() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        // One rule, so the cross check runs no search and every work-clock read after the probe is a timing try.
        simple("crash.test.alpha", "crashes", "alpha boom", null, "a-yes", "a-no");
        AtomicLong reads = new AtomicLong();
        // Reads 1 to 5 are one second apart: the probe, then two tries that each time out at their first check.
        // After that the work clock stands still, so the third try finishes.
        RegexClock slowTwice = pair(() -> Math.min(reads.incrementAndGet(), 5L) * 1_000_000_000L, () -> 0L);
        assertEquals(0, run(() -> 0L, slowTwice), out());
        assertFalse(out().contains("time limit"), out());

        captured.reset();
        AtomicLong now = new AtomicLong();
        RegexClock slowAlways = pair(() -> now.addAndGet(1_000_000_000L), () -> 0L);
        assertEquals(1, run(() -> 0L, slowAlways), out());
        assertTrue(out().contains("ran past the 100 ms time limit on the largest fixture"), out());
    }

    @Test
    void stalledCrossCheckIsNotAMismatch() throws IOException {
        longSample("a-yes", "alpha boom");
        longSample("a-no", "calm");
        longSample("b-yes", "beta only boom");
        longSample("b-no", "fine");
        simple("crash.test.alpha", "crashes", "alpha boom", null, "a-yes", "a-no");
        simple("crash.test.beta", "crashes", "beta only boom", null, "b-yes", "b-no");
        // Every wall read is two seconds later and the work clock stands still: each search passes the 1 s wall
        // ceiling at its first check (STALLED) without spending any work time.
        AtomicLong wallNow = new AtomicLong();
        LongSupplier wall = () -> wallNow.addAndGet(2_000_000_000L);
        int code = run(wall, pair(() -> 5_000L, wall));
        assertEquals(0, code, out());
        assertFalse(out().contains("FAIL:"), out());
        assertTrue(out().contains("could not be checked"), out());
        assertTrue(out().contains("the machine was too busy"), out());
        assertTrue(out().contains("Rule crash.test.alpha could not be checked against the sample 'b-yes' of rule "
                + "crash.test.beta: the machine was too busy."), out());
        assertTrue(out().contains("could not time alpha boom: the machine was too busy"), out());
    }

    private void longSample(String name, String tail) throws IOException {
        sample(name, "x".repeat(2000) + " " + tail);
    }

    @Test
    void aCrossCheckThatKeepsTimingOutFailsAndNamesBothRules() throws IOException {
        longSample("a-yes", "alpha boom");
        longSample("a-no", "calm");
        longSample("b-yes", "beta only boom");
        longSample("b-no", "fine");
        simple("crash.test.alpha", "crashes", "alpha boom", null, "a-yes", "a-no");
        simple("crash.test.beta", "crashes", "beta only boom", null, "b-yes", "b-no");
        AtomicLong now = new AtomicLong();
        int code = RulebookCheck.run(folder, shipped, fixture, new PrintStream(captured, true, StandardCharsets.UTF_8),
                () -> now.addAndGet(1_000_000_000L));
        assertEquals(1, code, out());
        assertTrue(out().contains("could not be checked against the sample"), out());
        assertTrue(out().contains("crash.test.alpha") && out().contains("crash.test.beta"), out());
    }

    @Test
    void aCrossCheckThatTimesOutOnceIsTriedAgain() throws IOException {
        longSample("a-yes", "alpha boom");
        longSample("a-no", "calm");
        longSample("b-yes", "beta only boom");
        longSample("b-no", "fine");
        simple("crash.test.alpha", "crashes", "alpha boom", null, "a-yes", "a-no");
        simple("crash.test.beta", "crashes", "beta only boom", null, "b-yes", "b-no");
        AtomicLong reads = new AtomicLong();
        // The first few looks at the clock run one second apart, so the first try is out of time. After that
        // the clock stands still, so the second try is not.
        int code = RulebookCheck.run(folder, shipped, fixture, new PrintStream(captured, true, StandardCharsets.UTF_8),
                () -> Math.min(reads.incrementAndGet(), 4L) * 1_000_000_000L);
        assertEquals(0, code, out());
    }

    @Test
    void missingPlaceholderFails() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        // The rule only reads crash.text.report; its words use a fact it never reads.
        rule("crash.test.alpha", "crashes", "alpha boom", null, null, "Free memory is {mc.tps.overworld.mspt}.",
                List.of("a-yes"), List.of("a-no"));
        assertEquals(1, run(), out());
        assertTrue(out().contains("crash.test.alpha") && out().contains("mc.tps.overworld.mspt"), out());
    }

    @Test
    void removedShippedIdFails() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        simple("crash.test.alpha", "crashes", "alpha boom", null, "a-yes", "a-no");
        Files.writeString(shipped, "crash.test.alpha\ncrash.test.gone\n", StandardCharsets.UTF_8);
        assertEquals(1, run(), out());
        assertTrue(out().contains("crash.test.gone"), out());
    }

    @Test
    void emptyAppliesToFails() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        rule("crash.test.alpha", "crashes", "alpha boom", null, "applies_to:\n  minecraft: []\n  loader: []\n",
                "Something went wrong.", List.of("a-yes"), List.of("a-no"));
        assertEquals(1, run(), out());
        assertTrue(out().contains("applies_to"), out());
    }

    @Test
    void legacyIdReported() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        simple("crash.test.alpha", "crashes", "alpha boom", null, "a-yes", "a-no");
        Files.writeString(folder.resolve("rules/old-pack.yaml"),
                "schema_version: 1\npack: { id: old, name: Old, priority: 10 }\nrules:\n  - id: some-old-rule\n"
                        + "    priority: 10\n    when:\n      all:\n        - { source: crash_report, regex: \"x\" }\n"
                        + "    emit:\n      failure_kind: mod_runtime\n      confidence: high\n",
                StandardCharsets.UTF_8);
        assertEquals(0, run(), out());
        assertTrue(out().contains("legacy id: some-old-rule"), out());
    }

    @Test
    void publicOverloadUsesStdout() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        simple("crash.test.alpha", "crashes", "alpha boom", null, "a-yes", "a-no");
        PrintStream old = System.out;
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            assertEquals(0, RulebookCheck.run(folder, shipped, fixture));
        } finally {
            System.setOut(old);
        }
        assertFalse(out().isEmpty());
    }

    private void entityRule(String id) throws IOException {
        String[] p = id.split("\\.");
        Path file = folder.resolve("rules/" + p[0] + "/" + p[1] + "/" + p[2] + ".yaml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "id: " + id + "\nshows_on: issues\npriority: 100\n"
                + "applies_to:\n  minecraft: [all versions]\n  loader: [all loaders]\n"
                + "when:\n  fact: world.item_share\n  above: 0.5\n"
                + "result:\n  severity: info\ntext:\n  title: A title\n  summary: Something went wrong.\n",
                StandardCharsets.UTF_8);
    }

    private void entityList(String body) throws IOException {
        Files.writeString(folder.resolve("entity-rules.txt"), body, StandardCharsets.UTF_8);
    }

    @Test
    void entityRuleMissingFromTheListFails() throws IOException {
        entityRule("issue.world.item-storm");
        entityList("# rules that read entity facts\n");
        assertEquals(1, run());
        assertTrue(out().contains("entity-rules.txt"), out());
        assertTrue(out().contains("issue.world.item-storm"), out());
    }

    @Test
    void entityRuleOnTheListPasses() throws IOException {
        entityRule("issue.world.item-storm");
        entityList("# rules that read entity facts\nissue.world.item-storm\n");
        assertEquals(0, run(), out());
    }

    @Test
    void listedRuleThatReadsNoEntityFactFails() throws IOException {
        simple("crash.demo.one", "crashes", "boom", null, "boom now", "quiet");
        entityList("crash.demo.one\n");
        assertEquals(1, run());
        assertTrue(out().contains("entity-rules.txt: crash.demo.one is on the list"), out());
    }

    @Test
    void noListFileSkipsTheEntityCheck() throws IOException {
        entityRule("issue.world.item-storm");
        assertEquals(0, run(), out());
    }

    @Test
    void aDeletedLagListFails() throws IOException {
        Files.delete(folder.resolve("lists/log-lag-lines.yaml"));
        assertEquals(1, run(), out());
        assertTrue(out().contains("list.log.lag_lines"), out());
    }

    @Test
    void aBadLagItemFails() throws IOException {
        writeLagList("- name: list.log.lag_lines\n  items:\n    - \"both contains Can't keep up\"\n"
                + "    - \"all contains nope\"\n    - \"scan fuzzy nope\"\n    - 'scan regex a(b'\n");
        assertEquals(1, run(), out());
        assertTrue(out().contains("not 'both' or 'scan'"), out());
        assertTrue(out().contains("not 'contains' or 'regex'"), out());
        assertTrue(out().contains("Unclosed group"), out());
    }

    @Test
    void aScanOnlyLagListFails() throws IOException {
        writeLagList("- name: list.log.lag_lines\n  items:\n    - 'scan contains only the scanner'\n");
        assertEquals(1, run(), out());
        assertTrue(out().contains("no 'both' item"), out());
    }

    @Test
    void anEmptyLagListFails() throws IOException {
        writeLagList("- name: list.log.lag_lines\n  items: []\n");
        assertEquals(1, run(), out());
        assertTrue(out().contains("list.log.lag_lines"), out());
    }

    @Test
    void aPackFolderNeedsNoLagList() throws IOException {
        // T16: only the built-in book must carry list.log.lag_lines. An official or local pack folder need not.
        Files.delete(folder.resolve("lists/log-lag-lines.yaml"));
        assertEquals(0, RulebookCheck.run(folder, shipped, fixture, new PrintStream(captured, true, StandardCharsets.UTF_8), System::nanoTime, false),
                out());
    }

    @Test
    void aDeletedFatalListFails() throws IOException {
        Files.delete(folder.resolve("lists/log-fatal-lines.yaml"));
        assertEquals(1, run(), out());
        assertTrue(out().contains("list.log.fatal_lines"), out());
    }

    @Test
    void aBadFatalItemFails() throws IOException {
        writeFatalList("- name: list.log.fatal_lines\n  items:\n    - 'regex ModLoadingException'\n"
                + "    - 'contains nope'\n    - 'regex a(b'\n    - 'regex " + "a".repeat(201) + "'\n");
        assertEquals(1, run(), out());
        assertTrue(out().contains("not 'regex'"), out());
        assertTrue(out().contains("Unclosed group"), out());
        assertTrue(out().contains("200"), out());
    }

    @Test
    void aPackFolderNeedsNoFatalList() throws IOException {
        Files.delete(folder.resolve("lists/log-fatal-lines.yaml"));
        assertEquals(0, RulebookCheck.run(folder, shipped, fixture, new PrintStream(captured, true, StandardCharsets.UTF_8), System::nanoTime, false),
                out());
    }

    @Test
    void aLongBothRegexFails() throws IOException {
        writeLagList("- name: list.log.lag_lines\n  items:\n    - \"both contains Can't keep up\"\n"
                + "    - 'both regex " + "a".repeat(201) + "'\n");
        assertEquals(1, run(), out());
        assertTrue(out().contains("200"), out());
    }

    @Test
    void modErrorsBadItemFails() throws IOException {
        Files.writeString(folder.resolve("lists/log-mod-errors.yaml"),
                "- name: list.log.mod_errors\n  items:\n    - 'kubejs_script regex KubeJS'\n"
                        + "    - 'no_such_category contains nope'\n    - 'logger_error fuzzy nope'\n"
                        + "    - 'logger_error regex a(b'\n    - 'logger_error regex " + "a".repeat(201) + "'\n",
                StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("lists/log-vanilla-loggers.yaml"),
                "- name: list.log.vanilla_loggers\n  items:\n    - 'prefix net.minecraft'\n    - 'suffix nope'\n",
                StandardCharsets.UTF_8);
        assertEquals(1, run(), out());
        assertTrue(out().contains("no_such_category"), out());
        assertTrue(out().contains("not 'contains', 'regex'"), out());
        assertTrue(out().contains("Unclosed group"), out());
        assertTrue(out().contains("200"), out());
        assertTrue(out().contains("suffix"), out());
    }

    // LL3 Task 12: the silent-fail, tech-mod and client-class lists, and the mod= item of the fatal list.

    @Test
    void silentFailsBadItemFails() throws IOException {
        Files.writeString(folder.resolve("lists/log-silent-fails.yaml"),
                "- name: list.log.silent_fails\n  items:\n"
                        + "    - 'kubejs warning 0 KubeJS'\n    - 'kubejs loud 0 0 KubeJS'\n"
                        + "    - 'kubejs warning 2 0 KubeJS(x)'\n    - 'kubejs warning x 0 KubeJS'\n"
                        + "    - 'kubejs warning 0 0 a(b'\n    - 'kubejs warning 0 0 " + "a".repeat(201) + "'\n",
                StandardCharsets.UTF_8);
        assertEquals(1, run(), out());
        assertTrue(out().contains("<kind> <severity> <pathGroup> <lineGroup> <regex>"), out());
        assertTrue(out().contains("'loud'"), out());
        assertTrue(out().contains("group 2"), out());
        assertTrue(out().contains("'x'"), out());
        assertTrue(out().contains("Unclosed group"), out());
        assertTrue(out().contains("200"), out());
    }


    @Test
    void silentFailKindNeedsItsScriptRule() throws IOException {
        Files.writeString(folder.resolve("lists/log-silent-fails.yaml"),
                "- name: list.log.silent_fails\n  items:\n    - 'no_such_kind warning 0 0 NoSuchKind'\n",
                StandardCharsets.UTF_8);
        assertEquals(1, run(), out());
        assertTrue(out().contains("issue.script.no-such-kind"), out());
    }

    @Test
    void techModErrorsBadItemFails() throws IOException {
        Files.writeString(folder.resolve("lists/log-tech-mods.yaml"),
                "- name: list.log.tech_mod_errors\n  items:\n    - 'kubejs_script \\[KubeJS error,exception'\n"
                        + "    - 'kubejs_script \\[KubeJS'\n    - 'no_such_category \\[KubeJS error'\n"
                        + "    - 'ae2_grid a(b error'\n    - 'ae2_grid appeng Error'\n"
                        + "    - 'ae2_grid " + "a".repeat(201) + " error'\n",
                StandardCharsets.UTF_8);
        assertEquals(1, run(), out());
        assertTrue(out().contains("<category> <regex> <keyword,keyword>"), out());
        assertTrue(out().contains("no_such_category"), out());
        assertTrue(out().contains("Unclosed group"), out());
        assertTrue(out().contains("lower case"), out());
        assertTrue(out().contains("200"), out());
    }

    @Test
    void clientClassLinesBadItemFails() throws IOException {
        Files.writeString(folder.resolve("lists/crash-client-class.yaml"),
                "- name: list.crash.client_class_lines\n  items:\n"
                        + "    - 'regex-exact ^([a-z][a-z0-9_-]*): .*net[/.]minecraft[/.]client'\n"
                        + "    - 'regex-exact ^[a-z]+: .*client'\n    - 'regex ^([a-z]+): client'\n"
                        + "    - 'regex-exact a(b'\n",
                StandardCharsets.UTF_8);
        assertEquals(1, run(), out());
        assertTrue(out().contains("list.crash.client_class_lines"), out());
        assertTrue(out().contains("group 1"), out());
        assertTrue(out().contains("not 'regex-exact'"), out());
        assertTrue(out().contains("Unclosed group"), out());
    }

    @Test
    void namespaceListMissingFromBuiltinFails() throws IOException {
        Files.delete(folder.resolve("lists/frames-namespace.yaml"));
        assertEquals(1, run(), out());
        assertTrue(out().contains("list.frames.namespaces"), out());
    }

    @Test
    void namespaceItemWithNoIdFails() throws IOException {
        Files.writeString(folder.resolve("lists/frames-namespace.yaml"),
                "- name: list.frames.namespaces\n  items:\n    - 'examplevendor'\n    - 'okvendor okmod'\n",
                StandardCharsets.UTF_8);
        assertEquals(1, run(), out());
        assertTrue(out().contains("list.frames.namespaces"), out());
    }

    @Test
    void namespaceStopItemMustBeOneWord() throws IOException {
        Files.writeString(folder.resolve("lists/frames-namespace.yaml"),
                "- name: list.frames.namespaces\n  items:\n    - 'okvendor okmod'\n"
                        + "- name: list.frames.namespace_stops\n  items:\n    - 'compat'\n    - 'two words'\n",
                StandardCharsets.UTF_8);
        assertEquals(1, run(), out());
        assertTrue(out().contains("list.frames.namespace_stops"), out());
    }

    @Test
    void fatalModItemNeedsAGroup() throws IOException {
        writeFatalList("- name: list.log.fatal_lines\n  items:\n    - 'regex ModLoadingException'\n"
                + "    - 'mod=\\bfrom mod ([a-z0-9_.-]+)'\n    - 'mod=\\bfrom mod [a-z0-9_.-]+'\n"
                + "    - 'mod=a(b'\n");
        assertEquals(1, run(), out());
        assertTrue(out().contains("group"), out());
        assertTrue(out().contains("Unclosed group"), out());
    }

    @Test
    void namedRuleNearMissFailsWhenTheRuleMatches() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        sample("b-yes", "beta only boom");
        sample("b-no", "calm");
        simple("crash.test.alpha", "crashes", "alpha boom", null, "a-yes", "a-no");
        simple("crash.test.beta", "crashes", "beta only boom", null, "b-yes", "b-no");
        Path file = folder.resolve("rules/crash/test/alpha.yaml");
        Files.writeString(file, Files.readString(file, StandardCharsets.UTF_8)
                + "  - must_not_match_rule:\n      - { sample: b-yes, rule: crash.test.beta }\n", StandardCharsets.UTF_8);
        assertEquals(1, run(), out());
        assertTrue(out().contains("crash.test.beta") && out().contains("b-yes"), out());
    }

    @Test
    void namedRuleNearMissPassesAndUnknownIdFails() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        sample("b-yes", "beta only boom");
        sample("b-no", "calm");
        simple("crash.test.alpha", "crashes", "alpha boom", null, "a-yes", "a-no");
        simple("crash.test.beta", "crashes", "beta only boom", null, "b-yes", "b-no");
        Path file = folder.resolve("rules/crash/test/alpha.yaml");
        String base = Files.readString(file, StandardCharsets.UTF_8);
        Files.writeString(file, base + "  - must_not_match_rule:\n      - { sample: a-no, rule: crash.test.beta }\n",
                StandardCharsets.UTF_8);
        assertEquals(0, run(), out());
        Files.writeString(file, base + "  - must_not_match_rule:\n      - { sample: a-no, rule: crash.test.nope }\n",
                StandardCharsets.UTF_8);
        captured.reset();
        assertEquals(1, run(), out());
        assertTrue(out().contains("crash.test.nope"), out());
    }

    // MN1 B2 item 1: a missing mod list is a failure for the built-in book only.

    @Test
    void modListMissingFromBuiltinFails() throws IOException {
        Files.delete(folder.resolve("lists/log-mod-list.yaml"));
        assertEquals(1, run(), out());
        assertTrue(out().contains("list.log.mod_list_lines"), out());
    }

    @Test
    void aPackFolderNeedsNoModList() throws IOException {
        Files.delete(folder.resolve("lists/log-mod-list.yaml"));
        assertEquals(0, runPack(), out());
    }

    @Test
    void aBadModListItemFailsInBothBooks() throws IOException {
        writeModList("- name: list.log.mod_list_lines\n  items:\n    - 'no group here'\n");
        assertEquals(1, run(), out());
        assertTrue(out().contains("list.log.mod_list_lines"), out());
        captured.reset();
        assertEquals(1, runPack(), out());
        assertTrue(out().contains("list.log.mod_list_lines"), out());
    }

    private int runPack() {
        return RulebookCheck.run(folder, shipped, fixture, new PrintStream(captured, true, StandardCharsets.UTF_8),
                System::nanoTime, false);
    }

    // MN1 B2 item 2: suppress_if_raised names real rules, and two rules never hold each other back.

    private void twoIssueRules() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        sample("b-yes", "beta only boom");
        sample("b-no", "fine");
        simple("issue.test.alpha", "issues", "alpha boom", null, "a-yes", "a-no");
        simple("issue.test.beta", "issues", "beta only boom", null, "b-yes", "b-no");
    }

    private void suppress(String id, String targets) throws IOException {
        String[] p = id.split("\\.");
        Path file = folder.resolve("rules/" + p[0] + "/" + p[1] + "/" + p[2] + ".yaml");
        Files.writeString(file, Files.readString(file, StandardCharsets.UTF_8)
                + "suppress_if_raised: [" + targets + "]\n", StandardCharsets.UTF_8);
    }

    @Test
    void suppressOneWayPasses() throws IOException {
        twoIssueRules();
        suppress("issue.test.alpha", "issue.test.beta");
        assertEquals(0, run(), out());
    }

    @Test
    void suppressUnknownIdFailsInTheBuiltinBook() throws IOException {
        twoIssueRules();
        suppress("issue.test.alpha", "issue.test.nope");
        assertEquals(1, run(), out());
        assertTrue(out().contains("issue.test.alpha") && out().contains("issue.test.nope")
                && out().contains("suppress_if_raised"), out());
    }

    @Test
    void aPackFolderMayNameABuiltinRuleToSuppress() throws IOException {
        twoIssueRules();
        String shippedId = dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook().rules().get(0).id();
        suppress("issue.test.alpha", shippedId);
        assertEquals(0, runPack(), out());
        // The same id is unknown to the built-in book run, which only knows its own folder.
        captured.reset();
        assertEquals(1, run(), out());
        assertTrue(out().contains(shippedId), out());
    }

    @Test
    void aPackFolderUnknownSuppressIdFails() throws IOException {
        twoIssueRules();
        suppress("issue.test.alpha", "issue.test.nope");
        assertEquals(1, runPack(), out());
        assertTrue(out().contains("issue.test.alpha") && out().contains("issue.test.nope")
                && out().contains("suppress_if_raised"), out());
    }

    @Test
    void suppressTwoCycleFails() throws IOException {
        twoIssueRules();
        suppress("issue.test.alpha", "issue.test.beta");
        suppress("issue.test.beta", "issue.test.alpha");
        assertEquals(1, run(), out());
        assertTrue(out().contains("issue.test.alpha") && out().contains("issue.test.beta")
                && out().contains("suppress_if_raised") && out().contains("each other"), out());
        captured.reset();
        assertEquals(1, runPack(), out());
    }

    @Test
    void suppressThreeCycleFails() throws IOException {
        twoIssueRules();
        sample("c-yes", "gamma only boom");
        sample("c-no", "ok");
        simple("issue.test.gamma", "issues", "gamma only boom", null, "c-yes", "c-no");
        suppress("issue.test.alpha", "issue.test.beta");
        suppress("issue.test.beta", "issue.test.gamma");
        suppress("issue.test.gamma", "issue.test.alpha");
        assertEquals(1, run(), out());
        assertTrue(out().contains("suppress_if_raised") && out().contains("cycle"), out());
        assertTrue(out().contains("issue.test.alpha") && out().contains("issue.test.beta")
                && out().contains("issue.test.gamma"), out());
    }

    // MN1 B2 item 4: must_not_match_rule entries that cannot be used are reported, never dropped.

    private void namedRuleEntry(String entry) throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        sample("b-yes", "beta only boom");
        sample("b-no", "calm");
        simple("crash.test.alpha", "crashes", "alpha boom", null, "a-yes", "a-no");
        simple("crash.test.beta", "crashes", "beta only boom", null, "b-yes", "b-no");
        Path file = folder.resolve("rules/crash/test/alpha.yaml");
        Files.writeString(file, Files.readString(file, StandardCharsets.UTF_8)
                + "  - must_not_match_rule:\n      - " + entry + "\n", StandardCharsets.UTF_8);
    }

    @Test
    void namedRuleSampleThatCannotBeReadFails() throws IOException {
        namedRuleEntry("{ sample: broken, rule: crash.test.beta }");
        Files.writeString(folder.resolve("samples/broken.json"), "not json at all", StandardCharsets.UTF_8);
        assertEquals(1, run(), out());
        // The load-time hook also says "could not be read", so only the cross check wording pins its branch.
        assertTrue(out().contains("'broken' in must_not_match_rule, but that sample could not be read"), out());
    }

    @Test
    void namedRuleSampleThatIsMissingFails() throws IOException {
        namedRuleEntry("{ sample: nowhere, rule: crash.test.beta }");
        assertEquals(1, run(), out());
        assertTrue(out().contains("nowhere") && out().contains("could not be read"), out());
    }

    /** A failure while building the one-rule book must throw, not read as "the rule does not match". */
    @Test
    void aFailureBuildingTheOneRuleBookThrows() {
        dev.mcstatus.watchtower.core.rulebook.Rulebook book = dev.mcstatus.watchtower.core.rulebook.RulebookService
                .builtinBook();
        dev.mcstatus.watchtower.core.rulebook.Facts facts = dev.mcstatus.watchtower.core.rulebook.Facts
                .builder(dev.mcstatus.watchtower.core.rulebook.FactCatalogue.builtin()).build();
        org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class,
                () -> RulebookCheck.matchOnce(book, null, facts, System::nanoTime, RegexClock.live()));
    }

    /** Old-format files skip the loader but still go through scanYaml, so namedRuleTests is tested on raw maps. */
    @Test
    void namedRuleTestsReportsEveryMalformedPair() {
        java.util.Map<String, Object> rule = java.util.Map.of("tests", List.of(
                java.util.Map.of("must_not_match_rule", List.of(
                        java.util.Map.of("sample", "a", "rule", "crash.x.y"),
                        java.util.Map.of("sample", "x"),
                        "just-a-word")),
                java.util.Map.of("must_not_match_rule", "not-a-list")));
        List<String> bad = new java.util.ArrayList<>();
        List<String[]> pairs = RulebookCheck.namedRuleTests(rule, bad);
        assertEquals(1, pairs.size());
        assertEquals("a", pairs.get(0)[0]);
        assertEquals("crash.x.y", pairs.get(0)[1]);
        assertEquals(List.of("{sample=x}", "just-a-word", "not-a-list"), bad);
    }

    @Test
    void malformedNamedRuleEntryFails() throws IOException {
        namedRuleEntry("{ sample: a-no }");
        assertEquals(1, run(), out());
        // The loader schema stops a malformed pair before the cross check runs, so it is the reporter.
        assertTrue(out().contains("alpha.yaml") && out().contains("Each entry needs a rule."), out());
        captured.reset();
        namedRuleEntry("just-a-word");
        assertEquals(1, run(), out());
        assertTrue(out().contains("alpha.yaml") && out().contains("FAIL"), out());
    }

    private void crashRule(String id, int priority, String family, String appliesTo, String regex,
                           String matchSample, String noMatchSample) throws IOException {
        String[] p = id.split("\\.");
        Path file = folder.resolve("rules/" + p[0] + "/" + p[1] + "/" + p[2] + ".yaml");
        Files.createDirectories(file.getParent());
        StringBuilder y = new StringBuilder();
        y.append("id: ").append(id).append('\n');
        y.append("shows_on: crashes\n");
        y.append("priority: ").append(priority).append('\n');
        y.append(appliesTo != null ? appliesTo
                : "applies_to:\n  minecraft: [all versions]\n  loader: [all loaders]\n");
        y.append("when:\n  fact: crash.text.report\n  regex: '").append(regex).append("'\n");
        y.append("result:\n  type: mod_runtime\n  confidence: high\n");
        if (family != null) {
            y.append("meta:\n  family: ").append(family).append('\n');
        }
        y.append("text:\n  title: A title\n  summary: Something went wrong.\n");
        y.append("tests:\n");
        y.append("  - must_match: [").append(matchSample).append("]\n");
        y.append("  - must_not_match: [").append(noMatchSample).append("]\n");
        Files.writeString(file, y.toString(), StandardCharsets.UTF_8);
    }

    private static int nextMonotonicPriority(int floor, java.util.Collection<Integer> existing) {
        int p = floor;
        while (existing.contains(p)) {
            p++;
        }
        return p;
    }

    @Test
    void modFamilyCrashRuleCannotClaimHostReservedBand() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        int reservedPriority = nextMonotonicPriority(970, java.util.List.of(965, 968, 969));
        crashRule("crash.test.mod-high", reservedPriority, "mod", null, "alpha boom", "a-yes", "a-no");
        assertEquals(1, run(), out());
        assertTrue(out().contains("crash.test.mod-high") && out().contains("965"), out());

        captured.reset();
        Files.delete(folder.resolve("rules/crash/test/mod-high.yaml"));
        crashRule("crash.test.mod-ok", 964, "mod", null, "alpha boom", "a-yes", "a-no");
        assertEquals(0, run(), out());
    }

    private void sampleScoped(String name, String mc, String loader, String report) throws IOException {
        String json = "{\"scope\":{\"minecraft\":\"" + mc + "\",\"loader\":\"" + loader
                + "\"},\"facts\":{\"crash.text.report\":\"" + report + "\"}}";
        Files.writeString(folder.resolve("samples/" + name + ".json"), json, StandardCharsets.UTF_8);
    }

    @Test
    void overlappingCrashPriorityTieFailsWhileDisjointLoadersPass() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        sample("b-yes", "beta only boom");
        sample("b-no", "fine");
        sampleScoped("b-yes-fabric", "1.21.1", "fabric", "beta only boom");
        sampleScoped("b-no-fabric", "1.21.1", "fabric", "fine");

        String neoforge = "applies_to:\n  minecraft: [all versions]\n  loader: [neoforge]\n";
        String fabric = "applies_to:\n  minecraft: [all versions]\n  loader: [fabric]\n";

        crashRule("crash.test.alpha", 972, "host", neoforge, "alpha boom", "a-yes", "a-no");
        crashRule("crash.test.beta", 972, "host", neoforge, "beta only boom", "b-yes", "b-no");
        assertEquals(1, run(), out());
        assertTrue(out().contains("972") && out().contains("crash.test.alpha") && out().contains("crash.test.beta"),
                out());

        captured.reset();
        crashRule("crash.test.beta", 972, "host", fabric, "beta only boom", "b-yes-fabric", "b-no-fabric");
        assertEquals(0, run(), out());
    }

    @Test
    void allLoadersAndPrefixVersionOverlapDetectPriorityTie() throws IOException {
        sample("a-yes", "alpha boom");
        sample("a-no", "calm");
        sample("b-yes", "beta only boom");
        sample("b-no", "fine");
        sampleScoped("b-yes-120", "1.20.1", "neoforge", "beta only boom");
        sampleScoped("b-no-120", "1.20.1", "neoforge", "fine");

        String mc121xAllLoaders = "applies_to:\n  minecraft: [\"1.21.x\"]\n  loader: [all loaders]\n";
        String mc1211Neoforge = "applies_to:\n  minecraft: [\"1.21.1\"]\n  loader: [neoforge]\n";
        String mc1201Neoforge = "applies_to:\n  minecraft: [\"1.20.1\"]\n  loader: [neoforge]\n";

        crashRule("crash.test.alpha", 972, "host", mc121xAllLoaders, "alpha boom", "a-yes", "a-no");
        crashRule("crash.test.beta", 972, "host", mc1201Neoforge, "beta only boom", "b-yes-120", "b-no-120");
        assertEquals(0, run(), out());

        captured.reset();
        crashRule("crash.test.beta", 972, "host", mc1211Neoforge, "beta only boom", "b-yes", "b-no");
        assertEquals(1, run(), out());
        assertTrue(out().contains("972") && out().contains("crash.test.alpha") && out().contains("crash.test.beta"),
                out());
    }
}
