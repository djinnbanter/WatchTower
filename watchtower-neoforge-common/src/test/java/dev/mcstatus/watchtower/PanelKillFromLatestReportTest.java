package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.InMemoryReportStore;
import dev.mcstatus.watchtower.core.report.ReportKind;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.report.ReportStores;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R53 T4 fix round 2 (maintainer: "Read last report"): the live scheduler also reads
 * {@code facts.optional.crafty_commands} from the newest report, through the report store both engines implement.
 */
class PanelKillFromLatestReportTest {

    private static final String KILL_TIME = "2026-11-16 10:41:03,552";
    private static final String KILL_ISO = "2026-11-16T10:41:03.552Z";

    @TempDir
    Path reportDir;

    @BeforeEach
    void reset() {
        FactsCache.resetForTests();
    }

    @AfterEach
    void unbind() {
        ReportStores.unbind(reportDir);
        FactsCache.resetForTests();
    }

    private static String facts(String... rows) {
        StringBuilder sb = new StringBuilder("{\"meta\":{\"generated\":\"2026-11-16T10:45:00Z\"},\"optional\":{\"crafty_commands\":[");
        for (int i = 0; i < rows.length; i++) {
            sb.append(i == 0 ? "" : ",").append(rows[i]);
        }
        return sb.append("]}}").toString();
    }

    private static String row(String time, String cmd) {
        return "{\"time\":\"" + time + "\",\"cmd\":\"" + cmd + "\"}";
    }

    /** JSON engine: the facts file sits in the report folder. */
    private void fileEngine(String factsJson) throws Exception {
        Files.writeString(reportDir.resolve(ReportNames.factsName("r1")), factsJson, StandardCharsets.UTF_8);
    }

    /** Database engine stand-in: no file, the bound store holds the text. */
    private void storedEngine(String factsJson) {
        InMemoryReportStore store = new InMemoryReportStore();
        store.save(ReportKind.REPORT, "r1", factsJson, null);
        ReportStores.bind(reportDir, store);
    }

    private JsonArray kills(OpsStore ops, Instant notBefore) {
        return ExternalKillPostmortemScheduler.extractPanelKillEvents(ops, reportDir, notBefore);
    }

    private static final String KILL = "User ran kill_server";

    @Test
    void reportCommandsGiveAPanelKillOnTheFileEngine() throws Exception {
        fileEngine(facts(row("2026-11-16 09:58:10,120", "User ran start_server skillpack"), row(KILL_TIME, KILL)));
        JsonArray out = kills(new InMemoryOpsStore(), Instant.parse("2026-11-16T09:00:00Z"));
        assertEquals(1, out.size(), "the kill_server row only");
        JsonObject ev = out.get(0).getAsJsonObject();
        assertEquals(KILL_ISO, ev.get("time").getAsString());
        assertEquals("panel_command", ev.get("type").getAsString());
    }

    @Test
    void reportCommandsGiveAPanelKillOnTheStoredEngine() {
        storedEngine(facts(row(KILL_TIME, KILL)));
        JsonArray out = kills(new InMemoryOpsStore(), Instant.parse("2026-11-16T09:00:00Z"));
        assertEquals(1, out.size());
        assertEquals(KILL_ISO, out.get(0).getAsJsonObject().get("time").getAsString());
    }

    @Test
    void noReportMeansNoCraftyData() {
        assertEquals(0, kills(new InMemoryOpsStore(), Instant.parse("2026-11-16T09:00:00Z")).size());
        storedEngine(facts());
        FactsCache.resetForTests();
        assertEquals(0, kills(new InMemoryOpsStore(), Instant.parse("2026-11-16T09:00:00Z")).size());
    }

    @Test
    void aDamagedReportMeansNoCraftyDataAndNoThrow() throws Exception {
        fileEngine("{ this is not json");
        assertEquals(0, kills(new InMemoryOpsStore(), Instant.parse("2026-11-16T09:00:00Z")).size());
    }

    @Test
    void aKillFromBeforeTheLastSessionIsNotRaisedAgain() throws Exception {
        fileEngine(facts(row("2026-11-15 22:10:00,000", KILL), row("2026-11-16 09:00:00,000", KILL)));
        // The last session booted at 09:30 on the 16th: both kills belong to earlier sessions.
        assertEquals(0, kills(new InMemoryOpsStore(), Instant.parse("2026-11-16T09:30:00Z")).size());
        // With an older bound the 09:00 kill counts, the 22:10 one of the day before still does not.
        assertEquals(1, kills(new InMemoryOpsStore(), Instant.parse("2026-11-16T08:00:00Z")).size());
    }

    @Test
    void aReportKindWithNoTimeIsNotTrusted() throws Exception {
        fileEngine(facts("{\"cmd\":\"" + KILL + "\"}"));
        assertEquals(0, kills(new InMemoryOpsStore(), Instant.parse("2026-11-16T09:00:00Z")).size());
    }

    @Test
    void anActivityEventForTheSameKillIsNotDoubled() throws Exception {
        fileEngine(facts(row(KILL_TIME, KILL)));
        // CraftyCollector's staging event: time with a T and the comma kept, detail is the command text.
        JsonObject doc = JsonParser.parseString("{\"activity\":{\"events\":[{\"time\":\"2026-11-16T10:41:03,552\","
                + "\"type\":\"panel_command\",\"source\":\"audit\",\"detail\":\"" + KILL + "\"}]}}").getAsJsonObject();
        OpsStore ops = new InMemoryOpsStore();
        ops.save(s -> doc.keySet().forEach(k -> s.document().add(k, doc.get(k))));
        JsonArray out = kills(ops, Instant.parse("2026-11-16T09:00:00Z"));
        assertEquals(1, out.size(), "the same kill from two routes is one event");
        assertTrue(out.get(0).getAsJsonObject().get("detail").getAsString().contains("kill_server"));
    }

    @Test
    void aDifferentKillTimeIsKeptAlongsideTheActivityEvent() throws Exception {
        fileEngine(facts(row("2026-11-16 10:50:00,000", KILL)));
        JsonObject doc = JsonParser.parseString("{\"activity\":{\"events\":[{\"time\":\"2026-11-16T10:41:03,552\","
                + "\"type\":\"panel_command\",\"detail\":\"" + KILL + "\"}]}}").getAsJsonObject();
        OpsStore ops = new InMemoryOpsStore();
        ops.save(s -> doc.keySet().forEach(k -> s.document().add(k, doc.get(k))));
        assertEquals(2, kills(ops, Instant.parse("2026-11-16T09:00:00Z")).size());
    }

    @Test
    void theSameRowTwiceInOneReportIsOneEvent() throws Exception {
        fileEngine(facts(row(KILL_TIME, KILL), row(KILL_TIME, KILL)));
        assertEquals(1, kills(new InMemoryOpsStore(), Instant.parse("2026-11-16T09:00:00Z")).size());
    }

    @Test
    void theLowerBoundIsTheLaterOfLookBackAndLastBoot() {
        assertEquals(Instant.parse("2026-11-16T09:30:00Z"),
                ExternalKillPostmortemScheduler.panelKillNotBefore("2026-11-16T09:00:00Z", "2026-11-16T09:30:00Z"));
        assertEquals(Instant.parse("2026-11-16T09:00:00Z"),
                ExternalKillPostmortemScheduler.panelKillNotBefore("2026-11-16T09:00:00Z", null));
        assertEquals(Instant.parse("2026-11-16T09:30:00Z"),
                ExternalKillPostmortemScheduler.panelKillNotBefore("garbage", "2026-11-16T09:30:00Z"));
    }
}
