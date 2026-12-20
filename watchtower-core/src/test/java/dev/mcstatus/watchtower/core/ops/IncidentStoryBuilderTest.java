package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncidentStoryBuilderTest {

    private static final Instant FIXTURE_NOW = Instant.parse("2026-07-16T22:30:00Z");
    private static final IncidentStoryBuilder.Settings SETTINGS =
            new IncidentStoryBuilder.Settings(true, 30, 48, 10);

    @Test
    void positiveFixtureProducesCoherentStoryWithCausalBackup() throws Exception {
        JsonObject root = loadFixture("incident-story-positive.json");
        JsonObject cache = stripExpected(root);
        JsonArray stories = IncidentStoryBuilder.build(cache, null, SETTINGS, FIXTURE_NOW);
        JsonObject expected = root.getAsJsonObject("expected");

        assertEquals(expected.get("story_count").getAsInt(), stories.size());
        assertTrue(stories.size() >= 1);
        JsonObject story = stories.get(0).getAsJsonObject();
        assertTrue(story.getAsJsonArray("events").size() >= expected.get("min_events").getAsInt());

        JsonArray rules = story.getAsJsonArray("rule_matches");
        assertTrue(rules.size() >= 1);
        assertEquals(IncidentStoryBuilder.RULE_BACKUP_AFTER_DOWNTIME, rules.get(0).getAsString());

        String narrative = story.get("narrative").getAsString();
        for (JsonElement el : expected.getAsJsonArray("narrative_contains")) {
            assertTrue(narrative.contains(el.getAsString()), "missing '" + el.getAsString() + "' in: " + narrative);
        }

        boolean hasLag = false;
        boolean hasCrash = false;
        boolean hasBackup = false;
        for (JsonElement el : story.getAsJsonArray("events")) {
            String type = el.getAsJsonObject().get("type").getAsString();
            String tab = el.getAsJsonObject().get("tab_link").getAsString();
            if ("lag_spike".equals(type)) {
                hasLag = true;
                assertEquals("issues", tab);
            }
            if ("crash".equals(type)) {
                hasCrash = true;
                assertEquals("crashes", tab);
            }
            if ("backup_failed".equals(type)) {
                hasBackup = true;
                assertEquals("backups", tab);
            }
        }
        assertTrue(hasLag && hasCrash && hasBackup);
    }

    @Test
    void negativeFixtureProducesNoStory() throws Exception {
        JsonObject root = loadFixture("incident-story-negative.json");
        JsonObject cache = stripExpected(root);
        JsonArray stories = IncidentStoryBuilder.build(cache, null, SETTINGS, FIXTURE_NOW);
        assertEquals(0, stories.size());
    }

    @Test
    void disabledYieldsEmpty() {
        JsonObject cache = new JsonObject();
        JsonObject lag = new JsonObject();
        JsonArray entries = new JsonArray();
        JsonObject entry = new JsonObject();
        entry.addProperty("time", "2026-07-16T20:14:00Z");
        entry.addProperty("incident_id", "x");
        entry.addProperty("title", "Lag");
        JsonObject metrics = new JsonObject();
        metrics.addProperty("mspt", 100);
        metrics.addProperty("tps", 10);
        entry.add("metrics", metrics);
        entries.add(entry);
        lag.add("entries", entries);
        cache.add(OpsCacheSchema.LAG_ISSUES, lag);

        JsonObject crashes = new JsonObject();
        JsonArray crashEntries = new JsonArray();
        JsonObject crash = new JsonObject();
        crash.addProperty("file", "crash.txt");
        crash.addProperty("mtime", Instant.parse("2026-07-16T20:16:00Z").getEpochSecond());
        crash.addProperty("display_label", "NPE");
        crashEntries.add(crash);
        crashes.add("entries", crashEntries);
        cache.add(OpsCacheSchema.CRASHES, crashes);

        IncidentStoryBuilder.Settings off = new IncidentStoryBuilder.Settings(false, 30, 48, 10);
        assertEquals(0, IncidentStoryBuilder.build(cache, null, off, FIXTURE_NOW).size());
    }

    @Test
    void maxStoriesCapsOutput() {
        JsonObject cache = new JsonObject();
        JsonObject lag = new JsonObject();
        JsonArray lagEntries = new JsonArray();
        JsonObject crashes = new JsonObject();
        JsonArray crashEntries = new JsonArray();

        for (int i = 0; i < 5; i++) {
            Instant lagAt = Instant.parse("2026-07-16T12:00:00Z").plusSeconds(i * 3600L);
            Instant crashAt = lagAt.plusSeconds(120);
            JsonObject entry = new JsonObject();
            entry.addProperty("time", lagAt.toString());
            entry.addProperty("incident_id", "lag-" + i);
            entry.addProperty("title", "Lag " + i);
            JsonObject metrics = new JsonObject();
            metrics.addProperty("mspt", 200);
            metrics.addProperty("tps", 5);
            entry.add("metrics", metrics);
            lagEntries.add(entry);

            JsonObject crash = new JsonObject();
            crash.addProperty("file", "crash-" + i + ".txt");
            crash.addProperty("mtime", crashAt.getEpochSecond());
            crash.addProperty("display_label", "Crash " + i);
            crashEntries.add(crash);
        }
        lag.add("entries", lagEntries);
        crashes.add("entries", crashEntries);
        cache.add(OpsCacheSchema.LAG_ISSUES, lag);
        cache.add(OpsCacheSchema.CRASHES, crashes);

        IncidentStoryBuilder.Settings capped = new IncidentStoryBuilder.Settings(true, 30, 48, 2);
        JsonArray stories = IncidentStoryBuilder.build(cache, null, capped, FIXTURE_NOW);
        assertEquals(2, stories.size());
    }

    @Test
    void sameDomainOnlyDoesNotCreateStory() {
        JsonObject cache = new JsonObject();
        JsonObject lag = new JsonObject();
        JsonArray entries = new JsonArray();
        for (int i = 0; i < 3; i++) {
            JsonObject entry = new JsonObject();
            entry.addProperty("time", Instant.parse("2026-07-16T20:00:00Z").plusSeconds(i * 60L).toString());
            entry.addProperty("incident_id", "same-" + i);
            entry.addProperty("title", "Lag " + i);
            JsonObject metrics = new JsonObject();
            metrics.addProperty("mspt", 100 + i);
            metrics.addProperty("tps", 10);
            entry.add("metrics", metrics);
            entries.add(entry);
        }
        lag.add("entries", entries);
        cache.add(OpsCacheSchema.LAG_ISSUES, lag);

        assertEquals(0, IncidentStoryBuilder.build(cache, null, SETTINGS, FIXTURE_NOW).size());
    }

    /** Positive fixture with the backup failure moved to the given time (crash is at 20:16:00Z). */
    private static JsonObject storyWithBackupAt(String backupAt) throws Exception {
        JsonObject cache = stripExpected(loadFixture("incident-story-positive.json"));
        cache.getAsJsonObject("backup_external").addProperty("updated_at", backupAt);
        JsonArray stories = IncidentStoryBuilder.build(cache, null, SETTINGS, FIXTURE_NOW);
        assertEquals(1, stories.size(), "one story for backupAt=" + backupAt);
        return stories.get(0).getAsJsonObject();
    }

    @Test
    void backupBeforeDownHasNoBecause() throws Exception {
        // backup fails 20:10, before the lag spike (20:14), stop (20:15:30) and crash (20:16)
        JsonObject story = storyWithBackupAt("2026-07-16T20:10:00Z");
        String narrative = story.get("narrative").getAsString();
        assertFalse(narrative.contains("because the server was down"), narrative);
        assertEquals(0, story.getAsJsonArray("rule_matches").size());
    }

    @Test
    void downBeforeBackupHasBecause() throws Exception {
        JsonObject story = storyWithBackupAt("2026-07-16T20:18:00Z");
        assertTrue(story.get("narrative").getAsString().contains("failed because the server was down"));
        assertEquals(IncidentStoryBuilder.RULE_BACKUP_AFTER_DOWNTIME,
                story.getAsJsonArray("rule_matches").get(0).getAsString());
    }

    /** The rule says "at or before": a backup that fails the same second the server went down still gets "because". */
    @Test
    void backupAtTheStopKeepsBecause() throws Exception {
        // the stop is logged at 20:15:30, the first down event in the story
        JsonObject story = storyWithBackupAt("2026-07-16T20:15:30Z");
        assertTrue(story.get("narrative").getAsString().contains("failed because the server was down"),
                story.get("narrative").getAsString());
        assertEquals(IncidentStoryBuilder.RULE_BACKUP_AFTER_DOWNTIME,
                story.getAsJsonArray("rule_matches").get(0).getAsString());
    }

    @Test
    void positiveGoldenKeepsBecause() throws Exception {
        JsonObject story = IncidentStoryBuilder.build(
                stripExpected(loadFixture("incident-story-positive.json")), null, SETTINGS, FIXTURE_NOW)
                .get(0).getAsJsonObject();
        assertTrue(story.get("narrative").getAsString().contains("failed because the server was down"));
    }


    private static String narrativeIn(String zone) throws Exception {
        java.util.TimeZone saved = java.util.TimeZone.getDefault();
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(zone));
            JsonObject cache = stripExpected(loadFixture("incident-story-positive.json"));
            return IncidentStoryBuilder.build(cache, null, SETTINGS, FIXTURE_NOW)
                    .get(0).getAsJsonObject().get("narrative").getAsString();
        } finally {
            java.util.TimeZone.setDefault(saved);
        }
    }

    @Test
    void clockIsInDisplayZone() throws Exception {
        // lag spike at 20:14Z is 08:14 NZST the next morning
        String narrative = narrativeIn("Pacific/Auckland");
        assertTrue(narrative.contains("08:14 NZST"), narrative);
    }

    @Test
    void utcZoneLabelled() throws Exception {
        String narrative = narrativeIn("UTC");
        assertTrue(narrative.contains("20:14 UTC"), narrative);
    }


    private static final Instant MISS_NOW = Instant.parse("2026-07-16T22:30:00Z");
    private static final IncidentStoryBuilder.Settings MISS_SETTINGS =
            new IncidentStoryBuilder.Settings(true, 30, 72, 10, 24);

    /** A stale backup whose last good copy is 36 h old, so it was expected 12 h ago (10:30Z), plus a crash at 10:35Z. */
    private static JsonObject staleBackupCache(String stopAt, String startAt) {
        JsonObject cache = new JsonObject();
        JsonObject live = new JsonObject();
        JsonObject lb = new JsonObject();
        lb.addProperty("status", "stale");
        lb.addProperty("stale", true);
        lb.addProperty("mtime", MISS_NOW.minusSeconds(36 * 3600L).getEpochSecond());
        live.add("last_backup", lb);
        cache.add(OpsCacheSchema.BACKUPS_LIVE, live);
        JsonObject crashes = new JsonObject();
        JsonArray ce = new JsonArray();
        JsonObject crash = new JsonObject();
        crash.addProperty("file", "crash-1.txt");
        crash.addProperty("mtime", Instant.parse("2026-07-16T10:35:00Z").getEpochSecond());
        crash.addProperty("display_label", "Create NPE");
        ce.add(crash);
        crashes.add("entries", ce);
        cache.add(OpsCacheSchema.CRASHES, crashes);
        JsonObject activity = new JsonObject();
        JsonArray ev = new JsonArray();
        if (stopAt != null) {
            JsonObject e = new JsonObject();
            e.addProperty("type", "clean_stop");
            e.addProperty("time", stopAt);
            ev.add(e);
        }
        if (startAt != null) {
            JsonObject e = new JsonObject();
            e.addProperty("type", "server_start");
            e.addProperty("time", startAt);
            ev.add(e);
        }
        activity.add("events", ev);
        cache.add(OpsCacheSchema.ACTIVITY, activity);
        return cache;
    }

    private static JsonObject missStory(JsonObject cache) {
        java.util.TimeZone saved = java.util.TimeZone.getDefault();
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
            JsonArray stories = IncidentStoryBuilder.build(cache, null, MISS_SETTINGS, MISS_NOW);
            assertEquals(1, stories.size());
            return stories.get(0).getAsJsonObject();
        } finally {
            java.util.TimeZone.setDefault(saved);
        }
    }

    @Test
    void missDatedByExpectedTime() {
        JsonObject story = missStory(staleBackupCache(null, null));
        assertEquals(MISS_NOW.minusSeconds(12 * 3600L),
                Instant.parse(story.get("started_at").getAsString()));
        assertTrue(story.get("narrative").getAsString().contains("Backup expected by 10:30 UTC"),
                story.get("narrative").getAsString());
    }

    @Test
    void downOnlyWhenWindowCovers() {
        String withStop = missStory(staleBackupCache("2026-07-16T10:20:00Z", null)).get("narrative").getAsString();
        assertTrue(withStop.contains("the server was down then"), withStop);
        String noStop = missStory(staleBackupCache(null, null)).get("narrative").getAsString();
        assertFalse(noStop.contains("the server was down"), noStop);
    }

    @Test
    void startAfterStopEndsTheWindow() {
        String narrative = missStory(staleBackupCache("2026-07-16T10:10:00Z", "2026-07-16T10:20:00Z"))
                .get("narrative").getAsString();
        assertFalse(narrative.contains("the server was down"), narrative);
    }

    private static JsonObject loadFixture(String name) throws Exception {
        Path path = Path.of("..", "samples", "fixtures", "ops-cache", name);
        if (!Files.isRegularFile(path)) {
            path = Path.of("samples", "fixtures", "ops-cache", name);
        }
        String text = Files.readString(path.toAbsolutePath().normalize(), StandardCharsets.UTF_8);
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static JsonObject stripExpected(JsonObject root) {
        JsonObject cache = root.deepCopy();
        cache.remove("expected");
        return cache;
    }

    @Test
    void shortSettingsUseTheConfigKeyDefault() {
        int real = Integer.parseInt(dev.mcstatus.watchtower.core.config.ConfKeys.BACKUP_STALE_HOURS.defaultValue());
        assertEquals(real, new IncidentStoryBuilder.Settings(true, 30, 48, 10).backupStaleHours());
        assertEquals(real, IncidentStoryBuilder.Settings.defaults().backupStaleHours());
    }
}
