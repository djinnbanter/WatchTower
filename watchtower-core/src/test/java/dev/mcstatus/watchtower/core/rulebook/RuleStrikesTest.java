package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcstatus.watchtower.core.findings.RunBudget;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pause, trial and back-off. Every test uses one clock base (ruling D2): the times passed to
 * {@link RuleStrikes} are the same wall nanos the runner would read.
 */
class RuleStrikesTest {

    @TempDir
    Path root;

    private static final long T0 = 5_000_000_000_000L;
    private static final RunLimits LIMITS = new RunLimits(Duration.ofMillis(100), Duration.ofSeconds(5), 262_144);

    private static long minutes(long m) {
        return TimeUnit.MINUTES.toNanos(m);
    }

    private Rulebook book(String name, String when) throws IOException {
        String y = "id: issue.strikes." + name + "\n"
                + "shows_on: issues\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 50\n"
                + "when: " + when + "\n"
                + "result: { severity: warning }\n"
                + "text: { title: T, summary: S }\n";
        Path p = root.resolve(name).resolve("rules").resolve("issue/strikes/" + name + ".yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, y, StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root.resolve(name), Source.OFFICIAL, RulebookLoader.TestHook.NONE);
        assertEquals(List.of(), r.diagnostics());
        return new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(), r.book().factsRead());
    }

    private Rule rule(String name) throws IOException {
        return book(name, "{ fact: mc.tps.overworld.mspt, above: 50 }").rules().get(0);
    }

