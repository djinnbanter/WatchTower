package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;

import static org.junit.jupiter.api.Assertions.*;

class WorldPressureAnalyzerTest {

    @Test
    void itemStormRaisesOnlyAfterSustainedScans() throws Exception {
        JsonObject fixture = load("item-storm.json");
        JsonObject census = fixture.getAsJsonObject("census");
        JsonObject baseline = richBaseline();
        JsonObject streaks = new JsonObject();

        WorldPressureAnalyzer.ClassifyResult r1 = WorldPressureAnalyzer.classify(
                census, baseline, streaks, false, false);
        assertEquals(0, r1.classifiers().size(), "scan 1 should not emit yet");
        streaks = r1.streaks();

        WorldPressureAnalyzer.ClassifyResult r2 = WorldPressureAnalyzer.classify(
                census, baseline, streaks, false, false);
        assertEquals(0, r2.classifiers().size(), "scan 2 should not emit yet");
        streaks = r2.streaks();

        WorldPressureAnalyzer.ClassifyResult r3 = WorldPressureAnalyzer.classify(
                census, baseline, streaks, false, false);
        assertTrue(r3.classifiers().size() >= 1);
        assertTrue(hasKind(r3.classifiers(), "item_storm"));
        assertFalse(detailMentionsModId(r3.classifiers()));
    }

    /** R15b T17: the world rules own severity, so no classifier carries the field (spec 5.11). */
    @Test
    void classifierHasNoSeverity() throws Exception {
        JsonObject census = load("item-storm.json").getAsJsonObject("census");
        JsonObject baseline = richBaseline();
        JsonObject streaks = new JsonObject();
        WorldPressureAnalyzer.ClassifyResult r = null;
        for (int i = 0; i < 3; i++) {
            r = WorldPressureAnalyzer.classify(census, baseline, streaks, false, false);
            streaks = r.streaks();
        }
        assertTrue(r.classifiers().size() >= 1, "the fixture must raise a classifier");
        for (JsonElement el : r.classifiers()) {
            assertFalse(el.getAsJsonObject().has("severity"), "classifier still has severity: " + el);
        }
    }

    /** A limits book that lacks every world limit, so each read answers NaN. */
    static LimitResolver noWorldLimits() {
        return LimitResolver.bookOnly(new Rulebook("b", "1", List.of(), Map.of(), Map.of(), Map.of(),
                java.util.Set.of(), null, null, Map.of(), Map.of(), Map.of(), Map.of()));
    }

    /** R11 final M5: a missing world limit falls back to its shipped number; it does not switch the check off. */
    @Test
    void missingWorldLimitsFallBackToTheShippedNumbers() throws Exception {
        JsonObject fixture = load("item-storm.json");
        JsonObject census = fixture.getAsJsonObject("census");
        JsonObject baseline = richBaseline();
        LimitResolver none = noWorldLimits();
        JsonObject streaks = new JsonObject();
        WorldPressureAnalyzer.ClassifyResult r = null;
        for (int i = 0; i < 3; i++) {
            r = WorldPressureAnalyzer.classify(census, baseline, streaks, false, false, none);
            streaks = r.streaks();
        }
        assertTrue(hasKind(r.classifiers(), "item_storm"));
    }

    @Test
    void busyBaselineUsesBusyHourRows() {
        // Hours 18-20: high players + high entities; hours 3-5: low players + low entities
        List<JsonObject> rows = new ArrayList<>();
        for (int day = 0; day < 2; day++) {
            for (int hour = 0; hour < 24; hour++) {
                for (int m = 0; m < 30; m++) {
                    JsonObject row = new JsonObject();
                    row.addProperty("ts", String.format("2026-07-%02dT%02d:%02d:00Z", 27 + day, hour, m));
                    boolean busy = hour >= 18 && hour <= 20;
                    row.addProperty("players_max", busy ? 12 : 1);
                    row.addProperty("mspt_avg", busy ? 40.0 : 20.0);
                    row.addProperty("entities_max", busy ? 5000 : 800);
                    row.addProperty("chunks_max", busy ? 900 : 200);
                    rows.add(row);
                }
            }
        }
        JsonObject busy = WorldPressureAnalyzer.busyBaseline(rows);
        assertTrue(busy.get("sample_minutes").getAsInt() > 0);
        assertEquals(5000.0, busy.get("entities_p95").getAsDouble(), 0.1);
        assertTrue(busy.has("hours_utc"));
        assertTrue(busy.getAsJsonArray("hours_utc").size() > 0);

        JsonObject quiet = WorldPressureAnalyzer.quietBaseline(rows);
        assertTrue(quiet.get("entities_p95").getAsDouble() < busy.get("entities_p95").getAsDouble());
    }

