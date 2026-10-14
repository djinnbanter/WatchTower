package dev.mcstatus.watchtower.core.ops;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.StateManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where a caller gets its store from, and how a test swaps one in. */
class OpsStoresTest {

    @TempDir
    Path temp;

    Path ops;
    Path state;
    final List<Path> bound = new ArrayList<>();

    @BeforeEach
    void paths() {
        ops = temp.resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        state = temp.resolve(WatchtowerFiles.STATE_FILENAME);
    }

    @AfterEach
    void unbindAll() {
        for (Path p : bound) {
            OpsStores.unbind(p);
        }
    }

    private void bind(Path path, OpsStore store) {
        bound.add(path);
        OpsStores.bind(path, store);
    }

    @Test
    void unboundPathGivesAJsonStoreOnThatFile() throws Exception {
        OpsStore store = OpsStores.at(ops, state);
        store.save(s -> {
            s.bumpSeq();
            s.document().addProperty("x", 1);
        });
        assertTrue(Files.exists(ops));
        assertEquals(1, StateManager.loadStateObject(state).get("ops_cache_seq").getAsInt());
    }

    @Test
    void forServerUsesTheStandardFiles() throws Exception {
        OpsStores.forServer(temp).save(s -> {
            s.bumpSeq();
            s.document().addProperty("x", 1);
        });
        assertTrue(Files.exists(WatchtowerFiles.opsCache(temp)));
        assertEquals(1, StateManager.loadStateObject(WatchtowerFiles.state(temp)).get("ops_cache_seq").getAsInt());
    }

    @Test
    void forServerWithStatePathBumpsThatFile() throws Exception {
        Path custom = temp.resolve("custom-state.json");
        OpsStores.forServer(temp, custom).save(s -> {
            s.bumpSeq();
            s.document().addProperty("x", 1);
        });
        assertTrue(Files.exists(WatchtowerFiles.opsCache(temp)));
        assertEquals(1, StateManager.loadStateObject(custom).get("ops_cache_seq").getAsInt());
        assertFalse(Files.exists(WatchtowerFiles.state(temp)));
    }

    @Test
    void boundStoreIsReturnedAndNoFileIsWritten() throws Exception {
        InMemoryOpsStore memory = new InMemoryOpsStore();
        bind(ops, memory);

        OpsStore found = OpsStores.at(ops, state);
        assertSame(memory, found);
        found.save(s -> {
            s.bumpSeq();
            s.document().addProperty("x", 1);
        });
        assertEquals(1, memory.seq());
        assertFalse(Files.exists(ops));
        assertFalse(Files.exists(state));
        try (Stream<Path> files = Files.list(temp)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void bindingIsKeyedByNormalisedAbsolutePath() {
        InMemoryOpsStore memory = new InMemoryOpsStore();
        bind(temp.resolve(".").resolve(WatchtowerFiles.OPS_CACHE_FILENAME), memory);

        assertSame(memory, OpsStores.at(ops, state));
    }

    @Test
    void unbindRestoresTheJsonStore() {
        InMemoryOpsStore memory = new InMemoryOpsStore();
        bind(ops, memory);
        assertSame(memory, OpsStores.at(ops, state));

        OpsStores.unbind(ops);

        OpsStore after = OpsStores.at(ops, state);
        assertNotSame(memory, after);
        assertTrue(after instanceof JsonOpsStore);
    }
}
