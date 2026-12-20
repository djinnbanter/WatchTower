package dev.mcstatus.watchtower.core.collect.spark;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.SparkGoldenSupport;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R53 T5: the parsed model. For every Spark fixture the method frames the model sorts and writes out give the same
 * {@code top_methods}, {@code deep} and {@code threads_other} that {@code SparkParser.toFacts} gave before the split.
 */
class SparkModelTest {

    @Test
    void everyFixtureModelsLikeBefore() throws Exception {
        for (Path fixture : SparkGoldenSupport.fixtures()) {
            String name = SparkGoldenSupport.name(fixture);
            JsonObject sections = SparkGoldenSupport.golden(fixture).getAsJsonObject("sections");
            SparkModel.ThreadScan scan = SparkReader.scanThreads(SparkGoldenSupport.data(fixture));
            List<SparkModel.MethodFrame> sorted = SparkModel.sortFrames(scan.frames());
            double norm = scan.normalizationWeight();

            assertEquals(sections.get("top_methods").getAsString(),
                    SparkGoldenSupport.hash(SparkModel.methodsJson(sorted, norm, SparkParser.TOP_METHODS)),
                    name + " top_methods");
            JsonObject deep = new JsonObject();
            deep.add("top_methods", SparkModel.methodsJson(sorted, norm, SparkParser.DEEP_METHODS));
            assertEquals(sections.get("deep").getAsString(), SparkGoldenSupport.hash(deep), name + " deep");

            JsonArray other = SparkModel.otherThreadsJson(scan.otherThreads(), scan.allThreadWeight());
            if (sections.has("threads_other")) {
                assertEquals(sections.get("threads_other").getAsString(), SparkGoldenSupport.hash(other),
                        name + " threads_other");
            } else {
                assertTrue(other.isEmpty(), name + " threads_other stays out when empty");
            }
        }
    }

    @Test
    void numberHelpers() {
        assertEquals(1.23, SparkModel.round2(1.2345));
        assertEquals(12.35, SparkModel.usagePercent(0.12345));
        assertEquals(-1.0, SparkModel.usagePercent(-1.0));
        JsonObject out = new JsonObject();
        SparkModel.addNonnegative(out, "ok", 2.5);
        SparkModel.addNonnegative(out, "negative", -1.0);
        SparkModel.addNonnegative(out, "nan", Double.NaN);
        SparkModel.addNonnegative(out, "count", 7);
        assertTrue(out.has("ok"));
        assertFalse(out.has("negative"));
        assertFalse(out.has("nan"));
        assertEquals(7, out.get("count").getAsInt());
    }
}
