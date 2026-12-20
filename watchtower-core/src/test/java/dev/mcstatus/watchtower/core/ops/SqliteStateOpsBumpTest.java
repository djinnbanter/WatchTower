package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.SqliteStateStore;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SqliteStateOpsBumpTest {

    @TempDir
    Path dir;

    private SqliteStoreFixture fixture;
    private Path statePath;

    @BeforeEach
    void setUp() throws Exception {
        fixture = SqliteStoreFixture.open(dir);
        statePath = dir.resolve(".watchtower-state.json");
    }

    @AfterEach
    void tearDown() throws Exception {
        StateStores.unbind(statePath);
        fixture.close();
    }

    @Test
    void opsCacheSeqBumpIsItsOwnCommit() throws Exception {
        StateStores.bind(statePath, SqliteStateStore.open(fixture.writer()));
        SqliteOpsStore ops = SqliteOpsStore.open(fixture.writer(), statePath);
        ops.save(s -> {
            s.bumpSeq();
            s.document().addProperty("note", "first");
        });
        assertEquals(1, StateStores.at(statePath).read().get("ops_cache_seq").getAsInt());

        ops.setBeforeApplyForTest(() -> {
            throw new java.sql.SQLException("disk full");
        });
        assertThrows(IOException.class, () -> ops.save(s -> {
            s.bumpSeq();
            s.document().addProperty("note", "second");
        }));

        JsonObject reopened = SqliteStateStore.open(fixture.writer()).read();
        assertEquals(2, reopened.get("ops_cache_seq").getAsInt());
        assertEquals(2, StateManager.incrementOpsCacheSeq(statePath) - 1);
    }
}
