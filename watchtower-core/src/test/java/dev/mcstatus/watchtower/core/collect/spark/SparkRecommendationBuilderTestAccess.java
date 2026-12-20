package dev.mcstatus.watchtower.core.collect.spark;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.SparkWorldRules;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;

import java.util.Map;

/** Test-source bridge for the sink overloads and world inputs of {@link SparkRecommendationBuilder}. */
public final class SparkRecommendationBuilderTestAccess {
    private SparkRecommendationBuilderTestAccess() {
    }

    public static void enrich(JsonObject profile, LimitResolver limits) {
        SparkRecommendationBuilder.enrich(profile, limits);
    }

    public static void enrich(JsonObject profile, LimitResolver limits, Map<String, AdviceDecision> sink) {
        SparkRecommendationBuilder.enrich(profile, limits, sink);
    }

    public static void mergeModRecommendations(JsonObject profile, JsonArray modRecs, LimitResolver limits,
            Map<String, AdviceDecision> sink) {
        SparkRecommendationBuilder.mergeModRecommendations(profile, modRecs, limits, sink);
    }

    public static SparkWorldRules.Inputs worldInputs(JsonObject profile, LimitResolver limits) {
        return SparkRecommendationBuilder.worldInputs(profile, limits);
    }
}
