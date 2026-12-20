package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ScorecardCrashReviewTest {

    @Test
    void cacheZeroStaysZero() {
        JsonObject crashes = new JsonObject();
        crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, 0);
        JsonObject ops = new JsonObject();
        ops.add(OpsCacheSchema.CRASHES, crashes);
        JsonObject facts = factsWithSummary("crash-a.txt", false);
        JsonObject card = ScorecardBuilder.build(ops, null, 19.5, 50, 8);
        assertEquals(0, card.getAsJsonObject("crashes").get("unreviewed").getAsInt());
    }

    @Test
    void missingCacheCountsNothingFromTheLastReport() {
        JsonObject facts = factsWithSummary("crash-a.txt", true);
        JsonArray summaries = facts.getAsJsonObject("optional").getAsJsonArray("crash_summaries");
        JsonObject second = new JsonObject();
        second.addProperty("file", "crash-b.txt");
        summaries.add(second);
        JsonObject card = ScorecardBuilder.build(new JsonObject(), null, 19.5, 50, 8);
        JsonObject crashes = card.getAsJsonObject("crashes");
        // Old reports are not used (21 Nov): no live count means 0 and no latest crash from the report.
        assertEquals(0, crashes.get("unreviewed").getAsInt());
        assertFalse(crashes.has("latest_label"));
        assertFalse(crashes.has("latest_file"));
        assertFalse(crashes.has("latest_at"));
        assertFalse(crashes.has("latest_unreviewed_at"));
    }

    @Test
    void badOrZeroMtimeOnLatestIsAbsentNotNineteenSeventy() {
        for (Object bad : new Object[] {"not-a-number", 0L}) {
            JsonObject latest = new JsonObject();
            latest.addProperty("file", "crash-a.txt");
            if (bad instanceof Long l) {
                latest.addProperty("mtime", l);
            } else {
                latest.addProperty("mtime", (String) bad);
            }
            JsonObject card = ScorecardBuilder.build(opsWith(latest, null), null, 19.5, 50, 8);
            JsonObject crashes = card.getAsJsonObject("crashes");
            assertFalse(crashes.has("latest_at"), "mtime " + bad + " must not give a latest_at");
            assertFalse(crashes.has("latest_unreviewed_at"), "mtime " + bad + " must not give an unreviewed time");
        }
    }

    @Test
    void badMtimeFallsBackToTheRowsOwnTime() {
        JsonObject latest = new JsonObject();
        latest.addProperty("file", "crash-a.txt");
        latest.addProperty("mtime", "not-a-number");
        latest.addProperty("time", "2026-06-20T05:53:26Z");
        JsonObject card = ScorecardBuilder.build(opsWith(latest, latest), null, 19.5, 50, 8);
        JsonObject crashes = card.getAsJsonObject("crashes");
        assertEquals("2026-06-20T05:53:26Z", crashes.get("latest_at").getAsString());
        assertEquals("2026-06-20T05:53:26Z", crashes.get("latest_unreviewed_at").getAsString());
    }

    @Test
    void millisecondMtimeIsReadAsSecondsOnEveryPath() {
        String expected = dev.mcstatus.watchtower.core.collect.CrashMtimeScanner.formatMtimeIso(1781934806L);
        JsonObject row = new JsonObject();
        row.addProperty("file", "crash-a.txt");
        row.addProperty("mtime", 1781934806000L);
        // latest and latest_unreviewed
        JsonObject card = ScorecardBuilder.build(opsWith(row, row), null, 19.5, 50, 8);
        JsonObject crashes = card.getAsJsonObject("crashes");
        assertEquals(expected, crashes.get("latest_at").getAsString());
        assertEquals(expected, crashes.get("latest_unreviewed_at").getAsString());
        // the entries loop (no latest_unreviewed)
        JsonObject block = new JsonObject();
        JsonArray entries = new JsonArray();
        entries.add(row);
        block.add(OpsCacheSchema.CRASHES_ENTRIES, entries);
        assertEquals(expected, ScorecardBuilder.newestUnreviewedCrashAt(block));
    }

    private static JsonObject opsWith(JsonObject latest, JsonObject latestUnreviewed) {
        JsonObject crashes = new JsonObject();
        crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, 1);
        crashes.add(OpsCacheSchema.CRASHES_LATEST, latest);
        if (latestUnreviewed != null) {
            crashes.add("latest_unreviewed", latestUnreviewed);
        }
        JsonObject ops = new JsonObject();
        ops.add(OpsCacheSchema.CRASHES, crashes);
        return ops;
    }

    private static JsonObject factsWithSummary(String file, boolean acked) {
        JsonObject facts = new JsonObject();
        JsonObject health = new JsonObject();
        health.addProperty("status", "ok");
        facts.add("health", health);
        JsonObject optional = new JsonObject();
        JsonArray summaries = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("file", file);
        summaries.add(row);
        optional.add("crash_summaries", summaries);
        JsonObject acks = new JsonObject();
        if (acked) {
            acks.add(file, new JsonObject());
        }
        optional.add("acknowledged_crashes", acks);
        facts.add("optional", optional);
        return facts;
    }
}
