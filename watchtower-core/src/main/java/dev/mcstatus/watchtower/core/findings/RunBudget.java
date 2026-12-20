package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.RegexClock;
import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * The time one {@link Findings#evaluate} call may spend: a wall budget for the whole call and a regex
 * budget for each rule evaluation. Created per call and handed down, so two calls never share it.
 *
 * <p>The wall budget reads only the wall clock. Regex searches use {@link #regexClock()}: its work clock
 * charges the regex budget and its wall clock bounds one search.
 */
public final class RunBudget {

    private static final Duration DEFAULT_REGEX = Duration.ofMillis(100);

    private final LongSupplier clock;
    private final RegexClock regexClock;
    private final long startNanos;
    private final long wallNanos;
    private final Duration regex;
    private volatile boolean hit;

    private RunBudget(LongSupplier clock, RegexClock regexClock, Duration wall, Duration regex) {
        this.clock = clock;
        this.regexClock = regexClock;
        this.wallNanos = wall.toNanos();
        this.regex = regex;
        this.startNanos = clock.getAsLong();
    }

    public static RunBudget start(LongSupplier clock, Duration wall) {
        return new RunBudget(clock, RegexClock.single(clock), wall, DEFAULT_REGEX);
    }

    public static RunBudget start(LongSupplier clock, Duration wall, Duration regex) {
        return new RunBudget(clock, RegexClock.single(clock), wall, regex);
    }

    /** Same budget, with {@code regexClock} for the regex searches. The wall budget reads {@code wallClock}. */
    public static RunBudget start(LongSupplier wallClock, RegexClock regexClock, Duration wall, Duration regex) {
        return new RunBudget(wallClock, java.util.Objects.requireNonNull(regexClock, "regexClock"), wall, regex);
    }

    /** The clock pair for regex searches. A single pair (both clocks the budget's clock) for the one-clock forms. */
    public RegexClock regexClock() {
        return regexClock;
    }

    /** The monotonic wall clock in nanoseconds, for the rule runner's time checks. */
    public long nowNanos() {
        return clock.getAsLong();
    }

    /** True once the wall budget is spent. Stays true after that and costs no clock read. */
    public boolean exhausted() {
        if (hit) {
            return true;
        }
        if (nowNanos() - startNanos >= wallNanos) {
            hit = true;
        }
        return hit;
    }

    /** True when a rule was held back, or when the time used is over the wall budget (even on the last rule). */
    public boolean hit() {
        return hit || nowNanos() - startNanos >= wallNanos;
    }

    /** The time one rule evaluation may spend in regex searches, all its list items together. */
    public Duration regexBudget() {
        return regex;
    }

    public long usedNanos() {
        return nowNanos() - startNanos;
    }
}
