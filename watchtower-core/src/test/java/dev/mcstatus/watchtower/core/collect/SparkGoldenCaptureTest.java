package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.spark.SparkParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Writes the Spark goldens from the public {@code SparkParser.toFacts}. Runs only while the marker file {@code build/spark-golden-write} exists. */
class SparkGoldenCaptureTest {

    @Test
    void captureGoldens() throws Exception {
        assumeTrue(java.nio.file.Files.exists(Path.of("build", "spark-golden-write")), "golden capture is opt-in");
        for (Path fixture : SparkGoldenSupport.fixtures()) {
            JsonObject facts = SparkParser.toFacts(SparkGoldenSupport.result(fixture), SparkGoldenSupport.config(),
                    SparkGoldenSupport.limits());
            assertNotNull(facts, fixture.toString());
            SparkGoldenSupport.write(fixture, facts);
        }
    }
}
