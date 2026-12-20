package dev.mcstatus.watchtower.core.analyze;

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
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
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

/**
 * R15b task 21 (spec 5.9, D19, D46): the running server's scope reaches the insight rules through the real core
 * callers. An installed rule narrowed by {@code applies_to} to one Minecraft version and loader raises the idle
 * card to critical on that server, and is skipped on any other.
 */
class InsightScopeCallersTest {

    static final String IDLE = "insight.lag.outlier-idle";

    @TempDir
    Path temp;

    @AfterEach
    void reset() {
        AdviceRules.install(null);
    }

    private static LimitResolver shipped() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    private static JsonObject row(Instant ts, int players, double mspt) {
        JsonObject r = new JsonObject();
        r.addProperty("ts", ts.toString());
        r.addProperty("players_max", players);
        r.addProperty("mspt_avg", mspt);
        return r;
    }

    /** As {@code InsightListCallersTest}: an hour of play, then twenty slow idle minutes, then a player is back. */
    static List<JsonObject> rows() {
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

    static JsonObject meta(String minecraft, String loader) {
        JsonObject m = new JsonObject();
        m.addProperty("minecraft_version", minecraft);
        m.addProperty("loader", loader);
        return m;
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

    private static JsonObject dashboard(JsonObject meta) {
        PerformanceContext ctx = new PerformanceContext(null, List.of(), null, 0).withMeta(meta);
        return PerformanceDashboardBuilder.build(rows(), "7d", 50, 19.5, ctx, shipped());
    }

    @Test
    void dashboardBuilderNarrowRuleFiresOnlyOnItsServer() throws Exception {
        installNarrowIdleRule();
        assertEquals("critical", severityOf(dashboard(meta("1.20.1", "neoforge")), IDLE),
                "the narrow rule raises the idle card on its own server");
        for (JsonObject other : List.of(meta("1.21.1", "neoforge"), meta("1.20.1", "fabric"))) {
            assertNotEquals("critical", severityOf(dashboard(other), IDLE), "skipped on " + other);
        }
        assertNotEquals("critical", severityOf(dashboard(null), IDLE), "no meta: no scope, the rule is skipped");
        assertEquals(ServerScope.fromMeta(meta("1.20.1", "neoforge")),
                ServerScope.fromMeta(PerformanceInsightEngine.metaOf(new ServerScope("1.20.1", "neoforge"))),
                "metaOf reads back as the same scope");
    }

    private JsonObject overviewTldr(JsonObject serverMeta) throws IOException {
        Path rollups = temp.resolve("rollups-" + System.nanoTime() + ".json");
        InMemoryMetricsStore store = new InMemoryMetricsStore();
        store.configureRollups(null, 7, true);
        for (JsonObject r : rows()) {
            store.appendRollup(r);
        }
        MetricsStores.bind(rollups, store);
        try {
            JsonObject facts = new JsonObject();
            if (serverMeta != null) {
                facts.add("meta", serverMeta);
            }
            JsonObject out = new JsonObject();
            OverviewMetaBuilder.applyOpsMeta(out, facts, new JsonObject(), rollups, null,
                    ReportConfig.fromMap(Map.of()), 8, false, false, false, null, shipped());
            return out.has("performance_insights_tldr") ? out.getAsJsonObject("performance_insights_tldr") : null;
        } finally {
            MetricsStores.unbind(rollups);
        }
    }

    @Test
    void overviewMetaNarrowRuleFiresOnlyOnItsServer() throws Exception {
        String idleTitle = null;
        for (JsonElement el : dashboard(null).getAsJsonArray("insights")) {
            if (IDLE.equals(el.getAsJsonObject().get("id").getAsString())) {
                idleTitle = el.getAsJsonObject().get("title").getAsString();
            }
        }
        assertNotNull(idleTitle, "the rows make an idle card");
        installNarrowIdleRule();
        JsonObject own = overviewTldr(meta("1.20.1", "neoforge"));
        assertNotNull(own);
        assertEquals(idleTitle, own.get("label").getAsString(),
                "on its own server the raised idle card is the peek's top card");
        JsonObject other = overviewTldr(meta("1.21.1", "neoforge"));
        assertNotNull(other);
        assertNotEquals(idleTitle, other.get("label").getAsString(), "on another server the rule is skipped");
    }
}
