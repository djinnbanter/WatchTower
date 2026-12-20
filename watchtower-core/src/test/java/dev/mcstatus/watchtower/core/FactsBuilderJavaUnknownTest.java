package dev.mcstatus.watchtower.core;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ReportPipeline;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R40 task 5: SERVER_DOWN and ABNORMAL_STOP need a known "not running", never an unknown one. */
class FactsBuilderJavaUnknownTest {

    private static JsonObject stagingWith(boolean javaRunning, boolean unknown) {
        JsonObject staging = ValidatePocTest.baseStagingPublic();
        JsonObject flags = staging.getAsJsonObject("flags");
        flags.addProperty("java_running", javaRunning);
        if (unknown) {
            flags.addProperty("java_running_unknown", true);
        }
        // Activity in the window, no clean stop, and a long silence: every down-state path is open.
        staging.addProperty("health_log_gap_minutes", 90);
        return staging;
    }

    private static Set<String> issueIds(JsonObject facts) {
        Set<String> ids = new HashSet<>();
        for (JsonElement e : facts.getAsJsonArray("issues")) {
            ids.add(e.getAsJsonObject().get("id").getAsString());
        }
        return ids;
    }

    @Test
    void unknownRaisesNoServerDown() {
        JsonObject facts = ReportPipeline.buildFacts(stagingWith(false, true), limits());
        assertFalse(issueIds(facts).contains("issue.server.down"), issueIds(facts).toString());
    }

    @Test
    void unknownRaisesNoAbnormalStop() {
        JsonObject facts = ReportPipeline.buildFacts(stagingWith(false, true), limits());
        assertFalse(issueIds(facts).contains("issue.server.abnormal-stop"), issueIds(facts).toString());
    }

    @Test
    void unknownSaysSoInTheHealthBlock() {
        JsonObject health = ReportPipeline.buildFacts(stagingWith(false, true), limits()).getAsJsonObject("health");
        assertTrue(health.get("java_running_unknown").getAsBoolean());
        assertEquals("Could not tell whether the server is running.", health.get("java_running_note").getAsString());
        JsonObject known = ReportPipeline.buildFacts(stagingWith(false, false), limits()).getAsJsonObject("health");
        assertFalse(known.has("java_running_unknown"));
        assertFalse(known.has("java_running_note"));
    }

    @Test
    void falseStillRaises() {
        Set<String> ids = issueIds(ReportPipeline.buildFacts(stagingWith(false, false), limits()));
        // One row for one stop: the stop row is raised and server down is not (23 Nov ruling).
        assertFalse(ids.contains("issue.server.down"), ids.toString());
        assertTrue(ids.contains("issue.server.abnormal-stop"), ids.toString());
    }

    @Test
    void configCarriesUnknownNextToTheBoolean() {
        ReportConfig unknown = ReportConfig.fromMap(Map.of("JAVA_RUNNING", "unknown"));
        assertTrue(unknown.javaRunningUnknown());
        assertFalse(unknown.javaRunning());
        ReportConfig no = ReportConfig.fromMap(Map.of("JAVA_RUNNING", "false"));
        assertFalse(no.javaRunningUnknown());
        assertFalse(no.javaRunning());
        ReportConfig yes = ReportConfig.fromMap(Map.of("JAVA_RUNNING", "true"));
        assertFalse(yes.javaRunningUnknown());
        assertTrue(yes.javaRunning());
        assertFalse(ReportConfig.fromMap(Map.of()).javaRunningUnknown());
        assertTrue(ReportConfig.builder().javaRunningUnknown(true).build().javaRunningUnknown());
    }

    @Test
    void opsCacheOverrideIsOnlyCopiedNeverReadFromTheEnvironment() {
        assertEquals("", ReportConfig.fromMap(Map.of("OPS_CACHE_FILE", "x.json")).opsCacheFile());
        ReportConfig set = ReportConfig.builder().opsCacheFile("copy/ops-cache.json").build();
        assertEquals("copy/ops-cache.json", set.opsCacheFile());
        assertEquals("copy/ops-cache.json", ReportConfig.builder().from(set).build().opsCacheFile());
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