    @Test
    void windowPeakTracksMaxEntitiesAndChunks() {
        List<JsonObject> rows = new ArrayList<>();
        JsonObject low = new JsonObject();
        low.addProperty("ts", "2026-07-28T10:00:00Z");
        low.addProperty("entities_max", 100);
        low.addProperty("chunks_max", 50);
        rows.add(low);
        JsonObject peakE = new JsonObject();
        peakE.addProperty("ts", "2026-07-28T18:30:00Z");
        peakE.addProperty("entities_max", 7777);
        peakE.addProperty("chunks_max", 100);
        rows.add(peakE);
        JsonObject peakC = new JsonObject();
        peakC.addProperty("ts", "2026-07-28T19:00:00Z");
        peakC.addProperty("entities_max", 200);
        peakC.addProperty("chunks_max", 888);
        rows.add(peakC);

        JsonObject peak = WorldPressureAnalyzer.windowPeak(rows);
        assertEquals(7777.0, peak.get("entities_max").getAsDouble(), 0.1);
        assertEquals("2026-07-28T18:30:00Z", peak.get("entities_at").getAsString());
        assertEquals(888.0, peak.get("chunks_max").getAsDouble(), 0.1);
        assertEquals("2026-07-28T19:00:00Z", peak.get("chunks_at").getAsString());
    }

