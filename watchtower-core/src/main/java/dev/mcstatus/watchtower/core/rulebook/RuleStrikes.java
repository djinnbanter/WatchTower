package dev.mcstatus.watchtower.core.rulebook;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * The one owner of the regex time-out strikes and pauses. Only time-outs in a row are strikes: a clean
 * finish sets the count back to 0. After {@link RuleRunner#MAX_TIMEOUTS} strikes the rule is paused for
 * {@link #PAUSE_MINUTES}. When the pause ends the rule runs again as a trial: a clean finish brings it fully
 * back, a time-out pauses it again for double the last pause (at most {@link #MAX_PAUSE_MINUTES}), and a
 * stall or an error does not count. Two scans that start at the same time may both run the trial; the
 * state stays right, because the first result is kept and a later one that lands inside the new pause, or
 * after the rule is back, changes nothing, so the pause WARNING and the back-on INFO still come once each.
 * Times are the caller's wall clock in nanoseconds.
 *
 * <p>State is kept in memory only, by rule identity, and dropped when the rule is no longer used. A load
 * makes new {@link Rule} objects, which start clean; {@link #forget} drops the old book's rules at once.
 * Every change to one rule's state happens under that state's lock, so this is safe from many threads.
 */
final class RuleStrikes {

    /** First pause length. {@code watchtower.rulebook.pauseMinutes} (1 to 60) shortens it for the jar check. */
    static final long PAUSE_MINUTES = pauseMinutes(System.getProperty("watchtower.rulebook.pauseMinutes"));

    /** Longest pause after failed trials: one day. */
    static final long MAX_PAUSE_MINUTES = 1440;

    private static final long MINUTE_NANOS = TimeUnit.MINUTES.toNanos(1);

    private static final Map<Rule, State> STATES = Collections.synchronizedMap(new WeakHashMap<>());

    private RuleStrikes() {}

    /** What one strike did: the strike count, and the length of the pause it started (0 when none). */
    record Hit(int count, long pausedMinutes) {}

    /** The strike and pause state of one rule. The count is the same counter {@link Rule#timeouts()} returns. */
    static final class State {
        private final AtomicInteger strikes;
        /** Length of the last pause; 0 means the rule is not paused and not waiting for a trial. */
        private long lastPauseMinutes;
        /** End of the last pause in wall nanos; read only while {@code lastPauseMinutes > 0}. */
        private long pausedUntil;

        private State(AtomicInteger strikes, long lastPauseMinutes, long pausedUntil) {
            this.strikes = strikes;
            this.lastPauseMinutes = lastPauseMinutes;
            this.pausedUntil = pausedUntil;
        }

        synchronized int strikes() {
            return strikes.get();
        }

        /** True while the pause has not ended. */
        synchronized boolean pausedAt(long nowNanos) {
            return lastPauseMinutes > 0 && nowNanos - pausedUntil < 0;
        }

        /** Whole minutes left in the pause, rounded up; 0 when not paused. */
        synchronized long minutesLeft(long nowNanos) {
            if (!pausedAt(nowNanos)) {
                return 0;
            }
            long left = pausedUntil - nowNanos;
            return left / MINUTE_NANOS + (left % MINUTE_NANOS == 0 ? 0 : 1);
        }

        /** True while the rule is paused or its trial has not passed yet. Reads no clock. */
        private synchronized boolean onPause() {
            return lastPauseMinutes > 0;
        }

        private synchronized Hit strike(long nowNanos) {
            if (pausedAt(nowNanos)) {
                // A run that began before the pause: the pause already stands.
                return new Hit(strikes.get(), 0);
            }
            if (lastPauseMinutes > 0) {
                // A failed trial.
                return pause(Math.min(lastPauseMinutes * 2, MAX_PAUSE_MINUTES), nowNanos);
            }
            int n = strikes.incrementAndGet();
            return n >= RuleRunner.MAX_TIMEOUTS ? pause(PAUSE_MINUTES, nowNanos) : new Hit(n, 0);
        }

        private Hit pause(long minutes, long nowNanos) {
            strikes.set(RuleRunner.MAX_TIMEOUTS);
            lastPauseMinutes = minutes;
            pausedUntil = nowNanos + minutes * MINUTE_NANOS;
            return new Hit(RuleRunner.MAX_TIMEOUTS, minutes);
        }

        /** True when this clean finish was a passed trial. Reads {@code now} only when a pause is set. */
        private synchronized boolean clean(LongSupplier now) {
            if (lastPauseMinutes == 0) {
                strikes.set(0);
                return false;
            }
            if (pausedAt(now.getAsLong())) {
                // A run that began before the pause and finished inside it does not lift the pause.
                return false;
            }
            strikes.set(0);
            lastPauseMinutes = 0;
            pausedUntil = 0;
            return true;
        }

        private synchronized State copy() {
            return new State(new AtomicInteger(strikes.get()), lastPauseMinutes, pausedUntil);
        }

        private synchronized void set(int count, long last, long until) {
            strikes.set(count);
            lastPauseMinutes = last;
            pausedUntil = until;
        }
    }

    /** The pause length from the system property: whole minutes from 1 to 60, else 60. */
    static long pauseMinutes(String property) {
        if (property == null) {
            return 60;
        }
        try {
            long m = Long.parseLong(property.trim());
            return m >= 1 && m <= 60 ? m : 60;
        } catch (NumberFormatException e) {
            return 60;
        }
    }

    private static State state(Rule rule) {
        return STATES.computeIfAbsent(rule, r -> new State(new AtomicInteger(), 0, 0));
    }

    /** The state when there is one; never adds an entry. */
    private static State existing(Rule rule) {
        return STATES.get(rule);
    }

    /** The live strike count of {@code rule}, for {@link Rule#timeouts()}. */
    static AtomicInteger counter(Rule rule) {
        return state(rule).strikes;
    }

    /** For tests: true while the rule is paused or waiting for its trial run. Reads no clock. */
    static boolean switchedOff(Rule rule) {
        State s = existing(rule);
        return s != null && s.onPause();
    }

    /** One time-out at {@code nowNanos}: adds a strike, and pauses at 3 strikes or on a failed trial. */
    static Hit hit(Rule rule, long nowNanos) {
        return state(rule).strike(nowNanos);
    }

    /** Adds one strike and returns the new count. */
    static int strike(Rule rule, long nowNanos) {
        return hit(rule, nowNanos).count();
    }

    /**
     * A clean finish: strikes back to 0, and a passed trial ends the pause level. True when the rule is back
     * on after a pause. A rule with no state costs one map read; {@code now} is read only when a pause is set.
     */
    static boolean clean(Rule rule, LongSupplier now) {
        State s = existing(rule);
        if (s == null) {
            return false;
        }
        return s.clean(now);
    }

    static boolean paused(Rule rule, long nowNanos) {
        State s = existing(rule);
        return s != null && s.pausedAt(nowNanos);
    }

    /** Whole minutes left in the pause, rounded up; 0 when not paused. */
    static long pausedMinutesLeft(Rule rule, long nowNanos) {
        State s = existing(rule);
        return s == null ? 0 : s.minutesLeft(nowNanos);
    }

    /** Same, reading {@code now} only when the rule has a pause set. */
    static long pausedMinutesLeft(Rule rule, LongSupplier now) {
        State s = existing(rule);
        return s == null || !s.onPause() ? 0 : s.minutesLeft(now.getAsLong());
    }

    /** A detached copy of the rule's state (clean when it has none). */
    static State snapshot(Rule rule) {
        State s = existing(rule);
        return s == null ? new State(new AtomicInteger(), 0, 0) : s.copy();
    }

    /** Puts {@code saved} back into the rule's state, keeping its counter object. */
    static void restore(Rule rule, State saved) {
        State copy = saved.copy();
        state(rule).set(copy.strikes.get(), copy.lastPauseMinutes, copy.pausedUntil);
    }

    /** Sets the rule's state back to clean (no strikes, no pause), keeping its counter object. */
    static void reset(Rule rule) {
        state(rule).set(0, 0, 0);
    }

    /** A copy of the map of live states, taken under the map's lock. Read each state through its own methods. */
    static Map<Rule, State> view() {
        synchronized (STATES) {
            return Map.copyOf(STATES);
        }
    }

    /** Drops the state of {@code rules}, for example the rules of a book that was just replaced. */
    static void forget(Collection<Rule> rules) {
        synchronized (STATES) {
            for (Rule r : rules) {
                STATES.remove(r);
            }
        }
    }
}
