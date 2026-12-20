package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InMemoryOpsStoreSeededTest {

    @TempDir
    Path dir;

    private Path statePath;

    @AfterEach
    void unbind() {
        if (statePath != null) {
            StateStores.unbind(statePath);
        }
    }

    private InMemoryStateStore bindState(int seq) {
        statePath = dir.resolve("state.json");
        JsonObject state = new JsonObject();
        state.addProperty("ops_cache_seq", seq);
        InMemoryStateStore store = InMemoryStateStore.seeded(state);
        StateStores.bind(statePath, store);
        return store;
    }

    @Test
    void seededStoreCountsThroughState() throws Exception {
        InMemoryStateStore state = bindState(812);
        JsonObject seed = new JsonObject();
        seed.addProperty("kept", 1);
        InMemoryOpsStore store = new InMemoryOpsStore(seed, statePath);
        AtomicInteger bumped = new AtomicInteger();
        store.save(s -> {
            assertTrue(s.sequenced());
            bumped.set(s.bumpSeq());
        });
        assertEquals(813, bumped.get());
        assertEquals(813, state.read().get("ops_cache_seq").getAsInt());
        assertEquals(1, store.readDocument().get("kept").getAsInt());
    }

    @Test
    void withoutCounterSharesTheDocumentButHasNoCounter() throws Exception {
        bindState(10);
        InMemoryOpsStore store = new InMemoryOpsStore(new JsonObject(), statePath);
        OpsStore plain = store.withoutCounter();
        plain.save(s -> {
            assertFalse(s.sequenced());
            assertThrows(IllegalStateException.class, s::bumpSeq);
            s.document().addProperty("x", 1);
        });
        assertEquals(1, store.readDocument().get("x").getAsInt());
        assertEquals(1, plain.readDocument().get("x").getAsInt());
    }

    @Test
    void opsStoresHandsOutTheNoCounterViewForANullStatePath() throws Exception {
        bindState(10);
        Path opsPath = dir.resolve("ops-cache.json");
        InMemoryOpsStore store = new InMemoryOpsStore(new JsonObject(), statePath);
        OpsStores.bind(opsPath, store);
        try {
            OpsStore plain = OpsStores.at(opsPath, null);
            plain.save(s -> assertFalse(s.sequenced()));
            OpsStores.at(opsPath, statePath).save(s -> assertTrue(s.sequenced()));
        } finally {
            OpsStores.unbind(opsPath);
        }
    }
}
