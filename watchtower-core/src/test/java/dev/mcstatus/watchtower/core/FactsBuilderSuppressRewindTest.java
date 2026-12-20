package dev.mcstatus.watchtower.core;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ReportPipeline;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FactsBuilderSuppressRewindTest {

    @Test
    void suppressingTheOnlyCriticalIssueRewindsHealthStatus() {
        JsonObject staging = ValidatePocTest.baseStagingPublic();
        JsonObject flags = staging.getAsJsonObject("flags");
        flags.addProperty("java_running", false);
        JsonObject meta = staging.getAsJsonObject("meta");
        meta.addProperty("issue_suppressions", "SERVER_DOWN,ABNORMAL_STOP");

        JsonObject facts = ReportPipeline.buildFacts(staging, limits());
        assertTrue(facts.getAsJsonArray("issues").isEmpty(), "suppressed issues must leave the queue");
        assertEquals(
                "ok",
                facts.getAsJsonObject("health").get("status").getAsString(),
                "health.status must rewind with the filtered list (sprint 11)");
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
