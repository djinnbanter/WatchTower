package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.*;

class ScorecardBuilderTest {

    @Test
    void build_degradedWhenLowTpsSpikes() throws Exception {
        Instant recent = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        String t0 = recent.minus(30, ChronoUnit.MINUTES).toString();
        String t1 = recent.minus(29, ChronoUnit.MINUTES).toString();
        Path rollups = Files.createTempFile("rollups", ".json");
        Files.writeString(rollups, """
                {"retention_days":90,"rows":[
                  {"ts":"%s","low_tps_flag":true,"mspt_p95":55,"mspt_jitter_max":12},
                  {"ts":"%s","low_tps_flag":true,"mspt_p95":48,"mspt_jitter_max":10}
                ]}
                """.formatted(t0, t1));

        JsonObject facts = new JsonObject();
        JsonObject health = new JsonObject();
        health.addProperty("status", "ok");
        facts.add("health", health);

        JsonObject opsCache = JsonParser.parseString("""
                {"crashes":{"unreviewed":0,"latest":{"file":"c.txt","display_label":"Test"}}}
                """).getAsJsonObject();

        JsonObject scorecard = ScorecardBuilder.build(opsCache, rollups, 19.5, 50.0, 1);
        assertEquals("degraded", scorecard.get("grade").getAsString());
        assertTrue(scorecard.has("grade_reasons"));
        assertTrue(scorecard.getAsJsonArray("grade_reasons").size() >= 1);
        assertEquals("low_tps_24h",
                scorecard.getAsJsonArray("grade_reasons").get(0).getAsJsonObject().get("code").getAsString());
        assertTrue(scorecard.getAsJsonObject("performance").get("low_tps_minutes_24h").getAsInt() >= 2);
        Files.deleteIfExists(rollups);
    }

    @Test
    void build_criticalWhenUnreviewedCrashes() {
        JsonObject facts = new JsonObject();
        JsonObject health = new JsonObject();
        health.addProperty("status", "critical");
        facts.add("health", health);

        JsonObject opsCache = JsonParser.parseString("""
                {"crashes":{"unreviewed":2,"latest":{"file":"c.txt","display_label":"Watchdog"}}}
                """).getAsJsonObject();

        JsonObject scorecard = ScorecardBuilder.build(opsCache, Path.of("nonexistent.json"), 19.5, 50.0, 5);
        assertEquals("critical", scorecard.get("grade").getAsString());
        assertEquals("Critical", scorecard.get("grade_word").getAsString());
        assertEquals(2, scorecard.getAsJsonObject("crashes").get("unreviewed").getAsInt());
    }

    private static JsonObject factsWith(String status) {
        JsonObject facts = new JsonObject();
        JsonObject health = new JsonObject();
        health.addProperty("status", status);
        facts.add("health", health);
        return facts;
    }

    @Test
    void unreviewedCrashIsCriticalWhenHealthReportIsOk() {
        JsonObject opsCache = JsonParser.parseString("{\"crashes\":{\"unreviewed\":1}}").getAsJsonObject();
        JsonObject sc = ScorecardBuilder.build(
                opsCache, Path.of("nonexistent.json"), 19.5, 50.0, 5);
        assertEquals("critical", sc.get("grade").getAsString());
        assertEquals("Critical", sc.get("grade_word").getAsString());
        JsonObject r = sc.getAsJsonArray("grade_reasons").get(0).getAsJsonObject();
        assertEquals("unreviewed_crashes", r.get("code").getAsString());
        assertEquals("1 unreviewed crash report", r.get("message").getAsString());
        assertEquals("crashes", r.get("tab").getAsString());
        assertEquals("critical", r.get("severity").getAsString());
    }

    @Test
    void unreviewedCrashBeatsWarningHealthReport() {
        JsonObject opsCache = JsonParser.parseString("{\"crashes\":{\"unreviewed\":2}}").getAsJsonObject();
        JsonObject sc = ScorecardBuilder.build(
                opsCache, Path.of("nonexistent.json"), 19.5, 50.0, 5);
        assertEquals("critical", sc.get("grade").getAsString());
        assertEquals("2 unreviewed crash reports",
                sc.getAsJsonArray("grade_reasons").get(0).getAsJsonObject().get("message").getAsString());
    }

    @Test
    void noFactsAndUnreviewedCrashIsCritical() {
        JsonObject opsCache = JsonParser.parseString("{\"crashes\":{\"unreviewed\":1}}").getAsJsonObject();
        JsonObject sc = ScorecardBuilder.build(
                opsCache, Path.of("nonexistent.json"), 19.5, 50.0, 5);
        assertEquals("critical", sc.get("grade").getAsString());
    }

