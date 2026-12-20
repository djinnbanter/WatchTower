package dev.mcstatus.watchtower.core.incident;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SqliteIncidentStoreTest {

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

    private SqliteIncidentStore open() throws IOException {
        return SqliteIncidentStore.open(fixture.writer());
    }

    private static JsonObject incident(String id) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("pinned_at", "2026-10-15T10:00:00+01:00");
        o.addProperty("source", "lag_spike");
        o.addProperty("trigger", "mspt_high");
        o.addProperty("severity", "warn");
        o.addProperty("note", "n-" + id);
        o.addProperty("tps", 14.5);
        o.addProperty("players_online", 7);
        o.addProperty("secret_extra", "not in summaries");
        return o;
    }

    private static List<String> idsOf(List<JsonObject> summaries) {
        return summaries.stream().map(o -> o.get("id").getAsString()).toList();
    }

    private List<String> rowIds() throws Exception {
        List<String> out = new ArrayList<>();
        try (Connection c = fixture.readConnection();
                Statement st = c.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT incident_id FROM incidents ORDER BY modified_at_ms DESC, incident_id DESC")) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        }
        return out;
    }

    private String column(String id, String column) throws Exception {
        try (Connection c = fixture.readConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT " + column + " FROM incidents WHERE incident_id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "<no row>";
            }
        }
    }

    @Test
    void payloadEqualsIncidentWriterText() throws Exception {
        SqliteIncidentStore store = open();
        Path folder = dir.resolve("json-incidents");
        IncidentWriter.write(folder, incident("inc-a"), 100);
        store.write(incident("inc-a"), 100);
        String fileText = Files.readString(folder.resolve("inc-a.json"), StandardCharsets.UTF_8);
        assertEquals(fileText, column("inc-a", "payload"));
    }

    @Test
    void missingIdAndPinnedAtAreFilledLikeTheFileWriter() throws Exception {
        SqliteIncidentStore store = open();
        JsonObject bare = new JsonObject();
        bare.addProperty("source", "lag_spike");
        String id = store.write(bare, 100);
        assertNotNull(id);
        assertEquals(id, bare.get("id").getAsString());
        assertNotNull(store.load(id).get("pinned_at"));
    }

    @Test
    void columnsCopiedWhenPresent() throws Exception {
        SqliteIncidentStore store = open();
        store.write(incident("full"), 100);
        JsonObject bare = new JsonObject();
        bare.addProperty("id", "bare");
        store.write(bare, 100);

        assertEquals("lag_spike", column("full", "source"));
        assertEquals("mspt_high", column("full", "trigger"));
        assertEquals("warn", column("full", "severity"));
        assertEquals("2026-10-15T10:00:00+01:00", column("full", "pinned_at"));
        assertNull(column("bare", "source"));
        assertNull(column("bare", "trigger"));
        assertNull(column("bare", "severity"));
        assertNotNull(column("bare", "pinned_at"));
    }

    @Test
    void writeTrimsInSameTransaction() throws Exception {
        SqliteIncidentStore store = open();
        for (int i = 1; i <= 5; i++) {
            store.write(incident("i" + i), 3);
        }
        assertEquals(List.of("i5", "i4", "i3"), rowIds());
        assertEquals(List.of("i5", "i4", "i3"), idsOf(store.listSummaries(10)));
        assertNull(store.load("i1"));

        for (int i = 6; i <= 8; i++) {
            store.write(incident("i" + i), 0);
        }
        assertEquals(6, rowIds().size());
        store.trim(-1);
        assertEquals(6, rowIds().size());
        store.trim(2);
        assertEquals(List.of("i8", "i7"), rowIds());
        assertEquals(List.of("i8", "i7"), idsOf(store.listSummaries(10)));
    }

    @Test
    void sameMillisecondWritesKeepWriteOrder() throws Exception {
        SqliteIncidentStore store = open();
        List<String> written = new ArrayList<>();
        // Descending ids, so an id-order fallback would give the opposite of write order.
        for (int i = 0; i < 40; i++) {
            String id = "z" + (40 - i);
            store.write(incident(id), 100);
            written.add(id);
        }
        List<String> newestFirst = new ArrayList<>(written);
        Collections.reverse(newestFirst);
        assertEquals(newestFirst, idsOf(store.listSummaries(100)));
        assertEquals(newestFirst, rowIds());

        store.trim(5);
        assertEquals(newestFirst.subList(0, 5), rowIds());
        assertEquals(newestFirst.subList(0, 5), idsOf(open().listSummaries(100)));
    }

    @Test
    void oddIncidentIdAnswersLikeJson() throws Exception {
        JsonIncidentStore json = new JsonIncidentStore(dir.resolve("json-odd"));
        SqliteIncidentStore sqlite = open();
        for (String id : List.of("a b", "é", "plain-1", "../x")) {
            json.write(incident(id), 100);
            sqlite.write(incident(id), 100);
        }
        try {
            for (String probe : List.of("a b", "ab", "é", "../x", "..x", "x", "plain-1", "plain-1/", " plain-1 ")) {
                assertEquals(json.load(probe), sqlite.load(probe), "load " + probe);
            }
            // The file store writes "../x" outside its folder, so only the sqlite list shows it.
            List<String> jsonIds = idsOf(json.listSummaries(10)).stream().sorted().toList();
            List<String> sqliteIds = idsOf(sqlite.listSummaries(10)).stream()
                    .filter(id -> !id.equals("../x")).sorted().toList();
            assertEquals(jsonIds, sqliteIds);
        } finally {
            Files.deleteIfExists(dir.resolve("x.json"));
        }
    }

    @Test
    void listSummariesMatchesJsonKeys() throws Exception {
        JsonIncidentStore json = new JsonIncidentStore(dir.resolve("json-keys"));
        SqliteIncidentStore sqlite = open();
        JsonObject full = incident("inc-m");
        full.addProperty("mspt", 88.25);
        full.addProperty("narrative", "Chunk loading stalled.");
        json.write(full.deepCopy(), 100);
        sqlite.write(full.deepCopy(), 100);
        json.write(incident("inc-n"), 100);
        sqlite.write(incident("inc-n"), 100);

        assertEquals(json.listSummaries(10), sqlite.listSummaries(10));
        assertEquals(json.listSummaries(1), sqlite.listSummaries(1));
        assertNull(sqlite.listSummaries(10).get(0).get("secret_extra"));
    }

    @Test
    void filesWithTheSameModifiedTimeListLikeTheDatabase() throws Exception {
        Path jsonDir = dir.resolve("json-ties");
        JsonIncidentStore json = new JsonIncidentStore(jsonDir);
        SqliteIncidentStore sqlite = open();
        for (String id : List.of("inc-a", "inc-b", "inc-c", "inc-d")) {
            json.write(incident(id), 100);
            sqlite.write(incident(id), 100);
        }
        // One shared modified time, as a coarse file clock gives two quick writes.
        java.nio.file.attribute.FileTime same = java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000L);
        try (var files = Files.list(jsonDir)) {
            for (Path f : files.toList()) {
                Files.setLastModifiedTime(f, same);
            }
        }
        assertEquals(List.of("inc-d", "inc-c", "inc-b", "inc-a"), idsOf(sqlite.listSummaries(10)));
        assertEquals(idsOf(sqlite.listSummaries(10)), idsOf(json.listSummaries(10)));
        assertEquals(idsOf(sqlite.listSummaries(2)), idsOf(json.listSummaries(2)));
        json.trim(2);
        assertEquals(List.of("inc-d", "inc-c"), idsOf(json.listSummaries(10)));
    }

    @Test
    void tiedTimesListInTheSameIdOrderOnEveryEngine() throws Exception {
        Path jsonDir = dir.resolve("json-ties-ids");
        JsonIncidentStore json = new JsonIncidentStore(jsonDir);
        SqliteIncidentStore sqlite = open();
        // "inc-a-b" sorts before "inc-a.json" by file name but after "inc-a" by id.
        List<String> ids = List.of("inc-a", "inc-a-b", "inc-a2");
        for (String id : ids) {
            json.write(incident(id), 100);
            sqlite.write(incident(id), 100);
        }
        java.nio.file.attribute.FileTime same = java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000L);
        try (var files = Files.list(jsonDir)) {
            for (Path f : files.toList()) {
                Files.setLastModifiedTime(f, same);
            }
        }
        java.util.Map<String, JsonObject> docs = new java.util.LinkedHashMap<>();
        java.util.Map<String, Long> modified = new java.util.HashMap<>();
        for (String id : ids) {
            docs.put(id, incident(id));
            modified.put(id, 1_700_000_000_000L);
        }
        InMemoryIncidentStore memory = InMemoryIncidentStore.seeded(docs, modified);

        List<String> expected = List.of("inc-a2", "inc-a-b", "inc-a");
        assertEquals(expected, idsOf(json.listSummaries(10)));
        assertEquals(expected, idsOf(memory.listSummaries(10)));
        assertEquals(expected, idsOf(sqlite.listSummaries(10)));
        assertEquals(expected.subList(0, 2), idsOf(json.listSummaries(2)));
    }

    @Test
    void corruptPayloadSkippedAndKept() throws Exception {
        SqliteIncidentStore store = open();
        store.write(incident("good"), 100);
        store.write(incident("bad"), 100);
        try (Connection c = fixture.readConnection(); Statement st = c.createStatement()) {
            st.executeUpdate("UPDATE incidents SET payload = '{not json' WHERE incident_id = 'bad'");
        }

        List<String> messages = new ArrayList<>();
        Logger logger = Logger.getLogger(SqliteIncidentStore.class.getName());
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
        SqliteIncidentStore reopened;
        try {
            reopened = open();
        } finally {
            logger.removeHandler(handler);
        }
        assertEquals(List.of("good"), idsOf(reopened.listSummaries(10)));
        assertNull(reopened.load("bad"));
        assertEquals(List.of("WatchTower could not read the saved incident bad record and left it out."
                + " It is still in the database."), messages);
        assertEquals("{not json", column("bad", "payload"));
    }

    @Test
    void reopenedStoreKeepsOrderAndNewWritesStayNewest() throws Exception {
        SqliteIncidentStore store = open();
        store.write(incident("one"), 100);
        store.write(incident("two"), 100);
        SqliteIncidentStore reopened = open();
        reopened.write(incident("three"), 100);
        assertEquals(List.of("three", "two", "one"), idsOf(reopened.listSummaries(10)));
    }

    @Test
    void writeAfterCloseFails() throws Exception {
        SqliteIncidentStore store = open();
        store.write(incident("kept"), 100);
        store.close();
        assertThrows(IOException.class, () -> store.write(incident("late"), 100));
        assertThrows(IOException.class, () -> store.trim(1));
        assertNotNull(store.load("kept"));
        assertNull(store.load("late"));
        assertEquals(List.of("kept"), rowIds());
    }

    @Test
    void toMemoryCopiesWhatReadsReturn() throws Exception {
        SqliteIncidentStore store = open();
        store.write(incident("inc-a"), 10);
        store.write(incident("inc-b"), 10);
        InMemoryIncidentStore copy = store.toMemory();
        assertEquals(store.listSummaries(10), copy.listSummaries(10));
        assertEquals(store.listSummaries(1), copy.listSummaries(1));
        assertEquals(store.load("inc-a"), copy.load("inc-a"));
        assertEquals(store.load("inc-b"), copy.load("inc-b"));
        assertEquals(null, copy.load("inc-none"));
        copy.trim(1);
        assertEquals(List.of("inc-b"), idsOf(copy.listSummaries(10)));
        assertEquals(List.of("inc-b", "inc-a"), idsOf(store.listSummaries(10)));
    }
}
