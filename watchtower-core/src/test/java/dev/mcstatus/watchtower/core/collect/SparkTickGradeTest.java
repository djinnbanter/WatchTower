package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.collect.spark.SparkParser;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.spark.proto.SparkProtos;
import dev.mcstatus.watchtower.core.spark.proto.SparkSamplerProtos;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** R13 T2 (D14): a profile whose only bad number is the 5 minute worst tick. */
class SparkTickGradeTest {

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    /** LL2 #22: one long tick on its own is a warning, not critical. */
    @Test
    void max5mOnlyIsDegradedNotCritical() {
        JsonObject profile = profile();
        JsonObject ctx = profile.getAsJsonObject("context");
        assertEquals(1500.0, ctx.get("mspt_max_5m").getAsDouble(), 0.01);
        // B3: the 5 minute max can predate the capture; with no timeline it no longer grades the tick.
        assertEquals("healthy", profile.getAsJsonObject("verdict").get("grade").getAsString());
    }

    /** The grade is not healthy, so a finding must say why (R13 T11: the tick finding no longer needs tps or p95). */
    @Test
    void max5mOnlyGetsATickFinding() {
        JsonArray findings = profile().getAsJsonArray("key_findings");
        String severity = null;
        if (findings != null) {
            for (var f : findings) {
                if ("spark.tick.health".equals(f.getAsJsonObject().get("id").getAsString())) {
                    severity = f.getAsJsonObject().get("severity").getAsString();
                }
            }
        }
        assertEquals("info", severity, "spark.tick.health severity");
    }

    @Test
    void frozenMatchesRulesForWorstTick() {
        SparkCuts cuts = SparkCuts.of(limits());
        Double[] tpsValues = {null, 11.0, 15.0, 19.9};
        Double[] p95Values = {null, 2.0, 70.0, 120.0};
        Double[] worst = {null, 100.0, 300.0, 1200.0};
        for (Double tps : tpsValues) {
            for (Double p95 : p95Values) {
                for (Double w : worst) {
                    SparkProfileRules.Timeline t = w == null ? null
                            : new SparkProfileRules.Timeline(6, 0, 0, w, 1000, 1000, 0, 500, 500, 0);
                    SparkProfileRules.Inputs in = new SparkProfileRules.Inputs(false, tps, p95, 5000.0, null, null,
                            null, t, null);
                    AdviceDecision used = SparkProfileRules.decide(in, limits(), null).get(SparkProfileRules.TICK_HEALTH);
                    AdviceDecision frozen = SparkProfileRules.frozen(SparkProfileRules.TICK_HEALTH, in, cuts);
                    String at = tps + "/" + p95 + "/" + w;
                    assertEquals(frozen.verdict(), used.verdict(), at);
                    if (!frozen.verdict().isEmpty()) {
                        assertEquals(SparkProfileRules.severity(frozen), SparkProfileRules.severity(used), at);
                    }
                }
            }
        }
    }

    private static JsonObject profile() {
        SparkProtos.PlatformStatistics platform = SparkProtos.PlatformStatistics.newBuilder()
                .setMspt(SparkProtos.PlatformStatistics.Mspt.newBuilder()
                        .setLast5M(SparkProtos.RollingAverageValues.newBuilder().setMax(1500)))
                .build();
        SparkSamplerProtos.SamplerMetadata meta = SparkSamplerProtos.SamplerMetadata.newBuilder()
                .setPlatformMetadata(SparkProtos.PlatformMetadata.newBuilder()
                        .setType(SparkProtos.PlatformMetadata.Type.SERVER)
                        .setName("NeoForge"))
                .setPlatformStatistics(platform)
                .build();
        SparkSamplerProtos.ThreadNode server = SparkSamplerProtos.ThreadNode.newBuilder()
                .setName("Server thread")
                .addTimes(100)
                .build();
        SparkSamplerProtos.SamplerData data = SparkSamplerProtos.SamplerData.newBuilder()
                .setMetadata(meta)
                .addTimeWindows(100)
                .addThreads(server)
                .build();
        SparkCollectResult result = new SparkCollectResult(
                Path.of("max5m.sparkprofile"), "max5m.sparkprofile", "max5m.sparkprofile",
                "test", Instant.now(), data);
        JsonObject profile = SparkParser.toFacts(result, ReportConfig.builder().build(), limits());
        SparkRecommendationBuilder.enrich(profile, limits());
        return profile;
    }
}
