package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.report.ReportNames;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportIndexTest {

    @TempDir
    Path reportDir;

    @BeforeEach
    void reset() {
        ReportIndex.resetForTests();
    }

    @Test
    void rebuildsOnFolderChange() throws Exception {
        writeFacts("one", "{\"meta\":{\"generated\":\"2026-11-05T00:00:00Z\",\"window_start\":\"2026-11-04T00:00:00Z\",\"lookback_hours\":24}}");
        writeFacts("two", "{\"meta\":{\"generated\":\"2026-11-05T01:00:00Z\",\"lookback_hours\":6}}");

        List<ReportIndex.Entry> first = ReportIndex.entries(reportDir);
        List<ReportIndex.Entry> second = ReportIndex.entries(reportDir);

        assertEquals(1, ReportIndex.rebuildCount());
        assertEquals(ids(first), ids(second));
        assertEquals(2, first.size());
        assertTrue(ids(first).containsAll(List.of("one", "two")));
        ReportIndex.Entry one = find(first, "one");
        assertEquals("2026-11-05T00:00:00Z", one.generated());
        assertEquals("2026-11-04T00:00:00Z", one.windowStart());
        assertEquals(Integer.valueOf(24), one.lookbackHours());
        assertEquals(ReportNames.factsName("one"), one.factsName());
        assertEquals(ReportNames.briefName("one"), one.briefName());
        assertTrue(one.size() > 0);
        assertTrue(one.modifiedAtMs() > 0);
        assertNull(find(first, "two").windowStart());

        writeFacts("three", "{\"meta\":{\"generated\":\"2026-11-05T02:00:00Z\"}}");
        List<ReportIndex.Entry> third = ReportIndex.entries(reportDir);
        assertEquals(2, ReportIndex.rebuildCount());
        assertEquals(3, third.size());
        assertTrue(ids(third).contains("three"));
        assertEquals("2026-11-05T02:00:00Z", find(third, "three").generated());
        assertNull(find(third, "three").windowStart());
        assertNull(find(third, "three").lookbackHours());

        List<String> snapshot = ids(third);
        third.remove(0);
        List<ReportIndex.Entry> fourth = ReportIndex.entries(reportDir);
        assertEquals(snapshot, ids(fourth));
        assertEquals(2, ReportIndex.rebuildCount());
    }

    @Test
    void addedFileVisibleWhenDirectoryMtimeStaysPut() throws Exception {
        writeFacts("one", "{\"meta\":{\"generated\":\"2026-11-05T00:00:00Z\"}}");
        ReportIndex.entries(reportDir);
        assertEquals(1, ReportIndex.rebuildCount());

        FileTime before = Files.getLastModifiedTime(reportDir);
        writeFacts("added", "{\"meta\":{\"generated\":\"2026-11-05T03:00:00Z\"}}");
        Files.setLastModifiedTime(reportDir, before);
        assertEquals(before, Files.getLastModifiedTime(reportDir));

        List<ReportIndex.Entry> again = ReportIndex.entries(reportDir);
        assertEquals(2, ReportIndex.rebuildCount());
        assertTrue(ids(again).contains("one"));
        assertTrue(ids(again).contains("added"));
    }

    private void writeFacts(String id, String json) throws Exception {
        Files.createDirectories(reportDir);
        Files.writeString(reportDir.resolve(ReportNames.factsName(id)), json, StandardCharsets.UTF_8);
    }

    private static List<String> ids(List<ReportIndex.Entry> entries) {
        List<String> ids = new ArrayList<>();
        for (ReportIndex.Entry entry : entries) {
            ids.add(entry.id());
        }
        return ids;
    }

    private static ReportIndex.Entry find(List<ReportIndex.Entry> entries, String id) {
        for (ReportIndex.Entry entry : entries) {
            if (id.equals(entry.id())) {
                return entry;
            }
        }
        throw new AssertionError(id);
    }
}
