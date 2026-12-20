package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R51 T5e-3 (D30): {@code OpsStores.withoutCounter} picks the no-counter twin by what the store is, with no
 * {@code instanceof Sqlite*} in the registry. Behaviour is the same as before for every store kind.
 */
class OpsStoresWithoutCounterTest {

    @TempDir
    Path dir;

    private SqliteWriter writer;

    @AfterEach
    void closeWriter() throws Exception {
        if (writer != null) {
            StorageTestHooks.closeWriter(writer);
        }
    }

    @Test
    void aSqliteStoreGivesAnUnsequencedTwinOverTheSameData() throws Exception {
        Connection c = SqliteTestSupport.openFile(dir.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        writer = new SqliteWriter(c, SqliteTestSupport.loadRealDriver());
        writer.start();
        SqliteOpsStore store = SqliteOpsStore.open(writer, dir.resolve("state.json"));
        OpsStore twin = OpsStores.withoutCounter(store);
        assertNotSame(store, twin);
        twin.save(s -> {
            assertFalse(s.sequenced());
            s.document().addProperty("viaTwin", 1);
        });
        assertTrue(store.readDocument().has("viaTwin"));
        store.save(s -> assertTrue(s.sequenced()));
    }

    @Test
    void aMemoryStoreThatCountsThroughStateGivesAnUnsequencedTwin() throws Exception {
        InMemoryOpsStore store = InMemoryOpsStore.seeded(new JsonObject(), dir.resolve("state.json"));
        OpsStore twin = OpsStores.withoutCounter(store);
        assertNotSame(store, twin);
        twin.save(s -> {
            assertFalse(s.sequenced());
            s.document().addProperty("viaTwin", 1);
        });
        assertTrue(store.readDocument().has("viaTwin"));
    }

    @Test
    void aMemoryStoreWithNoCounterAndAJsonStoreComeBackAsTheyAre() {
        InMemoryOpsStore plain = new InMemoryOpsStore();
        assertSame(plain, OpsStores.withoutCounter(plain));
        JsonOpsStore json = new JsonOpsStore(dir.resolve("ops-cache.json"), dir.resolve("state.json"));
        assertSame(json, OpsStores.withoutCounter(json));
    }
}
