package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.StorageStoppedException;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R51 T5a (D26, D31): the state helpers reach the state document through the storage handle that owns the path.
 * They keep their Path API, follow a rebind to memory, and refuse once the handle is closed instead of building a
 * JSON store (M9, M-A).
 */
class StateManagerHandleTest {

    @TempDir
    Path server;

    private StorageHandle handle;

    @AfterEach
    void closeHandle() {
        if (handle != null) {
            handle.close();
        }
    }

    /** A state store that is neither a copyable SQLite store nor a memory one, so a rebind starts memory empty. */
    private static final class CountingStore implements StateStore {
        final InMemoryStateStore inner = new InMemoryStateStore();
        final AtomicInteger writes = new AtomicInteger();

        @Override
        public JsonObject read() throws IOException {
            return inner.read();
        }

        @Override
        public void write(JsonObject state) throws IOException {
            writes.incrementAndGet();
            inner.write(state);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    @Test
    void helpersFollowARebindToMemoryAndNeverTouchTheOldStore() throws Exception {
        Path state = WatchtowerFiles.state(server);
        handle = StorageHandles.of(server);
        CountingStore before = new CountingStore();
        handle.install(Kind.STATE, before);

        StateManager.setLagBreachStreak(state, 2);
        assertEquals(2, StateManager.getLagBreachStreak(state));
        assertEquals(1, before.writes.get());

        handle.rebindToMemory(new StorageHandle.RebindListener() {
        });

        StateManager.setLagBreachStreak(state, 5);
        StateManager.batch(state, e -> e.setLagHealthyStreak(7));
        assertEquals(5, StateManager.getLagBreachStreak(state), "the call after the rebind reads the memory store");
        assertEquals(7, StateManager.getLagHealthyStreak(state));
        assertEquals(1, before.writes.get(), "the replaced store gets no more writes");
        assertFalse(Files.exists(state), "a memory world writes no state file");
    }

    @Test
    void aClosedHandleRefusesEveryHelperAndWritesNoFile() throws Exception {
        Path state = WatchtowerFiles.state(server);
        handle = StorageHandles.of(server);
        handle.close();

        assertThrows(StorageStoppedException.class, () -> StateManager.loadStateObject(state));
        assertThrows(StorageStoppedException.class, () -> StateManager.setLagBreachStreak(state, 1));
        assertThrows(StorageStoppedException.class, () -> StateManager.batch(state, e -> e.setLagBreachStreak(1)));
        assertThrows(StorageStoppedException.class, () -> StateManager.writeStateObject(state, new JsonObject()));
        assertFalse(Files.exists(state), "a stopped world must not make a state file (M9)");
        assertFalse(Files.exists(state.getParent()), "nor its folder");
    }

    @Test
    void reopeningTheWorldClearsTheRefusal() throws Exception {
        Path state = WatchtowerFiles.state(server);
        handle = StorageHandles.of(server);
        handle.close();
        assertThrows(StorageStoppedException.class, () -> StateManager.loadStateObject(state));

        handle = StorageHandles.of(server);
        StateManager.setLagBreachStreak(state, 4);
        assertEquals(4, StateManager.getLagBreachStreak(state));
        assertTrue(Files.exists(state), "a JSON world on a fresh handle saves to its file again");
    }

    @Test
    void aPathNoHandleOwnsStillWorksAsBefore() throws Exception {
        Path loose = server.resolve("loose").resolve(".watchtower-state.json");
        StateManager.setLagBreachStreak(loose, 3);
        assertEquals(3, StateManager.getLagBreachStreak(loose));
        assertTrue(Files.exists(loose));
    }
}
