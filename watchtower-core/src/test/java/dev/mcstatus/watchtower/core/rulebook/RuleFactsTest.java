package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleFactsTest {

    private static JsonObject sample(String name) throws IOException {
        try (InputStream in = RuleFactsTest.class.getResourceAsStream("/rulebook-findings/" + name)) {
            assertNotNull(in, name);
            try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(r).getAsJsonObject();
            }
        }
    }

    @Test
    void everyMappedFactIsCatalogued() {
        FactCatalogue cat = FactCatalogue.builtin();
        for (var table : java.util.List.of(RuleFacts.ISSUE_TABLE, RuleFacts.INSIGHT_TABLE, RuleFacts.ADVICE_TABLE)) {
            for (String name : table.keySet()) {
                assertTrue(cat.get(name).isPresent(), name);
            }
        }
        assertEquals(1, RuleFacts.ADVICE_TABLE.size());
        assertEquals("safe_restart.verdict", RuleFacts.ADVICE_TABLE.get("safe_restart.verdict"));
    }

    @Test
    void forIssuesReadsSample() throws IOException {
        JsonObject ops = sample("ops-cache.json");
        Facts f = RuleFacts.forIssues(ops, FactCatalogue.builtin());
        double disk = ops.getAsJsonObject("disk_jump").get("disk_use_pct").getAsDouble();
        assertEquals(disk, ((Number) f.get("system.disk_use_pct").orElseThrow()).doubleValue());
        long open = 0;
        for (JsonElement e : ops.getAsJsonArray("issues_live")) {
            if ("open".equals(e.getAsJsonObject().get("status").getAsString())) {
                open++;
            }
        }
        assertEquals(open, ((Number) f.get("issues.open_count").orElseThrow()).longValue());
        assertEquals(ops.getAsJsonObject("external_kill").get("subtype").getAsString(),
                f.get("external_kill.subtype").orElseThrow());
        assertEquals(ops.getAsJsonObject("scorecard").get("mspt_p95_24h").getAsDouble(),
                ((Number) f.get("scorecard.performance.mspt_p95_24h").orElseThrow()).doubleValue());
    }

    @Test
    void forInsightsReadsSample() throws IOException {
        JsonObject a = sample("performance-insights.json");
        Facts f = RuleFacts.forInsights(a, FactCatalogue.builtin());
        assertEquals(a.get("sufficient_data").getAsBoolean(), f.get("insights.sufficient_data").orElseThrow());
        assertEquals(a.get("generated_at").getAsString(), f.get("insights.generated_at").orElseThrow());
    }

    @Test
    void forAdviceReadsSample() throws IOException {
        JsonObject m = sample("overview-meta.json");
        Facts f = RuleFacts.forAdvice(m, FactCatalogue.builtin());
        assertEquals(m.getAsJsonObject("safe_restart").get("verdict").getAsString(),
                f.get("safe_restart.verdict").orElseThrow());
    }

    @Test
    void absentPathPutsNothing() {
        Facts f = RuleFacts.forIssues(new JsonObject(), FactCatalogue.builtin());
        assertTrue(f.get("system.disk_use_pct").isEmpty());
        assertTrue(f.get("issues.open_count").isEmpty());
        assertTrue(RuleFacts.forInsights(new JsonObject(), FactCatalogue.builtin())
                .get("insights.sufficient_data").isEmpty());
        assertTrue(RuleFacts.forAdvice(new JsonObject(), FactCatalogue.builtin())
                .get("safe_restart.verdict").isEmpty());
    }

    @Test
    void wrongTypedValueIsSkipped() {
        JsonObject ops = new JsonObject();
        JsonObject dj = new JsonObject();
        dj.addProperty("disk_use_pct", "lots");
        ops.add("disk_jump", dj);
        ops.add("issues_live", new JsonArray());
        Facts f = RuleFacts.forIssues(ops, FactCatalogue.builtin());
        assertTrue(f.get("system.disk_use_pct").isEmpty());
    }
}
