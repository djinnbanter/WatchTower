package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.OverviewMetaBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookGoldenRecorder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The facts card and the Overview card are built from the same inputs (R64 12a). Both tests drive the real
 * callers: {@link FactsStatusStep#safeRestart} and {@link OverviewMetaBuilder#safeRestartInput}.
 */
class SafeRestartInputsTest {

    private static final Instant NOW = Instant.parse("2026-11-07T12:00:00Z");
    private static final List<String> STATUS_KEYS = List.of("health_status", "scorecard_grade", "crashes.unreviewed");

    @TempDir
    Path tmp;

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static ReportConfig config() {
        return ReportConfig.fromMap(Map.of("SPARK_ENABLED", "false"));
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static JsonObject read(Path file) throws IOException {
        return json(Files.readString(file, StandardCharsets.UTF_8));
    }

    private static JsonObject obj(JsonObject parent, String key) {
        return parent.has(key) && parent.get(key).isJsonObject() ? parent.getAsJsonObject(key) : new JsonObject();
    }

    /** The facts side: the real caller, with the advisor swapped for a capture of its input. */
    private static JsonObject factsInput(JsonObject facts, JsonObject block) {
        JsonObject[] seen = new JsonObject[1];
        JsonObject card = FactsStatusStep.safeRestart(obj(facts, "optional"), obj(facts, "system"),
                obj(facts, "minecraft"), obj(facts, "thresholds"), new JsonObject(), block, NOW, limits(), in -> {
                    seen[0] = in;
                    return SafeRestartAdvisor.evaluate(in, limits());
                });
        assertNotNull(card, "the facts card must be built");
        return seen[0];
    }

    private static String at(JsonObject input, String key) {
        JsonElement el = key.startsWith("crashes.") ? obj(input, "crashes").get(key.substring(8)) : input.get(key);
        return String.valueOf(el);
    }

    @ParameterizedTest
    @ValueSource(strings = {"busy", "small"})
    void factsAndOverviewAgree(String sample) throws Exception {
        Path root = RulebookGoldenRecorder.fixturesRoot().resolve("wire-servers").resolve(sample).resolve("watchtower");
        Path factsFile;
        try (Stream<Path> files = Files.list(root)) {
            factsFile = files.filter(p -> p.getFileName().toString().matches("watchtower-facts-.*\\.json"))
                    .findFirst().orElseThrow();
        }
        JsonObject facts = read(factsFile);
        JsonObject ops = read(root.resolve("ops-cache.json"));
        // Let the stored cache catch up with the report's crash list, so both callers count the same.
        int reported = FactsBuilder.countUnreviewedCrashSummaries(obj(facts, "optional"));
        JsonObject cacheCrashes = obj(ops, "crashes");
        int cached = cacheCrashes.has("unreviewed") ? cacheCrashes.get("unreviewed").getAsInt() : 0;
        cacheCrashes.addProperty("unreviewed", Math.max(reported, cached));

        JsonObject block = FactsStatusStep.status(ops, facts, StatusLimits.of(limits()), NOW).toJson();
        JsonObject fromFacts = factsInput(facts, block);

        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(meta, facts, ops, null, null, config(), 8, false, false, false, null,
                limits());
        JsonObject fromOverview = OverviewMetaBuilder.safeRestartInput(meta, ops, obj(facts, "optional"),
                obj(facts, "system"), config(), null, null);

        for (String key : STATUS_KEYS) {
            assertFalse("null".equals(at(fromFacts, key)), sample + ": facts input lacks " + key + " " + fromFacts);
            assertEquals(at(fromFacts, key), at(fromOverview, key), sample + ": " + key);
        }
        assertEquals(block.get("status").getAsString(), fromFacts.get("health_status").getAsString());
    }

    @Test
    void bothCallersTakeTheCountAndTheWordFromTheStatusBlock() {
        // The scorecard is stale (healthy, no crashes); the status block is what the report worked out.
        JsonObject block = json("{\"status\":\"critical\",\"grade\":\"critical\",\"unreviewed_crashes\":3}");
        JsonObject facts = json("{\"optional\":{\"last_backup\":{\"warn_days\":7}}}");

        JsonObject fromFacts = factsInput(facts, block);

        JsonObject meta = json("{\"scorecard\":{\"grade\":\"healthy\",\"crashes\":{\"unreviewed\":0}}}");
        meta.add("status", block);
        JsonObject fromOverview = OverviewMetaBuilder.safeRestartInput(meta, null, obj(facts, "optional"), null,
                config(), null, null);

        for (JsonObject input : List.of(fromFacts, fromOverview)) {
            assertEquals("critical", input.get("health_status").getAsString());
            assertEquals("critical", input.get("scorecard_grade").getAsString());
            assertEquals(3, obj(input, "crashes").get("unreviewed").getAsInt());
        }
    }

    // I2: which issue set the card keeps. It keeps the status block's: issue severity does not set the word,
    // so an open critical issue alone gives no health_critical reason; an unreviewed crash does. Suppressing
    // an issue changes nothing about the card. This is the same answer Overview gives.

    private static boolean cardHasHealthCritical(JsonObject facts) {
        return obj(obj(facts, "optional"), "safe_restart").toString().contains("health_critical");
    }

    private JsonObject report(JsonObject staging) {
        return FactsBuilder.buildFacts(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits());
    }

    @Test
    void theCardKeepsTheStatusBlockNotIssueSeverity() throws Exception {
        JsonObject quiet = report(FactsAssemblyCases.serverStaging(tmp.resolve("quiet"), false));
        assertTrue(quiet.getAsJsonArray("issues").size() > 0, "the fixture must carry an open issue");
        assertFalse(cardHasHealthCritical(quiet), obj(quiet, "optional").get("safe_restart").toString());

        JsonObject crashes = report(FactsAssemblyCases.serverStaging(tmp.resolve("crashes"), true));
        assertTrue(cardHasHealthCritical(crashes), obj(crashes, "optional").get("safe_restart").toString());
    }
}
