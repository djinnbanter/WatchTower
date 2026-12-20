package dev.mcstatus.watchtower.core.collect.spark;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Pins the 4/3/2/1 scale: an unknown or null severity stays below info, as before the shared order. */
class SparkSeverityRankPinTest {

    @Test
    void scaleIsUnchanged() {
        assertEquals(4, SparkRecommendationBuilder.severityRank("critical"));
        assertEquals(4, SparkRecommendationBuilder.severityRank("danger"));
        assertEquals(4, SparkRecommendationBuilder.severityRank("error"));
        assertEquals(3, SparkRecommendationBuilder.severityRank("warning"));
        assertEquals(3, SparkRecommendationBuilder.severityRank("warn"));
        assertEquals(2, SparkRecommendationBuilder.severityRank("info"));
        assertEquals(1, SparkRecommendationBuilder.severityRank("low"));
        assertEquals(1, SparkRecommendationBuilder.severityRank(null));
    }
}
