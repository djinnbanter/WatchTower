package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.Reference;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RulePausesTest {

    private static final String ID = "crash.world.nbt-corrupt";
    private static final long T0 = 5_000_000_000L;

    @AfterEach
    void clean() {
        RulePausesTestHooks.clear();
    }

    private static long minutes(long m) {
        return TimeUnit.MINUTES.toNanos(m);
    }

    /** A second engine, like a crash registry's: its own book, its own Rule objects. */
    private static Rule ruleOf(RulebookService engine, String id) {
        return engine.current().rules().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow();
    }

    /** Lets the collector run: the strike map keys are weak, so a Rule nobody holds loses its pause. */
    private static void gc() {
        for (int i = 0; i < 5; i++) {
            System.gc();
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void pause(Rule r, long t) {
        RuleStrikes.hit(r, t);
        RuleStrikes.hit(r, t);
        RuleStrikes.hit(r, t);
    }

    @Test
    void crashRegistryPauseIsSeen() {
        Rule r = ruleOf(RulebookService.builtin(), ID);
        pause(r, T0);
        gc();
        Map<String, Long> now = RulePauses.now(T0 + minutes(18));
        assertEquals(List.of(ID), List.copyOf(now.keySet()));
        assertEquals(42L, now.get(ID));
        Reference.reachabilityFence(r);
    }

    @Test
    void sameIdTwoEnginesKeepsLarger() {
        Rule a = ruleOf(RulebookService.builtin(), ID);
        Rule b = ruleOf(RulebookService.builtin(), ID);
        assertFalse(a == b, "two engines, two Rule objects");
        pause(a, T0);
        pause(b, T0 + minutes(10));
        gc();
        assertEquals(50L, RulePauses.now(T0 + minutes(20)).get(ID));
        assertEquals(1, RulePauses.now(T0 + minutes(20)).size());
        Reference.reachabilityFence(a);
        Reference.reachabilityFence(b);
    }

    @Test
    void endedPauseIsNotListed() {
        Rule r = ruleOf(RulebookService.builtin(), ID);
        pause(r, T0);
        gc();
        assertTrue(RulePauses.now(T0 + minutes(60)).isEmpty());
        Reference.reachabilityFence(r);
    }

    @Test
    void resultIsSortedByIdAndACopy() {
        Rule nbt = ruleOf(RulebookService.builtin(), "crash.world.nbt-corrupt");
        Rule axis = ruleOf(RulebookService.builtin(), "crash.create.contraption-null-axis");
        pause(nbt, T0);
        pause(axis, T0);
        gc();
        Map<String, Long> now = RulePauses.now(T0);
        assertEquals(List.of("crash.create.contraption-null-axis", "crash.world.nbt-corrupt"),
                List.copyOf(now.keySet()));
        now.clear();
        assertEquals(2, RulePauses.now(T0).size(), "a change to the copy does not reach the strikes");
        Reference.reachabilityFence(nbt);
        Reference.reachabilityFence(axis);
    }
}
