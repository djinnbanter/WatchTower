package dev.mcstatus.watchtower.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.PreCrashContextBuilder;
import dev.mcstatus.watchtower.core.live.JsonMetricsStore;
import dev.mcstatus.watchtower.core.live.LiveHistoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreCrashContextBuilderMetricsTest {

    @Test
    void buildWithMetricsEqualsBuildForTheSameLoadedData(@TempDir Path tmp) throws Exception {
        Path historyFile = tmp.resolve("live-history.json");
        LiveHistoryStore writer = new LiveHistoryStore();
        writer.configure(1, 24, 30, null);
        for (int i = 9; i >= 0; i--) {
            JsonObject snap = new JsonObject();
            snap.addProperty("tps", 18.0 + i * 0.2);
            snap.addProperty("mspt", 40.0 + i);
            snap.addProperty("players_online", i);
            writer.append(snap);
            Thread.sleep(5);
        }
        LiveHistoryStore.writeSnapshot(historyFile, writer.snapshotForFlush());

        LiveHistoryStore engine = new LiveHistoryStore();
        engine.configure(1, 24, 30, historyFile);
        engine.loadFromDisk();
        JsonMetricsStore metrics = new JsonMetricsStore();
        metrics.configureLive(1, 24, 30, historyFile);
        metrics.loadLive();

        Path log = tmp.resolve("logs").resolve("latest.log");
        Files.createDirectories(log.getParent());
        Files.writeString(log, "", StandardCharsets.UTF_8);
        long crashEpoch = Instant.now().getEpochSecond();

        JsonObject viaEngine = PreCrashContextBuilder.build(
                crashEpoch, 10, engine, log, new JsonObject(), new JsonArray());
        JsonObject viaMetrics = PreCrashContextBuilder.buildWithMetrics(
                crashEpoch, 10, metrics, log, new JsonObject(), new JsonArray());

        assertTrue(viaEngine.has("tps"), "the engine result carries the live window");
        assertTrue(viaEngine.getAsJsonObject("tps").has("points")
                        && viaEngine.getAsJsonObject("tps").getAsJsonArray("points").size() > 0,
                "the loaded file put points in the window");
        assertFalse(viaEngine.has("unavailable_reason"), "points were found, so no 'unavailable' note");
        assertEquals(viaEngine, viaMetrics);
    }
}
