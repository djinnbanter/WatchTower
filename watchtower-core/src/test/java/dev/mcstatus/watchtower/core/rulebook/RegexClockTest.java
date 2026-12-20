package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ThreadMXBean;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;

class RegexClockTest {
    private static final String CPU = "Rule regex time is measured as CPU time.";
    private static final String ELAPSED =
            "Rule regex time is measured as elapsed time (this Java does not report thread CPU time).";

    /** Answers only the three CPU-time methods. A negative read value of Long.MIN_VALUE throws. */
    private static ThreadMXBean fakeBean(boolean supported, boolean enabled, long value) {
        return (ThreadMXBean) Proxy.newProxyInstance(
                ThreadMXBean.class.getClassLoader(),
                new Class<?>[] {ThreadMXBean.class},
                (p, m, a) -> switch (m.getName()) {
                    case "isCurrentThreadCpuTimeSupported" -> supported;
                    case "isThreadCpuTimeEnabled" -> enabled;
                    case "getCurrentThreadCpuTime" -> {
                        if (value == Long.MIN_VALUE) throw new UnsupportedOperationException("no cpu time");
                        yield value;
                    }
                    default -> throw new UnsupportedOperationException(m.getName());
                });
    }

    @Test
    void cpuClockFallsBackWhenUnsupported() {
        List<String> lines = new ArrayList<>();
        RegexClock c = RegexClock.fromBean(fakeBean(false, true, 5L), () -> 42L, lines::add);
        assertTrue(c.isSingle());
        assertEquals(42L, c.work());
        assertEquals(List.of(ELAPSED), lines);
    }

    @Test
    void cpuClockUsedWhenSupported() {
        List<String> lines = new ArrayList<>();
        RegexClock c = RegexClock.fromBean(fakeBean(true, true, 7L), () -> 42L, lines::add);
        assertFalse(c.isSingle());
        assertEquals(7L, c.work());
        assertEquals(42L, c.wall());
        assertEquals(List.of(CPU), lines);
    }

    @Test
    void minusOneReadUsesWall() {
        List<String> lines = new ArrayList<>();
        RegexClock c = RegexClock.fromBean(fakeBean(true, true, -1L), () -> 42L, lines::add);
        assertFalse(c.isSingle());
        assertEquals(42L, c.work());
        assertEquals(List.of(CPU), lines, "no extra line per search");
    }

    @Test
    void disabledFallsBack() {
        List<String> lines = new ArrayList<>();
        RegexClock c = RegexClock.fromBean(fakeBean(true, false, 5L), () -> 42L, lines::add);
        assertTrue(c.isSingle());
        assertEquals(42L, c.work());
        assertEquals(List.of(ELAPSED), lines);
    }

    @Test
    void throwingBeanFallsBack() {
        List<String> lines = new ArrayList<>();
        RegexClock c = RegexClock.fromBean(fakeBean(true, true, Long.MIN_VALUE), () -> 42L, lines::add);
        assertTrue(c.isSingle());
        assertEquals(42L, c.work());
        assertEquals(List.of(ELAPSED), lines);
    }

    @Test
    void throwingBeanSupplierFallsBack() {
        List<String> lines = new ArrayList<>();
        RegexClock c = RegexClock.fromBeanSupplier(
                () -> {
                    throw new UnsupportedOperationException("no mxbean");
                },
                () -> 42L,
                lines::add);
        assertTrue(c.isSingle());
        assertEquals(42L, c.work());
        assertEquals(List.of(ELAPSED), lines);
    }

    @Test
    void workClockFollowsTheBeanEachRead() {
        long[] cpu = {1L};
        ThreadMXBean bean = (ThreadMXBean) Proxy.newProxyInstance(
                ThreadMXBean.class.getClassLoader(),
                new Class<?>[] {ThreadMXBean.class},
                (p, m, a) -> switch (m.getName()) {
                    case "isCurrentThreadCpuTimeSupported", "isThreadCpuTimeEnabled" -> true;
                    case "getCurrentThreadCpuTime" -> cpu[0];
                    default -> throw new UnsupportedOperationException(m.getName());
                });
        RegexClock c = RegexClock.fromBean(bean, () -> 100L, s -> {});
        assertEquals(1L, c.work());
        cpu[0] = 9L;
        assertEquals(9L, c.work());
        cpu[0] = -1L;
        assertEquals(100L, c.work());
    }

    @Test
    void singleReadsTheSameSupplier() {
        LongSupplier s = () -> 9L;
        RegexClock c = RegexClock.single(s);
        assertTrue(c.isSingle());
        assertEquals(9L, c.work());
        assertEquals(9L, c.wall());
    }

    @Test
    void liveIsSharedAndWorks() {
        assertSame(RegexClock.live(), RegexClock.live());
        RegexClock c = RegexClock.live();
        long w1 = c.wall();
        long w2 = c.wall();
        assertTrue(w2 >= w1);
        assertTrue(c.work() >= 0L);
    }
}
