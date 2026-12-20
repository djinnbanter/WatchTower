package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.SqliteStateDao;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import dev.mcstatus.watchtower.core.storage.StorageBusyException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteStateStoreTest {

    @TempDir
    Path dir;

    private SqliteStoreFixture fixture;

    @BeforeEach
    void setUp() throws Exception {
        fixture = SqliteStoreFixture.open(dir);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (fixture != null) {
            fixture.close();
        }
    }

    private SqliteStateStore open() throws IOException {
        return SqliteStateStore.open(fixture.writer());
    }

    private static List<String> keys(JsonObject o) {
        return new ArrayList<>(o.keySet());
    }

    private String updatedAt(String section) throws Exception {
        try (Connection c = fixture.readConnection();
                PreparedStatement ps = c.prepareStatement("SELECT updated_at FROM state_sections WHERE section = ?")) {
            ps.setString(1, section);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection c = fixture.readConnection(); Statement st = c.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    @Test
    void emptyDatabaseReadsEmptyObject() throws Exception {
        assertEquals(new JsonObject(), open().read());
    }

    @Test
    void onlyChangedKeysAreWritten() throws Exception {
        SqliteStateStore store = open();
        JsonObject doc = new JsonObject();
        doc.addProperty("a", 1);
        doc.addProperty("b", 2);
        store.write(doc);
        String aBefore = updatedAt("a");
        Thread.sleep(20);
        doc.addProperty("b", 3);
        store.write(doc);
        assertEquals(aBefore, updatedAt("a"));
        assertTrue(java.time.Instant.parse(updatedAt("b")).isAfter(java.time.Instant.parse(aBefore)));
        assertEquals(3, open().read().get("b").getAsInt());
    }

    @Test
    void removedKeyIsDeleted() throws Exception {
        SqliteStateStore store = open();
        JsonObject doc = new JsonObject();
        doc.addProperty("a", 1);
        doc.addProperty("b", 2);
        store.write(doc);
        doc.remove("a");
        store.write(doc);
        assertEquals(null, updatedAt("a"));
        JsonObject reopened = open().read();
        assertEquals(List.of("b"), keys(reopened));
    }

    @Test
    void keyOrderAndNullMemberSurviveReopen() throws Exception {
        SqliteStateStore store = open();
        JsonObject doc = new JsonObject();
        doc.addProperty("zeta", 1);
        doc.add("nullable", JsonNull.INSTANCE);
        doc.addProperty("alpha", 2);
        store.write(doc);
        JsonObject reopened = open().read();
        assertEquals(List.of("zeta", "nullable", "alpha"), keys(reopened));
        assertTrue(reopened.has("nullable"));
        assertTrue(reopened.get("nullable").isJsonNull());
        assertFalse(reopened.has(SqliteStateDao.KEY_ORDER));
    }

    @Test
    void removedThenReAddedKeyGoesLast() throws Exception {
        SqliteStateStore store = open();
        JsonObject doc = new JsonObject();
        doc.addProperty("a", 1);
        doc.addProperty("b", 2);
        doc.addProperty("c", 3);
        store.write(doc);
        doc.remove("a");
        store.write(doc);
        assertEquals(List.of("b", "c"), keys(open().read()));
        doc.addProperty("a", 1);
        store.write(doc);
        assertEquals(List.of("b", "c", "a"), keys(store.read()));
        assertEquals(List.of("b", "c", "a"), keys(open().read()));
    }

    @Test
    void everyValueTypeRoundTrips() throws Exception {
        SqliteStateStore store = open();
        JsonObject doc = new JsonObject();
        JsonObject obj = new JsonObject();
        obj.addProperty("k", "v");
        obj.add("inner_null", JsonNull.INSTANCE);
        doc.add("object", obj);
        JsonArray arr = new JsonArray();
        arr.add(1);
        arr.add("x");
        doc.add("array", arr);
        doc.addProperty("string_number", "3");
        doc.addProperty("number", 3);
        doc.addProperty("flag", true);
        doc.add("nothing", JsonNull.INSTANCE);
        store.write(doc);
        JsonObject reopened = open().read();
        assertEquals(doc, reopened);
        assertTrue(reopened.get("string_number").getAsJsonPrimitive().isString());
        assertTrue(reopened.get("number").getAsJsonPrimitive().isNumber());
        assertTrue(reopened.get("object").getAsJsonObject().has("inner_null"));
        assertEquals(keys(doc), keys(reopened));
    }

    @Test
    void corruptRowIsSkippedAndKept() throws Exception {
        SqliteStateStore store = open();
        JsonObject doc = new JsonObject();
        doc.addProperty("good", 1);
        doc.addProperty("tps_samples", 2);
        store.write(doc);
        execute("UPDATE state_sections SET payload = '{not json' WHERE section = 'tps_samples'");

        List<String> messages = new ArrayList<>();
        Logger logger = Logger.getLogger(SqliteStateStore.class.getName());
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel().intValue() >= Level.WARNING.intValue()) {
                    messages.add(new java.text.MessageFormat(r.getMessage()).format(r.getParameters()));
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        JsonObject reopened;
        try {
            reopened = open().read();
        } finally {
            logger.removeHandler(handler);
        }
        assertEquals(List.of("good"), keys(reopened));
        assertEquals(List.of("WatchTower could not read the saved state section tps_samples record and left it out."
                + " It is still in the database."), messages);
        assertEquals("{not json", payload("tps_samples"));
    }

    @Test
    void corruptKeyOrderLogsOnce() throws Exception {
        SqliteStateStore store = open();
        JsonObject doc = new JsonObject();
        doc.addProperty("zebra", 1);
        doc.addProperty("apple", 2);
        store.write(doc);
        execute("UPDATE state_sections SET payload = '{not json' WHERE section = '#key_order'");

        List<String> messages = new ArrayList<>();
        Logger logger = Logger.getLogger(dev.mcstatus.watchtower.core.storage.SqliteStateDao.class.getName());
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel().intValue() >= Level.WARNING.intValue()) {
                    messages.add(r.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        JsonObject reopened;
        try {
            reopened = open().read();
        } finally {
            logger.removeHandler(handler);
        }
        assertEquals(List.of("apple", "zebra"), keys(reopened));
        assertEquals(List.of("WatchTower could not read the saved key order for the state record,"
                + " so keys are in database order."), messages);
    }

    private String payload(String section) throws Exception {
        try (Connection c = fixture.readConnection();
                PreparedStatement ps = c.prepareStatement("SELECT payload FROM state_sections WHERE section = ?")) {
            ps.setString(1, section);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    @Test
    void timedOutWriteLeavesMemoryAndDatabase() throws Exception {
        SqliteStateStore store = open();
        JsonObject doc = new JsonObject();
        doc.addProperty("a", 1);
        store.write(doc);
        fixture.writer().setSubmitTimeoutMs(100);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        fixture.writer().submitJob(() -> {
            started.countDown();
            release.await(30, TimeUnit.SECONDS);
            return null;
        });
        assertTrue(started.await(10, TimeUnit.SECONDS));
        JsonObject next = doc.deepCopy();
        next.addProperty("a", 2);
        try {
            assertThrows(StorageBusyException.class, () -> store.write(next));
        } finally {
            release.countDown();
        }
        fixture.writer().submitJob(() -> null).done().get(10, TimeUnit.SECONDS);
        assertEquals(1, store.read().get("a").getAsInt());
        assertEquals(doc, open().read());
    }

    @Test
    void writeAfterCloseFails() throws Exception {
        SqliteStateStore store = open();
        JsonObject doc = new JsonObject();
        doc.addProperty("a", 1);
        store.write(doc);
        store.close();
        doc.addProperty("a", 2);
        IOException e = assertThrows(IOException.class, () -> store.write(doc));
        assertEquals("storage is closed", e.getMessage());
        assertEquals(1, store.read().get("a").getAsInt());
        assertEquals(1, open().read().get("a").getAsInt());
    }

    @Test
    void reservedKeyIsRefused() throws Exception {
        SqliteStateStore store = open();
        JsonObject doc = new JsonObject();
        doc.addProperty(SqliteStateDao.KEY_ORDER, 1);
        assertThrows(IOException.class, () -> store.write(doc));
    }

    @Test
    void toMemoryCopiesWhatReadsReturn() throws Exception {
        SqliteStateStore store = open();
        JsonObject doc = new JsonObject();
        doc.addProperty("zeta", 1);
        doc.addProperty("alpha", "two");
        store.write(doc);
        doc.addProperty("ops_cache_seq", 5);
        store.write(doc);
        InMemoryStateStore copy = store.toMemory();
        assertEquals(store.read(), copy.read());
        assertEquals(keys(store.read()), keys(copy.read()));
        JsonObject changed = copy.read();
        changed.addProperty("zeta", 99);
        copy.write(changed);
        assertEquals(1, store.read().get("zeta").getAsInt());
    }
}
