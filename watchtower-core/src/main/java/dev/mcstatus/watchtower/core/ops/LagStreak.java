package dev.mcstatus.watchtower.core.ops;

/** How long the server has been in a row of lag breaches, in seconds. Feeds the fact {@code lag.streak_seconds}. */
public final class LagStreak {

    private LagStreak() {
    }

    /** {@code max(0, breachStreak) * max(1, sampleIntervalSec)}. A streak of -1 (not seeded yet) or 0 is zero. */
    public static int seconds(int breachStreak, int sampleIntervalSec) {
        return Math.max(0, breachStreak) * Math.max(1, sampleIntervalSec);
    }
}