    @Test
    void compareBaselinesIncludesQuietBusyPeakAndLabelsWindow() {
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", String.format("2026-07-28T%02d:00:00Z", i % 24));
            row.addProperty("players_max", i % 24 >= 18 ? 10 : 1);
            row.addProperty("mspt_avg", 25.0);
            row.addProperty("entities_max", 1000 + i);
            row.addProperty("chunks_max", 300);
            rows.add(row);
        }
        JsonObject cmp = WorldPressureAnalyzer.compareBaselines(rows, "30d");
        assertEquals("30d", cmp.get("window").getAsString());
        assertTrue(cmp.has("quiet"));
        assertTrue(cmp.has("busy"));
        assertTrue(cmp.has("peak"));
        assertTrue(cmp.get("method").getAsString().contains("quiet=p95"));
        assertEquals(1000 + 119, cmp.getAsJsonObject("peak").get("entities_max").getAsDouble(), 0.1);
    }

    @Test
    void quietNormalRaisesNothing() throws Exception {
        JsonObject fixture = load("quiet-normal.json");
        JsonObject census = fixture.getAsJsonObject("census");
        JsonObject baseline = richBaseline();
        JsonObject streaks = new JsonObject();
        for (int i = 0; i < 5; i++) {
            WorldPressureAnalyzer.ClassifyResult r = WorldPressureAnalyzer.classify(
                    census, baseline, streaks, false, false);
            streaks = r.streaks();
            assertEquals(0, r.classifiers().size(), "quiet normal must not classify");
        }
    }

    @Test
    void unattendedChunksDoNotRaiseClassifier() throws Exception {
        JsonObject fixture = load("unattended-chunks.json");
        JsonObject census = fixture.getAsJsonObject("census");
        JsonObject baseline = richBaseline();
        JsonObject streaks = new JsonObject();
        WorldPressureAnalyzer.ClassifyResult last = null;
        for (int i = 0; i < 5; i++) {
            last = WorldPressureAnalyzer.classify(census, baseline, streaks, false, false);
            streaks = last.streaks();
        }
        assertNotNull(last);
        assertFalse(hasKind(last.classifiers(), "unattended_chunk_pressure"));
        assertEquals(0, last.classifiers().size());
    }

    @Test
    void learningSuppressesMobSpike() throws Exception {
        JsonObject fixture = load("mob-spike.json");
        JsonObject census = fixture.getAsJsonObject("census");
        JsonObject thin = new JsonObject();
        thin.addProperty("entities_p50", 500);
        thin.addProperty("entities_p95", 800);
        thin.addProperty("chunks_p95", 200);
        thin.addProperty("sample_minutes", 40); // < LEARNING_MIN_MINUTES
        JsonObject streaks = new JsonObject();
        WorldPressureAnalyzer.ClassifyResult last = null;
        for (int i = 0; i < 5; i++) {
            last = WorldPressureAnalyzer.classify(census, thin, streaks, true, false);
            streaks = last.streaks();
        }
        assertNotNull(last);
        assertFalse(hasKind(last.classifiers(), "mob_spike"));
    }

    @Test
    void correlationFalseWhenEntitiesRiseWithoutMspt() {
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < 240; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", "2026-07-28T" + String.format("%02d", i % 24) + ":00:00Z");
            row.addProperty("entities_max", i < 60 ? 200 : (i >= 180 ? 5000 : 1000));
            row.addProperty("mspt_p95", 25.0); // flat MSPT
            rows.add(row);
        }
        JsonObject corr = WorldPressureAnalyzer.correlation(rows, 40.0);
        assertFalse(corr.get("correlated").getAsBoolean());
    }

    @Test
    void analyzeSetsLearningWhenThinRollups() throws Exception {
        JsonObject fixture = load("item-storm.json");
        JsonObject out = WorldPressureAnalyzer.analyze(
                fixture.getAsJsonObject("census"), List.of(), null, 40.0);
        assertTrue(out.get("learning").getAsBoolean());
        assertTrue(out.has("dimensions"));
        assertTrue(out.has("classifiers"));
    }

    @Test
    void dimensionLabels() {
        assertEquals("Overworld", WorldPressureAnalyzer.dimensionLabel("minecraft:overworld"));
        assertEquals("Nether", WorldPressureAnalyzer.dimensionLabel("minecraft:the_nether"));
        assertEquals("The End", WorldPressureAnalyzer.dimensionLabel("minecraft:the_end"));
        assertEquals("Mining", WorldPressureAnalyzer.dimensionLabel("create:mining"));
    }

    private static JsonObject richBaseline() {
        JsonObject b = new JsonObject();
        b.addProperty("entities_p50", 1200);
        b.addProperty("entities_p95", 1900);
        b.addProperty("chunks_p95", 320);
        b.addProperty("sample_minutes", 640);
        return b;
    }

    private static boolean hasKind(JsonArray classifiers, String kind) {
        for (JsonElement el : classifiers) {
            if (el.isJsonObject() && kind.equals(el.getAsJsonObject().get("kind").getAsString())) {
                return true;
            }
        }
        return false;
    }

    private static boolean detailMentionsModId(JsonArray classifiers) {
        for (JsonElement el : classifiers) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject c = el.getAsJsonObject();
            String detail = c.has("detail") ? c.get("detail").getAsString() : "";
            String headline = c.has("headline") ? c.get("headline").getAsString() : "";
            // Copy must not blame a random mod id (e.g. "create:" as a culprit)
            if (detail.matches("(?i).*\\bmod\\s+id\\b.*") || headline.matches("(?i).*blame.*mod.*")) {
                return true;
            }
        }
        return false;
    }

    private static JsonObject load(String name) throws Exception {
        Path cwd = Path.of("").toAbsolutePath();
        Path[] candidates = {
                cwd.resolve("samples/fixtures/world-pressure").resolve(name),
                cwd.resolve("../samples/fixtures/world-pressure").resolve(name),
                cwd.resolve("../../samples/fixtures/world-pressure").resolve(name),
        };
        for (Path c : candidates) {
            if (Files.isRegularFile(c)) {
                return JsonParser.parseString(Files.readString(c)).getAsJsonObject();
            }
        }
        throw new IllegalStateException("Fixture not found: " + name + " (cwd=" + cwd + ")");
    }

    private static JsonObject pile(String dim, String kind, String type, int cx, int cz, int x, int y, int z, int count) {
        JsonObject p = new JsonObject();
        p.addProperty("dimension", dim);
        p.addProperty("kind", kind);
        p.addProperty("type", type);
        p.addProperty("chunk_x", cx);
        p.addProperty("chunk_z", cz);
        p.addProperty("x", x);
        p.addProperty("y", y);
        p.addProperty("z", z);
        p.addProperty("count", count);
        return p;
    }

    private static String detailOf(JsonArray classifiers, String kind) {
        for (JsonElement el : classifiers) {
            JsonObject c = el.getAsJsonObject();
            if (kind.equals(c.get("kind").getAsString())) {
                return c.get("detail").getAsString();
            }
        }
        throw new AssertionError("no " + kind + " classifier in " + classifiers);
    }

    private static JsonObject stormCensusWithPiles() throws Exception {
        JsonObject census = load("item-storm.json").getAsJsonObject("census").deepCopy();
        JsonArray piles = new JsonArray();
        piles.add(pile("minecraft:overworld", "items", "minecraft:wheat", 4, 9, 70, 64, 150, 120));
        piles.add(pile("minecraft:overworld", "items", "minecraft:cobblestone", -22, 73, -340, 70, 1180, 812));
        piles.add(pile("minecraft:the_nether", "items", null, 1, 1, 20, 60, 20, 5000));
        census.add("piles", piles);
        census.addProperty("piles_at", "2026-07-29T00:11:58Z");
        census.addProperty("piles_truncated", false);
        return census;
    }

    @Test
    void itemStormAlertNamesTheBiggestPileOfThatDimension() throws Exception {
        JsonObject census = stormCensusWithPiles();
        JsonObject baseline = richBaseline();
        JsonObject streaks = new JsonObject();
        WorldPressureAnalyzer.ClassifyResult r = null;
        for (int i = 0; i < 3; i++) {
            r = WorldPressureAnalyzer.classify(census, baseline, streaks, false, false);
            streaks = r.streaks();
        }
        String detail = detailOf(r.classifiers(), "item_storm");
        assertTrue(detail.contains("812"), detail);
        assertTrue(detail.contains("chunk -22,73"), detail);
        assertTrue(detail.contains("near -340 70 1180"), detail);
        assertFalse(detail.contains("5,000"), "a pile from another dimension must not be named: " + detail);
    }

    @Test
    void itemStormAlertWithoutPilesReadsAsBefore() throws Exception {
        JsonObject census = load("item-storm.json").getAsJsonObject("census");
        JsonObject baseline = richBaseline();
        JsonObject streaks = new JsonObject();
        WorldPressureAnalyzer.ClassifyResult r = null;
        for (int i = 0; i < 3; i++) {
            r = WorldPressureAnalyzer.classify(census, baseline, streaks, false, false);
            streaks = r.streaks();
        }
        String detail = detailOf(r.classifiers(), "item_storm");
        assertFalse(detail.contains("chunk"), detail);
    }

    @Test
    void analyzeCarriesThePileTableAndItsFlags() throws Exception {
        JsonObject census = stormCensusWithPiles();
        census.addProperty("piles_truncated", true);
        JsonObject out = WorldPressureAnalyzer.analyze(census, List.of(), null, 40.0);
        assertEquals(3, out.getAsJsonArray("piles").size());
        assertEquals("2026-07-29T00:11:58Z", out.get("piles_at").getAsString());
        assertTrue(out.get("piles_truncated").getAsBoolean());
        assertEquals(812, out.getAsJsonArray("piles").get(1).getAsJsonObject().get("count").getAsInt());
    }

    @Test
    void analyzeLeavesPileFieldsOutWhenTheCensusSkippedThem() throws Exception {
        JsonObject out = WorldPressureAnalyzer.analyze(
                load("item-storm.json").getAsJsonObject("census"), List.of(), null, 40.0);
        assertFalse(out.has("piles"));
        assertFalse(out.has("piles_at"));
        assertFalse(out.has("piles_truncated"));
    }

    private static JsonObject censusWithItems(long items) {
        JsonObject census = new JsonObject();
        census.addProperty("census_at", "2026-07-29T00:11:58Z");
        JsonArray dims = new JsonArray();
        JsonObject d = new JsonObject();
        d.addProperty("id", "minecraft:overworld");
        d.addProperty("entities", 4000);
        d.addProperty("items", items);
        d.addProperty("living", 900);
        d.addProperty("loaded_chunks", 800);
        d.addProperty("forced_chunks", 0);
        d.addProperty("players", 3);
        dims.add(d);
        census.add("dimensions", dims);
        return census;
    }

    private static JsonElement itemsBaseline(JsonObject block) {
        return block.getAsJsonArray("dimensions").get(0).getAsJsonObject().get("items_baseline");
    }

    @Test
    void itemsBaselineIsNullBeforeAnyCalmScanAndStartsAtTheFirstCalmCount() {
        JsonObject storm = WorldPressureAnalyzer.analyze(censusWithItems(2200), List.of(), null, 40.0);
        assertTrue(itemsBaseline(storm).isJsonNull(), "no calm scan yet, so no baseline");
        JsonObject calm = WorldPressureAnalyzer.analyze(censusWithItems(300), List.of(), null, 40.0);
        assertEquals(300.0, itemsBaseline(calm).getAsDouble(), 0.01);
    }

    @Test
    void itemsBaselineMovesSlowlyOnCalmScansAndHoldsDuringAStorm() {
        JsonObject first = WorldPressureAnalyzer.analyze(censusWithItems(300), List.of(), null, 40.0);
        JsonObject prev = new JsonObject();
        prev.add("world_pressure", first);
        JsonObject second = WorldPressureAnalyzer.analyze(censusWithItems(400), List.of(), prev, 40.0);
        double moved = itemsBaseline(second).getAsDouble();
        assertTrue(moved > 300.0 && moved < 320.0, "one calm scan moves the baseline a little: " + moved);
        prev = new JsonObject();
        prev.add("world_pressure", second);
        JsonObject storm = WorldPressureAnalyzer.analyze(censusWithItems(2500), List.of(), prev, 40.0);
        assertEquals(moved, itemsBaseline(storm).getAsDouble(), 0.01, "a storm must not drag the baseline up");
    }

    @Test
    void headlinesComeFromTextKeys() {
        CrashClassifierHintsTest.installMarkers();
        try {
            assertEquals("S:text.issue.world.item_storm_headline", WorldPressureAnalyzer.itemHeadline("x"));
            assertEquals("S:text.issue.world.mob_spike_headline", WorldPressureAnalyzer.mobHeadline("x"));
            assertEquals("S:text.issue.world.mob_spike_detail", WorldPressureAnalyzer.mobDetail(10, 100, "x", 50));
            assertEquals("S:text.issue.world.item_storm_detail", WorldPressureAnalyzer.itemStormDetail(10, 100, "x", 50, false));
            assertEquals("S:text.issue.world.item_storm_detail_learning", WorldPressureAnalyzer.itemStormDetail(10, 100, "x", 50, true));
            assertEquals(List.of("S:text.issue.world.item_storm_step_1", "S:text.issue.world.item_storm_step_2",
                    "S:text.issue.world.item_storm_step_3"), WorldPressureAnalyzer.itemSteps("x"));
            assertEquals(List.of("S:text.issue.world.mob_spike_step_1", "S:text.issue.world.mob_spike_step_2",
                    "S:text.issue.world.mob_spike_step_3"), WorldPressureAnalyzer.mobSteps("x"));
        } finally {
            dev.mcstatus.watchtower.core.rulebook.RulebookText.install(
                    dev.mcstatus.watchtower.core.rulebook.RulebookService.builtin().current());
        }
    }
}
