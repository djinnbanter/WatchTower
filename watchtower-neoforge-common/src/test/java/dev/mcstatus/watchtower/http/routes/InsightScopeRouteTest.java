package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.PerformanceContext;
import dev.mcstatus.watchtower.core.analyze.PerformanceDashboardBuilder;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.runtime.ServerContext;
import java.io.IOException;
import java.lang.reflect.Proxy;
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
 * R15b task 21 (spec 5.9, D46): the insights route hands the engine the running server's scope, built from the
 * server context as {@code RuleCards.scopeOf} does. A rule narrowed to one Minecraft version fires there only.
 */
class InsightScopeRouteTest {

    static final String IDLE = "insight.lag.outlier-idle";

    @TempDir
    Path temp;

    @AfterEach
    void reset() {
        AdviceRules.install(null);
    }

    /** A server context that knows only its versions; every other call answers a zero value. */
    static ServerContext server(String minecraft) {
        return (ServerContext) Proxy.newProxyInstance(ServerContext.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "minecraftVersion" -> minecraft;
                    case "modVersion" -> "1.2.0-beta.2";
                    case "loaderVersion" -> "21.1.233";
                    case "modId" -> "watchtower";
                    case "toString" -> "server " + minecraft;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> {
                        Class<?> t = method.getReturnType();
                        if (t == boolean.class) {
                            yield false;
                        }
                        if (t == int.class) {
                            yield 0;
                        }
                        if (t == double.class) {
                            yield 0.0;
                        }
                        yield null;
                    }
                });
    }

    private static JsonObject row(Instant ts, int players, double mspt) {
        JsonObject r = new JsonObject();
        r.addProperty("ts", ts.toString());
        r.addProperty("players_max", players);
        r.addProperty("mspt_avg", mspt);
        return r;
    }

    /** An hour of play, then twenty slow idle minutes, then a player is back. */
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

    /** Installs a local rule raising the idle card to critical on 1.20.1 NeoForge only. */
    static void installNarrowIdleRule(Path temp) throws IOException {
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

    static String severityOf(JsonObject withInsights, String id) {
        for (JsonElement el : withInsights.getAsJsonArray("insights")) {
            JsonObject o = el.getAsJsonObject();
            if (id.equals(o.get("id").getAsString())) {
                return o.get("severity").getAsString();
            }
        }
        return "absent";
    }

    private static JsonObject dashboard(ServerContext server) {
        PerformanceContext ctx = OverviewRoutes.scopedContext(new PerformanceContext(null, List.of(), null, 0), server);
        return PerformanceDashboardBuilder.build(rows(), "7d", 50, 19.5, ctx,
                LimitResolver.bookOnly(RulebookService.builtinBook()));
    }

    /** R15b D47: the dashboard route hands the builder a context scoped to the running server. */
    @Test
    void dashboardRouteNarrowRuleFiresOnlyOnItsServer() throws Exception {
        installNarrowIdleRule(temp);
        assertEquals("critical", severityOf(dashboard(server("1.20.1")), IDLE),
                "the narrow rule raises the idle card on its own server");
        assertNotEquals("critical", severityOf(dashboard(server("1.21.1")), IDLE),
                "skipped on another Minecraft version");
        assertNotEquals("critical", severityOf(dashboard(null), IDLE), "no server: no scope, the rule is skipped");
    }

    @Test
    void insightsRouteNarrowRuleFiresOnlyOnItsServer() throws Exception {
        installNarrowIdleRule(temp);
        ReportConfig config = ReportConfig.fromMap(Map.of());
        assertEquals("critical", severityOf(OverviewRoutes.insightsFor(rows(), "7d", config, server("1.20.1")), IDLE),
                "the narrow rule raises the idle card on its own server");
        assertNotEquals("critical", severityOf(OverviewRoutes.insightsFor(rows(), "7d", config, server("1.21.1")),
                IDLE), "skipped on another Minecraft version");
        assertNotEquals("critical", severityOf(OverviewRoutes.insightsFor(rows(), "7d", config, null), IDLE),
                "no server: no scope, the rule is skipped");
    }
}
