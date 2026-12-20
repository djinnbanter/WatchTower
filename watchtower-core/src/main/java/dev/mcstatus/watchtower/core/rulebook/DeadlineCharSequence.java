package dev.mcstatus.watchtower.core.rulebook;

import java.util.function.LongSupplier;

/**
 * A read-only view of text that checks its clocks every 1,024 {@code charAt} calls and throws
 * {@link DeadlineExceeded} once the work time is up, or {@link Stalled} once the wall ceiling passes. Regex engines read their input through
 * {@code charAt}, so this stops a runaway match without a second thread.
 *
 * <p>Views made with {@link #view} share one {@link Clock}, so a head and a tail window of the
 * same field spend one budget.
 */
final class DeadlineCharSequence implements CharSequence {

    /** Thrown from inside a match when the time budget is spent. Never leaves {@link SafeRegex}. */
    static final class DeadlineExceeded extends RuntimeException {
        private static final long serialVersionUID = 1L;

        DeadlineExceeded() {
            super(null, null, false, false);
        }
    }

    /** Thrown when the wall ceiling passes while the work clock is still inside its limit. Never leaves {@link SafeRegex}. */
    static final class Stalled extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Stalled() {
            super(null, null, false, false);
        }
    }

    /**
     * One time budget, shared by every view of a field. It has a work deadline (the caller's limit on
     * the work clock) and a wall deadline (the ceiling on the wall clock). With a single clock pair it
     * reads that clock once per stride and compares the one value with both deadlines.
     */
    static final class Clock {
        private final RegexClock clocks;
        private final boolean single;
        private final long workDeadline;
        private final long wallDeadline;
        private int reads;

        Clock(LongSupplier nanoClock, long limitNanos) {
            this(RegexClock.single(nanoClock), limitNanos, limitNanos);
        }

        Clock(RegexClock clocks, long limitNanos, long ceilingNanos) {
            this.clocks = clocks;
            this.single = clocks.isSingle();
            this.workDeadline = clocks.work() + limitNanos;
            this.wallDeadline = single ? this.workDeadline - limitNanos + ceilingNanos : clocks.wall() + ceilingNanos;
        }

        void tick() {
            if ((++reads & 1023) != 0) {
                return;
            }
            long work = clocks.work();
            if (work - workDeadline >= 0) {
                throw new DeadlineExceeded();
            }
            if ((single ? work : clocks.wall()) - wallDeadline >= 0) {
                throw new Stalled();
            }
        }
    }

    private final CharSequence base;
    private final int start;
    private final int end;
    private final Clock clock;

    private DeadlineCharSequence(CharSequence base, int start, int end, Clock clock) {
        this.base = base;
        this.start = start;
        this.end = end;
        this.clock = clock;
    }

    static DeadlineCharSequence view(CharSequence base, int start, int end, Clock clock) {
        return new DeadlineCharSequence(base, start, end, clock);
    }

    @Override
    public int length() {
        return end - start;
    }

    @Override
    public char charAt(int index) {
        clock.tick();
        return base.charAt(start + index);
    }

    @Override
    public CharSequence subSequence(int from, int to) {
        if (from < 0 || to > length() || from > to) {
            throw new IndexOutOfBoundsException("from=" + from + " to=" + to + " length=" + length());
        }
        return new DeadlineCharSequence(base, start + from, start + to, clock);
    }

    @Override
    public String toString() {
        return base.subSequence(start, end).toString();
    }
}
