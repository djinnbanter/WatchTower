package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * G4 jar boot: the newest crash was reviewed, an older one was not. The fast crash scan writes no per-row ack
 * flags, so the card and the crash teaser must name the newest unreviewed crash, not the newest crash.
 */
class CrashTldrUnreviewedTest {

    @TempDir
    Path temp;

    private static JsonObject entry(String file, String label, Instant at) {
        JsonObject e = new JsonObject();
        e.addProperty(OpsCacheSchema.ENTRY_FILE, file);
        e.addProperty(OpsCacheSchema.ENTRY_MTIME, at.getEpochSecond());
        e.addProperty(OpsCacheSchema.ENTRY_DISPLAY_LABEL, label);
        return e;
    }

    private JsonObject opsWithNewestReviewed(Instant newest, Instant older) {
        JsonObject crashes = new JsonObject();
        crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, 1);
        JsonArray entries = new JsonArray();
        entries.add(entry("crash-new.txt", "Create crash", newest));
        entries.add(entry("crash-old.txt", "NBT crash", older));
        crashes.add(OpsCacheSchema.CRASHES_ENTRIES, entries);
        crashes.add(OpsCacheSchema.CRASHES_LATEST, entries.get(0).deepCopy());
        JsonObject ops = new JsonObject();
        ops.add(OpsCacheSchema.CRASHES, crashes);
        return ops;
    }

    @Test
    void teaserAndCardNameTheNewestUnreviewedCrash() throws Exception {
        Instant now = Instant.now();
        Instant newest = now.minus(2, ChronoUnit.HOURS);
        Instant older = now.minus(3, ChronoUnit.HOURS);
        Path state = temp.resolve("state.json");
        StateManager.acknowledgeCrash(state, "crash-new.txt", now);

        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(
                meta, new JsonObject(), opsWithNewestReviewed(newest, older), null, state,
                ReportConfig.fromMap(Map.of("SPARK_ENABLED", "false")),
                8, false, false, false, null,
                LimitResolver.bookOnly(RulebookService.builtin().current()));

        JsonObject tldr = meta.getAsJsonObject("crash_tldr");
        assertEquals("crash-old.txt", tldr.get("file").getAsString());
        assertEquals("NBT crash", tldr.get("label").getAsString());
        assertEquals(1, tldr.get("unreviewed").getAsInt());
        assertEquals(older.getEpochSecond(), Instant.parse(tldr.get("at").getAsString()).getEpochSecond());
        JsonObject crashes = meta.getAsJsonObject("scorecard").getAsJsonObject("crashes");
        assertEquals(older.getEpochSecond(),
                Instant.parse(crashes.get("latest_unreviewed_at").getAsString()).getEpochSecond());
        String card = meta.getAsJsonObject("safe_restart").toString();
        assertTrue(card.contains("3h"), card);
        assertFalse(card.contains("2h"), card);
    }

    @Test
    void allReviewedLeavesNoUnreviewedAge() throws Exception {
        Instant now = Instant.now();
        Path state = temp.resolve("state.json");
        StateManager.acknowledgeCrash(state, "crash-new.txt", now);
        StateManager.acknowledgeCrash(state, "crash-old.txt", now);
        JsonObject ops = opsWithNewestReviewed(now.minus(2, ChronoUnit.HOURS), now.minus(3, ChronoUnit.HOURS));
        ops.getAsJsonObject(OpsCacheSchema.CRASHES).addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, 0);

        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(
                meta, new JsonObject(), ops, null, state,
                ReportConfig.fromMap(Map.of("SPARK_ENABLED", "false")),
                8, false, false, false, null,
                LimitResolver.bookOnly(RulebookService.builtin().current()));

        JsonObject crashes = meta.getAsJsonObject("scorecard").getAsJsonObject("crashes");
        assertFalse(crashes.has("latest_unreviewed_at"));
        assertEquals(0, meta.getAsJsonObject("crash_tldr").get("unreviewed").getAsInt());
    }

    private static JsonObject entryNoLabel(String file, Instant at) {
        JsonObject e = new JsonObject();
        e.addProperty(OpsCacheSchema.ENTRY_FILE, file);
        e.addProperty(OpsCacheSchema.ENTRY_MTIME, at.getEpochSecond());
        return e;
    }

    private JsonObject applyMeta(JsonObject ops, Path state) {
        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(
                meta, new JsonObject(), ops, null, state,
                ReportConfig.fromMap(Map.of("SPARK_ENABLED", "false")),
                8, false, false, false, null,
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        return meta;
    }

    private static JsonObject opsOf(int unreviewed, JsonObject latest, JsonObject... rows) {
        JsonObject crashes = new JsonObject();
        crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, unreviewed);
        JsonArray entries = new JsonArray();
        for (JsonObject r : rows) {
            entries.add(r);
        }
        crashes.add(OpsCacheSchema.CRASHES_ENTRIES, entries);
        crashes.add(OpsCacheSchema.CRASHES_LATEST, latest.deepCopy());
        JsonObject ops = new JsonObject();
        ops.add(OpsCacheSchema.CRASHES, crashes);
        return ops;
    }

    @Test
    void labelLessUnreviewedCrashIsNamedByItsFileNotByTheOverallLabel() throws Exception {
        Instant now = Instant.now();
        Instant older = now.minus(3, ChronoUnit.HOURS);
        Path state = temp.resolve("state.json");
        StateManager.acknowledgeCrash(state, "crash-new.txt", now);
        JsonObject newest = entry("crash-new.txt", "Create crash", now.minus(2, ChronoUnit.HOURS));
        JsonObject meta = applyMeta(opsOf(1, newest, newest, entryNoLabel("crash-old.txt", older)), state);

        JsonObject tldr = meta.getAsJsonObject("crash_tldr");
        assertEquals("crash-old.txt", tldr.get("file").getAsString());
        assertEquals("crash-old.txt", tldr.get("label").getAsString());
        assertEquals(older.getEpochSecond(), Instant.parse(tldr.get("at").getAsString()).getEpochSecond());
        JsonObject crashes = meta.getAsJsonObject("scorecard").getAsJsonObject("crashes");
        assertEquals("crash-old.txt", crashes.get("latest_unreviewed_label").getAsString());
        assertTrue(crashes.get("latest_unreviewed_at").getAsString().endsWith("Z"));
    }

    @Test
    void teaserIsBuiltWhenOnlyTheUnreviewedCrashHasALabel() throws Exception {
        Instant now = Instant.now();
        Instant older = now.minus(3, ChronoUnit.HOURS);
        Path state = temp.resolve("state.json");
        StateManager.acknowledgeCrash(state, "crash-new.txt", now);
        JsonObject newest = entryNoLabel("crash-new.txt", now.minus(2, ChronoUnit.HOURS));
        JsonObject meta = applyMeta(opsOf(1, newest, newest, entry("crash-old.txt", "NBT crash", older)), state);

        JsonObject tldr = meta.getAsJsonObject("crash_tldr");
        assertEquals("NBT crash", tldr.get("label").getAsString());
        assertEquals("crash-old.txt", tldr.get("file").getAsString());
    }

    @Test
    void unreviewedCrashWithoutATimeDoesNotBorrowTheOverallTime() throws Exception {
        Instant now = Instant.now();
        Path state = temp.resolve("state.json");
        StateManager.acknowledgeCrash(state, "crash-new.txt", now);
        JsonObject newest = entry("crash-new.txt", "Create crash", now.minus(2, ChronoUnit.HOURS));
        JsonObject noTime = new JsonObject();
        noTime.addProperty(OpsCacheSchema.ENTRY_FILE, "crash-old.txt");
        noTime.addProperty(OpsCacheSchema.ENTRY_DISPLAY_LABEL, "NBT crash");
        JsonObject meta = applyMeta(opsOf(1, newest, newest, noTime), state);

        JsonObject tldr = meta.getAsJsonObject("crash_tldr");
        assertEquals("crash-old.txt", tldr.get("file").getAsString());
        assertFalse(tldr.has("at"), tldr.toString());
    }

    @Test
    void nonNumericMtimeDoesNotThrowOutOfTheBuilder() throws Exception {
        Instant now = Instant.now();
        Path state = temp.resolve("state.json");
        StateManager.acknowledgeCrash(state, "crash-new.txt", now);
        JsonObject newest = entry("crash-new.txt", "Create crash", now.minus(2, ChronoUnit.HOURS));
        JsonObject bad = new JsonObject();
        bad.addProperty(OpsCacheSchema.ENTRY_FILE, "crash-old.txt");
        bad.addProperty(OpsCacheSchema.ENTRY_MTIME, "not-a-number");
        bad.addProperty(OpsCacheSchema.ENTRY_DISPLAY_LABEL, "NBT crash");
        JsonObject meta = applyMeta(opsOf(1, newest, newest, bad), state);

        JsonObject tldr = meta.getAsJsonObject("crash_tldr");
        assertEquals("crash-old.txt", tldr.get("file").getAsString());
        assertFalse(tldr.has("at"), tldr.toString());
        assertFalse(meta.getAsJsonObject("scorecard").getAsJsonObject("crashes").has("latest_unreviewed_at"));
    }
}
