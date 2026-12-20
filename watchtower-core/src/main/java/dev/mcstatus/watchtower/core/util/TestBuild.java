package dev.mcstatus.watchtower.core.util;

import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.util.Optional;

/**
 * The test-build switch. The shipped jar carries it, off by default. It turns on only with the JVM flag
 * {@code -Dwatchtower.testBuild=true}; nothing in {@code watchtower.conf} or the dashboard can set it. With it on,
 * fault switches {@code -Dwatchtower.fault.<key>=<value>} take effect: {@code job=<name>} makes that job fail,
 * and {@code killDuringWrite=<file name>} halts the JVM during a safe write, once the temp file is written and before the move. Without it every fault switch is ignored.
 *
 * <p>Flags are read on each call, so a test can set and clear them.
 */
public final class TestBuild {

    /** The JVM flag that turns test builds on. */
    public static final String FLAG = "watchtower.testBuild";
    /** Prefix of every fault switch. */
    public static final String FAULT_PREFIX = "watchtower.fault.";

    private TestBuild() {
    }

    /** True only when {@code -Dwatchtower.testBuild=true} (any case, spaces ignored). */
    public static boolean isOn() {
        String v = System.getProperty(FLAG);
        return v != null && v.trim().equalsIgnoreCase("true");
    }

    /** The value of {@code -Dwatchtower.fault.<key>} in a test build; null when off, unset or blank. */
    public static String faultValue(String key) {
        if (key == null || !isOn()) {
            return null;
        }
        String v = System.getProperty(FAULT_PREFIX + key);
        if (v == null || v.isBlank()) {
            return null;
        }
        return v.trim();
    }

    /** True when the on/off fault switch {@code key} is {@code true} in a test build. */
    public static boolean fault(String key) {
        return "true".equalsIgnoreCase(faultValue(key));
    }

    /** True when {@code -Dwatchtower.fault.job} names this job in a test build. */
    public static boolean faultsJob(String jobName) {
        return jobName != null && jobName.equals(faultValue("job"));
    }

    /** The WARN line to log at boot when test builds are on; empty otherwise. */
    public static Optional<String> bootWarning() {
        if (!isOn()) {
            return Optional.empty();
        }
        return Optional.of(RulebookText.say("text.common.test_build_on", RulebookText.values()));
    }
}
