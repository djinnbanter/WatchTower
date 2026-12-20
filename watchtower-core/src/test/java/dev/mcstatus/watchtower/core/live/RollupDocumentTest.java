package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RollupDocumentTest {

    @TempDir
    Path dir;

    private static JsonObject row(long agoSec, double tps) {
        long minute = Instant.now().getEpochSecond() - agoSec;
        minute -= minute % 60;
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        acc.addSample(tps, 20.0, 3, 2.0, 6.0, 30.0, 19.5);
        return acc.finalizeRow(minute);
    }

    @Test
    void documentMatchesWrittenFile() throws IOException {
        List<JsonObject> rows = List.of(row(3600, 19.0), row(600, 20.0));
        Path file = dir.resolve("r.json");
        PerformanceRollupWriter.writeFile(file, 90, rows);
        JsonObject parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(PerformanceRollupWriter.document(90, rows), parsed);
    }

    @Test
    void jsonStoreIncludesUnflushedRow() throws IOException {
        Path file = dir.resolve("performance-rollups.json");
        PerformanceRollupWriter.writeFile(file, 90, List.of());
        JsonMetricsStore s = new JsonMetricsStore();
        s.configureLive(1, 24, 30, dir.resolve("live-history.json"));
        s.configureRollups(file, 90, true);
        JsonObject r = row(600, 20.0);
        s.appendRollup(r);
        long mtime = Files.getLastModifiedTime(file).toMillis();
        long size = Files.size(file);
        String text = s.rollupsDocumentText(90);
        assertTrue(text.contains(r.get("ts").toString()), text);
        assertEquals(mtime, Files.getLastModifiedTime(file).toMillis());
        assertEquals(size, Files.size(file));
    }

    @Test
    void bindAcceptsPlainRollupSource() throws IOException {
        Path staged = dir.resolve("staged.json");
        PerformanceRollupWriter.writeFile(staged, 90, List.of(row(600, 20.0)));
        Path p = dir.resolve("bound.json");
        MetricsStores.bind(p, new FileRollupSource(staged));
        try {
            assertEquals(1, MetricsStores.rollupsAt(p).rollupsForHours(24).size());
        } finally {
            MetricsStores.unbind(p);
        }
    }
}
