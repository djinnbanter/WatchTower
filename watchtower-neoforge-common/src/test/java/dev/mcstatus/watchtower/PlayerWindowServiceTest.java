package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerWindowServiceTest {

    private static final Instant T0 = Instant.parse("2026-11-21T12:00:00Z");

    private final AtomicReference<Instant> clock = new AtomicReference<>(T0);
    private final AtomicInteger calls = new AtomicInteger();

    private static JsonObject stats(int unique) {
        JsonObject o = new JsonObject();
        o.addProperty("unique_players", unique);
        return o;
    }

    private PlayerWindowService direct(java.util.function.Function<dev.mcstatus.watchtower.runtime.ServerContext, JsonObject> scan) {
        return new PlayerWindowService(scan, clock::get, Runnable::run);
    }

    @Test
    void firstCallBeforeScanHasNoStats() {
        AtomicReference<Runnable> held = new AtomicReference<>();
        PlayerWindowService svc = new PlayerWindowService(s -> stats(1), clock::get, held::set);
        assertTrue(svc.latest(null).isEmpty());
        assertNotNull(held.get());
        held.get().run();
        assertTrue(svc.latest(null).isPresent());
    }

    @Test
    void secondCallWithin600sDoesNotRescan() {
        PlayerWindowService svc = direct(s -> {
            calls.incrementAndGet();
            return stats(2);
        });
        assertTrue(svc.latest(null).isPresent());
        clock.set(T0.plusSeconds(599));
        assertTrue(svc.latest(null).isPresent());
        assertEquals(1, calls.get());
    }

    @Test
    void rescanAfter600s() {
        PlayerWindowService svc = direct(s -> {
            calls.incrementAndGet();
            return stats(2);
        });
        svc.latest(null);
        clock.set(T0.plusSeconds(601));
        svc.latest(null);
        assertEquals(2, calls.get());
    }

    @Test
    void failedScanKeepsLastResult() {
        PlayerWindowService svc = direct(s -> {
            if (calls.incrementAndGet() == 2) {
                throw new IllegalStateException("boom");
            }
            return stats(7);
        });
        PlayerWindowService.Result first = svc.latest(null).orElseThrow();
        clock.set(T0.plusSeconds(700));
        Optional<PlayerWindowService.Result> again = svc.latest(null);
        assertEquals(2, calls.get());
        assertEquals(7, again.orElseThrow().stats().get("unique_players").getAsInt());
        assertEquals(first.computedAt(), again.get().computedAt());
    }

    @Test
    void addToDoesNotWaitForScan() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        PlayerWindowService svc = new PlayerWindowService(s -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return stats(4);
        }, clock::get, r -> new Thread(r).start());
        JsonObject roster = new JsonObject();
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> svc.addTo(roster, null));
        assertFalse(roster.has("window_stats"));
        assertFalse(roster.has("window_stats_at"));
        release.countDown();
    }

    @Test
    void playersPayloadCarriesWindowStats() {
        PlayerWindowService svc = direct(s -> stats(3));
        JsonObject roster = new JsonObject();
        svc.addTo(roster, null);
        assertEquals(3, roster.getAsJsonObject("window_stats").get("unique_players").getAsInt());
        assertEquals(T0, Instant.parse(roster.get("window_stats_at").getAsString()));
    }

    @Test
    void resetForStopClearsResult() {
        AtomicReference<Runnable> held = new AtomicReference<>();
        PlayerWindowService svc = new PlayerWindowService(s -> {
            calls.incrementAndGet();
            return stats(3);
        }, clock::get, r -> {
            held.set(r);
        });
        svc.latest(null);
        held.get().run();
        assertTrue(svc.latest(null).isPresent());
        assertEquals(1, calls.get());

        svc.resetForStop();
        held.set(null);
        assertTrue(svc.latest(null).isEmpty());
        assertNotNull(held.get());
        held.get().run();
        assertEquals(2, calls.get());
    }

    @Test
    void scanFinishingAfterResetDoesNotWriteStaleResult() {
        AtomicReference<Runnable> held = new AtomicReference<>();
        PlayerWindowService svc = new PlayerWindowService(s -> stats(9), clock::get, held::set);
        svc.latest(null);
        svc.resetForStop();
        held.get().run();
        assertTrue(svc.latest(null).isEmpty());
    }

    @Test
    void refusedStartReleasesScanningFlag() {
        AtomicInteger runs = new AtomicInteger();
        PlayerWindowService svc = new PlayerWindowService(s -> stats(5), clock::get, r -> {
            if (runs.incrementAndGet() == 1) {
                throw new java.util.concurrent.RejectedExecutionException("refused");
            }
            r.run();
        });
        assertTrue(svc.latest(null).isEmpty());
        clock.set(T0.plusSeconds(601));
        assertTrue(svc.latest(null).isPresent());
        assertEquals(2, runs.get());
    }
}
