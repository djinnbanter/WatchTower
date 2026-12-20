package dev.mcstatus.watchtower;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * R15b task 21 (spec 5.9, D46): the live sticky-lag hook asks the engine for the running server, with the scope
 * {@code RuleCards.scopeOf} gives. The hook itself reads only {@code sticky_lag}; this pins that the analysis it
 * gets is the one a narrowed rule shapes, on its own server only.
 */
class LiveMetricsStickyLagScopeTest {

    static final String IDLE = "insight.lag.outlier-idle";

    @TempDir
    Path temp;

    @AfterEach
    void reset() {
        AdviceRules.install(null);
    }

    private static JsonObject row(Instant ts, int players, double mspt) {
        JsonObject r = new JsonObject();
        r.addProperty("ts", ts.toString());
        r.addProperty("players_max", players);
        r.addProperty("mspt_avg", mspt);
        return r;
    }

    private static List<JsonObject> rows() {
        List<JsonObject> rows = new ArrayList<>();
        Instant t = Instant.now().truncatedTo(ChronoUnit.MINUTES).minus(90, ChronoUnit.MINUTES);
        for (int i = 0; i < 65; i++, t = t.plus(1, ChronoUnit.MINUTES)) {
            rows.add(row(t, 2, 12.0));
        }
        for (int i = 0; i < 20; i++, t = t.plus(1, ChronoUnit.MINUTES)) {
            rows.add(row(t, 0, 65.0));
        }
        rows.add(row(t, 1, 12.0));
        return rows;
    }

    private void installNarrowIdleRule() throws IOException {
        Path root = Files.createTempDirectory(temp, "narrow");
        Path p = root.resolve("rules/insight/lag/outlier-idle.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, "id: " + IDLE + "\n"
                + "shows_on: insights\n"
                + "applies_to: { minecraft: [\"1.20.1\"], loader: [\"neoforge\"] }\n"
                + "priority: 900\n"
                + "when: { fact: insights.outlier_idle.count, above: 0 }\n"
                + "result: { severity: critical }\n"
                + "text: { title: T, summary: S }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        AdviceRules.install(new RulebookService(new Rulebook("l", "1", r.book().rules(), Map.of(), Map.of(),
                Map.of(), r.book().factsRead())));
    }

    private static String severityOf(JsonObject withInsights, String id) {
        for (JsonElement el : withInsights.getAsJsonArray("insights")) {
            JsonObject o = el.getAsJsonObject();
            if (id.equals(o.get("id").getAsString())) {
                return o.get("severity").getAsString();
            }
        }
        return "absent";
    }

    @Test
    void stickyLagHookNarrowRuleFiresOnlyOnItsServer() throws Exception {
        installNarrowIdleRule();
        ReportConfig config = ReportConfig.fromMap(Map.of());
        FakeServerContext own = new FakeServerContext(temp) {
            @Override
            public String minecraftVersion() {
                return "1.20.1";
            }
        };
        FakeServerContext other = new FakeServerContext(temp); // 1.21.1
        assertEquals("critical", severityOf(LiveMetricsService.stickyLagAnalysis(rows(), config, own), IDLE),
                "the narrow rule shapes the hook's analysis on its own server");
        assertNotEquals("critical", severityOf(LiveMetricsService.stickyLagAnalysis(rows(), config, other), IDLE),
                "skipped on another Minecraft version");
    }
}
