package dev.mcstatus.watchtower.core.rulebook;

/**
 * One named limit with its metadata. {@code conf} is the watchtower.conf key an admin can set instead
 * (null or blank when there is none), {@code display} says whether the dashboard shows the number, and
 * {@code min} / {@code max} bound both the book value and a conf value (null means no bound).
 */
public record LimitDef(double value, String conf, boolean display, Double min, Double max) {

    /** A bare number with no metadata, which is what a number-only limit in an old book means. */
    public static LimitDef plain(double value) {
        return new LimitDef(value, null, false, null, null);
    }

    /** True when any of conf, display, min or max is set; the bundle writes a {@code limitMeta} entry then. */
    public boolean hasMeta() {
        return conf != null && !conf.isBlank() || display || min != null || max != null;
    }

    /** True when {@code value} lies outside this limit's own min/max. */
    public boolean outOfRange() {
        return min != null && value < min || max != null && value > max;
    }
}
