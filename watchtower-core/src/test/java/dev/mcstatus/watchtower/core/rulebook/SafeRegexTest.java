package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.rulebook.SafeRegex.MatchOutcome;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;

class SafeRegexTest {

    private static final Duration LIMIT = Duration.ofMillis(100);

    private static String as(int n, String tail) {
        return "a".repeat(n) + tail;
    }

    /** Fake clock: every read moves time forward by one millisecond. */
    private static LongSupplier fakeClock() {
        AtomicLong now = new AtomicLong();
        return () -> now.addAndGet(1_000_000L);
    }

    @Test
    void nestedQuantifierOn50kTimesOut() {
        SafeRegex re = SafeRegex.compile("(a+)+$");
        long start = System.nanoTime();
        MatchOutcome out = re.find(as(50_000, "!"), LIMIT, fakeClock());
        long wallMs = (System.nanoTime() - start) / 1_000_000;
        assertEquals(MatchOutcome.TIMEOUT, out);
        assertTrue(wallMs < 2_000, "wall time " + wallMs + " ms");
    }

    @Test
    void simpleMatchAndNoMatch() {
        SafeRegex re = SafeRegex.compile("ab+c");
        assertEquals(MatchOutcome.MATCH, re.find("xxabbbcxx", LIMIT));
        assertEquals(MatchOutcome.NO_MATCH, re.find("xxacxx", LIMIT));
    }

    private static void assertFastOnBoth(String pattern, String text, MatchOutcome expected) {
        for (boolean legacy : new boolean[] {false, true}) {
            SafeRegex re = legacy ? SafeRegex.compileLegacy(pattern) : SafeRegex.compile(pattern);
            long start = System.nanoTime();
            MatchOutcome out = re.find(text, LIMIT);
            long wallMs = (System.nanoTime() - start) / 1_000_000;
            assertTrue(wallMs < 2_000, pattern + (legacy ? " legacy" : " re2") + " took " + wallMs + " ms");
            if (!legacy) {
                assertEquals(expected, out, pattern + " re2 gave " + out);
            } else {
                assertTrue(out == MatchOutcome.TIMEOUT || out == expected,
                        pattern + " legacy gave " + out);
            }
        }
    }

    @Test
    void h1NestedPlus() {
        assertFastOnBoth("(a+)+$", as(50_000, "!"), MatchOutcome.NO_MATCH);
    }

    @Test
    void h2AlternationPlus() {
        assertFastOnBoth("(a|aa)+$", as(50_000, "!"), MatchOutcome.NO_MATCH);
    }

    @Test
    void h3AlternationStar() {
        // (a|a)* may match nothing, so the pattern matches the empty text at the very end.
        assertFastOnBoth("(a|a)*$", as(50_000, "!"), MatchOutcome.MATCH);
    }

    @Test
    void h4WordSpaceStar() {
        assertFastOnBoth("^(\\w+\\s?)*$", as(50_000, "!"), MatchOutcome.NO_MATCH);
    }

    @Test
    void h5RepeatedDotStar() {
        assertFastOnBoth("(.*a){12}$", as(200, "!"), MatchOutcome.NO_MATCH);
    }

