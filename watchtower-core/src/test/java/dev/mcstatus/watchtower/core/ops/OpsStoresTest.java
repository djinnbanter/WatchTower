package dev.mcstatus.watchtower.core.ops;


import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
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

    SqliteWriter writer;
    final List<String> warnings = new ArrayList<>();
    final Logger logger = Logger.getLogger(OpsStores.class.getName());
    final Handler capture = new Handler() {
        @Override
        public void publish(LogRecord r) {
            if (r.getLevel() == Level.WARNING) {
                String msg = r.getMessage();
                Object[] params = r.getParameters();
                if (params != null) {
                    for (int i = 0; i < params.length; i++) {
                        msg = msg.replace("{" + i + "}", String.valueOf(params[i]));
                    }
                }
                warnings.add(msg);
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    @BeforeEach
    void captureLog() {
        logger.addHandler(capture);
    }

    @AfterEach
    void unbindAll() throws Exception {
        logger.removeHandler(capture);
        for (Path p : bound) {
            OpsStores.unbind(p);
        }
        OpsStores.unbind(ops);
        if (writer != null) {
            StorageTestHooks.closeWriter(writer);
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
    void bindServerBindsTheForServerPath() {
        InMemoryOpsStore memory = new InMemoryOpsStore();
        OpsStores.bindServer(temp, memory);
        try {
            assertSame(memory, OpsStores.forServer(temp, WatchtowerFiles.state(temp)));
        } finally {
            OpsStores.unbindServer(temp);
        }
        assertTrue(OpsStores.forServer(temp, WatchtowerFiles.state(temp)) instanceof JsonOpsStore);
    }

    private SqliteOpsStore openSqlite() throws Exception {
        Connection c = SqliteTestSupport.openFile(temp.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        writer = new SqliteWriter(c, SqliteTestSupport.loadRealDriver());
        writer.start();
        return SqliteOpsStore.open(writer, state);
    }

    @Test
    void nullStatePathGivesUnsequencedViewOfBoundStore() throws Exception {
        SqliteOpsStore sqlite = openSqlite();
        bind(ops, sqlite);

        OpsStore view = OpsStores.at(ops, null);

        assertNotSame(sqlite, view);
        view.save(save -> {
            assertFalse(save.sequenced());
            save.document().addProperty("probe", "x");
        });
        assertEquals("x", sqlite.readSection("probe").getAsString());
    }

    @Test
    void defaultStatePathGivesBoundStore() throws Exception {
        SqliteOpsStore sqlite = openSqlite();
        bind(ops, sqlite);

        assertSame(sqlite, OpsStores.at(ops, state));
    }

    @Test
    void nullStatePathOnNonSqliteBoundStoreGivesTheBoundStore() {
        InMemoryOpsStore memory = new InMemoryOpsStore();
        bind(ops, memory);

        assertSame(memory, OpsStores.at(ops, null));
    }

    @Test
    void bindWarnsWhenJsonStoreWasHandedOutFirst() {
        OpsStores.at(ops, state);

        bind(ops, new InMemoryOpsStore());

        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("An ops store was handed out for "));
        assertTrue(warnings.get(0).contains("before SQLite was bound."));
    }

    @Test
    void bindWarnsOnlyOnceForOneHandOut() {
        OpsStores.at(ops, state);

        bind(ops, new InMemoryOpsStore());
        bind(ops, new InMemoryOpsStore());

        assertEquals(1, warnings.size());
    }

    @Test
    void bindWithoutEarlierUseDoesNotWarn() {
        bind(ops, new InMemoryOpsStore());

        assertTrue(warnings.isEmpty());
    }

    @Test
    void unbindForgetsAnEarlierHandOut() {
        OpsStores.at(ops, state);
        OpsStores.unbind(ops);

        bind(ops, new InMemoryOpsStore());

        assertTrue(warnings.isEmpty());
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
