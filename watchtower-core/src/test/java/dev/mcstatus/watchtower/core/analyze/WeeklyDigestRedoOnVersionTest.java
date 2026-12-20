package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Beta.4 task 1.1: the newest digest is made again when the jar or rulebook version changed. */
class WeeklyDigestRedoOnVersionTest {

    private static final Instant NOW = Instant.parse("2026-12-15T12:00:00Z");
    private static final WeeklyDigestBuilder.Settings SETTINGS = new WeeklyDigestBuilder.Settings(true, 7, 8);

    @TempDir
    Path tempDir;

    private static JsonObject scorecard() {
        JsonObject s = new JsonObject();
        s.addProperty("grade", "healthy");
        s.addProperty("grade_word", "Healthy");
        return s;
    }

    private static JsonObject build(JsonArray prior, String jar, String rulebook) {
        return WeeklyDigestBuilder.build(new JsonObject(), scorecard(), List.of(), prior, "auto", SETTINGS, NOW,
                LimitResolver.bookOnly(RulebookService.builtin().current()),
                WeeklyDigestBuilder.DayInputs.none(), jar, rulebook);
    }

    private static JsonObject oldEntry(String id, String generatedAt) {
        JsonObject e = new JsonObject();
        e.addProperty("id", id);
        e.addProperty("generated_at", generatedAt);
        e.addProperty("period_start", "2026-12-06T21:00:00Z");
        e.addProperty("period_end", generatedAt);
        e.addProperty("trigger", "auto");
        e.addProperty("headline", "Create: Connected could not load more than 40 data files (Sun 23:31 UTC).");
        e.addProperty("summary", e.get("headline").getAsString());
        return e;
    }

    @Test
    void newEntryRecordsMadeBy() {
        JsonObject entry = build(null, "1.0.0-beta.4", "2026.12.16");
        JsonObject madeBy = entry.getAsJsonObject("made_by");
        assertEquals("1.0.0-beta.4", madeBy.get("jar").getAsString());
        assertEquals("2026.12.16", madeBy.get("rulebook").getAsString());
    }

    @Test
    void entryWithoutMadeByCountsAsOlder() {
        assertTrue(WeeklyDigestBuilder.madeByOlder(new JsonObject(), "1.0.0-beta.4", "x"));
    }

    @Test
    void sameVersionsAreNotOlder() {
        JsonObject entry = build(null, "1.0.0-beta.4", "2026.12.16");
        assertFalse(WeeklyDigestBuilder.madeByOlder(entry, "1.0.0-beta.4", "2026.12.16"));
        assertTrue(WeeklyDigestBuilder.madeByOlder(entry, "1.0.0-beta.5", "2026.12.16"));
        assertTrue(WeeklyDigestBuilder.madeByOlder(entry, "1.0.0-beta.4", "2026.12.17"));
    }

    @Test
    void newestOldEntryIsReplacedNotAdded() throws Exception {
        Path ops = tempDir.resolve("ops-cache.json");
        Path state = tempDir.resolve("state.json");
        Files.writeString(ops, "{}\n", StandardCharsets.UTF_8);
        Files.writeString(state, "{}\n", StandardCharsets.UTF_8);
        JsonObject newest = oldEntry("digest-2026-12-15", "2026-12-15T10:00:00Z");
        JsonObject older = oldEntry("digest-2026-12-08", "2026-12-08T10:00:00Z");
        // Stored oldest first, applied newest last, so the newest ends on top.
        OpsCacheWriter.applyWeeklyDigest(ops, state, older, 8);
        OpsCacheWriter.applyWeeklyDigest(ops, state, newest, 8);

        JsonObject doc = JsonParser.parseString(Files.readString(ops, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonArray history = doc.getAsJsonObject(OpsCacheSchema.WEEKLY_DIGEST).getAsJsonArray(OpsCacheSchema.WEEKLY_DIGEST_HISTORY);
        JsonObject oldNewest = history.get(0).getAsJsonObject();
        assertTrue(WeeklyDigestBuilder.madeByOlder(oldNewest, "1.0.0-beta.4", "2026.12.16"));
        String olderBytes = history.get(1).toString();

        JsonArray rest = new JsonArray();
        rest.add(history.get(1));
        JsonObject fresh = WeeklyDigestBuilder.carryOver(oldNewest, build(rest, "1.0.0-beta.4", "2026.12.16"));
        OpsCacheWriter.applyWeeklyDigest(new JsonOpsStore(ops, state), fresh, 8, true);

        JsonObject after = JsonParser.parseString(Files.readString(ops, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonArray h2 = after.getAsJsonObject(OpsCacheSchema.WEEKLY_DIGEST).getAsJsonArray(OpsCacheSchema.WEEKLY_DIGEST_HISTORY);
        assertEquals(2, h2.size());
        JsonObject top = h2.get(0).getAsJsonObject();
        assertEquals("1.0.0-beta.4", top.getAsJsonObject("made_by").get("jar").getAsString());
        assertFalse(top.get("headline").getAsString().contains("more than 40"));
        assertFalse(top.get("headline").getAsString().contains("UTC"));
        assertEquals("digest-2026-12-15", top.get("id").getAsString());
        // The dates are the window the new numbers were built from, not the old week's label.
        assertEquals(fresh.get("period_start").getAsString(), top.get("period_start").getAsString());
        assertNotEquals("2026-12-06T21:00:00Z", top.get("period_start").getAsString());
        assertEquals("2026-12-15T12:00:00Z", top.get("generated_at").getAsString().replace("+00:00", "Z"));
        assertEquals(olderBytes, h2.get(1).toString());
    }
}
