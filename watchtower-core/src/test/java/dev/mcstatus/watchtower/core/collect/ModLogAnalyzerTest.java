package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Beta.5 task 1.2: up to ten example lines per mod, and every matching line of this start on request. */
class ModLogAnalyzerTest {

    private static final String MOD = "create_things_and_misc";
    /** Today, as a NeoForge log writes the day: the live tail reads only lines with a full time, in the kept days. */
    private static final String DAY = java.time.format.DateTimeFormatter.ofPattern("ddMMMyyyy", java.util.Locale.ENGLISH)
            .format(java.time.LocalDate.now());

    private static String line(int i) {
        return String.format("[" + DAY + " 12:%02d:%02d] [Server thread/ERROR] [%s/]: Something odd happened, number %d",
                i / 60 % 60, i % 60, MOD, i);
    }

    private static Path log(Path dir, int matching) throws Exception {
        List<String> lines = new ArrayList<>();
        lines.add("[11:59:59] [main/INFO] [net.neoforged.Loader/]: Starting");
        for (int i = 0; i < matching; i++) {
            lines.add(line(i));
            lines.add("[" + DAY + " 12:00:00] [Server thread/INFO] [minecraft/]: Unrelated line " + i);
        }
        Path log = dir.resolve("latest.log");
        Files.write(log, lines, StandardCharsets.UTF_8);
        return log;
    }

    private static JsonObject row(JsonArray rows, String modId) {
        for (var e : rows) {
            if (modId.equals(e.getAsJsonObject().get("mod_id").getAsString())) {
                return e.getAsJsonObject();
            }
        }
        throw new AssertionError("no row for " + modId);
    }

    @Test
    void rowKeepsTenSamplesAndTheFullCount() {
        ModLogAnalyzer analyzer = new ModLogAnalyzer(Set.of(MOD));
        for (int i = 0; i < 14; i++) {
            analyzer.processLine(line(i));
        }
        analyzer.finish();
        JsonObject row = row(analyzer.toJsonArray(), MOD);
        assertEquals(14, row.get("total").getAsInt());
        assertEquals(10, row.getAsJsonArray("sample_lines").size());
    }

    @Test
    void linesForReturnsEveryMatchingLineWithTheCardCount(@TempDir Path dir) throws Exception {
        ModLogAnalyzer.ModLines got = ModLogAnalyzer.linesFor(log(dir, 14), MOD, 2_000, Set.of(MOD), null);
        assertEquals(14, got.total());
        assertEquals(14, got.lines().size());
        assertFalse(got.truncated());
        assertFalse(got.logMissing());
        ModLogAnalyzer.Line first = got.lines().get(0);
        assertEquals("12:00:00", first.time());
        assertEquals("ERROR", first.level());
        assertTrue(first.text().endsWith("number 0"), first.text());
    }

    @Test
    void linesForStopsAtTheCapAndSaysSo(@TempDir Path dir) throws Exception {
        ModLogAnalyzer.ModLines got = ModLogAnalyzer.linesFor(log(dir, 2_500), MOD, 2_000, Set.of(MOD), null);
        assertEquals(2_500, got.total());
        assertEquals(2_000, got.lines().size());
        assertTrue(got.truncated());
    }

    @Test
    void missingLogSaysSoWithoutThrowing(@TempDir Path dir) {
        ModLogAnalyzer.ModLines got = ModLogAnalyzer.linesFor(dir.resolve("latest.log"), MOD, 2_000);
        assertTrue(got.logMissing());
        assertEquals(0, got.total());
        assertTrue(got.lines().isEmpty());
    }

    // Beta.5 (lead, approved by the maintainer): per-mod line counts of the mods a row's lines point at.
    private static String pointing(int i, String missing) {
        return String.format("[" + DAY + " 13:00:%02d] [Worker-Main-3/ERROR] [net.minecraft.world.level.storage.loot.LootDataType/]: "
                + "Couldn't parse element ResourceKey[minecraft:root / minecraft:loot_table]:railways:blocks/track_%d - "
                + "Unknown registry key in ResourceKey[minecraft:root / minecraft:item]: %s", i % 60, i, missing);
    }

    private static List<String> points(JsonObject row) {
        List<String> out = new ArrayList<>();
        row.getAsJsonArray("points_at").forEach(e -> {
            JsonObject p = e.getAsJsonObject();
            out.add(p.get("mod_id").getAsString() + " " + p.get("lines").getAsInt() + " " + p.get("installed").getAsBoolean());
        });
        return out;
    }

    @Test
    void pointsAtCountsEveryLineByTheModOfItsMissingId() {
        ModLogAnalyzer a = new ModLogAnalyzer(Set.of("railways", "create"));
        int n = 0;
        for (String id : List.of("create:a", "create:b", "create:c", "createdeco:d", "createdeco:e",
                "biomesoplenty:f", "minecraft:x")) {
            a.processLine(pointing(n++, id), true);
        }
        a.finish();
        JsonObject railways = row(a.toJsonArray(), "railways");
        assertEquals(List.of("create 3 true", "createdeco 2 false", "biomesoplenty 1 false"), points(railways));
        assertFalse(railways.has("points_at_more"));
    }

