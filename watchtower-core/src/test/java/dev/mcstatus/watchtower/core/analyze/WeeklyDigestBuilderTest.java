package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WeeklyDigestBuilderTest {

    private static final Instant FIXTURE_NOW = Instant.parse("2026-07-28T15:00:00Z");
    private static final WeeklyDigestBuilder.Settings SETTINGS =
            new WeeklyDigestBuilder.Settings(true, 7, 8);

    @TempDir
    Path tempDir;

    @Test
    void positiveFixtureProducesExpectedDigest() throws Exception {
        JsonObject root = loadFixture("weekly-digest-positive.json");
        JsonObject expected = root.getAsJsonObject("expected");
        JsonObject scorecard = root.getAsJsonObject("scorecard");
        List<JsonObject> rows = extractRows(root);
        JsonArray priorHistory = priorHistory(root);
        JsonObject cache = stripMeta(root);

        JsonObject entry = WeeklyDigestBuilder.build(
                cache, scorecard, rows, priorHistory, "auto", SETTINGS, FIXTURE_NOW, limits());
        assertNotNull(entry);

        assertEquals(expected.get("grade").getAsString(), entry.get("grade").getAsString());
        assertEquals(expected.get("grade_trend").getAsString(), entry.get("grade_trend").getAsString());
        assertEquals(
                expected.get("performance_trend").getAsString(),
                entry.getAsJsonObject("performance").get("trend").getAsString());
        assertEquals(expected.get("crash_count").getAsInt(),
                entry.getAsJsonObject("crashes").get("count").getAsInt());
        assertEquals(expected.get("top_mod_id").getAsString(),
                entry.getAsJsonObject("crashes").get("top_mod_id").getAsString());
        assertEquals(expected.get("top_mod_count").getAsInt(),
                entry.getAsJsonObject("crashes").get("top_mod_count").getAsInt());

        String summary = entry.get("summary").getAsString();
        for (JsonElement el : expected.getAsJsonArray("summary_contains")) {
            assertTrue(summary.contains(el.getAsString()),
                    "missing '" + el.getAsString() + "' in: " + summary);
        }
        assertEquals("auto", entry.get("trigger").getAsString());
        assertFalse(entry.get("top_action").isJsonNull());
    }

    @Test
    void sparseFixtureYieldsInsufficientTrendAndNullTopAction() throws Exception {
        JsonObject root = loadFixture("weekly-digest-sparse.json");
        JsonObject expected = root.getAsJsonObject("expected");
        JsonObject scorecard = root.getAsJsonObject("scorecard");
        List<JsonObject> rows = extractRows(root);
        JsonObject cache = stripMeta(root);

        JsonObject entry = WeeklyDigestBuilder.build(
                cache, scorecard, rows, null, "auto", SETTINGS, FIXTURE_NOW, limits());
        assertNotNull(entry);

        assertEquals(expected.get("grade").getAsString(), entry.get("grade").getAsString());
        assertEquals(expected.get("grade_trend").getAsString(), entry.get("grade_trend").getAsString());
        assertEquals(
                expected.get("performance_trend").getAsString(),
                entry.getAsJsonObject("performance").get("trend").getAsString());
        assertEquals(0, entry.getAsJsonObject("crashes").get("count").getAsInt());
        assertTrue(entry.get("top_action").isJsonNull());

        String summary = entry.get("summary").getAsString();
        for (JsonElement el : expected.getAsJsonArray("summary_contains")) {
            assertTrue(summary.contains(el.getAsString()),
                    "missing '" + el.getAsString() + "' in: " + summary);
        }
        if (expected.has("summary_excludes")) {
            for (JsonElement el : expected.getAsJsonArray("summary_excludes")) {
                assertFalse(summary.contains(el.getAsString()),
                        "unexpected '" + el.getAsString() + "' in: " + summary);
            }
        }
    }

    /** The headline is a sentence about the week. It carries no time stamp and no "Grade at digest" prefix. */
    @Test
    void headlineHasNoSnapshotTime() {
        JsonObject scorecard = new JsonObject();
        scorecard.addProperty("grade", "healthy");
        scorecard.addProperty("grade_word", "Healthy");
        JsonObject entry = WeeklyDigestBuilder.build(
                new JsonObject(), scorecard, List.of(), null, "auto", SETTINGS, FIXTURE_NOW, limits());
        assertEquals("No crashes this week.", entry.get("headline").getAsString());
        assertEquals(entry.get("headline").getAsString(), entry.get("summary").getAsString());
        assertFalse(entry.get("summary").getAsString().contains("UTC"));
    }

    @Test
    void disabledYieldsNull() {
        JsonObject scorecard = new JsonObject();
        scorecard.addProperty("grade", "healthy");
        scorecard.addProperty("grade_word", "Healthy");
        WeeklyDigestBuilder.Settings disabled = new WeeklyDigestBuilder.Settings(false, 7, 8);
        assertNull(WeeklyDigestBuilder.build(
                new JsonObject(), scorecard, List.of(), null, "auto", disabled, FIXTURE_NOW, limits()));
    }

    @Test
    void applyWeeklyDigestCapsHistoryNewestFirst() throws Exception {
        Path opsCache = tempDir.resolve("ops-cache.json");
        Path state = tempDir.resolve("state.json");
        Files.writeString(opsCache, "{}\n", StandardCharsets.UTF_8);
        Files.writeString(state, "{}\n", StandardCharsets.UTF_8);

        int historyMax = 3;
        for (int i = 0; i < historyMax + 3; i++) {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", "digest-" + i);
            entry.addProperty("generated_at", Instant.parse("2026-07-0" + (i + 1) + "T15:00:00Z").toString());
            entry.addProperty("summary", "entry " + i);
            OpsCacheWriter.applyWeeklyDigest(opsCache, state, entry, historyMax);
        }

        JsonObject cache = JsonParser.parseString(
                Files.readString(opsCache, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonArray history = cache.getAsJsonObject(OpsCacheSchema.WEEKLY_DIGEST)
                .getAsJsonArray(OpsCacheSchema.WEEKLY_DIGEST_HISTORY);
        assertEquals(historyMax, history.size());
        assertEquals("digest-5", history.get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("digest-4", history.get(1).getAsJsonObject().get("id").getAsString());
        assertEquals("digest-3", history.get(2).getAsJsonObject().get("id").getAsString());
    }

    @Test
    void manualAndAutoTriggersMatchApartFromTrigger() throws Exception {
        JsonObject root = loadFixture("weekly-digest-positive.json");
        JsonObject scorecard = root.getAsJsonObject("scorecard");
        List<JsonObject> rows = extractRows(root);
        JsonArray priorHistory = priorHistory(root);
        JsonObject cache = stripMeta(root);

        JsonObject auto = WeeklyDigestBuilder.build(
                cache, scorecard, rows, priorHistory, "auto", SETTINGS, FIXTURE_NOW, limits());
        JsonObject manual = WeeklyDigestBuilder.build(
                cache, scorecard, rows, priorHistory, "manual", SETTINGS, FIXTURE_NOW, limits());
        assertNotNull(auto);
        assertNotNull(manual);
        assertEquals("auto", auto.get("trigger").getAsString());
        assertEquals("manual", manual.get("trigger").getAsString());

        auto.remove("trigger");
        manual.remove("trigger");
        assertEquals(auto, manual);
    }


    // ---- wording pins: the disk and performance lines, piece by piece

    private static JsonObject lineFor(String area, String disk, String perf) {
        JsonObject ops = new JsonObject();
        JsonObject scorecard = new JsonObject();
        scorecard.addProperty("grade", "healthy");
        scorecard.addProperty("grade_word", "Healthy");
        ops.add("disk_projection", JsonParser.parseString(disk).getAsJsonObject());
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            rows.add(JsonParser.parseString("{\"ts\":\"2026-07-28T1" + (i % 6) + ":" + (10 + i % 40)
                    + ":00Z\",\"tps_avg\":20,\"mspt_avg\":" + perf + "}").getAsJsonObject());
        }
        JsonObject entry = WeeklyDigestBuilder.build(ops, scorecard, rows, null, "auto", SETTINGS, FIXTURE_NOW, limits());
        for (JsonElement el : entry.getAsJsonArray("lines")) {
            if (area.equals(el.getAsJsonObject().get("area").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        return null;
    }

    @Test
    void diskLinePieces() {
        assertEquals("57% full, grew about 14.7 GB this week, about 174 days until full",
                lineFor("disk", "{\"confidence\":\"ok\",\"disk_use_pct\":57,\"fill_rate_gb_per_day\":2.1,"
                        + "\"days_until_full\":173.5}", "10").get("text").getAsString());
        assertEquals("57% full, shrank about 2.5 GB this week",
                lineFor("disk", "{\"confidence\":\"ok\",\"disk_use_pct\":57,\"fill_rate_gb_per_day\":-0.357}", "10")
                        .get("text").getAsString());
        assertEquals("57% full", lineFor("disk", "{\"confidence\":\"ok\",\"disk_use_pct\":57,"
                + "\"fill_rate_gb_per_day\":0.001}", "10").get("text").getAsString());
        assertNull(lineFor("disk", "{\"confidence\":\"low\",\"disk_use_pct\":57}", "10"));
    }

    @Test
    void performanceLineHasAWholeNumberWithoutADecimal() {
        assertEquals("Tick time averaged 10 ms, too little data to compare with last week",
                lineFor("performance", "{}", "10").get("text").getAsString());
    }

    @Test
    void unknownGradeWordWhenScorecardHasNoGrade() throws Exception {
        JsonObject entry = WeeklyDigestBuilder.build(new JsonObject(), null, List.of(), null, "auto", SETTINGS,
                FIXTURE_NOW, limits());
        assertEquals("Unknown", entry.get("grade_word").getAsString());
        assertEquals("No crashes this week.", entry.get("summary").getAsString());
    }



    private static JsonObject loadFixture(String name) throws Exception {
        Path path = Path.of("..", "samples", "fixtures", "ops-cache", name);
        if (!Files.isRegularFile(path)) {
            path = Path.of("samples", "fixtures", "ops-cache", name);
        }
        String text = Files.readString(path.toAbsolutePath().normalize(), StandardCharsets.UTF_8);
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static JsonObject stripMeta(JsonObject root) {
        JsonObject cache = root.deepCopy();
        cache.remove("expected");
        cache.remove("scorecard");
        cache.remove("rollup_rows");
        return cache;
    }

    private static List<JsonObject> extractRows(JsonObject root) {
        List<JsonObject> rows = new ArrayList<>();
        if (root.has("rollup_rows") && root.get("rollup_rows").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("rollup_rows")) {
                if (el.isJsonObject()) {
                    rows.add(el.getAsJsonObject());
                }
            }
        }
        return rows;
    }

    private static JsonArray priorHistory(JsonObject root) {
        if (root.has(OpsCacheSchema.WEEKLY_DIGEST)
                && root.get(OpsCacheSchema.WEEKLY_DIGEST).isJsonObject()) {
            JsonObject block = root.getAsJsonObject(OpsCacheSchema.WEEKLY_DIGEST);
            if (block.has(OpsCacheSchema.WEEKLY_DIGEST_HISTORY)
                    && block.get(OpsCacheSchema.WEEKLY_DIGEST_HISTORY).isJsonArray()) {
                return block.getAsJsonArray(OpsCacheSchema.WEEKLY_DIGEST_HISTORY);
            }
        }
        return new JsonArray();
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