    private static Facts facts(Object... kv) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        for (int i = 0; i < kv.length; i += 2) {
            b.put((String) kv[i], kv[i + 1]);
        }
        return b.scope(new ServerScope("1.21.1", "neoforge")).build();
    }

    private static long pause(Rule r, long t) {
        RuleStrikes.hit(r, t);
        RuleStrikes.hit(r, t);
        return RuleStrikes.hit(r, t).pausedMinutes();
    }

    // ------------------------------------------------------------------ strikes and pauses

    @Test
    void pauseThenTrialThenBack() throws Exception {
        Rule r = rule("trial");
        assertEquals(0, RuleStrikes.hit(r, T0).pausedMinutes());
        assertEquals(0, RuleStrikes.hit(r, T0).pausedMinutes());
        RuleStrikes.Hit third = RuleStrikes.hit(r, T0);
        assertEquals(3, third.count());
        assertEquals(60, third.pausedMinutes(), "three time-outs in a row pause the rule for an hour");
        assertTrue(RuleStrikes.paused(r, T0 + minutes(59)), "still paused at 59 minutes");
        assertFalse(RuleStrikes.paused(r, T0 + minutes(60)), "runs again at 60 minutes");
        assertTrue(RuleStrikes.clean(r, () -> T0 + minutes(60)), "a clean trial brings the rule back");
        assertEquals(0, r.timeouts().get());
        assertFalse(RuleStrikes.paused(r, T0 + minutes(60)));
        assertEquals(60, pause(r, T0 + minutes(61)), "back to normal: the next pause is one hour again");
    }

    @Test
    void failedTrialDoublesUpToADay() throws Exception {
        Rule r = rule("double");
        long t = T0;
        List<Long> lengths = new ArrayList<>();
        long m = pause(r, t);
        lengths.add(m);
        for (int i = 0; i < 6; i++) {
            t += minutes(m);
            assertFalse(RuleStrikes.paused(r, t), "the pause has ended, trial " + i);
            RuleStrikes.Hit trial = RuleStrikes.hit(r, t);
            assertEquals(3, trial.count(), "a failed trial reads time-out 3 of 3");
            m = trial.pausedMinutes();
            lengths.add(m);
            assertTrue(RuleStrikes.paused(r, t + minutes(m) - 1));
        }
        assertEquals(List.of(60L, 120L, 240L, 480L, 960L, 1440L, 1440L), lengths);
    }

    @Test
    void cleanRunClearsStrikes() throws Exception {
        Rule r = rule("clean");
        RuleStrikes.hit(r, T0);
        RuleStrikes.hit(r, T0);
        RuleStrikes.clean(r, () -> T0);
        RuleStrikes.Hit a = RuleStrikes.hit(r, T0);
        RuleStrikes.Hit b = RuleStrikes.hit(r, T0);
        assertEquals(1, a.count());
        assertEquals(2, b.count());
        assertEquals(0, b.pausedMinutes());
        assertFalse(RuleStrikes.paused(r, T0));
    }

    @Test
    void reloadClearsPause() throws Exception {
        Rule r = rule("reload");
        pause(r, T0);
        assertTrue(RuleStrikes.paused(r, T0 + 1));
        Rule fresh = r.withFreshTimeouts();
        assertFalse(RuleStrikes.paused(fresh, T0 + 1));
        assertEquals(0, fresh.timeouts().get());
        assertEquals(0, RuleStrikes.pausedMinutesLeft(fresh, T0 + 1));
    }

    @Test
    void stallOnTrialIsNotCounted() throws Exception {
        Rule r = rule("stall");
        pause(r, T0);
        long end = T0 + minutes(60);
        // A stall or an error on the trial calls neither strike nor clean.
        assertFalse(RuleStrikes.paused(r, end));
        assertFalse(RuleStrikes.paused(r, end + minutes(5)), "still runnable at the next check");
        assertEquals(120, RuleStrikes.hit(r, end + minutes(10)).pausedMinutes(), "the level did not move");
    }

    @Test
    void minutesLeftRoundsUp() throws Exception {
        Rule r = rule("round");
        pause(r, T0);
        long end = T0 + minutes(60);
        assertEquals(60, RuleStrikes.pausedMinutesLeft(r, T0));
        assertEquals(2, RuleStrikes.pausedMinutesLeft(r, end - TimeUnit.SECONDS.toNanos(61)));
        assertEquals(1, RuleStrikes.pausedMinutesLeft(r, end - TimeUnit.SECONDS.toNanos(60)));
        assertEquals(1, RuleStrikes.pausedMinutesLeft(r, end - 1));
        assertEquals(0, RuleStrikes.pausedMinutesLeft(r, end));
        assertEquals(0, RuleStrikes.pausedMinutesLeft(rule("never"), T0));
    }

    @Test
    void negativeClockValuesWork() throws Exception {
        // System.nanoTime may be negative: no time value is used as a "not paused" marker.
        Rule r = rule("negative");
        long t = -minutes(30);
        assertEquals(60, pause(r, t));
        assertTrue(RuleStrikes.paused(r, 0));
        assertEquals(30, RuleStrikes.pausedMinutesLeft(r, 0));
        assertFalse(RuleStrikes.paused(r, t + minutes(60)));
    }

    @Test
    void cleanDuringThePauseKeepsIt() throws Exception {
        // A run that began before the pause and finishes inside it must not lift the pause.
        Rule r = rule("during");
        pause(r, T0);
        assertFalse(RuleStrikes.clean(r, () -> T0 + minutes(30)));
        assertTrue(RuleStrikes.paused(r, T0 + minutes(30)));
        assertEquals(3, r.timeouts().get());
    }

    @Test
    void aStrikeDuringThePauseChangesNothing() throws Exception {
        Rule r = rule("concurrent-strike");
        pause(r, T0);
        RuleStrikes.Hit late = RuleStrikes.hit(r, T0 + minutes(1));
        assertEquals(3, late.count());
        assertEquals(0, late.pausedMinutes(), "no second pause");
        assertEquals(59, RuleStrikes.pausedMinutesLeft(r, T0 + minutes(1)), "the pause end did not move");
    }

    @Test
    void cleanAndPauseCheckReadNoClockWithoutAPause() throws Exception {
        Rule r = rule("reads");
        AtomicInteger reads = new AtomicInteger();
        LongSupplier counting = () -> {
            reads.incrementAndGet();
            return T0;
        };
        assertFalse(RuleStrikes.clean(r, counting));
        assertEquals(0, RuleStrikes.pausedMinutesLeft(r, counting));
        RuleStrikes.hit(r, T0);
        assertFalse(RuleStrikes.clean(r, counting), "strikes but no pause: nothing to bring back");
        assertEquals(0, r.timeouts().get());
        assertEquals(0, RuleStrikes.pausedMinutesLeft(r, counting));
        assertEquals(0, reads.get(), "no clock read when the rule has no pause");
        pause(r, T0);
        assertEquals(60, RuleStrikes.pausedMinutesLeft(r, counting));
        assertEquals(1, reads.get());
    }

    @Test
    void timeoutsIsTheStateCounter() throws Exception {
        // Ruling D6: Rule.timeouts() is the live, settable strike count of the state object.
        Rule r = rule("counter");
        AtomicInteger c = r.timeouts();
        RuleStrikes.hit(r, T0);
        assertSame(c, r.timeouts());
        assertEquals(1, c.get());
        c.set(2);
        assertEquals(60, RuleStrikes.hit(r, T0).pausedMinutes(), "the third strike counts from the set value");
        assertSame(c, r.timeouts());
    }

    @Test
    void snapshotAndRestore() throws Exception {
        Rule r = rule("snap");
        pause(r, T0);
        AtomicInteger c = r.timeouts();
        RuleStrikes.State saved = RuleStrikes.snapshot(r);
        RuleStrikes.restore(r, RuleStrikes.snapshot(rule("blank")));
        assertFalse(RuleStrikes.paused(r, T0 + 1), "restored to a clean state");
        assertEquals(0, r.timeouts().get());
        pause(r, T0 + 5);
        RuleStrikes.restore(r, saved);
        assertSame(c, r.timeouts(), "restore keeps the same counter");
        assertEquals(3, r.timeouts().get());
        assertEquals(60, RuleStrikes.pausedMinutesLeft(r, T0), "the saved pause end, not the later one");
        assertEquals(120, RuleStrikes.hit(r, T0 + minutes(60)).pausedMinutes(), "the saved level");
    }

    @Test
    void viewSeesLiveStateAndForgetDropsIt() throws Exception {
        Rule r = rule("view");
        Rule other = rule("other");
        pause(r, T0);
        pause(other, T0);
        Map<Rule, RuleStrikes.State> v = RuleStrikes.view();
        assertTrue(v.get(r).pausedAt(T0 + minutes(59)));
        assertEquals(60, v.get(r).minutesLeft(T0));
        assertEquals(3, v.get(r).strikes());
        RuleStrikes.forget(List.of(r));
        assertFalse(RuleStrikes.view().containsKey(r), "forgotten rules leave the view");
        assertFalse(RuleStrikes.paused(r, T0 + 1));
        assertTrue(RuleStrikes.paused(other, T0 + 1), "other rules keep their pause");
    }

    @Test
    void pauseMinutesProperty() {
        assertEquals(60, RuleStrikes.pauseMinutes(null));
        assertEquals(2, RuleStrikes.pauseMinutes("2"));
        assertEquals(1, RuleStrikes.pauseMinutes("1"));
        assertEquals(60, RuleStrikes.pauseMinutes("60"));
        assertEquals(60, RuleStrikes.pauseMinutes("0"));
        assertEquals(60, RuleStrikes.pauseMinutes("61"));
        assertEquals(60, RuleStrikes.pauseMinutes("1.5"));
        assertEquals(60, RuleStrikes.pauseMinutes("soon"));
        assertEquals(60, RuleStrikes.PAUSE_MINUTES, "the test JVM does not set the property");
        assertEquals(1440, RuleStrikes.MAX_PAUSE_MINUTES);
    }

    @Test
    void manyThreadsPauseOnce() throws Exception {
        // Ruling D9: strike, clean and pause checks for one rule run under its state's lock.
        Rule base = rule("threads");
        for (int round = 0; round < 50; round++) {
            Rule r = base.withFreshTimeouts();
            int threads = 12;
            CountDownLatch go = new CountDownLatch(1);
            List<RuleStrikes.Hit> hits = Collections.synchronizedList(new ArrayList<>());
            List<Thread> all = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Thread th = new Thread(() -> {
                    try {
                        go.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    hits.add(RuleStrikes.hit(r, T0));
                });
                th.start();
                all.add(th);
            }
            go.countDown();
            for (Thread th : all) {
                th.join(10_000);
            }
            assertEquals(threads, hits.size());
            assertEquals(1, hits.stream().filter(h -> h.pausedMinutes() > 0).count(), "round " + round);
            assertEquals(3, r.timeouts().get(), "round " + round);
            assertEquals(60, RuleStrikes.pausedMinutesLeft(r, T0), "round " + round);
        }
    }

    // ------------------------------------------------------------------ the runner

    private static final class Seen implements RuleRunner.Observer {
        final List<String> ran = new ArrayList<>();
        final List<String> reasons = new ArrayList<>();
        final List<String> messages = new ArrayList<>();

        @Override
        public void ran(String ruleId) {
            ran.add(ruleId);
        }

        @Override
        public void skipped(String ruleId, String reason, String message, List<String> missingFacts) {
            reasons.add(reason);
            messages.add(message);
        }
    }

    private static Seen runAt(Rulebook b, Facts f, long t) {
        Seen seen = new Seen();
        RunBudget budget = RunBudget.start(() -> t, Duration.ofSeconds(2), Duration.ofMillis(100));
        RuleRunner.run(RuleRunner.sortForRun(b.rules()), b, f, LIMITS, LimitResolver.bookOnly(b), budget,
                "issues", seen);
        return seen;
    }

    private static final class Records extends Handler implements AutoCloseable {
        final List<LogRecord> got = Collections.synchronizedList(new ArrayList<>());
        private final Logger logger = Logger.getLogger(RuleRunner.class.getName());

        Records() {
            logger.addHandler(this);
        }

        @Override
        public void publish(LogRecord record) {
            got.add(record);
        }

        @Override
        public void flush() {}

        @Override
        public void close() {
            logger.removeHandler(this);
        }

        long count(Level level, String text) {
            synchronized (got) {
                return got.stream().filter(r -> r.getLevel() == level && r.getMessage().contains(text)).count();
            }
        }
    }

    @Test
    void pausedRuleIsSkippedWithTheNote() throws Exception {
        Rulebook b = book("skip", "{ fact: mc.tps.overworld.mspt, above: 50 }");
        Rule r = b.rules().get(0);
        pause(r, T0);
        Seen seen = runAt(b, facts("mc.tps.overworld.mspt", 60), T0 + minutes(29) - 1);
        assertEquals(List.of(), seen.ran, "a paused rule is not evaluated");
        assertEquals(List.of("switched_off"), seen.reasons);
        assertEquals(List.of("Rule issue.strikes.skip is paused for about 32 more minutes after slow regex searches."),
                seen.messages);
    }

    @Test
    void trialRunsAfterThePauseAndSaysBackOnOnce() throws Exception {
        Rulebook b = book("back", "{ fact: mc.tps.overworld.mspt, above: 50 }");
        Rule r = b.rules().get(0);
        pause(r, T0);
        Facts f = facts("mc.tps.overworld.mspt", 60);
        try (Records logs = new Records()) {
            Seen first = runAt(b, f, T0 + minutes(60));
            assertEquals(List.of("issue.strikes.back"), first.ran, "the trial runs when the pause ends");
            assertEquals(List.of(), first.reasons);
            Seen second = runAt(b, f, T0 + minutes(61));
            assertEquals(List.of("issue.strikes.back"), second.ran);
            assertEquals(1, logs.count(Level.INFO, "Rule issue.strikes.back is back on after a pause."));
        }
        assertEquals(0, r.timeouts().get());
        assertEquals(60, pause(r, T0 + minutes(62)), "the level went back to the start");
    }

    /** A work and wall pair: work time from {@code work}, the search's wall ceiling from {@code wall}. */
    private static RegexClock pair(LongSupplier work, LongSupplier wall) {
        java.lang.management.ThreadMXBean bean = (java.lang.management.ThreadMXBean) java.lang.reflect.Proxy
                .newProxyInstance(java.lang.management.ThreadMXBean.class.getClassLoader(),
                        new Class<?>[] {java.lang.management.ThreadMXBean.class},
                        (p, m, a) -> switch (m.getName()) {
                            case "isCurrentThreadCpuTimeSupported", "isThreadCpuTimeEnabled" -> true;
                            case "getCurrentThreadCpuTime" -> work.getAsLong();
                            default -> throw new UnsupportedOperationException(m.getName());
                        });
        RegexClock c = RegexClock.fromBean(bean, wall, msg -> {});
        assertFalse(c.isSingle());
        return c;
    }

    @Test
    void aStalledTrialIsNotCounted() throws Exception {
        Rulebook b = book("stalled-trial", "{ fact: crash.text.combined, regex: \"zzz\" }");
        Rule r = b.rules().get(0);
        pause(r, T0);
        long t = T0 + minutes(60);
        AtomicLong wall = new AtomicLong();
        // The pair's wall clock jumps 2 s per read while the work clock stays flat: the trial stalls.
        RegexClock busy = pair(() -> 0L, () -> wall.getAndAdd(2_000_000_000L));
        Seen seen = new Seen();
        try (Records logs = new Records()) {
            RuleRunner.run(RuleRunner.sortForRun(b.rules()), b, facts("crash.text.combined", "a".repeat(5000)),
                    LIMITS, LimitResolver.bookOnly(b),
                    RunBudget.start(() -> t, busy, Duration.ofSeconds(5), Duration.ofMillis(100)), "issues", seen);
            assertEquals(List.of("issue.strikes.stalled-trial"), seen.ran, "the trial ran");
            assertEquals(List.of("stalled"), seen.reasons);
            assertEquals(0, logs.count(Level.INFO, "is back on after a pause"), "a stall is not a passed trial");
        }
        assertTrue(RuleStrikes.switchedOff(r), "still waiting for its trial");
        assertEquals(120, RuleStrikes.hit(r, t + minutes(1)).pausedMinutes(), "the next time-out doubles the pause");
    }

    /** A condition that always throws, as a broken rule would. */
    private static final class Boom extends Cond {
        @Override Tri eval(Ctx c) { throw new IllegalStateException("boom"); }
        @Override int leaves() { return 1; }
        @Override boolean hasPresent() { return true; }
    }

    @Test
    void aTrialThatThrowsIsNotCounted() throws Exception {
        Rule r = new Rule("issue.strikes.boom-trial", Source.OFFICIAL, List.of(), false, "issues", 50,
                java.util.Set.of(), new Boom(), List.of("all versions"), List.of("all loaders"), null, null, null, null);
        Rulebook b = new Rulebook("b", "1", List.of(r), Map.of(), Map.of(), Map.of(), java.util.Set.of());
        pause(r, T0);
        long t = T0 + minutes(60);
        Seen seen;
        try (Records logs = new Records()) {
            seen = runAt(b, facts(), t);
            assertEquals(List.of("issue.strikes.boom-trial"), seen.ran, "the trial ran");
            assertEquals(List.of("error"), seen.reasons);
            assertEquals(List.of("Rule issue.strikes.boom-trial could not be checked (IllegalStateException)."),
                    seen.messages);
            assertEquals(0, logs.count(Level.INFO, "is back on after a pause"), "an error is not a passed trial");
        }
        assertTrue(RuleStrikes.switchedOff(r), "still waiting for its trial");
        assertEquals(120, RuleStrikes.hit(r, t + minutes(1)).pausedMinutes(), "the next time-out doubles the pause");
    }

    @Test
    void thirdTimeoutWarnsOncePerPause() throws Exception {
        Rulebook b = book("warn", "{ fact: crash.text.combined, regex: \"(a+)+$\" }");
        Rule r = b.rules().get(0);
        Facts f = facts("crash.text.combined", "a".repeat(5000) + "!");
        RunLimits tight = new RunLimits(Duration.ofMillis(1), Duration.ofSeconds(5), 262_144);
        AtomicLong now = new AtomicLong(System.nanoTime());
        LongSupplier stepping = () -> now.getAndAdd(1_000_000L);
        List<String> notes = new ArrayList<>();
        try (Records logs = new Records()) {
            for (int i = 1; i <= 4; i++) {
                RunResult res = RuleRunner.run(b, f, tight, stepping);
                res.skipped().forEach(d -> notes.add(d.message()));
            }
            assertEquals(1, logs.count(Level.WARNING, "The rule is paused for 60 minutes."));
        }
        assertEquals(List.of(
                "Rule issue.strikes.warn hit the regex time limit (TIMEOUT), time-out 1 of 3.",
                "Rule issue.strikes.warn hit the regex time limit (TIMEOUT), time-out 2 of 3.",
                "Rule issue.strikes.warn hit the regex time limit (TIMEOUT), time-out 3 of 3."
                        + " The rule is paused for 60 minutes."), notes, "the fourth run skips the paused rule");
        assertTrue(RuleStrikes.paused(r, now.get()));
        // The trial after the pause times out again: the doubled pause, warned once more.
        now.addAndGet(minutes(60));
        try (Records logs = new Records()) {
            RunResult trial = RuleRunner.run(b, f, tight, stepping);
            assertEquals(List.of("Rule issue.strikes.warn hit the regex time limit (TIMEOUT), time-out 3 of 3."
                    + " The rule is paused for 120 minutes."), trial.skipped().stream().map(Diagnostic::message).toList());
            assertEquals(1, logs.count(Level.WARNING, "The rule is paused for 120 minutes."));
        }
    }
}
