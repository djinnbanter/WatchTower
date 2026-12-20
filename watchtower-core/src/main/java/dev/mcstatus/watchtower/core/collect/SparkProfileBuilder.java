package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.spark.SparkParser;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;

import java.time.Duration;

/**
 * Builds the full {@code optional.spark_profile} JSON from a collected CPU export.
 */
public final class SparkProfileBuilder {

    private SparkProfileBuilder() {
    }

    public static JsonObject build(SparkCollectResult result, String serverDir, ReportConfig config,
            LimitResolver limits) {
        if (result == null) {
            return null;
        }
        JsonObject profile = SparkParser.toFacts(result, config, limits);
        if (profile == null) {
            return null;
        }
        if (serverDir != null && !serverDir.isBlank()) {
            SparkHeapCollector.collect(serverDir, config).ifPresent(heap -> {
                if (heap.capturedAt() == null || result.capturedAt() == null
                        || Math.abs(Duration.between(result.capturedAt(), heap.capturedAt()).toMinutes()) > 15) {
                    return;
                }
                JsonObject heapSummary = SparkHeapParser.toSummary(heap, result);
                if (heapSummary != null) {
                    profile.add("heap_summary", heapSummary);
                }
            });
        }
        SparkRecommendationBuilder.enrich(profile, limits);
        return profile;
    }
}
