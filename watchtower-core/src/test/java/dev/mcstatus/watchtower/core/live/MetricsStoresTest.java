package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where a reader gets its rollups from, and how a store is bound for a path. */
class MetricsStoresTest {

    @TempDir
    Path temp;

    final List<Path> bound = new ArrayList<>();

    @AfterEach
    void unbindAll() {
        for (Path p : bound) {
            MetricsStores.unbind(p);
        }
    }

    private void bind(Path path, MetricsStore store) {
        bound.add(path);
        MetricsStores.bind(path, store);
    }

    private static JsonObject row(Instant ts, double tps) {
        JsonObject row = new JsonObject();
        row.addProperty("ts", ts.truncatedTo(ChronoUnit.SECONDS).toString());
        row.addProperty("tps_avg", tps);
        row.addProperty("tps_min", tps);
        row.addProperty("mspt_avg", 20.0);
        row.addProperty("mspt_max", 30.0);
        return row;
    }

    private static Path writeRollupFile(Path file, double tps) throws Exception {
        Instant now = Instant.now();
        String json = "{\"retention_days\":90,\"rows\":["
                + row(now.minusSeconds(120), tps) + ","
                + row(now.minusSeconds(60), tps) + "]}";
        Files.writeString(file, json, StandardCharsets.UTF_8);
        return file;
    }

    private static MetricsStore memoryWithRows(int count) {
        MetricsStore store = new InMemoryMetricsStore();
        store.configureRollups(null, 90, true);
        Instant now = Instant.now();
        for (int i = 0; i < count; i++) {
            store.appendRollup(row(now.minusSeconds(60L * (count - i)), 19.5));
        }
        return store;
    }

    @Test
    void unboundPathReadsTheFile() throws Exception {
        Path file = writeRollupFile(temp.resolve("performance-rollups.json"), 19.0);

        RollupSource source = MetricsStores.rollupsAt(file);

        assertEquals(PerformanceRollupWriter.loadRowsFromFile(file, 24), source.rollupsForHours(24));
        assertEquals(2, source.rollupsForHours(24).size());
        assertEquals(PerformanceRollupWriter.summarizeFromFile(file, 24), source.rollupSummary(24));
    }

    @Test
    void unboundMissingFileIsEmpty() {
        Path missing = temp.resolve("nope.json");

        RollupSource source = MetricsStores.rollupsAt(missing);

        assertTrue(source.rollupsForHours(24).isEmpty());
        assertEquals(PerformanceRollupWriter.summarizeFromFile(missing, 24), source.rollupSummary(24));
    }

    @Test
    void nullPathReadsEmpty() {
        RollupSource source = MetricsStores.rollupsAt(null);

        assertTrue(source.rollupsForHours(24).isEmpty());
        assertEquals(PerformanceRollupWriter.summarizeFromFile(null, 24), source.rollupSummary(24));
    }

    @Test
    void boundStoreServesReadersWithNoFile() {
        Path path = temp.resolve("performance-rollups.json");
        MetricsStore memory = memoryWithRows(3);
        bind(path, memory);

        List<JsonObject> rows = MetricsStores.rollupsAt(path).rollupsForHours(24);

        assertEquals(3, rows.size());
        assertEquals(memory.rollupsForHours(24), rows);
        assertFalse(Files.exists(path));
    }

    @Test
    void bindingIsKeyedByNormalisedAbsolutePath() {
        Path viaDot = temp.resolve(".").resolve("performance-rollups.json");
        Path plain = temp.resolve("performance-rollups.json");
        bind(viaDot, memoryWithRows(2));

        assertEquals(2, MetricsStores.rollupsAt(plain).rollupsForHours(24).size());
    }

    @Test
    void unbindRestoresTheFileReader() throws Exception {
        Path file = writeRollupFile(temp.resolve("performance-rollups.json"), 18.0);
        bind(file, memoryWithRows(5));
        assertEquals(5, MetricsStores.rollupsAt(file).rollupsForHours(24).size());

        MetricsStores.unbind(file);

        assertEquals(2, MetricsStores.rollupsAt(file).rollupsForHours(24).size());
    }

    @Test
    void nullArgumentsAreRejected() {
        Path p = temp.resolve("x.json");
        MetricsStore store = new InMemoryMetricsStore();
        assertThrows(NullPointerException.class, () -> MetricsStores.bind(null, store));
        assertThrows(NullPointerException.class, () -> MetricsStores.bind(p, null));
        assertThrows(NullPointerException.class, () -> MetricsStores.unbind(null));
    }
}
