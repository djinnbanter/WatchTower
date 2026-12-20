package dev.mcstatus.watchtower.core.collect.spark;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.SparkGoldenSupport;
import dev.mcstatus.watchtower.core.spark.proto.SparkSamplerProtos;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R53 T5: the raw read and decode step. For every Spark fixture, what {@link SparkReader} reads gives the same
 * thread list, mod catalog, mod rollups and source rollups that {@code SparkParser.toFacts} gave before the split
 * (golden records in {@code src/test/resources/spark-golden}).
 */
class SparkReaderTest {

    @Test
    void serverThreadNames() {
        assertTrue(SparkReader.isServerThread("Server thread"));
        assertTrue(SparkReader.isServerThread("SERVER THREAD"));
        assertTrue(SparkReader.isServerThread("MinecraftServer"));
        assertFalse(SparkReader.isServerThread("Worker-Main-3"));
        assertFalse(SparkReader.isServerThread(null));
    }

    @Test
    void everyFixtureReadsLikeBefore() throws Exception {
        for (Path fixture : SparkGoldenSupport.fixtures()) {
            String name = SparkGoldenSupport.name(fixture);
            SparkSamplerProtos.SamplerData data = SparkGoldenSupport.data(fixture);
            SparkSamplerProtos.SamplerMetadata meta = data.getMetadata();
            JsonObject sections = SparkGoldenSupport.golden(fixture).getAsJsonObject("sections");

            SparkModel.ThreadScan scan = SparkReader.scanThreads(data);
            assertNotNull(scan, name);
            assertEquals(sections.get("threads_analyzed").getAsString(),
                    SparkGoldenSupport.hash(scan.threadNames()), name + " threads_analyzed");

            JsonObject catalog = SparkReader.buildModCatalog(meta);
            SparkReader.addSyntheticSources(catalog);
            if (sections.has("mod_catalog")) {
                assertEquals(sections.get("mod_catalog").getAsString(), SparkGoldenSupport.hash(catalog),
                        name + " mod_catalog");
            } else {
                assertTrue(catalog.entrySet().isEmpty(), name + " mod_catalog stays out when empty");
            }

            Map<String, SparkParser.ModRollup> rollups = SparkReader.rollupMods(SparkModel.sortFrames(scan.frames()),
                    scan.normalizationWeight());
            JsonArray rollupJson = new JsonArray();
            for (SparkParser.ModRollup r : rollups.values()) {
                rollupJson.add(r.toRollupJson(catalog));
            }
            assertEquals(sections.get("mod_rollups").getAsString(), SparkGoldenSupport.hash(rollupJson),
                    name + " mod_rollups");
            // The summary adds the platform_or_infrastructure flag to each source row (R64 T11); the reader's rows are the rest.
            JsonElement sources = SparkSummary.flagPlatformSources(SparkReader.sourceRollups(rollups, catalog),
                    SparkGoldenSupport.limits());
            assertEquals(sections.get("source_rollups").getAsString(), SparkGoldenSupport.hash(sources),
                    name + " source_rollups");
        }
    }

    @Test
    void emptyDataReadsAsNoThreads() {
        SparkModel.ThreadScan scan = SparkReader.scanThreads(SparkSamplerProtos.SamplerData.getDefaultInstance());
        assertTrue(scan.frames().isEmpty());
        assertEquals(0, scan.threadNames().size());
        assertEquals(1.0, scan.normalizationWeight());
    }
}