    @Test
    void nullLimitIsRefusedWithAPlainMessage() {
        SafeRegex re = SafeRegex.compile("a");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> re.find("a", null));
        assertEquals("A regex search needs a time limit.", e.getMessage());
    }

    @Test
    void hugeLimitIsClampedNotAnArithmeticException() {
        SafeRegex re = SafeRegex.compile("a");
        assertEquals(MatchOutcome.MATCH, re.find("xax", Duration.ofSeconds(Long.MAX_VALUE)));
        assertEquals(MatchOutcome.MATCH, re.find("xax", Duration.ofSeconds(Long.MAX_VALUE), fakeClock()));
        assertTrue(SafeRegex.nanos(Duration.ofSeconds(Long.MAX_VALUE)) > 0);
        assertThrows(IllegalArgumentException.class, () -> SafeRegex.nanos(null));
    }

    @Test
    void patternOf501CharactersIsRejected() {
        String ok = "a".repeat(500);
        SafeRegex.compile(ok);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> SafeRegex.compile("a".repeat(501)));
        assertTrue(e.getMessage().contains("500"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> SafeRegex.compileLegacy("a".repeat(501)));
    }

    @Test
    void inlineFlagOnlyAtStart() {
        SafeRegex start = SafeRegex.compile("(?i)abc");
        assertEquals(MatchOutcome.MATCH, start.find("xxABCxx", LIMIT));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> SafeRegex.compile("abc(?i)def"));
        assertTrue(e.getMessage().contains("start"), e.getMessage());
    }

    @Test
    void lookaheadRejectedByCompileAcceptedByLegacy() {
        assertThrows(IllegalArgumentException.class, () -> SafeRegex.compile("a(?=b)"));
        SafeRegex legacy = SafeRegex.compileLegacy("a(?=b)");
        assertEquals(MatchOutcome.MATCH, legacy.find("xab", LIMIT));
        assertEquals(MatchOutcome.NO_MATCH, legacy.find("xac", LIMIT));
    }

    @Test
    void legacyBackreferenceWorks() {
        SafeRegex legacy = SafeRegex.compileLegacy("(a)\\1");
        assertEquals(MatchOutcome.MATCH, legacy.find("baab", LIMIT));
        assertThrows(IllegalArgumentException.class, () -> SafeRegex.compile("(a)\\1"));
    }

    @Test
    void badSyntaxGivesPlainMessage() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> SafeRegex.compile("(unclosed"));
        // The engine's own description sits in the middle and can change with the library version.
        assertTrue(e.getMessage().startsWith("Regex not supported: "), e.getMessage());
        assertTrue(e.getMessage().endsWith(" (in: (unclosed)"), e.getMessage());
        org.junit.jupiter.api.Assertions.assertInstanceOf(com.google.re2j.PatternSyntaxException.class, e.getCause());
    }

    @Test
    void bomAndCrlfAreStrippedBeforeMatch() {
        SafeRegex re = SafeRegex.compile("(?m)^a$");
        assertEquals(MatchOutcome.MATCH, re.find("\uFEFFa\r\n", LIMIT));
        SafeRegex legacy = SafeRegex.compileLegacy("(?m)^a$");
        assertEquals(MatchOutcome.MATCH, legacy.find("\uFEFFa\r\n", LIMIT));
    }

    @Test
    void longFieldSearchesOnlyFirstAndLast128Kb() {
        int kb = 1024;
        int total = 600 * kb;
        for (boolean legacy : new boolean[] {false, true}) {
            SafeRegex re = legacy ? SafeRegex.compileLegacy("NEEDLE") : SafeRegex.compile("NEEDLE");

            StringBuilder head = new StringBuilder("x".repeat(total));
            head.replace(1000, 1006, "NEEDLE");
            assertEquals(MatchOutcome.MATCH, re.find(head, LIMIT), "head " + legacy);

            StringBuilder mid = new StringBuilder("x".repeat(total));
            mid.replace(300 * kb, 300 * kb + 6, "NEEDLE");
            assertEquals(MatchOutcome.NO_MATCH, re.find(mid, LIMIT), "middle " + legacy);

            StringBuilder tail = new StringBuilder("x".repeat(total));
            tail.replace(total - 5000, total - 4994, "NEEDLE");
            assertEquals(MatchOutcome.MATCH, re.find(tail, LIMIT), "tail " + legacy);
        }
    }

    @Test
    void fieldAtExactlyCapIsSearchedWhole() {
        SafeRegex re = SafeRegex.compile("NEEDLE");
        StringBuilder sb = new StringBuilder("x".repeat(256 * 1024));
        sb.replace(130 * 1024, 130 * 1024 + 6, "NEEDLE");
        assertEquals(MatchOutcome.MATCH, re.find(sb, LIMIT));
    }

    @Test
    void legacyDeepBacktrackTimesOutWithoutStackOverflowEscaping() {
        SafeRegex re = SafeRegex.compileLegacy("(a|a)*b");
        String text = as(100_000, "");
        MatchOutcome out = re.find(text, LIMIT);
        assertEquals(MatchOutcome.TIMEOUT, out);
    }

    /** A clock pair whose work clock and wall clock each step through their own supplier on every read. */
    private static RegexClock pair(LongSupplier work, LongSupplier wall) {
        java.lang.management.ThreadMXBean bean = (java.lang.management.ThreadMXBean) java.lang.reflect.Proxy.newProxyInstance(
                java.lang.management.ThreadMXBean.class.getClassLoader(),
                new Class<?>[] {java.lang.management.ThreadMXBean.class},
                (p, m, a) -> switch (m.getName()) {
                    case "isCurrentThreadCpuTimeSupported", "isThreadCpuTimeEnabled" -> true;
                    case "getCurrentThreadCpuTime" -> work.getAsLong();
                    default -> throw new UnsupportedOperationException(m.getName());
                });
        return RegexClock.fromBean(bean, wall, s -> {});
    }

    private static LongSupplier stepping(long start, long stepNanos) {
        AtomicLong now = new AtomicLong(start);
        return () -> now.getAndAdd(stepNanos);
    }

    private static final Duration CEILING = LIMIT.multipliedBy(10);

    @Test
    void wallPauseDoesNotTimeOut() {
        AtomicLong wallNow = new AtomicLong(1_000L);
        int[] reads = {0};
        LongSupplier wall = () -> {
            if (++reads[0] == 3) {
                wallNow.addAndGet(500_000_000L);
            }
            return wallNow.get();
        };
        RegexClock clocks = pair(() -> 5_000L, wall);
        MatchOutcome out = SafeRegex.compile("zzz").find(as(10_240, ""), LIMIT, clocks, CEILING);
        assertEquals(MatchOutcome.NO_MATCH, out);
    }

    @Test
    void wallCeilingGivesStalled() {
        RegexClock clocks = pair(stepping(1_000L, 1_000L), stepping(1_000L, 5_000_000L));
        MatchOutcome out = SafeRegex.compile("[a-z]+9").find(as(600_000, ""), LIMIT, clocks, CEILING);
        assertEquals(MatchOutcome.STALLED, out);
    }

    @Test
    void workTimeStillTimesOut() {
        RegexClock clocks = pair(stepping(1_000L, 1_000_000L), stepping(1_000L, 1_000_000L));
        MatchOutcome out = SafeRegex.compile("[a-z]+9").find(as(600_000, ""), LIMIT, clocks, CEILING);
        assertEquals(MatchOutcome.TIMEOUT, out);
    }

    @Test
    void legacyBacktrackStillTimesOut() {
        SafeRegex re = SafeRegex.compileLegacy("(.*x){14}y");
        assertEquals(MatchOutcome.TIMEOUT, re.find("x".repeat(40), LIMIT, RegexClock.live(), CEILING));
    }

    @Test
    void singleClockReadsOncePerStride() {
        long[] reads = {0};
        LongSupplier counting = () -> {
            reads[0]++;
            return 0L;
        };
        MatchOutcome out = SafeRegex.compile("zzz").find(as(10_240, ""), LIMIT, counting);
        assertEquals(MatchOutcome.NO_MATCH, out);
        long viaPair = 0;
        long[] pairReads = {0};
        LongSupplier counting2 = () -> {
            pairReads[0]++;
            return 0L;
        };
        SafeRegex.compile("zzz").find(as(10_240, ""), LIMIT, RegexClock.single(counting2), CEILING);
        assertEquals(reads[0], pairReads[0], "single pair reads like the one-clock form");
        assertEquals(EXPECTED_STRIDE_READS, reads[0]);
    }

    private static final long EXPECTED_STRIDE_READS = 11L;
}
