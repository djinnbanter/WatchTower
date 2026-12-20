package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.SparkCollectResult;
import dev.mcstatus.watchtower.core.collect.SparkCollector;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.http.routes.SparkRoutesTestAccess;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * R13 T5: a Spark limit in the live book reaches the Spark route and the auto-capture trigger, the two common
 * callers of {@code SparkProfileBuilder.build}.
 */
class SparkLiveLimitsReachTest {

    private static final Path FIXTURE = Path.of("..", "samples/fixtures/spark/CXrvhrNd1R.sparkprofile");

    @AfterEach
    void forget() {
        RulebookRuntime.clearForTest();
    }

    private static void installLowTickMsptCut() {
        Rulebook b = RulebookService.builtinBook();
        Map<String, Object> nums = new LinkedHashMap<>(b.limits());
        nums.put("limit.spark.tick_mspt_critical", 0.0);
        RulebookRuntime.install(new RulebookService(new Rulebook(b.id(), b.version(), b.rules(), nums, b.lists(),
                b.text(), b.factsRead(), b.minWatchtower(), b.maxWatchtower())));
    }

    private static ReportConfig config(Path server) {
        return ReportConfig.builder().serverDir(server.toString()).sparkEnabled(true).sparkFreshHours(100000)
                .build();
    }

    private static String grade(JsonObject profile) {
        return profile.getAsJsonObject("verdict").get("grade").getAsString();
    }

    @Test
    void theSparkRouteReadsTheLiveLimits(@TempDir Path temp) throws Exception {
        Path upload = temp.resolve("server/watchtower/spark-upload");
        Files.createDirectories(upload);
        Files.copy(FIXTURE, upload.resolve("route.sparkprofile"));
        ReportConfig config = config(temp.resolve("server"));
        String source = "watchtower/spark-upload/route.sparkprofile";
        RulebookRuntime.install(RulebookService.builtin());
        assertEquals("degraded", grade(SparkRoutesTestAccess.load(config, source)));
        RulebookRuntime.clearForTest();
        installLowTickMsptCut();
        assertEquals("critical", grade(SparkRoutesTestAccess.load(config, source)));
    }

    @Test
    void theAutoCaptureTriggerReadsTheLiveLimits(@TempDir Path temp) throws Exception {
        Path upload = temp.resolve("server/watchtower/spark-upload");
        Files.createDirectories(upload);
        Files.copy(FIXTURE, upload.resolve("auto.sparkprofile"));
        ReportConfig config = config(temp.resolve("server"));
        SparkCollectResult result = SparkCollector.readProfile(temp.resolve("server").toString(), config,
                "watchtower/spark-upload/auto.sparkprofile").orElseThrow();
        RulebookRuntime.install(RulebookService.builtin());
        assertEquals("degraded", grade(SparkAutoCaptureTrigger.buildProfile(result,
                temp.resolve("server").toString(), config)));
        RulebookRuntime.clearForTest();
        installLowTickMsptCut();
        assertEquals("critical", grade(SparkAutoCaptureTrigger.buildProfile(result,
                temp.resolve("server").toString(), config)));
    }
}
