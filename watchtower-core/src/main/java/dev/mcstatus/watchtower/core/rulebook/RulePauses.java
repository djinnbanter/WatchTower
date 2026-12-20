package dev.mcstatus.watchtower.core.rulebook;

import java.util.Map;
import java.util.TreeMap;

/**
 * Which rules are paused for time right now, for the Rulebook page and the support pack. Reads the live
 * strike states of every engine (the main one and the crash registries), so a pause on any of them shows.
 */
public final class RulePauses {

    private RulePauses() {
    }

    /** Rule id to whole minutes left (rounded up), sorted by id. When two engines hold one id, the larger wins. */
    public static Map<String, Long> now() {
        return now(System.nanoTime());
    }

    static Map<String, Long> now(long nowNanos) {
        Map<String, Long> out = new TreeMap<>();
        for (Map.Entry<Rule, RuleStrikes.State> e : RuleStrikes.view().entrySet()) {
            long left = e.getValue().minutesLeft(nowNanos);
            if (left > 0) {
                out.merge(e.getKey().id(), left, Math::max);
            }
        }
        return out;
    }
}
