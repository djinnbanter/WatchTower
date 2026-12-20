package dev.mcstatus.watchtower;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R14 T9: the two callers of {@code PerformanceInsightEngine.analyze} that sit behind a running server (the HTTP route
 * and the live service's sticky-lag hook) cannot be driven from a unit test. Like {@link OverviewPeekArchitectureTest},
 * this pins their source: each hands the engine the live limits, so the list cards follow the installed book.
 * Behaviour of the same call is covered in the core module by {@code InsightListCallersTest} and
 * {@code LiveMetricsServiceStickyLagTest}.
 */
class InsightListCallerWiringTest {

    private static String source(String relative) throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower").resolve(relative);
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-neoforge-common").resolve(path);
        }
        return Files.readString(path);
    }

    private static String callAt(String src, String from) {
        int at = src.indexOf(from);
        assertTrue(at >= 0, "call not found: " + from);
        int end = src.indexOf(");", at);
        return src.substring(at, end + 2);
    }

    @Test
    void theInsightsRouteGivesTheEngineTheLiveLimitsThenAppliesTheRuleCards() throws Exception {
        String src = source("http/routes/OverviewRoutes.java");
        String call = callAt(src, "PerformanceInsightEngine.analyze(rows, window");
        assertTrue(call.contains("RulebookRuntime.limits()"), call);
        int after = src.indexOf("RuleCards.applyInsights(out, serverContext)", src.indexOf(call));
        assertTrue(after > 0, "the route must still run RuleCards.applyInsights on the engine output");
    }

    @Test
    void theStickyLagHookGivesTheEngineTheLiveLimits() throws Exception {
        String src = source("LiveMetricsService.java");
        String call = callAt(src, "PerformanceInsightEngine.analyze(");
        assertTrue(call.contains("RulebookRuntime.limits()"), call);
    }
}
