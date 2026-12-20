package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.Facts;

/**
 * Helpers for the advice fact bags. A bag refuses a NaN or infinite number, so a computed double goes in
 * through {@link #putFinite}, and a seam that sees an infinite input lets the frozen answer decide.
 */
final class AdviceBags {

    private AdviceBags() {
    }

    /** Puts the number in the bag unless it is NaN or infinite, in which case the fact stays absent. */
    static Facts.Builder putFinite(Facts.Builder b, String name, double value) {
        return Double.isFinite(value) ? b.put(name, value) : b;
    }

    /** True when any value is positive or negative infinity. NaN is not counted: it already means missing. */
    static boolean anyInfinite(double... values) {
        for (double v : values) {
            if (Double.isInfinite(v)) {
                return true;
            }
        }
        return false;
    }
}
