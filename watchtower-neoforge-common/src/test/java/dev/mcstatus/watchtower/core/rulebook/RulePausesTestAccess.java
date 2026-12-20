package dev.mcstatus.watchtower.core.rulebook;

/** Lets tests in other packages reach the test-only pause seams in {@link RulePausesTestHooks}. */
public final class RulePausesTestAccess {

    private RulePausesTestAccess() {
    }

    public static void pause(Rule rule, long minutesLeft) {
        RulePausesTestHooks.pause(rule, minutesLeft);
    }

    public static void clear() {
        RulePausesTestHooks.clear();
    }
}
