package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R49 T5, spec 3.3: a store's lock guards the in-memory swap only; rule evaluation runs outside it. */
class TickSafetyTest {

    @TempDir
    Path temp;

    @AfterEach
    void clearHook() {
        OpsCacheWriter.duringEvalForTest = null;
    }

    /** Runs {@code body} on another thread and says whether it finished within the wait. No sleeping. */
    private static boolean finishesWithin(Runnable body, long millis) throws InterruptedException {
        Thread t = new Thread(body, "tick-safety-probe");
        t.setDaemon(true);
        t.start();
        t.join(millis);
        return !t.isAlive();
    }

    @Test
    void storeLockNotHeldDuringEval() throws Exception {
        InMemoryOpsStore store = new InMemoryOpsStore();
        IssueSuppressionStore none = IssueSuppressionStore.load(temp.resolve("s.json"), "", "");
        AtomicInteger probes = new AtomicInteger();
        AtomicInteger saved = new AtomicInteger();
        OpsCacheWriter.duringEvalForTest = () -> {
            if (probes.incrementAndGet() > 1) {
                return; // the pass that runs again after the swap missed has nothing to prove
            }
            // Another writer saving while the evaluation runs: with the lock held this waits, and the join times out.
            boolean done = false;
            try {
                done = finishesWithin(() -> {
                    try {
                        store.save(save -> save.document().addProperty("other_writer", true));
                        saved.incrementAndGet();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }, 2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            assertTrue(done, "a save by another writer must not wait for the evaluation");
        };

        JsonObject result = OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, none, null);

        assertTrue(probes.get() >= 1, "the evaluation ran");
        assertEquals(1, saved.get(), "the other writer's save finished while the evaluation ran");
        assertTrue(store.readDocument().has("other_writer"), "the other writer's change was not lost");
        assertFalse(result == null);
    }

    @Test
    void aChangeDuringEvalMakesThePassRunAgainOnTheNewDocument() throws Exception {
        InMemoryOpsStore store = new InMemoryOpsStore();
        IssueSuppressionStore none = IssueSuppressionStore.load(temp.resolve("s2.json"), "", "");
        AtomicInteger runs = new AtomicInteger();
        OpsCacheWriter.duringEvalForTest = () -> {
            if (runs.incrementAndGet() == 1) {
                try {
                    store.save(save -> save.document().addProperty("acked_meanwhile", true));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };

        OpsCacheWriter.refreshIssuesLive(store, true, 7.0, null, 48.0, none, null);

        assertEquals(2, runs.get(), "the stale pass is thrown away and run again");
        assertTrue(store.readDocument().has("acked_meanwhile"), "a concurrent change is never wiped");
    }
}
