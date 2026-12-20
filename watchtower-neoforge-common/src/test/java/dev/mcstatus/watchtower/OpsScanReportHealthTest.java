package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The live Issues refresh does not read the latest report (21 Nov: old reports are not part of the grade). The file
 * name is from when this pinned the report health word; it now pins the whole rule for the refresh path: a latest
 * report that says warning or critical, or lists an unreviewed crash, writes nothing to the ops cache and does not
 * move the stored grade or crash count.
 */
class OpsScanReportHealthTest {

    @TempDir
    Path serverDir;

    @BeforeEach
    void reset() {
        FactsCache.resetForTests();
    }

    private void writeLatestReport(String word) throws Exception {
        Path reportDir = WatchtowerPaths.reportDir(serverDir);
        Files.createDirectories(reportDir);
        Path facts = reportDir.resolve(ReportNames.factsName("2026-11-01_00-00-00"));
        Files.writeString(facts, "{\"health\":{\"status\":\"" + word + "\"}}\n", StandardCharsets.UTF_8);
    }

    private OpsStore seededStore(boolean withCrashCount) throws Exception {
        OpsStore store = StorageHandles.opsStoreForServer(serverDir);
        JsonObject seed = JsonParser.parseString("{\"issues_live\":["
                + "{\"id\":\"issue.a\",\"severity\":\"warning\",\"status\":\"open\"},"
                + "{\"id\":\"issue.b\",\"severity\":\"warning\",\"status\":\"open\"}],"
                + (withCrashCount ? "\"crashes\":{\"unreviewed\":0}," : "")
                + "\"scorecard\":{\"low_tps_minutes_24h\":0,\"mspt_p95_24h\":21.0,\"sample_minutes_24h\":30}}")
                .getAsJsonObject();
        StatusStamp.save(store, save -> {
            for (String key : seed.keySet()) {
                save.document().add(key, seed.get(key).deepCopy());
            }
        });
        return store;
    }

    @Test
    void aLiveRefreshIgnoresTheLatestReportsHealthWord() throws Exception {
        for (String word : new String[] {"warning", "critical"}) {
            OpsStore store = seededStore(true);
            writeLatestReport(word);
            OpsScanService.refreshIssuesLive(new Stub(serverDir));
            JsonObject doc = store.readDocument();
            assertEquals(false, doc.has(OpsCacheSchema.REPORT_HEALTH), word + ": no report_health written");
            assertEquals("healthy", doc.getAsJsonObject(OpsCacheSchema.STATUS).get("grade").getAsString(), word);
        }
    }

    @Test
    void aLiveRefreshDoesNotCountTheLatestReportsCrashesWhenTheCacheHasNoCount() throws Exception {
        OpsStore store = seededStore(false);
        Path reportDir = WatchtowerPaths.reportDir(serverDir);
        Files.createDirectories(reportDir);
        Files.writeString(reportDir.resolve(ReportNames.factsName("2026-11-01_00-00-00")),
                "{\"health\":{\"status\":\"critical\"},\"optional\":{\"crash_summaries\":[{\"file\":\"crash-a.txt\"}]}}",
                StandardCharsets.UTF_8);
        OpsScanService.refreshIssuesLive(new Stub(serverDir));
        JsonObject status = store.readDocument().getAsJsonObject(OpsCacheSchema.STATUS);
        assertEquals(0, status.get("unreviewed_crashes").getAsInt());
        assertEquals("healthy", status.get("grade").getAsString());
    }

    private static WatchtowerSample.Sample emptySample() {
        return new WatchtowerSample.Sample(
                50, 20, 0, -1, -1, 0, List.of(),
                new WatchtowerSample.SessionMspt(0, 0, 0, 0, Instant.EPOCH),
                new WatchtowerSample.HeapMb(100, 200, 512),
                List.of(),
                List.of());
    }

    private static final class Stub implements ServerContext {
        private final Path dir;

        Stub(Path dir) {
            this.dir = dir;
        }

        @Override public Path serverDirectory() { return dir; }
        @Override public void execute(Runnable task) { task.run(); }
        @Override public boolean runSparkCommand(dev.mcstatus.watchtower.runtime.SparkCommand command) { return false; }
        @Override public boolean isModLoaded(String modId) { return false; }
        @Override public int playerCount() { return 0; }
        @Override public String modId() { return "watchtower"; }
        @Override public String modVersion() { return "test"; }
        @Override public String minecraftVersion() { return "1.21.1"; }
        @Override public Logger logger() { return LoggerFactory.getLogger("OpsScanReportHealthTest"); }
        @Override public List<OnlinePlayerView> onlinePlayers() { return new ArrayList<>(); }
        @Override public WatchtowerSample.Sample collectSample() { return emptySample(); }
        @Override public WatchtowerSample.Sample collectSampleLight() { return emptySample(); }
        @Override public double smoothedMspt() { return 50; }
        @Override public WatchtowerSample.SessionMspt sessionMspt() {
            return new WatchtowerSample.SessionMspt(0, 0, 0, 0, Instant.EPOCH);
        }
    }
}
