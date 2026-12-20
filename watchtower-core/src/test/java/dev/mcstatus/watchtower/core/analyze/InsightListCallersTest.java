package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.report.OverviewMetaBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R14 T9: the list cards reach the callers that ask {@code PerformanceInsightEngine.analyze} for them. A limit moved in
 * the book and a local rule must both change what the caller gives back. {@code OverviewRoutes} and
 * {@code LiveMetricsService} cannot be driven from here, so their calls are pinned in the common module's
 * {@code InsightListCallerWiringTest}.
 */
class InsightListCallersTest {

    @TempDir
    Path temp;

    @AfterEach
    void reset() {
        AdviceRules.install(null);
    }

    private static LimitResolver shipped() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    private static LimitResolver moved(String name, Object value) {
        return LiveLimitsReachEveryPathTest.moved(name, value);
    }

    private static JsonObject row(Instant ts, int players, double mspt) {
        JsonObject r = new JsonObject();
        r.addProperty("ts", ts.toString());
        r.addProperty("players_max", players);
        r.addProperty("mspt_avg", mspt);
        return r;
    }

    /** An hour of normal play, five busy minutes, twenty slow idle minutes, then a player comes back. */
    private static List<JsonObject> rows() {
        List<JsonObject> rows = new ArrayList<>();
        Instant t = Instant.now().truncatedTo(ChronoUnit.MINUTES).minus(90, ChronoUnit.MINUTES);
        for (int i = 0; i < 60; i++, t = t.plus(1, ChronoUnit.MINUTES)) {
            rows.add(row(t, 2, 12.0));
        }
        for (int i = 0; i < 5; i++, t = t.plus(1, ChronoUnit.MINUTES)) {
            rows.add(row(t, 2, 12.0));
        }
        for (int i = 0; i < 20; i++, t = t.plus(1, ChronoUnit.MINUTES)) {
            rows.add(row(t, 0, 65.0));
        }
        rows.add(row(t, 1, 12.0));
        return rows;
    }

    private static List<String> idsOf(JsonObject withInsights) {
        List<String> ids = new ArrayList<>();
        for (JsonElement el : withInsights.getAsJsonArray("insights")) {
            ids.add(el.getAsJsonObject().get("id").getAsString());
        }
        return ids;
    }

    private static String severityOf(JsonObject withInsights, String id) {
        for (JsonElement el : withInsights.getAsJsonArray("insights")) {
            JsonObject o = el.getAsJsonObject();
            if (id.equals(o.get("id").getAsString())) {
                return o.get("severity").getAsString();
            }
        }
        throw new AssertionError("no card " + id + " in " + withInsights);
    }

    private void installLocalRule(String id, String when, String severity) throws IOException {
        Path root = Files.createTempDirectory(temp, "lbook");
        Path p = root.resolve("rules").resolve(id.replace('.', '/') + ".yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, "id: " + id + "\n"
                + "shows_on: insights\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 900\n"
                + "when: " + when + "\n"
                + "result: { severity: " + severity + " }\n"
                + "text: { title: T, summary: S }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        AdviceRules.install(new RulebookService(new Rulebook("l", "1", r.book().rules(), Map.of(), Map.of(),
                Map.of(), r.book().factsRead())));
    }

    // ------------------------------------------------------------------ PerformanceDashboardBuilder

    @Test
    void theDashboardBuilderTakesItsCardsFromTheBookAndTheLimits() throws Exception {
        JsonObject withBook = PerformanceDashboardBuilder.build(rows(), "7d", 50, 19.5, null, shipped());
        assertTrue(idsOf(withBook).contains("insight.lag.sticky"), idsOf(withBook).toString());
        assertTrue(idsOf(withBook).contains("insight.lag.outlier-idle"), idsOf(withBook).toString());

        JsonObject longerBar = PerformanceDashboardBuilder.build(rows(), "7d", 50, 19.5, null,
                moved("limit.insights.sticky_lag_minutes", 10000.0));
        assertTrue(!idsOf(longerBar).contains("insight.lag.sticky"), idsOf(longerBar).toString());

        installLocalRule("insight.lag.outlier-idle", "{ fact: insights.outlier_idle.count, above: 0 }", "critical");
        JsonObject withLocal = PerformanceDashboardBuilder.build(rows(), "7d", 50, 19.5, null, shipped());
        assertEquals("critical", severityOf(withLocal, "insight.lag.outlier-idle"));
        assertEquals("insight.lag.outlier-idle", idsOf(withLocal).get(0), "a critical card sorts first");
    }

    // ------------------------------------------------------------------ OverviewMetaBuilder

    private JsonObject overviewTldr(LimitResolver limits) throws IOException {
        Path rollups = temp.resolve("rollups-" + System.nanoTime() + ".json");
        InMemoryMetricsStore store = new InMemoryMetricsStore();
        store.configureRollups(null, 7, true);
        for (JsonObject r : rows()) {
            store.appendRollup(r);
        }
        MetricsStores.bind(rollups, store);
        try {
            JsonObject meta = new JsonObject();
            OverviewMetaBuilder.applyOpsMeta(meta, new JsonObject(), new JsonObject(), rollups, null,
                    ReportConfig.fromMap(Map.of()), 8, false, false, false, null, limits);
            return meta.has("performance_insights_tldr") ? meta.getAsJsonObject("performance_insights_tldr") : null;
        } finally {
            MetricsStores.unbind(rollups);
        }
    }

    @Test
    void theOverviewPeekTakesItsTopCardFromTheBookAndTheLimits() throws Exception {
        JsonObject top = overviewTldr(shipped());
        assertNotNull(top);
        JsonObject longerBar = overviewTldr(moved("limit.insights.sticky_lag_minutes", 10000.0));
        assertNotNull(longerBar);
        assertNotEquals(top.get("label").getAsString(), longerBar.get("label").getAsString(),
                "no sticky episode, so the sticky title is not the top card");

        installLocalRule("insight.lag.outlier-idle", "{ fact: insights.outlier_idle.count, above: 0 }", "critical");
        JsonObject raised = overviewTldr(shipped());
        assertNotNull(raised);
        JsonObject idleCard = null;
        for (JsonElement el : PerformanceDashboardBuilder.build(rows(), "7d", 50, 19.5, null, shipped())
                .getAsJsonArray("insights")) {
            if ("insight.lag.outlier-idle".equals(el.getAsJsonObject().get("id").getAsString())) {
                idleCard = el.getAsJsonObject();
            }
        }
        assertNotNull(idleCard);
        assertEquals(idleCard.get("title").getAsString(), raised.get("label").getAsString(),
                "the raised card is the one the peek shows");
    }
}
