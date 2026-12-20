package dev.mcstatus.watchtower.core.findings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.snapshot.StagingBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The scope a report run records and the scope the fact supply reads must agree, because a rule's
 * {@code applies_to.watchtower} and a rule that reads {@code server.watchtower_version} both depend on it.
 * These tests go through the same steps production does: report config, then the staging meta, then the scope.
 */
class ProductionScopeTest {

    @TempDir
    Path server;

    private JsonObject stagingMeta(ReportConfig.Builder cfg) {
        ReportConfig config = cfg.serverDir(server.toString()).build();
        JsonObject staging = StagingBuilder.buildStaging(config, LimitResolver.bookOnly(RulebookService.builtin().current()));
        return staging.getAsJsonObject("meta");
    }

    @Test
    void theVersionsOnTheConfigReachTheFactSet() {
        JsonObject meta = stagingMeta(ReportConfig.builder().loader("neoforge")
                .loaderVersion("21.1.233").watchtowerVersion("2.0.0"));

        ServerScope scope = ServerScope.fromMeta(meta);
        assertEquals("2.0.0", scope.watchtowerVersion());
        assertEquals("21.1.233", scope.loaderVersion());
        assertEquals("neoforge", scope.loader());

        FactSet set = FactSupply.build(new FactInputs(scope, new JsonObject(), new JsonObject(), new JsonObject(), List.of()));
        for (var facts : List.of(set.issues(), set.insights(), set.advice())) {
            assertEquals("2.0.0", facts.get("server.watchtower_version").orElseThrow());
            assertEquals("21.1.233", facts.get("server.loader_version").orElseThrow());
        }
    }

    @Test
    void aConfigWithoutVersionsLeavesThemOutOfTheFactSet() {
        ServerScope scope = ServerScope.fromMeta(stagingMeta(ReportConfig.builder().loader("neoforge")));
        assertEquals("", scope.watchtowerVersion());
        FactSet set = FactSupply.build(new FactInputs(scope, new JsonObject(), null, null, List.of()));
        assertTrue(set.issues().get("server.watchtower_version").isEmpty(),
                "an unknown version is left out, never filled with a guess");
    }

    @Test
    void theEnvironmentKeysFillTheConfig() {
        ReportConfig config = ReportConfig.fromMap(java.util.Map.of(
                "SERVER_DIR", server.toString(), "WATCHTOWER_VERSION", "2.0.0", "LOADER_VERSION", "21.1.233"));
        assertEquals("2.0.0", config.watchtowerVersion());
        assertEquals("21.1.233", config.loaderVersion());
        assertEquals("", ReportConfig.fromMap(java.util.Map.of("SERVER_DIR", server.toString())).watchtowerVersion());
    }

    @Test
    void theWordUnknownAndBlankMeanNoValueInAScope() {
        JsonObject meta = new JsonObject();
        meta.addProperty("minecraft_version", "Unknown");
        meta.addProperty("loader", "unknown");
        meta.addProperty("loader_version", "  ");
        meta.addProperty("watchtower_version", " 2.0.0 ");

        ServerScope scope = ServerScope.fromMeta(meta);

        assertEquals("", scope.minecraftVersion());
        assertEquals("", scope.loader());
        assertEquals("", scope.loaderVersion());
        assertEquals("2.0.0", scope.watchtowerVersion());
    }
}
