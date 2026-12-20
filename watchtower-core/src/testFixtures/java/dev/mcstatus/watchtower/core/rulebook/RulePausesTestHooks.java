package dev.mcstatus.watchtower.core.rulebook;

/**
 * Test-only door to the rule pause state. It lives in the test source set, so these names no longer ship in
 * the mod jar. Moved out of {@link RulePauses} (R54 T5).
 */
public final class RulePausesTestHooks {

    private RulePausesTestHooks() {
    }

    /** Pauses {@code rule} so about {@code minutesLeft} minutes remain. */
    public static void pause(Rule rule, long minutesLeft) {
        long start = System.nanoTime() - (RuleStrikes.PAUSE_MINUTES - minutesLeft) * 60_000_000_000L;
        for (int i = 0; i < RuleRunner.MAX_TIMEOUTS; i++) {
            RuleStrikes.hit(rule, start);
        }
    }

    /** Clears every pause and strike. */
    public static void clear() {
        for (Rule r : RuleStrikes.view().keySet()) {
            RuleStrikes.reset(r);
        }
    }
}
