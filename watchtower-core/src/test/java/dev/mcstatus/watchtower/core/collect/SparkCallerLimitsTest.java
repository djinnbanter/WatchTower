package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.FactsBuilder;
import dev.mcstatus.watchtower.core.analyze.LiveLimitsReachEveryPathTest;
import dev.mcstatus.watchtower.core.collect.snapshot.StagingBuilder;
import dev.mcstatus.watchtower.core.report.OverviewMetaBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * R13 T5: a limit changed in the live book reaches every core caller of {@code SparkProfileBuilder.build}
 * and {@code mergeModRecommendations}, not only the builder's own tests (the R12 final review found the
 * limit-less paths ignoring local limits).
 */
class SparkCallerLimitsTest {

    private static final Path FIXTURE = Path.of("..", "samples/fixtures/spark/CXrvhrNd1R.sparkprofile");

    private static LimitResolver shipped() {
        return LiveLimitsReachEveryPathTest.shipped();
    }

    /** Pulls the critical tick-time cut under the fixture's 62 ms p95, so the fixture grades critical (B3: the grade no longer rests on the five-minute hitch alone). */
    private static LimitResolver lowMsptCut() {
        return LiveLimitsReachEveryPathTest.moved("limit.spark.tick_mspt_critical", 50.0);
    }

    private static Path serverWithProfile(Path temp) throws Exception {
        Path server = temp.resolve("server");
        Path upload = server.resolve("watchtower/spark-upload");
        Files.createDirectories(upload);
        Files.copy(FIXTURE, upload.resolve("caller.sparkprofile"));
        return server;
    }

    private static ReportConfig config(Path server) {
        return ReportConfig.builder().serverDir(server.toString()).sparkEnabled(true).sparkFreshHours(100000)
                .build();
    }

    // ---- StagingBuilder (the report) ---------------------------------------------------------------

    @Test
    void theReportStagingReadsTheLiveSparkLimits(@TempDir Path temp) throws Exception {
        Path server = serverWithProfile(temp);
        String a = stagingGrade(config(server), shipped());
        String b = stagingGrade(config(server), lowMsptCut());
        assertEquals("degraded", a);
        assertEquals("critical", b);
    }

    private static String stagingGrade(ReportConfig config, LimitResolver limits) {
        JsonObject staging = StagingBuilder.buildStaging(config, limits);
        JsonObject profile = staging.getAsJsonObject("optional").getAsJsonObject("spark_profile");
        assertNotNull(profile, staging.getAsJsonObject("optional").keySet().toString());
        return profile.getAsJsonObject("verdict").get("grade").getAsString();
    }

    // ---- OverviewMetaBuilder.applyOpsMeta (Overview peek) ------------------------------------------

    @Test
    void theOverviewPeekReadsTheLiveSparkLimits(@TempDir Path temp) throws Exception {
        Path server = serverWithProfile(temp);
        assertEquals("degraded", peekGrade(config(server), shipped()));
        assertEquals("critical", peekGrade(config(server), lowMsptCut()));
    }

    private static String peekGrade(ReportConfig config, LimitResolver limits) {
        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(meta, new JsonObject(), new JsonObject(), null, null, config,
                8, false, false, false, null, limits);
        assertNotNull(meta.get("spark_tldr"), meta.toString());
        return meta.getAsJsonObject("spark_tldr").get("grade").getAsString();
    }

    // ---- FactsBuilder (mergeModRecommendations) ----------------------------------------------------

    @Test
    void theReportFactsMergeReadsTheLiveOwnShareLimit(@TempDir Path temp) throws Exception {
        assertEquals(1, mergedLogFindings(temp, shipped()), "default merges the log row");
        assertEquals(0, mergedLogFindings(temp,
                LiveLimitsReachEveryPathTest.moved("limit.spark.own_share_pct", 9.0)), "limit 9 skips the mod");
    }

    private static int mergedLogFindings(Path dir, LimitResolver limits) throws Exception {
        Files.writeString(dir.resolve("server.properties"), "view-distance=10\n");
        JsonObject staging = new JsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", dir.toString());
        staging.add("meta", meta);
        staging.add("flags", new JsonObject());
        staging.add("minecraft", new JsonObject());
        staging.add("system", new JsonObject());
        JsonObject optional = new JsonObject();
        JsonObject summary = new JsonObject();
        summary.addProperty("likely_removable_count", 2);
        optional.add("client_only_mods_summary", summary);
        JsonObject spark = new JsonObject();
        spark.add("recommendations", new JsonArray());
        JsonArray rollups = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", "client_only_mods");
        row.addProperty("pct", 8.5);
        rollups.add(row);
        spark.add("mod_rollups", rollups);
        optional.add("spark_profile", spark);
        staging.add("optional", optional);
        JsonObject facts = FactsBuilder.buildFacts(staging, Instant.parse("2026-07-28T15:00:00Z"), limits);
        JsonObject merged = facts.getAsJsonObject("optional").getAsJsonObject("spark_profile");
        return merged.has("key_findings") ? merged.getAsJsonArray("key_findings").size() : 0;
    }
}
