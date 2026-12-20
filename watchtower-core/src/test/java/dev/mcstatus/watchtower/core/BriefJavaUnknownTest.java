package dev.mcstatus.watchtower.core;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ReportPipeline;
import dev.mcstatus.watchtower.core.brief.BriefWriter;
import dev.mcstatus.watchtower.core.brief.TldrBuilder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R40 fix round 1: the brief and the TLDR must not call an unknown server down. */
class BriefJavaUnknownTest {

    private static final String UNKNOWN_SENTENCE = "Could not tell whether the server is running.";

    private static JsonObject facts(boolean javaRunning, boolean unknown) {
        JsonObject staging = ValidatePocTest.baseStagingPublic();
        JsonObject flags = staging.getAsJsonObject("flags");
        flags.addProperty("java_running", javaRunning);
        if (unknown) {
            flags.addProperty("java_running_unknown", true);
        }
        staging.addProperty("health_log_gap_minutes", 90);
        return ReportPipeline.buildFacts(staging, limits());
    }

    @Test
    void unknownBriefNeverSaysDown() {
        String brief = BriefWriter.writeBrief(facts(false, true));
        assertFalse(brief.contains("DOWN"), brief);
        assertFalse(brief.contains("NOT RUNNING"), brief);
        assertFalse(brief.contains("Server is down."), brief);
        assertTrue(brief.contains("Java: UNKNOWN"), brief);
        assertTrue(brief.contains("Java process: UNKNOWN"), brief);
        assertTrue(brief.contains(UNKNOWN_SENTENCE), brief);
    }

    @Test
    void unknownTldrSaysSo() {
        String tldr = TldrBuilder.buildTldr(facts(false, true));
        assertTrue(tldr.contains(UNKNOWN_SENTENCE), tldr);
        assertFalse(tldr.contains("Server is down."), tldr);
    }

    @Test
    void unknownCurrentStatusIsNotWorseThanTheFindings() {
        JsonObject facts = facts(false, true);
        assertEquals(0, facts.getAsJsonArray("issues").size(), facts.getAsJsonArray("issues").toString());
        assertEquals("ok", facts.getAsJsonObject("health").get("current_status").getAsString());
    }

    @Test
    void knownFalseStillPrintsDown() {
        JsonObject facts = facts(false, false);
        String brief = BriefWriter.writeBrief(facts);
        assertTrue(brief.contains("Java: DOWN"), brief);
        assertTrue(brief.contains("Java process: NOT RUNNING"), brief);
        assertTrue(TldrBuilder.buildTldr(facts).contains("Server is down."));
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
