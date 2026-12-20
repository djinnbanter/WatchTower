package dev.mcstatus.watchtower.neoforge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.InMemorySnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.report.InMemoryReportStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.ReportKind;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.StateStores;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WatchtowerCommandsStoreTest {

    private static final String OLD_ID = "20261001-100000";
    private static final String NEW_ID = "20261002-100000";
    private static final String SUP_ID = "support-20261003-100000";
    private static final String FACTS_OLD = "{\"scorecard\":{\"grade_word\":\"Watch\"},\"issues\":[{\"id\":\"issue.crash.report-waiting\",\"severity\":\"error\",\"message\":\"Crash found\"},{\"id\":\"LOW_RAM\",\"severity\":\"warning\",\"message\":\"Low RAM\"},{\"id\":\"OLD\",\"severity\":\"info\",\"message\":\"Old\",\"historical\":true}],\"optional\":{\"crash_summaries\":[{\"exception\":\"NPE\",\"mod_file\":\"x.jar\"}]}}";
    private static final String FACTS_NEW = "{\"scorecard\":{\"grade_word\":\"Healthy\"},\"issues\":[{\"id\":\"TPS\",\"severity\":\"warning\",\"message\":\"TPS dips\"}]}";
    private static final String FACTS_SUP = "{\"scorecard\":{\"grade_word\":\"Support\"},\"issues\":[]}";

    @TempDir
    Path dir;

    @AfterEach
    void unbind() {
        ReportStores.unbind(dir);
        StateStores.unbind(dir.resolve("state.json"));
        SnapshotStores.unbind(dir);
    }

    @Test
    void jsonOutputUnchanged() throws Exception {
        write("watchtower-facts-" + OLD_ID + ".json", FACTS_OLD, 1000);
        write("watchtower-brief-" + OLD_ID + ".txt", "old brief\nline2", 1000);
        write("watchtower-facts-" + NEW_ID + ".json", FACTS_NEW, 2000);
        write("watchtower-brief-" + NEW_ID + ".txt", "new brief\nline2", 2000);
        String health = dir.resolve("watchtower-facts-" + NEW_ID + ".json").toString();
        String healthBrief = dir.resolve("watchtower-brief-" + NEW_ID + ".txt").toString();

        assertEquals("[new brief, line2] @watchtower-brief-" + NEW_ID + ".txt", briefLine(healthBrief));

        write("watchtower-facts-support-20261003-100000.json", FACTS_SUP, 3000);
        write("watchtower-brief-support-20261003-100000.txt", "support brief", 3000);
        String support = dir.resolve("watchtower-facts-support-20261003-100000.json").toString();
        String supportBrief = dir.resolve("watchtower-brief-support-20261003-100000.txt").toString();

        assertEquals("[new brief, line2] @watchtower-brief-" + NEW_ID + ".txt", briefLine(supportBrief));
    }

    @Test
    void sqliteReadsHealthReportFromStore() throws Exception {
        InMemoryReportStore store = new InMemoryReportStore();
        store.save(ReportKind.REPORT, OLD_ID, FACTS_NEW, "old brief");
        Thread.sleep(5);
        store.save(ReportKind.REPORT, NEW_ID, FACTS_OLD, "stored brief\nline2");
        ReportStores.bind(dir, store);
        String factsPath = dir.resolve("watchtower-facts-" + NEW_ID + ".json").toString();
        String briefPath = dir.resolve("watchtower-brief-" + NEW_ID + ".txt").toString();

        assertEquals(List.of("stored brief", "line2"),
                WatchtowerCommandText.briefMessages(WatchtowerCommandText.resolveBrief(dir, briefPath)));
        assertEquals(List.of("stored brief", "line2"),
                WatchtowerCommandText.briefMessages(WatchtowerCommandText.resolveBrief(dir, null)));
    }

    @Test
    void supportIdReadsFileThenFallsBack() throws Exception {
        InMemoryReportStore store = new InMemoryReportStore();
        store.save(ReportKind.REPORT, NEW_ID, FACTS_NEW, "stored brief");
        ReportStores.bind(dir, store);
        Path supportFile = dir.resolve("watchtower-facts-" + SUP_ID + ".json");
        Files.writeString(supportFile, FACTS_SUP, StandardCharsets.UTF_8);

        // A Support brief is never printed; the newest health brief is.
        assertEquals("stored brief", WatchtowerCommandText.briefMessages(
                WatchtowerCommandText.resolveBrief(dir, supportFile.toString())).get(0));
        Files.delete(supportFile);
        assertEquals("stored brief", WatchtowerCommandText.briefMessages(
                WatchtowerCommandText.resolveBrief(dir, supportFile.toString())).get(0));
    }

    @Test
    void trendSamplesFromStore() throws Exception {
        Path statePath = dir.resolve("state.json");
        InMemoryStateStore store = new InMemoryStateStore();
        StateStores.bind(statePath, store);
        assertEquals("", WatchtowerCommandText.trendSuffix(statePath));

        JsonObject doc = new JsonObject();
        JsonArray samples = new JsonArray();
        samples.add(1);
        samples.add(2);
        samples.add(3);
        doc.add("tps_samples", samples);
        store.write(doc);
        assertEquals(" | Trend samples 3", WatchtowerCommandText.trendSuffix(statePath));
    }

    @Test
    void snapshotAgeFromSavedAtMs() throws Exception {
        InMemorySnapshotStore store = new InMemorySnapshotStore();
        SnapshotStores.bind(dir, store);
        assertEquals("", WatchtowerCommandText.snapshotSuffix(dir, System.currentTimeMillis()));

        store.write("snapshot", "{}");
        long savedAt = store.savedAtMs("snapshot");
        assertEquals(" | Snapshot 42s ago", WatchtowerCommandText.snapshotSuffix(dir, savedAt + 42_500));
    }

    @Test
    void briefReadFailureKeepsOldText() throws Exception {
        InMemoryReportStore inner = new InMemoryReportStore();
        ReportStores.bind(dir, (dev.mcstatus.watchtower.core.report.ReportStore) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {dev.mcstatus.watchtower.core.report.ReportStore.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("brief")) {
                        throw new java.io.IOException("disk gone");
                    }
                    try {
                        return method.invoke(inner, args);
                    } catch (java.lang.reflect.InvocationTargetException ex) {
                        throw ex.getCause();
                    }
                }));
        Exception thrown = null;
        try {
            WatchtowerCommandText.resolveBrief(dir, dir.resolve("watchtower-brief-" + NEW_ID + ".txt").toString());
        } catch (Exception e) {
            thrown = e;
        }
        assertEquals("Failed to read brief: disk gone", WatchtowerCommandText.briefReadFailure(thrown));
    }

    @Test
    void jsonSnapshotAgeFromFileMtime() throws Exception {
        write("snapshot.json", "{}", 100_000);
        assertEquals(" | Snapshot 42s ago", WatchtowerCommandText.snapshotSuffix(dir, 142_500));
    }

    @Test
    void jsonTrendSamplesFromStateFile() throws Exception {
        write("state.json", "{\"tps_samples\":[1,2,3,4]}", 1000);
        assertEquals(" | Trend samples 4", WatchtowerCommandText.trendSuffix(dir.resolve("state.json")));
    }

    private String briefLine(String last) throws Exception {
        var brief = WatchtowerCommandText.resolveBrief(dir, last);
        return WatchtowerCommandText.briefMessages(brief) + " @" + Path.of(brief.label()).getFileName();
    }

    private void write(String name, String text, long mtime) throws Exception {
        Path p = dir.resolve(name);
        Files.writeString(p, text, StandardCharsets.UTF_8);
        Files.setLastModifiedTime(p, FileTime.fromMillis(mtime));
    }
}
