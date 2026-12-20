package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RulebookServiceTest {

    /** A swap installs its book as the live text; give the next test the built-in text again. */
    @AfterEach
    void resetLiveText() {
        RulebookText.install(null);
    }

    private static Rulebook book(String id) {
        return new Rulebook(id, "1", List.of(), Map.of(), Map.of(), Map.of(), Set.of());
    }

    private static Facts noFacts() {
        return Facts.builder(FactCatalogue.builtin()).build();
    }

    @Test
    void swapThenCurrentReturnsTheNewBook() {
        RulebookService svc = new RulebookService(book("first"));
        assertEquals("first", svc.current().id());
        Rulebook next = book("second");
        svc.swap(next);
        assertSame(next, svc.current());
    }

    @Test
    void swapRejectsNull() {
        RulebookService svc = new RulebookService(book("first"));
        assertThrows(IllegalArgumentException.class, () -> svc.swap(null));
        assertEquals("first", svc.current().id());
    }

    @Test
    void builtinLoadsTheBundleFromTheClasspath() {
        RulebookService svc = RulebookService.builtin();
        assertNotNull(svc.current());
        RunResult r = svc.run(noFacts());
        assertTrue(r.findings().isEmpty());
        assertFalse(r.partial());
    }

    @Test
    void readerNeverSeesANullBookWhileSwapsHappen() throws Exception {
        final int readers = 3;
        final int swaps = 100;
        Set<String> known = new java.util.HashSet<>();
        for (int i = 0; i <= swaps; i++) {
            known.add("b" + i);
        }
        RulebookService svc = new RulebookService(book("b0"));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Facts facts = noFacts();
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean swapping = new java.util.concurrent.atomic.AtomicBoolean(true);
        List<Thread> threads = new java.util.ArrayList<>();
        for (int t = 0; t < readers; t++) {
            Thread reader = new Thread(() -> {
                try {
                    start.await();
                    // 1,000 runs at least, and keep reading until the last swap is done.
                    for (int i = 0; i < 1000 || swapping.get(); i++) {
                        Rulebook seen = svc.current();
                        if (seen == null) {
                            throw new IllegalStateException("null book at read " + i);
                        }
                        if (!known.contains(seen.id())) {
                            throw new IllegalStateException("unknown book id " + seen.id());
                        }
                        if (svc.run(facts) == null) {
                            throw new IllegalStateException("null result at run " + i);
                        }
                    }
                } catch (Throwable e) {
                    failure.compareAndSet(null, e);
                }
            });
            threads.add(reader);
            reader.start();
        }
        start.countDown();
        for (int i = 1; i <= swaps; i++) {
            svc.swap(book("b" + i));
            if (i % 10 == 0) {
                Thread.yield();
            }
        }
        swapping.set(false);
        for (Thread reader : threads) {
            reader.join(30_000);
            assertFalse(reader.isAlive(), "a reader did not finish");
        }
        assertNull(failure.get());
        assertEquals("b" + swaps, svc.current().id());
    }
}
