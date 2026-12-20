package dev.mcstatus.watchtower.core.rulebook;

import java.time.Duration;

/**
 * Time and size limits for one run. {@code perRegex} is the budget of a single regex search,
 * {@code perScan} is the budget of the whole run (checked between rules), and {@code maxInputBytes}
 * is the longest text one regex reads (a longer text keeps its first and last half).
 */
public record RunLimits(Duration perRegex, Duration perScan, int maxInputBytes) {

    public RunLimits {
        if (perRegex == null || perScan == null) {
            throw new IllegalArgumentException("RunLimits needs a perRegex and a perScan duration.");
        }
    }
}
