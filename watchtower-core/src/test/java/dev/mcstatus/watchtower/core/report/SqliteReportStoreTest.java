package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteReportStoreTest {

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

    private SqliteReportStore open() throws IOException {
        return SqliteReportStore.open(fixture.writer());
    }

    private static List<String> ids(List<ReportRef> refs) {
        return refs.stream().map(ReportRef::id).toList();
    }

    private String column(String id, String column) throws Exception {
        try (Connection c = fixture.readConnection();
                Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT " + column + " FROM reports WHERE report_id = '" + id + "'")) {
            return rs.next() ? rs.getString(1) : "<no row>";
        }
    }

    @Test
    void textsRoundTripExactlyThroughReopen() throws Exception {
        String[] facts = {
                "{\"a\":1}" + System.lineSeparator(),
                "{\"a\":1}",
                "{\"name\":\"café ☃ 😀\"}\n",
                "{\r\n\"a\":1\r\n}\r\n",
        };
        String[] briefs = {"line\n", "no separator", "ünicode ☃\n", "one\r\ntwo\r\n"};
        SqliteReportStore store = open();
        for (int i = 0; i < facts.length; i++) {
            store.save(ReportKind.REPORT, "2026-06-0" + (i + 1) + "_00-00-00", facts[i], briefs[i]);
        }
        store.close();
        SqliteReportStore again = open();
        for (int i = 0; i < facts.length; i++) {
            String id = "2026-06-0" + (i + 1) + "_00-00-00";
            assertEquals(facts[i], again.factsJson(id));
            assertEquals(briefs[i], again.brief(id));
        }
    }

    @Test
    void nullBriefKeepsStoredBrief() throws Exception {
        AtomicLong clock = new AtomicLong(1_000);
        SqliteReportStore store = SqliteReportStore.open(fixture.writer(), clock::get);
        String id = "2026-06-02_00-00-00";
        store.save(ReportKind.REPORT, id, "{\"v\":1}", "Keep me\n");
        clock.set(5_000);
        store.save(ReportKind.REPORT, id, "{\"v\":2}", null);
        assertEquals("{\"v\":2}", store.factsJson(id));
        assertEquals("Keep me\n", store.brief(id));
        assertEquals(5_000L, store.listReports().get(0).modifiedAtMs());
        assertEquals("Keep me\n", column(id, "brief"));
        assertEquals("{\"v\":2}", column(id, "facts"));
        assertEquals("5000", column(id, "modified_at_ms"));
        assertEquals(id, column(id, "created_at"));
    }

    @Test
    void nullBriefSaveForUnknownIdCreatesFactsOnly() throws Exception {
        SqliteReportStore store = open();
        String id = "2026-06-03_00-00-00";
        store.save(ReportKind.REPORT, id, "{}", null);
        assertEquals("{}", store.factsJson(id));
        assertNull(store.brief(id));
        assertNull(store.listReports().get(0).briefName());
        assertEquals(ReportNames.factsName(id), store.listReports().get(0).factsName());
        assertNull(column(id, "brief"));
    }

    @Test
    void briefNameIsSetWhenABriefIsStored() throws Exception {
        SqliteReportStore store = open();
        String id = "2026-06-04_00-00-00";
        store.save(ReportKind.REPORT, id, "{}", "b");
        assertEquals(ReportNames.briefName(id), store.listReports().get(0).briefName());
    }

    @Test
    void supportIdsStayOutOfListAndPrune() throws Exception {
        SqliteReportStore store = open();
        String support = "support-2026-01-01_00-00-00_000";
        String health = "2026-06-01_00-00-00";
        store.save(ReportKind.SUPPORT, support, "{\"s\":1}", "support brief");
        store.save(ReportKind.REPORT, health, "{}", null);
        assertEquals(List.of(health), ids(store.listReports()));
        assertEquals(Set.of(support, health), Set.copyOf(ids(store.listEveryFactsFile())));
        assertEquals(2, store.listEveryFactsFile().size());
        assertEquals("{\"s\":1}", store.factsJson(support));
        assertEquals("support brief", store.brief(support));
        assertEquals("support", column(support, "kind"));
        assertEquals("report", column(health, "kind"));
        assertEquals(0, store.prune(1, 1));
        assertEquals("{\"s\":1}", store.factsJson(support));
        assertEquals("support brief", column(support, "brief"));
    }

    @Test
    void supportComposeSurvivesReopen() throws Exception {
        SqliteReportStore store = open();
        String support = "support-2026-01-01_00-00-00_000";
        store.save(ReportKind.SUPPORT, support, "{\"s\":1}", "sb");
        store.close();
        SqliteReportStore again = open();
        assertEquals(List.of(), ids(again.listReports()));
        assertEquals(List.of(support), ids(again.listEveryFactsFile()));
        assertEquals("sb", again.brief(support));
    }

    @Test
    void listReportsNewestFirst() throws Exception {
        AtomicLong clock = new AtomicLong();
        SqliteReportStore store = SqliteReportStore.open(fixture.writer(), clock::get);
        clock.set(3_000);
        store.save(ReportKind.REPORT, "b", "{}", null);
        clock.set(9_000);
        store.save(ReportKind.REPORT, "a", "{}", null);
        clock.set(6_000);
        store.save(ReportKind.REPORT, "c", "{}", null);
        assertEquals(List.of("a", "c", "b"), ids(store.listReports()));
        store.close();
        assertEquals(List.of("a", "c", "b"), ids(open().listReports()));
    }

    @Test
    void listEveryFactsFileReturnsEveryIdOnce() throws Exception {
        SqliteReportStore store = open();
        store.save(ReportKind.REPORT, "x", "{}", null);
        store.save(ReportKind.SUPPORT, "support-y", "{}", null);
        store.save(ReportKind.REPORT, "x", "{\"again\":true}", null);
        List<String> every = ids(store.listEveryFactsFile());
        assertEquals(2, every.size());
        assertEquals(Set.of("x", "support-y"), Set.copyOf(every));
    }

    @Test
    void pruneMatchesRetentionPolicy() throws Exception {
        long now = Instant.now().toEpochMilli();
        long day = ChronoUnit.DAYS.getDuration().toMillis();
        long[] ages = new long[35];
        for (int i = 0; i < ages.length; i++) {
            ages[i] = i < 5 ? 100 * day + i : day + i;
        }
        assertSurvivorsMatch(now, ages, 30, 90);
        long[] mixed = {2 * day, 40 * day, 80 * day, 95 * day, 120 * day, 89 * day};
        assertSurvivorsMatch(now, mixed, 30, 90);
        assertSurvivorsMatch(now, mixed, 2, 90);
    }

    private void assertSurvivorsMatch(long now, long[] ages, int count, int days) throws Exception {
        Path reportDir = Files.createTempDirectory(dir, "twin");
        AtomicLong clock = new AtomicLong();
        SqliteStoreFixture own = SqliteStoreFixture.open(Files.createTempDirectory(dir, "db"));
        try {
            SqliteReportStore sqlite = SqliteReportStore.open(own.writer(), clock::get);
            JsonReportStore json = new JsonReportStore(reportDir);
            for (int i = 0; i < ages.length; i++) {
                String id = String.format("2026-01-01_00-00-%02d", i);
                long mtime = now - ages[i];
                clock.set(mtime);
                sqlite.save(ReportKind.REPORT, id, "{\"i\":" + i + "}", "b" + i);
                json.save(ReportKind.REPORT, id, "{\"i\":" + i + "}", "b" + i);
                Files.setLastModifiedTime(reportDir.resolve(ReportNames.factsName(id)), FileTime.fromMillis(mtime));
            }
            clock.set(now);
            int fromSqlite = sqlite.prune(count, days);
            int fromJson = json.prune(count, days);
            assertEquals(fromJson, fromSqlite);
            Set<String> left = sqlite.listReports().stream().map(ReportRef::id).collect(Collectors.toSet());
            Set<String> jsonLeft = json.listReports().stream().map(ReportRef::id).collect(Collectors.toSet());
            assertEquals(jsonLeft, left);
            assertTrue(fromJson > 0);
            try (Stream<Path> files = Files.list(reportDir)) {
                assertEquals(left.size() * 2L, files.count());
            }
            assertEquals(left.size(), rowCount(own));
        } finally {
            own.close();
        }
    }

    private static int rowCount(SqliteStoreFixture f) throws Exception {
        try (Connection c = f.readConnection();
                Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM reports")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @Test
    void saveAfterCloseFails() throws Exception {
        SqliteReportStore store = open();
        store.save(ReportKind.REPORT, "keep", "{}", "b");
        store.close();
        assertThrows(IOException.class, () -> store.save(ReportKind.REPORT, "late", "{}", null));
        assertThrows(IOException.class, () -> store.prune(1, 1));
        assertEquals("{}", store.factsJson("keep"));
        assertNull(store.factsJson("late"));
        assertEquals(List.of("keep"), ids(store.listEveryFactsFile()));
    }

    @Test
    void toMemoryCopiesWhatReadsReturn() throws Exception {
        AtomicLong clock = new AtomicLong(1_000);
        SqliteReportStore store = SqliteReportStore.open(fixture.writer(), clock::get);
        store.save(ReportKind.REPORT, "2026-06-01_00-00-00", "{\"v\":1}", "Brief one\n");
        clock.set(5_000);
        store.save(ReportKind.REPORT, "2026-06-02_00-00-00", "{\"v\":2}", null);
        InMemoryReportStore copy = store.toMemory();
        for (String id : List.of("2026-06-01_00-00-00", "2026-06-02_00-00-00", "missing")) {
            assertEquals(store.factsJson(id), copy.factsJson(id));
            assertEquals(store.brief(id), copy.brief(id));
        }
        assertEquals(store.listReports(), copy.listReports());
        assertEquals(store.listEveryFactsFile(), copy.listEveryFactsFile());
        assertEquals(5_000L, copy.listReports().get(0).modifiedAtMs());
    }
}
