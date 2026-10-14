package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ScorecardBuilder;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.collect.JvmHealthCollector;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The file-only readers go through {@link MetricsStores#rollupsAt}: a bound store answers from
 * memory (no file exists), and with nothing bound they read the file as before.
 */
class RollupReadersUseTheBoundStoreTest {

    private static final int ROWS = 6;
    private static final int LOW_TPS_ROWS = 3;

    @TempDir
    Path temp;

    private final List<Path> bound = new ArrayList<>();

    @AfterEach
    void unbindAll() {
        for (Path p : bound) {
            MetricsStores.unbind(p);
        }
    }

    private static List<JsonObject> rows() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        List<JsonObject> out = new ArrayList<>();
        for (int i = 0; i < ROWS; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minusSeconds(60L * (ROWS - i)).toString());
            row.addProperty("tps_avg", 19.0);
            row.addProperty("tps_min", 18.0);
            row.addProperty("mspt_avg", 25.0);
            row.addProperty("mspt_max", 40.0);
            row.addProperty("mspt_p95", 35.0);
            row.addProperty("heap_pressure_pct_avg", 60.0);
            row.addProperty("gc_pause_pct_avg", 2.0);
            row.addProperty("low_tps_flag", i < LOW_TPS_ROWS);
            out.add(row);
        }
        return out;
    }

    /** A store holding the rows, bound at a rollups path where no file exists. */
    private Path boundPath() {
        Path path = temp.resolve("bound").resolve("performance-rollups.json");
        MetricsStore store = new InMemoryMetricsStore();
        store.configureRollups(null, 90, true);
        for (JsonObject row : rows()) {
            store.appendRollup(row);
        }
        bound.add(path);
        MetricsStores.bind(path, store);
        return path;
    }

    /** The same rows in a real file; nothing bound. */
    private Path filePath() throws Exception {
        Path file = temp.resolve("file").resolve("performance-rollups.json");
        Files.createDirectories(file.getParent());
        JsonObject root = new JsonObject();
        root.addProperty("retention_days", 90);
        com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
        rows().forEach(arr::add);
        root.add("rows", arr);
        Files.writeString(file, root.toString(), StandardCharsets.UTF_8);
        return file;
    }

    private static JsonObject jvm(Path p) {
        return JvmHealthCollector.averageL1JvmHealth(p, 24);
    }

    private static int scorecardLowTps(Path p) {
        JsonObject card = ScorecardBuilder.build(new JsonObject(), new JsonObject(), p, 19.0, 50.0, 30);
        return card.getAsJsonObject("performance").get("low_tps_minutes_24h").getAsInt();
    }

    private int opsSaveLowTps(Path rollups) throws Exception {
        InMemoryOpsStore store = new InMemoryOpsStore();
        CrashMtimeScanner.ScanResult empty = new CrashMtimeScanner.ScanResult(
                Instant.now(), 0, 0, List.of(), new LinkedHashMap<>(), new LinkedHashMap<>());
        JsonObject saved = OpsCacheWriter.applyScanResult(
                store, temp.resolve("state.json"), rollups, empty, OpsCacheSchema.SOURCE_SCAN);
        return saved.getAsJsonObject(OpsCacheSchema.SCORECARD).get("low_tps_minutes_24h").getAsInt();
    }

    @Test
    void jvmHealthReadsTheBoundStore() {
        JsonObject out = jvm(boundPath());
        assertEquals(ROWS, out.get("sample_minutes").getAsInt());
        assertEquals(60.0, out.get("heap_pressure_pct_avg").getAsDouble(), 0.001);
    }

    @Test
    void scorecardBuilderReadsTheBoundStore() {
        assertEquals(LOW_TPS_ROWS, scorecardLowTps(boundPath()));
    }

    @Test
    void scorecardInsideAnOpsSaveReadsTheBoundStore() throws Exception {
        assertEquals(LOW_TPS_ROWS, opsSaveLowTps(boundPath()));
    }

    @Test
    void unboundReadersStillReadTheFile() throws Exception {
        Path file = filePath();
        JsonObject out = jvm(file);
        assertEquals(ROWS, out.get("sample_minutes").getAsInt());
        assertEquals(60.0, out.get("heap_pressure_pct_avg").getAsDouble(), 0.001);
        assertEquals(LOW_TPS_ROWS, scorecardLowTps(file));
        assertEquals(LOW_TPS_ROWS, opsSaveLowTps(file));
        assertTrue(Files.isRegularFile(file));
    }
}
