package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.snapshot.StagingBuilder;
import dev.mcstatus.watchtower.core.report.OverviewMetaBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R15 T19: a local book that moves a lag band moves the lag incident and the Overview meta bands with no conf
 * change. Both read the band through the live limit resolver; conf still wins when the admin sets it.
 */
class BandsFollowBookTest {

    private static final Path SRC = Path.of("src", "main", "java", "dev", "mcstatus", "watchtower");
    private static final Path CORE = Path.of("..", "watchtower-core", "src", "main", "java", "dev", "mcstatus",
            "watchtower", "core");

    @AfterEach
    void forget() {
        RulebookRuntime.clearForTest();
    }

    private static void installMoved(String name, Object value) {
        installMoved(Map.of(name, value));
    }

    private static void installMoved(Map<String, Object> moved) {
        Rulebook b = RulebookService.builtinBook();
        Map<String, Object> nums = new LinkedHashMap<>(b.limits());
        nums.putAll(moved);
        RulebookRuntime.install(new RulebookService(new Rulebook(b.id(), b.version(), b.rules(), nums, b.lists(),
                b.text(), b.factsRead(), b.minWatchtower(), b.maxWatchtower())));
    }

    private static ReportConfig defaults() {
        return ReportConfig.fromMap(Map.of());
    }

    @Test
    void theBuiltInBandsEqualTheConfDefaults() {
        RulebookRuntime.install(RulebookService.builtin());
        ReportConfig c = defaults();
        assertEquals(c.msptWarn(), OverviewMetaBuilder.msptBand(RulebookRuntime.limits(), c));
        assertEquals(c.tpsWarn(), OverviewMetaBuilder.tpsBand(RulebookRuntime.limits(), c));
    }

    @Test
    void aMovedMsptBandMovesTheLagIncidentAndTheOverviewBand() {
        ReportConfig c = defaults();
        RulebookRuntime.install(RulebookService.builtin());
        assertFalse(LagSpikeDetector.breached(c, 20.0, 35.0), "35 ms is under the default 50");
        installMoved("limit.band.mspt.danger", 30.0);
        assertTrue(LagSpikeDetector.breached(c, 20.0, 35.0), "the book's 30 ms band catches it, conf unchanged");
        assertEquals(30.0, OverviewMetaBuilder.msptBand(RulebookRuntime.limits(), c));
    }

    @Test
    void aMovedTpsBandMovesTheLagIncidentAndTheOverviewBand() {
        ReportConfig c = defaults();
        RulebookRuntime.install(RulebookService.builtin());
        assertTrue(LagSpikeDetector.breached(c, 17.5, 10.0), "17.5 TPS is under the default 18");
        installMoved("limit.band.tps.warn", 17.0);
        assertFalse(LagSpikeDetector.breached(c, 17.5, 10.0), "the book's 17 TPS band lets 17.5 pass");
        assertEquals(17.0, OverviewMetaBuilder.tpsBand(RulebookRuntime.limits(), c));
    }

    @Test
    void theStagingThresholdsFollowTheBook() {
        installMoved(Map.of("limit.band.mspt.danger", 30.0, "limit.band.tps.warn", 17.0));
        ReportConfig c = defaults();
        JsonObject staging = StagingBuilder.buildStaging(c, RulebookRuntime.limits());
        JsonObject t = staging.getAsJsonObject("thresholds");
        assertEquals(30.0, t.get("mspt_warn").getAsDouble());
        assertEquals(17.0, t.get("tps_warn").getAsDouble());
    }

    @Test
    void confBeatsTheBookForTheLagIncidentAndTheOverviewBand() {
        Rulebook b = RulebookService.builtinBook();
        Map<String, Object> nums = new LinkedHashMap<>(b.limits());
        // A local book that keeps the shipped limit metadata (so the conf link stays) and moves two band values.
        Map<String, dev.mcstatus.watchtower.core.rulebook.LimitDef> defs = new LinkedHashMap<>(b.limitDefs());
        for (Map.Entry<String, Double> m : Map.of("limit.band.mspt.danger", 30.0, "limit.band.tps.warn", 17.0).entrySet()) {
            var d = defs.get(m.getKey());
            defs.put(m.getKey(), new dev.mcstatus.watchtower.core.rulebook.LimitDef(m.getValue(), d.conf(), d.display(), d.min(), d.max()));
            nums.put(m.getKey(), m.getValue());
        }
        RulebookService service = new RulebookService(new Rulebook(b.id(), b.version(), b.rules(), nums, b.lists(),
                b.text(), b.factsRead(), b.minWatchtower(), b.maxWatchtower(), defs, b.limitSources(),
                b.listSources(), b.textSources(), b.textArgs()));
        var conf = dev.mcstatus.watchtower.core.config.WatchtowerConf.parse("MSPT_WARN=80\nTPS_WARN=18.0\n");
        service.useConf(conf);
        RulebookRuntime.install(service);
        ReportConfig c = ReportConfig.fromConf(conf, Map.of());
        assertEquals(80.0, OverviewMetaBuilder.msptBand(RulebookRuntime.limits(), c), "conf 80 beats the book's 30");
        assertEquals(18.0, OverviewMetaBuilder.tpsBand(RulebookRuntime.limits(), c), "conf 18 beats the book's 17");
        assertFalse(LagSpikeDetector.breached(c, 19.0, 60.0), "60 ms is under the conf band, over the book's");
        assertTrue(LagSpikeDetector.breached(c, 17.5, 10.0), "17.5 TPS is under the conf band of 18");
    }

    @Test
    void noBandCallSiteReadsTheConfDirectly() throws Exception {
        String[] files = {
                SRC.resolve("LagSpikeDetector.java").toString(),
                SRC.resolve("LiveMetricsService.java").toString(),
                SRC.resolve("OpsScanService.java").toString(),
                SRC.resolve(Path.of("http", "routes", "OverviewRoutes.java")).toString(),
                CORE.resolve(Path.of("report", "OverviewMetaBuilder.java")).toString(),
                CORE.resolve(Path.of("collect", "snapshot", "StagingBuilder.java")).toString()};
        StringBuilder bad = new StringBuilder();
        for (String f : files) {
            int n = 0;
            for (String line : Files.readAllLines(Path.of(f), StandardCharsets.UTF_8)) {
                n++;
                String t = line.trim();
                if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) {
                    continue;
                }
                // The two fallbacks: the helper when the book has no band, and the bind-time seed in LiveMetricsService.
                if (t.contains("Double.isNaN") || t.contains("fallback only")) {
                    continue;
                }
                if (t.contains("config.msptWarn()") || t.contains("config.tpsWarn()")) {
                    bad.append(f).append(':').append(n).append(' ').append(t).append('\n');
                }
            }
        }
        assertEquals("", bad.toString(), "these lines still read the band from the config");
    }
}
