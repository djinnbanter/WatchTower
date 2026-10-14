package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OverviewMetaBuilderTest {

    @TempDir
    Path temp;

    @Test
    void missingLegacyFactsIsNeutralNotStale() {
        JsonObject meta = OverviewMetaBuilder.build(
                temp, temp, "bare", new JsonObject(), new JsonObject(), "1.0.0-test",
                ReportConfig.fromMap(java.util.Map.of()));
        assertTrue(meta.has("stale"));
        assertFalse(meta.get("stale").getAsBoolean());
        assertFalse(meta.has("last_report_at"));
    }

    @Test
    void supportOnlyFactsStillNeutral() throws Exception {
        Files.writeString(temp.resolve("watchtower-facts-support-2026-01-01.json"), "{}");
        JsonObject meta = OverviewMetaBuilder.build(
                temp, temp, "bare", new JsonObject(), new JsonObject(), "1.0.0-test",
                ReportConfig.fromMap(java.util.Map.of()));
        assertFalse(meta.get("stale").getAsBoolean());
        assertFalse(meta.has("last_report_at"));
    }

    @Test
    void realLegacyFactsExposeLastReportAt() throws Exception {
        Path facts = temp.resolve("watchtower-facts-2026-06-01.json");
        Files.writeString(facts, "{}");
        Files.setLastModifiedTime(facts, FileTime.from(Instant.now().minus(2, ChronoUnit.HOURS)));
        JsonObject meta = OverviewMetaBuilder.build(
                temp, temp, "bare", new JsonObject(), new JsonObject(), "1.0.0-test",
                ReportConfig.fromMap(java.util.Map.of()));
        assertTrue(meta.has("last_report_at"));
        assertEquals("watchtower-facts-2026-06-01.json", meta.get("last_report_file").getAsString());
        assertFalse(meta.get("stale").getAsBoolean());
    }

    @Test
    void crashTeaserCopiesTheScorecardCount() {
        JsonObject crashes = new JsonObject();
        crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, 0);
        JsonObject latest = new JsonObject();
        latest.addProperty("display_label", "Watchdog");
        latest.addProperty("file", "crash-a.txt");
        crashes.add(OpsCacheSchema.CRASHES_LATEST, latest);
        JsonObject ops = new JsonObject();
        ops.add(OpsCacheSchema.CRASHES, crashes);

        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(
                meta, new JsonObject(), ops, null, null,
                ReportConfig.fromMap(Map.of("SPARK_ENABLED", "false")),
                8, false, false, false, null);

        assertTrue(meta.has("crash_tldr"));
        JsonObject tldr = meta.getAsJsonObject("crash_tldr");
        assertEquals(0, tldr.get("unreviewed").getAsInt());
        assertEquals("Watchdog", tldr.get("label").getAsString());
        assertEquals("crash-a.txt", tldr.get("file").getAsString());
        assertFalse(meta.has("spark_tldr"));
    }

    @Test
    void liveFlagsAreCopied() {
        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(
                meta, new JsonObject(), new JsonObject(), null, null,
                ReportConfig.fromMap(Map.of("SPARK_ENABLED", "false")),
                8, true, false, true, null);
        assertTrue(meta.get("ops_poll_active").getAsBoolean());
        assertFalse(meta.get("ops_log_scan_active").getAsBoolean());
        assertTrue(meta.get("backup_poll_active").getAsBoolean());
    }
}
