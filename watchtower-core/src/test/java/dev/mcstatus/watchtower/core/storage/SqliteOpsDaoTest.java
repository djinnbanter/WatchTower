package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.OpsDiff;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteOpsDaoTest {

    private static final String NOW = "2026-10-17T10:00:00Z";

    @TempDir
    Path dir;

    Connection c;

    @BeforeEach
    void open() throws Exception {
        c = SqliteTestSupport.openFile(dir.resolve("watchtower.db"));
        SqliteSchema.createVersion1(c);
    }

    @AfterEach
    void close() throws Exception {
        c.close();
    }

    private static JsonObject doc(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private long count(String table) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private String one(String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private List<String> dump() throws SQLException {
        List<String> out = new ArrayList<>();
        for (String sql : List.of(
                "SELECT issue_key||'|'||position||'|'||payload FROM issues_live ORDER BY position",
                "SELECT section||'|'||updated_at||'|'||payload FROM ops_sections ORDER BY section",
                "SELECT key||'|'||value FROM meta ORDER BY key")) {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    @Test
    void emptyDatabaseLoadsSchemaVersion3() throws Exception {
        SqliteOpsDao.OpsLoad load = SqliteOpsDao.load(c);
        assertEquals(doc("{\"schema_version\":3}"), load.document());
        assertTrue(load.unreadable().isEmpty());
        assertFalse(SqliteOpsDao.hasOpsRows(c));
    }

    @Test
    void writeThenLoadRoundTripsKeyOrder() throws Exception {
        JsonObject d = doc("{\"schema_version\":3,\"updated_at\":\"2026-10-17T09:00:00Z\","
                + "\"issues_live\":[{\"key\":\"a\",\"n\":1}],\"crashes\":{\"x\":[1,2]},"
                + "\"mods_light\":{\"count\":4},\"ops_cache_seq\":12}");
        SqliteOpsDao.writeDocument(c, d, NOW);
        assertTrue(SqliteOpsDao.hasOpsRows(c));
        JsonObject back = SqliteOpsDao.load(c).document();
        assertEquals(new ArrayList<>(d.keySet()), new ArrayList<>(back.keySet()));
        assertEquals(d, back);
    }

    @Test
    void issuesLiveMissingAndRepeatedKeysRoundTripInOrder() throws Exception {
        JsonObject d = doc("{\"issues_live\":[{\"key\":\"a\"},{},{\"key\":\"a\"},{\"key\":5}]}");
        SqliteOpsDao.writeDocument(c, d, NOW);
        List<String> keys = new ArrayList<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT issue_key FROM issues_live ORDER BY position")) {
            while (rs.next()) {
                keys.add(rs.getString(1));
            }
        }
        assertEquals(List.of("a", "#1", "#2", "#3"), keys);
        assertEquals(d.get("issues_live"), SqliteOpsDao.load(c).document().get("issues_live"));
    }

    @Test
    void twoWindowsOfOneKeyRoundTripAsTwoRows() throws Exception {
        JsonObject d = doc("{\"issues_live\":[{\"id\":\"DISK_HIGH\",\"key\":\"DISK_HIGH\",\"window\":\"live\","
                + "\"clear_passes\":1,\"clear_since\":\"2026-11-08T10:00:00Z\"},"
                + "{\"id\":\"DISK_HIGH\",\"key\":\"DISK_HIGH\",\"window\":\"report\","
                + "\"resolved_reason\":\"superseded\",\"superseded_by\":\"X\",\"suppressed_by\":\"conf\"}]}");
        SqliteOpsDao.writeDocument(c, d, NOW);
        assertEquals(2, count("issues_live"));
        List<String> keys = new ArrayList<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT issue_key FROM issues_live ORDER BY position")) {
            while (rs.next()) {
                keys.add(rs.getString(1));
            }
        }
        assertEquals(List.of("DISK_HIGH", "#1"), keys);
        assertEquals(d.get("issues_live"), SqliteOpsDao.load(c).document().get("issues_live"));
    }

    @Test
    void standInDoesNotCollideWithRealKey() throws Exception {
        JsonObject d = doc("{\"issues_live\":[{\"key\":\"#1\"},{}]}");
        SqliteOpsDao.writeDocument(c, d, NOW);
        assertEquals(d, SqliteOpsDao.load(c).document());
    }

    @Test
    void nonArrayIssuesLiveGoesToSections() throws Exception {
        JsonObject d = doc("{\"issues_live\":{\"weird\":true}}");
        SqliteOpsDao.writeDocument(c, d, NOW);
        assertEquals(0, count("issues_live"));
        assertEquals(1, count("ops_sections"));
        assertEquals(d, SqliteOpsDao.load(c).document());
    }

    private void save(JsonObject before, JsonObject after) throws Exception {
        SqliteOpsDao.apply(c, OpsDiff.between(before, after), after, NOW);
    }

    @Test
    void keyThatChangesKindMovesTables() throws Exception {
        JsonObject a = doc("{\"crashes\":{\"n\":1}}");
        SqliteOpsDao.writeDocument(c, a, NOW);
        JsonObject b = doc("{\"crashes\":\"x\"}");
        save(a, b);
        assertEquals(0, count("ops_sections"));
        assertEquals("\"x\"", one("SELECT value FROM meta WHERE key='ops.crashes'"));

        JsonObject d1 = doc("{\"issues_live\":[{\"key\":\"k\"}]}");
        save(b, d1);
        assertEquals(1, count("issues_live"));
        assertEquals(0, count("meta WHERE key='ops.crashes'"));
        JsonObject d2 = doc("{\"issues_live\":{\"o\":1}}");
        save(d1, d2);
        assertEquals(0, count("issues_live"));
        assertEquals(1, count("ops_sections"));
        assertEquals(d2, SqliteOpsDao.load(c).document());
    }

    @Test
    void scalarAndPayloadTypesRoundTrip() throws Exception {
        JsonObject d = new JsonObject();
        d.addProperty("a", 3);
        d.addProperty("b", "3");
        d.addProperty("c", true);
        d.addProperty("d", "true");
        d.addProperty("e", "null");
        d.addProperty("f", "");
        d.addProperty("g", "Ünïcødé ✓");
        JsonObject big = new JsonObject();
        big.addProperty("text", "x".repeat(200_000));
        d.add("big", big);
        SqliteOpsDao.writeDocument(c, d, NOW);
        JsonObject back = SqliteOpsDao.load(c).document();
        assertEquals(d, back);
        assertTrue(back.get("a").getAsJsonPrimitive().isNumber());
        assertTrue(back.get("b").getAsJsonPrimitive().isString());
        assertTrue(back.get("c").getAsJsonPrimitive().isBoolean());
        assertTrue(back.get("d").getAsJsonPrimitive().isString());
        assertEquals("3", one("SELECT value FROM meta WHERE key='ops.a'"));
        assertEquals("\"3\"", one("SELECT value FROM meta WHERE key='ops.b'"));
    }

    @Test
    void opsKeyCannotTouchEngineMeta() throws Exception {
        try (Statement st = c.createStatement()) {
            st.executeUpdate("INSERT INTO meta(key, value) VALUES ('created_at', 'X')");
        }
        SqliteOpsDao.writeDocument(c, doc("{\"created_at\":\"mine\"}"), NOW);
        assertEquals("X", one("SELECT value FROM meta WHERE key='created_at'"));
        assertEquals("\"mine\"", one("SELECT value FROM meta WHERE key='ops.created_at'"));
        assertEquals("mine", SqliteOpsDao.load(c).document().get("created_at").getAsString());
    }

    @Test
    void unparseableRowIsSkippedAndKept() throws Exception {
        SqliteOpsDao.writeDocument(c, doc("{\"ok\":{\"v\":1}}"), NOW);
        try (Statement st = c.createStatement()) {
            st.executeUpdate("INSERT INTO ops_sections(section, updated_at, payload) VALUES ('broken', 'x', '{not json')");
            st.executeUpdate("INSERT INTO meta(key, value) VALUES ('ops.badscalar', '{nope')");
        }
        SqliteOpsDao.OpsLoad load = SqliteOpsDao.load(c);
        assertEquals(new LinkedHashSet<>(List.of("broken", "badscalar")), new LinkedHashSet<>(load.unreadable()));
        assertTrue(load.document().has("ok"));
        assertFalse(load.document().has("broken"));
        assertFalse(load.document().has("badscalar"));
        assertEquals("{not json", one("SELECT payload FROM ops_sections WHERE section='broken'"));
    }

    @Test
    void unparseableIssueRowIsNamedByTable() throws Exception {
        SqliteOpsDao.writeDocument(c, doc("{\"issues_live\":[{\"key\":\"a\"}]}"), NOW);
        try (Statement st = c.createStatement()) {
            st.executeUpdate("INSERT INTO issues_live(issue_key, position, payload) VALUES ('bad', 9, '{no')");
        }
        assertEquals(List.of("issues_live (bad)"), SqliteOpsDao.load(c).unreadable());
    }

    private Connection failing(java.util.List<String> calls, boolean failRollback) {
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, m, args) -> {
                    String name = m.getName();
                    if (name.equals("setAutoCommit")) {
                        calls.add("setAutoCommit(" + args[0] + ")");
                        return null;
                    }
                    if (name.equals("commit")) {
                        throw new SQLException("commit failed");
                    }
                    if (name.equals("rollback")) {
                        calls.add("rollback");
                        if (failRollback) {
                            throw new SQLException("rollback failed");
                        }
                        return null;
                    }
                    if (name.equals("getAutoCommit")) {
                        return true;
                    }
                    return m.invoke(c, args);
                });
    }

    @Test
    void failedRollbackDoesNotRestoreAutoCommit() {
        List<String> calls = new ArrayList<>();
        JsonObject d = doc("{\"s\":{\"v\":1}}");
        SQLException e = org.junit.jupiter.api.Assertions.assertThrows(SQLException.class,
                () -> SqliteOpsDao.apply(failing(calls, true), OpsDiff.between(new JsonObject(), d), d, NOW));
        assertEquals("commit failed", e.getMessage());
        assertEquals("rollback failed", e.getSuppressed()[0].getMessage());
        assertFalse(calls.contains("setAutoCommit(true)"));
    }

    @Test
    void failedCommitRollsBackThenRestoresAutoCommit() {
        List<String> calls = new ArrayList<>();
        JsonObject d = doc("{\"s\":{\"v\":1}}");
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class,
                () -> SqliteOpsDao.apply(failing(calls, false), OpsDiff.between(new JsonObject(), d), d, NOW));
        assertEquals(List.of("setAutoCommit(false)", "rollback", "setAutoCommit(true)"), calls);
    }

    @Test
    void badKeyOrderFallsBackToTableOrder() throws Exception {
        SqliteOpsDao.writeDocument(c, doc("{\"s\":{\"v\":1},\"m\":2}"), NOW);
        try (Statement st = c.createStatement()) {
            st.executeUpdate("UPDATE meta SET value='[oops' WHERE key='ops.key_order'");
        }
        SqliteOpsDao.OpsLoad load = SqliteOpsDao.load(c);
        assertEquals(List.of("key_order"), load.unreadable());
        assertEquals(List.of("s", "m"), new ArrayList<>(load.document().keySet()));
    }

    @Test
    void untouchedSectionKeepsUpdatedAt() throws Exception {
        JsonObject before = doc("{\"a\":{\"v\":1},\"b\":{\"v\":1}}");
        SqliteOpsDao.writeDocument(c, before, "2026-01-01T00:00:00Z");
        JsonObject after = doc("{\"a\":{\"v\":2},\"b\":{\"v\":1}}");
        SqliteOpsDao.apply(c, OpsDiff.between(before, after), after, NOW);
        assertEquals("2026-01-01T00:00:00Z", one("SELECT updated_at FROM ops_sections WHERE section='b'"));
        assertEquals(NOW, one("SELECT updated_at FROM ops_sections WHERE section='a'"));
    }

    @Test
    void failedApplyRollsBackEverything() throws Exception {
        JsonObject before = doc("{\"a\":{\"v\":1},\"m\":1}");
        SqliteOpsDao.writeDocument(c, before, NOW);
        try (Statement st = c.createStatement()) {
            st.executeUpdate("CREATE TRIGGER boom BEFORE INSERT ON meta WHEN NEW.key = 'ops.boom' "
                    + "BEGIN SELECT RAISE(ABORT, 'boom'); END");
        }
        List<String> snapshot = dump();
        JsonObject after = doc("{\"a\":{\"v\":2},\"m\":1,\"boom\":5}");
        LinkedHashMap<String, JsonElement> ups = new LinkedHashMap<>();
        ups.put("a", after.get("a"));
        ups.put("boom", after.get("boom"));
        OpsDiff.OpsChangeSet changes = new OpsDiff.OpsChangeSet(ups, new LinkedHashSet<>(), new ArrayList<>(after.keySet()));
        boolean autoCommit = c.getAutoCommit();
        assertThrows(SQLException.class, () -> SqliteOpsDao.apply(c, changes, after, NOW));
        assertEquals(snapshot, dump());
        assertEquals(autoCommit, c.getAutoCommit());
    }

    @Test
    void errorMidApplyRollsBackEverything() throws Exception {
        JsonObject before = doc("{\"a\":{\"v\":1},\"m\":1}");
        SqliteOpsDao.writeDocument(c, before, NOW);
        List<String> snapshot = dump();
        JsonObject after = doc("{\"a\":{\"v\":2},\"m\":2}");
        LinkedHashMap<String, JsonElement> ups = new LinkedHashMap<>();
        ups.put("a", after.get("a"));
        ups.put("m", after.get("m"));
        // The key order is written after the upserts, so the Error lands with rows already changed.
        List<String> order = new ArrayList<>(after.keySet()) {
            @Override
            public void forEach(java.util.function.Consumer<? super String> action) {
                throw new AssertionError("boom");
            }
        };
        OpsDiff.OpsChangeSet changes = new OpsDiff.OpsChangeSet(ups, new LinkedHashSet<>(), order);
        boolean autoCommit = c.getAutoCommit();
        assertThrows(AssertionError.class, () -> SqliteOpsDao.apply(c, changes, after, NOW));
        assertEquals(snapshot, dump());
        assertEquals(autoCommit, c.getAutoCommit());
    }

    @Test
    void emptyIssuesListRoundTrips() throws Exception {
        JsonObject d = doc("{\"schema_version\":3,\"issues_live\":[]}");
        SqliteOpsDao.writeDocument(c, d, NOW);
        assertEquals(d, SqliteOpsDao.load(c).document());
        JsonArray arr = SqliteOpsDao.load(c).document().getAsJsonArray("issues_live");
        assertEquals(0, arr.size());
    }
}