    @Test
    void stringUnreviewedDoesNotThrow() {
        JsonObject opsCache = JsonParser.parseString("{\"crashes\":{\"unreviewed\":\"abc\"}}").getAsJsonObject();
        JsonObject sc = ScorecardBuilder.build(
                opsCache, Path.of("nonexistent.json"), 19.5, 50.0, 5);
        assertNotEquals("critical", sc.get("grade").getAsString());
    }

    @Test
    void build_reportHealthWordDoesNotGrade() {
        JsonObject facts = new JsonObject();
        JsonObject health = new JsonObject();
        health.addProperty("status", "warning");
        facts.add("health", health);

        JsonObject opsCache = JsonParser.parseString(
                "{\"crashes\":{\"unreviewed\":0}}").getAsJsonObject();

        JsonObject scorecard = ScorecardBuilder.build(
                opsCache, Path.of("nonexistent.json"), 19.5, 50.0, 5);
        // No rollup file here, so the one reason is the empty history. Never a report-health reason.
        assertEquals("degraded", scorecard.get("grade").getAsString());
        assertEquals(1, scorecard.getAsJsonArray("grade_reasons").size());
        assertEquals("no_rollup_history",
                scorecard.getAsJsonArray("grade_reasons").get(0).getAsJsonObject()
                        .get("code").getAsString());
        health.addProperty("status", "critical");
        assertEquals("degraded", ScorecardBuilder.build(
                opsCache, Path.of("nonexistent.json"), 19.5, 50.0, 5).get("grade").getAsString());
    }

    @Test
    void criticalReportHealthDoesNotMakeLowTpsCritical() throws Exception {
        Instant recent = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        String t0 = recent.minus(10, ChronoUnit.MINUTES).toString();
        Path rollups = Files.createTempFile("rollups", ".json");
        Files.writeString(rollups, """
                {"retention_days":90,"rows":[
                  {"ts":"%s","low_tps_flag":true,"mspt_p95":80,"mspt_jitter_max":12}
                ]}
                """.formatted(t0));
        JsonObject facts = new JsonObject();
        JsonObject health = new JsonObject();
        health.addProperty("status", "critical");
        facts.add("health", health);
        JsonObject opsCache = JsonParser.parseString("{\"crashes\":{\"unreviewed\":0}}").getAsJsonObject();

        JsonObject scorecard = ScorecardBuilder.build(opsCache, rollups, 19.5, 50.0, 1);
        // The report word is not an input: low TPS and a high MSPT p95 degrade it, nothing more.
        assertEquals("degraded", scorecard.get("grade").getAsString());
        assertEquals("Degraded", scorecard.get("grade_word").getAsString());
        assertEquals(java.util.List.of("low_tps_24h", "mspt_p95_24h"),
                java.util.stream.StreamSupport.stream(scorecard.getAsJsonArray("grade_reasons").spliterator(), false)
                        .map(e -> e.getAsJsonObject().get("code").getAsString()).toList());
        Files.deleteIfExists(rollups);
    }

    @Test
    void missingRollupFileIsDegradedWhenHealthIsOk() {
        JsonObject facts = new JsonObject();
        JsonObject health = new JsonObject();
        health.addProperty("status", "ok");
        facts.add("health", health);
        JsonObject opsCache = JsonParser.parseString("{\"crashes\":{\"unreviewed\":0}}").getAsJsonObject();

        JsonObject scorecard = ScorecardBuilder.build(
                opsCache, Path.of("nonexistent.json"), 19.5, 50.0, 5);
        assertEquals("degraded", scorecard.get("grade").getAsString());
        assertEquals("Degraded", scorecard.get("grade_word").getAsString());
    }

    @Test
    void oneThousandMsTickDoesNotDegradeWhenP95IsUnderTheWarnLine() throws Exception {
        Instant recent = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        String t0 = recent.minus(10, ChronoUnit.MINUTES).toString();
        Path rollups = Files.createTempFile("rollups", ".json");
        Files.writeString(rollups, """
                {"retention_days":90,"rows":[
                  {"ts":"%s","low_tps_flag":false,"mspt_p95":40,"mspt_jitter_max":1000}
                ]}
                """.formatted(t0));

        JsonObject facts = new JsonObject();
        JsonObject health = new JsonObject();
        health.addProperty("status", "ok");
        facts.add("health", health);
        JsonObject opsCache = JsonParser.parseString(
                "{\"crashes\":{\"unreviewed\":0}}").getAsJsonObject();

        JsonObject scorecard = ScorecardBuilder.build(opsCache, rollups, 19.5, 50.0, 5);
        assertEquals("healthy", scorecard.get("grade").getAsString());
        assertFalse(scorecard.getAsJsonArray("grade_reasons").toString().contains("mspt_max"));
        assertFalse(scorecard.getAsJsonArray("grade_reasons").toString().contains("jitter"));
        Files.deleteIfExists(rollups);
    }
}
