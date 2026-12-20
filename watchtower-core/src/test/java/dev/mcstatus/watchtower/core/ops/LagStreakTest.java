package dev.mcstatus.watchtower.core.ops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class LagStreakTest {

    @Test
    void threeBreachesAtFiveSecondsIsFifteen() {
        assertEquals(15, LagStreak.seconds(3, 5));
    }

    @Test
    void missResetsToZero() {
        assertEquals(0, LagStreak.seconds(0, 5));
        assertEquals(0, LagStreak.seconds(-1, 5));
        assertEquals(4, LagStreak.seconds(4, 0), "a zero interval counts as one second");
    }

    @Test
    void writerKeepsNoBlockForAHealthyServerAndFollowsTheStreak() throws Exception {
        InMemoryOpsStore store = new InMemoryOpsStore();
        OpsCacheWriter.applyLagStreak(store, 0);
        assertFalse(store.readDocument().has(OpsCacheSchema.LAG_ISSUES));
        OpsCacheWriter.applyLagStreak(store, 15);
        assertEquals(15, store.readDocument().getAsJsonObject(OpsCacheSchema.LAG_ISSUES)
                .get(OpsCacheSchema.LAG_ISSUES_STREAK_SECONDS).getAsInt());
        int seq = store.seq();
        OpsCacheWriter.applyLagStreak(store, 15);
        assertEquals(seq, store.seq(), "an unchanged streak writes nothing");
        OpsCacheWriter.applyLagStreak(store, 0);
        assertEquals(0, store.readDocument().getAsJsonObject(OpsCacheSchema.LAG_ISSUES)
                .get(OpsCacheSchema.LAG_ISSUES_STREAK_SECONDS).getAsInt());
    }
}
