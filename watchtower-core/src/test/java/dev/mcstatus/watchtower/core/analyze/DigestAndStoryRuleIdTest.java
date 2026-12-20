package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.IncidentStoryBuilder;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R14 guard: the weekly digest and the incident story are not rulebook findings and carry no rule_id. */
class DigestAndStoryRuleIdTest {

    @Test
    void digestAndStoryHaveNoRuleId() throws Exception {
        LimitResolver limits = LimitResolver.bookOnly(RulebookService.builtin().current());
        JsonObject scorecard = new JsonObject();
        scorecard.addProperty("grade", "healthy");
        scorecard.addProperty("grade_word", "Healthy");
        JsonObject digest = WeeklyDigestBuilder.build(
                new JsonObject(), scorecard, java.util.List.of(), new JsonArray(), "manual",
                WeeklyDigestBuilder.Settings.defaults(), Instant.parse("2026-11-10T12:00:00Z"), limits);
        assertNotNull(digest);
        assertTrue(digest.get("id").getAsString().startsWith("digest-"), digest.get("id").getAsString());
        assertFalse(digest.has("rule_id"));

        Path path = Path.of("..", "samples", "fixtures", "ops-cache", "incident-story-positive.json");
        if (!Files.isRegularFile(path)) {
            path = Path.of("samples", "fixtures", "ops-cache", "incident-story-positive.json");
        }
        JsonObject cache = JsonParser.parseString(
                Files.readString(path.toAbsolutePath().normalize(), StandardCharsets.UTF_8)).getAsJsonObject();
        cache.remove("expected");
        JsonArray stories = IncidentStoryBuilder.build(cache, null,
                new IncidentStoryBuilder.Settings(true, 30, 48, 10), Instant.parse("2026-07-16T22:30:00Z"));
        assertEquals(1, stories.size());
        JsonObject story = stories.get(0).getAsJsonObject();
        assertTrue(story.get("id").getAsString().startsWith("story-"), story.get("id").getAsString());
        assertFalse(story.has("rule_id"));
    }
}
