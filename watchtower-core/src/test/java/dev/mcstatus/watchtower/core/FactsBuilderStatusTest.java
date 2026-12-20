package dev.mcstatus.watchtower.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.FactsAssembly;
import dev.mcstatus.watchtower.core.analyze.FactsGather;
import dev.mcstatus.watchtower.core.analyze.FactsStatusStep;
import dev.mcstatus.watchtower.core.brief.BriefWriter;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The brief and health.status say what the status block says (R64 12a). */
class FactsBuilderStatusTest {

    private static final Instant NOW = Instant.parse("2026-11-07T12:00:00Z");

    /** Fixture: ValidatePocTest base staging, java down, SERVER_DOWN and ABNORMAL_STOP suppressed. */
    private static JsonObject suppressedDownStaging() {
        JsonObject staging = ValidatePocTest.baseStagingPublic();
        staging.getAsJsonObject("flags").addProperty("java_running", false);
        staging.getAsJsonObject("meta").addProperty("issue_suppressions", "SERVER_DOWN,ABNORMAL_STOP");
        return staging;
    }

    private static JsonObject report(JsonObject staging, JsonObject ops) {
        LimitResolver limits = LimitResolver.bookOnly(RulebookService.builtin().current());
        return new FactsAssembly(List.of(FactsStatusStep.forReport(ops, limits, NOW)))
                .assemble(FactsGather.gather(staging, NOW, limits)).json();
    }

    @Test
    void briefAndHealthReadTheStatusBlock() {
        // Two unreviewed crashes in the live cache; the suppressed issues leave the queue empty.
        // The old code worked health.status out from the empty queue ("ok") beside a block that said "critical".
        JsonObject ops = JsonParser.parseString("{\"crashes\":{\"unreviewed\":2}}").getAsJsonObject();
        JsonObject facts = report(suppressedDownStaging(), ops);

        assertTrue(facts.getAsJsonArray("issues").isEmpty(), "suppressed issues must leave the queue");
        JsonObject block = facts.getAsJsonObject("status");
        assertEquals("critical", block.get("status").getAsString());
        assertEquals(block.get("status").getAsString(), facts.getAsJsonObject("health").get("status").getAsString());
        assertTrue(BriefWriter.writeBrief(facts).contains("CRITICAL"), "the brief must say what the block says");
    }

    @Test
    void withoutAnOpsCacheTheReportsOwnInputsFeedTheSameStatus() {
        JsonObject facts = report(suppressedDownStaging(), null);
        assertEquals("ok", facts.getAsJsonObject("status").get("status").getAsString());
        assertEquals("ok", facts.getAsJsonObject("health").get("status").getAsString());
        assertFalse(BriefWriter.writeBrief(facts).contains("CRITICAL"));
    }
}
