package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The per-key read {@code OpsScanService.scanDiskJump} uses: a bad PCT keeps a good GB. */
class OpsScanThresholdTest {

    @Test
    void badPctKeepsTheGoodGb() {
        WatchtowerConf conf = WatchtowerConf.parse("DISK_JUMP_PCT=five\nDISK_JUMP_GB= 25 \n");
        assertEquals(5.0, conf.decimal(ConfKeys.DISK_JUMP_PCT));
        assertEquals(25.0, conf.decimal(ConfKeys.DISK_JUMP_GB));
        assertEquals(10.0, WatchtowerConf.empty().decimal(ConfKeys.DISK_JUMP_GB));
    }

    /**
     * R14 T5: the weekly digest scorecard must read SCORECARD_LOW_TPS_MINUTES_24H, as the Overview
     * does, not pass a literal. There is no seam to call, so this reads the call site.
     */
    @Test
    void digestScorecardReadsSetting() throws Exception {
        Path src = Path.of("src", "main", "java", "dev", "mcstatus", "watchtower", "OpsScanService.java");
        String text = Files.readString(src);
        int at = text.indexOf("ScorecardBuilder.build(");
        assertTrue(at >= 0, "digest scorecard call present");
        String call = text.substring(at, text.indexOf(");", at) + 2);
        assertFalse(call.matches("(?s).*,\\s*5\\s*\\);"), "literal 5 passed as the low-TPS minutes: " + call);
    }

    private static dev.mcstatus.watchtower.core.rulebook.RulebookService withLimit(String name, Object value) {
        dev.mcstatus.watchtower.core.rulebook.Rulebook b =
                dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook();
        java.util.Map<String, Object> nums = new java.util.LinkedHashMap<>(b.limits());
        nums.put(name, value);
        return new dev.mcstatus.watchtower.core.rulebook.RulebookService(
                new dev.mcstatus.watchtower.core.rulebook.Rulebook(b.id(), b.version(), b.rules(), nums, b.lists(),
                        b.text(), b.factsRead(), b.minWatchtower(), b.maxWatchtower()));
    }

    /** Three low-TPS minutes in the last day, healthy otherwise. */
    private static String gradeOfThreeLowTpsMinutes(Path dir, String name) {
        Path rollups = dir.resolve(name).resolve("performance-rollups.json");
        dev.mcstatus.watchtower.core.live.MetricsStore store = new dev.mcstatus.watchtower.core.live.InMemoryMetricsStore();
        store.configureRollups(null, 90, true);
        java.time.Instant now = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        for (int i = 0; i < 6; i++) {
            com.google.gson.JsonObject row = new com.google.gson.JsonObject();
            row.addProperty("ts", now.minusSeconds(60L * (6 - i)).toString());
            row.addProperty("tps_avg", 19.9);
            row.addProperty("tps_min", 19.0);
            row.addProperty("mspt_avg", 20.0);
            row.addProperty("mspt_max", 30.0);
            row.addProperty("mspt_p95", 25.0);
            row.addProperty("low_tps_flag", i < 3);
            store.appendRollup(row);
        }
        dev.mcstatus.watchtower.core.live.MetricsStores.bind(rollups, store);
        try {
            return OpsScanService.digestScorecard(new com.google.gson.JsonObject(), new com.google.gson.JsonObject(),
                    rollups, dev.mcstatus.watchtower.core.report.engine.ReportConfig.fromMap(java.util.Map.of()))
                    .get("grade").getAsString();
        } finally {
            dev.mcstatus.watchtower.core.live.MetricsStores.unbind(rollups);
        }
    }

    /** R14 T5 (OpsScanService digest): a local limit of 2 reaches the digest scorecard; the shipped 5 does not trip on 3. */
    @Test
    void digestScorecardCallFollowsTheLimit(@org.junit.jupiter.api.io.TempDir Path dir) {
        try {
            RulebookRuntime.install(dev.mcstatus.watchtower.core.rulebook.RulebookService.builtin());
            assertEquals("healthy", gradeOfThreeLowTpsMinutes(dir, "a"));
            RulebookRuntime.clearForTest();
            RulebookRuntime.install(withLimit("limit.scorecard.low_tps_minutes_24h", 2));
            assertEquals("degraded", gradeOfThreeLowTpsMinutes(dir, "b"));
        } finally {
            RulebookRuntime.clearForTest();
        }
    }

    /** R14 T5 (OverviewRoutes, five sites): they read the limit through the helpers, not conf or the config copy. */
    @Test
    void overviewRoutesReadTheLimitsNotConf() throws Exception {
        Path src = Path.of("src", "main", "java", "dev", "mcstatus", "watchtower", "http", "routes",
                "OverviewRoutes.java");
        String text = Files.readString(src);
        assertFalse(text.contains("baselineRegressionThresholdPct()"), "baseline percent read from the config copy");
        assertFalse(text.contains("SCORECARD_LOW_TPS_MINUTES_24H"), "scorecard minutes read from conf");
        assertEquals(3, count(text, "OverviewMetaBuilder.scorecardLowTpsMinutes(RulebookRuntime.limits())"));
        assertEquals(2, count(text, "OverviewMetaBuilder.baselineRegressionPct(RulebookRuntime.limits())"));
    }

    private static int count(String text, String needle) {
        int n = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            n++;
        }
        return n;
    }

    /** R14 T5: the two helpers the routes call answer from the installed limits. */
    @Test
    void routeHelpersFollowTheInstalledLimits() {
        try {
            RulebookRuntime.install(withLimit("limit.baseline.regression_pct", 25.0));
            assertEquals(25.0, dev.mcstatus.watchtower.core.report.OverviewMetaBuilder
                    .baselineRegressionPct(RulebookRuntime.limits()));
            RulebookRuntime.clearForTest();
            RulebookRuntime.install(withLimit("limit.scorecard.low_tps_minutes_24h", 9));
            assertEquals(9, dev.mcstatus.watchtower.core.report.OverviewMetaBuilder
                    .scorecardLowTpsMinutes(RulebookRuntime.limits()));
        } finally {
            RulebookRuntime.clearForTest();
        }
    }
}