    @Test
    void pointsAtKeepsFiftyRowsAndCountsTheRest() {
        ModLogAnalyzer a = new ModLogAnalyzer(Set.of("railways"));
        int n = 0;
        for (int mod = 0; mod < 53; mod++) {
            for (int k = 0; k < (mod < 50 ? 2 : 1); k++) {
                a.processLine(pointing(n++, String.format("mod%02d:item%d", mod, k)), true);
            }
        }
        a.finish();
        JsonObject railways = row(a.toJsonArray(), "railways");
        assertEquals(50, railways.getAsJsonArray("points_at").size());
        assertEquals(3, railways.get("points_at_more").getAsInt());
        assertEquals("mod00 2 false", points(railways).get(0));
    }

    @Test
    void mergedRowsAddTheirPointsAt() {
        JsonObject kept = new JsonObject();
        JsonObject row = new JsonObject();
        dev.mcstatus.watchtower.core.analyze.ModLogCause.putPointsAt(kept, java.util.Map.of("create", 3, "createdeco", 1),
                dev.mcstatus.watchtower.core.collect.mods.KnownModIds.of(Set.of("create")));
        dev.mcstatus.watchtower.core.analyze.ModLogCause.putPointsAt(row, java.util.Map.of("createdeco", 4),
                dev.mcstatus.watchtower.core.collect.mods.KnownModIds.of(Set.of("create")));
        dev.mcstatus.watchtower.core.analyze.ModLogCause.merge(kept, row, true);
        assertEquals(List.of("createdeco 5 false", "create 3 true"), points(kept));
    }

    // Beta.5 (lead, approved by the maintainer): the popup of one points_at row lists that row's lines in full.
    private static Path pointingLog(Path dir) throws Exception {
        List<String> lines = new ArrayList<>();
        int n = 0;
        for (String id : List.of("create:a", "create:b", "create:c", "createdeco:d", "createdeco:e",
                "biomesoplenty:f", "minecraft:x")) {
            lines.add(pointing(n++, id));
        }
        Path log = dir.resolve("points.log");
        Files.write(log, lines, StandardCharsets.UTF_8);
        return log;
    }

    @Test
    void linesForOnePointsAtRowMatchItsCount(@TempDir Path dir) throws Exception {
        Path log = pointingLog(dir);
        Set<String> installed = Set.of("railways", "create");
        ModLogAnalyzer.ModLines create = ModLogAnalyzer.linesFor(log, "railways", "create", 2000, installed, null);
        assertEquals(3, create.total());
        assertEquals(3, create.lines().size());
        assertEquals("railways:blocks/track_0", create.lines().get(0).file());
        assertEquals("create:a", create.lines().get(0).missing());
        ModLogAnalyzer.ModLines deco = ModLogAnalyzer.linesFor(log, "railways", "createdeco", 2000, installed, null);
        assertEquals(2, deco.total());
        assertEquals("createdeco:d", deco.lines().get(0).missing());
        ModLogAnalyzer.ModLines capped = ModLogAnalyzer.linesFor(log, "railways", "create", 1, installed, null);
        assertEquals(3, capped.total());
        assertEquals(1, capped.lines().size());
        assertTrue(capped.truncated());
        // No filter: every line of the mod, as before.
        assertEquals(7, ModLogAnalyzer.linesFor(log, "railways", null, 2000, installed, null).total());
    }

    // Code review, beta.5: the popup reads latest.log the way the live tail does.
    @Test
    void linesForSkipsLinesWithNoTimeAsTheTailDoes(@TempDir Path dir) throws Exception {
        Path log = dir.resolve("latest.log");
        Files.write(log, List.of(
                "[12:00:01] [Server thread/ERROR] [" + MOD + "/]: A line with a clock time only",
                line(0), line(1)), StandardCharsets.UTF_8);
        ModLogAnalyzer.ModLines found = ModLogAnalyzer.linesFor(log, MOD, 2000);
        assertEquals(2, found.total());
        assertEquals(2, found.lines().size());
    }

    @Test
    void mergingRowsWithNoCountedPointsAtDoesNotThrow() {
        JsonObject kept = new JsonObject();
        kept.add("points_at", new JsonArray());
        JsonObject row = new JsonObject();
        JsonArray zeros = new JsonArray();
        JsonObject zero = new JsonObject();
        zero.addProperty("mod_id", "create");
        zero.addProperty("installed", true);
        zero.addProperty("lines", 0);
        zeros.add(zero);
        row.add("points_at", zeros);
        dev.mcstatus.watchtower.core.analyze.ModLogCause.merge(kept, row, true);
        assertFalse(kept.has("points_at"));
        assertFalse(kept.has("points_at_more"));
    }
}
