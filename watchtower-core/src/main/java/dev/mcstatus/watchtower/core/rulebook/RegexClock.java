package dev.mcstatus.watchtower.core.rulebook;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * A pair of clocks for one regex search: a work clock (CPU time of the current thread when the JVM
 * reports it) and a wall clock. Holds no per-thread state, so one instance is shared.
 */
public final class RegexClock {
    private static final Logger LOG = Logger.getLogger(RegexClock.class.getName());
    private static final String MSG_CPU = "Rule regex time is measured as CPU time.";
    private static final String MSG_ELAPSED =
            "Rule regex time is measured as elapsed time (this Java does not report thread CPU time).";

    private static volatile RegexClock live;

    private final LongSupplier work;
    private final LongSupplier wall;

    private RegexClock(LongSupplier work, LongSupplier wall) {
        this.work = work;
        this.wall = wall;
    }

    /** Both clocks read the same supplier. */
    public static RegexClock single(LongSupplier clock) {
        Objects.requireNonNull(clock, "clock");
        return new RegexClock(clock, clock);
    }

    /** CPU work clock plus System.nanoTime, built once per JVM. Falls back to a single wall clock. */
    public static RegexClock live() {
        RegexClock c = live;
        if (c == null) {
            synchronized (RegexClock.class) {
                c = live;
                if (c == null) {
                    c = fromBeanSupplier(ManagementFactory::getThreadMXBean, System::nanoTime, LOG::info);
                    live = c;
                }
            }
        }
        return c;
    }

    /** Test seam. Never turns CPU timing on or off; only reads it when it is already enabled. */
    static RegexClock fromBean(ThreadMXBean bean, LongSupplier wall, Consumer<String> info) {
        return fromBeanSupplier(() -> bean, wall, info);
    }

    /** Test seam. The bean is fetched inside the guarded probe, so any throw falls back to wall time. */
    static RegexClock fromBeanSupplier(Supplier<ThreadMXBean> beanSupplier, LongSupplier wall, Consumer<String> info) {
        ThreadMXBean probed = null;
        boolean usable;
        try {
            probed = beanSupplier.get();
            usable = probed.isCurrentThreadCpuTimeSupported()
                    && probed.isThreadCpuTimeEnabled()
                    && probed.getCurrentThreadCpuTime() >= -1L;
        } catch (RuntimeException | LinkageError e) {
            usable = false;
        }
        if (!usable) {
            info.accept(MSG_ELAPSED);
            return single(wall);
        }
        info.accept(MSG_CPU);
        final ThreadMXBean bean = probed;
        LongSupplier cpu = () -> {
            long t;
            try {
                t = bean.getCurrentThreadCpuTime();
            } catch (RuntimeException e) {
                return wall.getAsLong();
            }
            // -1: a virtual thread on JDK 21 has no CPU time; use the wall clock for that search.
            return t < 0L ? wall.getAsLong() : t;
        };
        return new RegexClock(cpu, wall);
    }

    public long work() {
        return work.getAsLong();
    }

    public long wall() {
        return wall.getAsLong();
    }

    /** True when work and wall are the same supplier object. */
    public boolean isSingle() {
        return work == wall;
    }
}
