package dev.mcstatus.watchtower.core.ops;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.SqliteStateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.SqliteOpsDao;
import dev.mcstatus.watchtower.core.storage.SqliteStateDao;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/** The golden cases against the SQLite store: same recorded text as the JSON file store. */
class SqliteOpsCacheGoldenTest extends OpsCacheGoldenCases {

    private static final Gson COMPACT = new GsonBuilder().create();
    private static final long JOB_TIMEOUT_MS = 30_000L;
    private static final long STARTED_GRACE_MS = 10_000L;

    private SqliteStoreFixture fixture;
    private SqliteStateStore stateStore;
    private final Map<Path, SqliteOpsStore> stores = new HashMap<>();
    private String seededText;
    private String seededStateText;

    /** Binds the state store before a case runs, so no caller is handed a JSON store for the state path. */
    @BeforeEach
    void bindState() throws Exception {
        writer();
    }

    @AfterEach
    void closeAll() throws Exception {
        closeStores();
        StateStores.unbind(state);
        if (stateStore != null) {
            stateStore.close();
        }
        if (fixture != null) {
            fixture.close();
        }
    }

    private SqliteWriter writer() throws Exception {
        if (fixture == null) {
            fixture = SqliteStoreFixture.open(temp);
            stateStore = SqliteStateStore.open(fixture.writer());
            StateStores.bind(state, stateStore);
        }
        return fixture.writer();
    }

    private void closeStores() {
        stores.values().forEach(SqliteOpsStore::close);
        stores.clear();
    }

    @Override
    protected OpsStore store(Path statePath) throws IOException {
        try {
            SqliteWriter w = writer();
            // Production binds one store and hands the counter-less view to callers with no state path.
            Path key = statePath != null ? statePath : state;
            SqliteOpsStore found = stores.get(key);
            if (found == null) {
                found = SqliteOpsStore.open(w, key);
                stores.put(key, found);
            }
            return statePath == null ? found.withoutCounter() : found;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    @Override
    protected void seedOps(String renderedOpsText) throws IOException {
        seededText = renderedOpsText;
        JsonObject doc = JsonParser.parseString(renderedOpsText).getAsJsonObject();
        String nowIso = Instant.now().toString();
        try {
            SqliteWriter w = writer();
            w.submitJob(() -> {
                SqliteOpsDao.writeDocument(w.connectionOnWriter(), doc, nowIso);
                return null;
            }).await(JOB_TIMEOUT_MS, STARTED_GRACE_MS);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
        closeStores();
    }

    @Override
    protected String actualOpsText() throws IOException {
        try {
            assertFalse(Files.exists(ops), "SQLite mode must not write ops-cache.json");
            SqliteWriter w = writer();
            boolean hasRows = w.submitJob(() -> SqliteOpsDao.hasOpsRows(w.connectionOnWriter()))
                    .await(JOB_TIMEOUT_MS, STARTED_GRACE_MS);
            if (!hasRows) {
                return "<ABSENT>";
            }
            SqliteOpsStore fresh = SqliteOpsStore.open(w, null);
            try {
                JsonObject read = fresh.readDocument();
                if (seededText != null && unchangedFromSeed(read)) {
                    return mask(seededText);
                }
                return mask(JsonOpsStore.GSON.toJson(read) + System.lineSeparator());
            } finally {
                fresh.close();
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    /**
     * A save that changes nothing leaves the JSON file as the seed wrote it, so its golden holds the seed
     * text; the database has no file to leave alone. Same members in the same order counts as unchanged.
     */
    private boolean unchangedFromSeed(JsonObject read) {
        String seeded = COMPACT.toJson(JsonParser.parseString(seededText));
        return seeded.equals(COMPACT.toJson(read));
    }

    @Override
    protected void seedState(String renderedStateText) throws IOException {
        seededStateText = renderedStateText;
        JsonObject doc = JsonParser.parseString(renderedStateText).getAsJsonObject();
        try {
            writer();
            stateStore.write(doc);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    @Override
    protected String actualStateText() throws IOException {
        try {
            assertFalse(Files.exists(state), "SQLite mode must not write the state file");
            SqliteWriter w = writer();
            boolean hasRows = w.submitJob(() -> SqliteStateDao.hasRows(w.connectionOnWriter()))
                    .await(JOB_TIMEOUT_MS, STARTED_GRACE_MS);
            if (!hasRows) {
                return "<ABSENT>";
            }
            JsonObject read = stateStore.read();
            if (seededStateText != null
                    && COMPACT.toJson(JsonParser.parseString(seededStateText)).equals(COMPACT.toJson(read))) {
                return mask(seededStateText);
            }
            return mask(read.toString() + System.lineSeparator());
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }
}
