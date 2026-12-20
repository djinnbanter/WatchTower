package dev.mcstatus.watchtower.core.util;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ServerThreadTest {

    @AfterEach
    void unbind() {
        ServerThread.unbind();
    }

    @Test
    void unboundIsFalse() throws Exception {
        ServerThread.unbind();
        assertFalse(ServerThread.isCurrent());

        // A thread named like the game's server thread is not the server thread unless bound.
        AtomicReference<Boolean> named = new AtomicReference<>();
        Thread t = new Thread(() -> named.set(ServerThread.isCurrent()), "Server thread");
        t.start();
        t.join();
        assertFalse(named.get());
    }

    @Test
    void boundThreadIsCurrent() throws Exception {
        ServerThread.bind(Thread.currentThread());
        assertTrue(ServerThread.isCurrent());

        ServerThread.unbind();
        assertFalse(ServerThread.isCurrent());
    }

    @Test
    void otherThreadNot() throws Exception {
        ServerThread.bind(Thread.currentThread());
        AtomicReference<Boolean> other = new AtomicReference<>();
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread t = new Thread(() -> {
            try {
                other.set(ServerThread.isCurrent());
            } catch (Throwable e) {
                err.set(e);
            }
        }, "Server thread");
        t.start();
        t.join();
        assertNull(err.get());
        assertFalse(other.get());
        assertTrue(ServerThread.isCurrent());
    }
}
