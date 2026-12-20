package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B13: the digest carries seven day rows, newest last, joined from the rollups, crashes, daily facts and change notes. */
class WeeklyDigestDaysTest {

    private static final Instant NOW = Instant.parse("2026-11-12T15:00:00Z");
    private static final WeeklyDigestBuilder.Settings SETTINGS = new WeeklyDigestBuilder.Settings(true, 7, 8);

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static JsonObject minute(String ts, double mspt, int players, boolean low) {
        JsonObject r = new JsonObject();
        r.addProperty("ts", ts);
        r.addProperty("mspt_avg", mspt);
        r.addProperty("tps_avg", low ? 15.0 : 20.0);
        r.addProperty("players_max", players);
        r.addProperty("low_tps_flag", low);
        return r;
    }

    private static JsonObject crash(String iso) {
        JsonObject c = new JsonObject();
        c.addProperty("mtime", Instant.parse(iso).getEpochSecond());
        return c;
    }

    private static JsonObject event(String time, String type, String detail) {
        JsonObject e = new JsonObject();
        e.addProperty("time", time);
        e.addProperty("type", type);
        e.addProperty("detail", detail);
        return e;
    }

    private static JsonObject fact(String date, double world) {
        JsonObject o = new JsonObject();
        o.addProperty("date", date);
        o.addProperty("world_gb", world);
        return o;
    }

    private static JsonObject cache(List<JsonObject> crashes, List<JsonObject> events) {
        JsonObject root = new JsonObject();
        JsonObject block = new JsonObject();
        JsonArray entries = new JsonArray();
        crashes.forEach(entries::add);
        block.add("entries", entries);
        root.add("crashes", block);
        JsonObject act = new JsonObject();
        JsonArray evs = new JsonArray();
        events.forEach(evs::add);
        act.add("events", evs);
        root.add("activity", act);
        return root;
    }

    private static JsonArray days(JsonObject entry) {
        return entry.getAsJsonArray("days");
    }

    private static JsonObject build(JsonObject cache, List<JsonObject> rows, WeeklyDigestBuilder.DayInputs in) {
        return WeeklyDigestBuilder.build(cache, new JsonObject(), rows, null, "auto", SETTINGS, NOW, limits(), in);
    }

    @Test
    void sevenRowsNewestLastAndMissingDaysHaveNoAverage() {
        List<JsonObject> rows = new ArrayList<>();
        // Only 10 Nov and 12 Nov have minutes.
        rows.add(minute("2026-11-10T08:00:00Z", 30, 4, false));
        rows.add(minute("2026-11-10T09:00:00Z", 50, 9, true));
        rows.add(minute("2026-11-12T10:00:00Z", 20, 2, false));
        JsonObject entry = build(cache(List.of(), List.of()), rows,
                new WeeklyDigestBuilder.DayInputs(ZoneId.of("UTC"), List.of(), null, List.of()));
        JsonArray d = days(entry);
        assertEquals(7, d.size());
        assertEquals("2026-11-06", d.get(0).getAsJsonObject().get("date").getAsString());
        assertEquals("2026-11-12", d.get(6).getAsJsonObject().get("date").getAsString());
        JsonObject missing = d.get(0).getAsJsonObject();
        assertTrue(missing.get("mspt_avg").isJsonNull());
        assertTrue(missing.get("world_growth_gb").isJsonNull());
        assertEquals(0, missing.get("low_tps_minutes").getAsInt());
        assertEquals(0, missing.get("crashes").getAsInt());
        assertEquals(0, missing.get("peak_players").getAsInt());
        assertEquals(0, missing.getAsJsonArray("notes").size());
        JsonObject tenth = d.get(4).getAsJsonObject();
        assertEquals(40.0, tenth.get("mspt_avg").getAsDouble(), 0.001);
        assertEquals(1, tenth.get("low_tps_minutes").getAsInt());
        assertEquals(9, tenth.get("peak_players").getAsInt());
    }

    @Test
    void crashesAreCountedOnTheirOwnDay() {
        JsonObject c = cache(List.of(crash("2026-11-08T07:44:00Z"), crash("2026-11-08T22:00:00Z"), crash("2026-11-11T01:00:00Z")),
                List.of());
        JsonArray d = days(build(c, List.of(),
                new WeeklyDigestBuilder.DayInputs(ZoneId.of("UTC"), List.of(), null, List.of())));
        assertEquals(2, d.get(2).getAsJsonObject().get("crashes").getAsInt());
        assertEquals(1, d.get(5).getAsJsonObject().get("crashes").getAsInt());
        assertEquals(0, d.get(6).getAsJsonObject().get("crashes").getAsInt());
    }

    @Test
    void theDayFollowsTheLocalZone() {
        // 03:30 UTC on 12 Nov is 22:30 on 11 Nov in New York.
        List<JsonObject> rows = List.of(minute("2026-11-12T03:30:00Z", 60, 7, true));
        JsonArray d = days(build(cache(List.of(crash("2026-11-12T03:30:00Z")), List.of()), rows,
                new WeeklyDigestBuilder.DayInputs(ZoneId.of("America/New_York"), List.of(), null, List.of())));
        JsonObject eleventh = d.get(5).getAsJsonObject();
        assertEquals("2026-11-11", eleventh.get("date").getAsString());
        assertEquals(1, eleventh.get("crashes").getAsInt());
        assertEquals(7, eleventh.get("peak_players").getAsInt());
    }

    @Test
    void worldGrowthIsTheDifferenceOfTwoReadingsAndTodayUsesTheCurrentSize() {
        List<JsonObject> facts = List.of(fact("2026-11-09", 40.0), fact("2026-11-10", 40.8), fact("2026-11-11", 41.0),
                fact("2026-11-12", 41.1));
        JsonArray d = days(build(cache(List.of(), List.of()), List.of(),
                new WeeklyDigestBuilder.DayInputs(ZoneId.of("UTC"), facts, 41.6, List.of())));
        assertEquals(0.8, d.get(3).getAsJsonObject().get("world_growth_gb").getAsDouble(), 0.001);
        assertEquals(0.2, d.get(4).getAsJsonObject().get("world_growth_gb").getAsDouble(), 0.001);
        assertEquals(0.1, d.get(5).getAsJsonObject().get("world_growth_gb").getAsDouble(), 0.001);
        assertEquals(0.5, d.get(6).getAsJsonObject().get("world_growth_gb").getAsDouble(), 0.001);
        assertTrue(d.get(2).getAsJsonObject().get("world_growth_gb").isJsonNull());
    }

    @Test
    void notesJoinModChangesAndRuntimeChangesByModNameOnly() {
        List<JsonObject> events = List.of(
                event("2026-11-10T09:00:00Z", "mod_jar_added", "ftbchunks-2101.1.6.jar"),
                event("2026-11-10T09:00:30Z", "mod_jar_removed", "oldmod-1.0.jar"),
                event("2026-11-11T09:00:00Z", "mod_jar_updated", "mods/create-6.0.jar"),
                event("2026-11-11T10:00:00Z", "config_changed", "config/create-common.toml"),
                event("2026-11-11T11:00:00Z", "player_join", "Steve"));
        JsonObject heap = new JsonObject();
        heap.addProperty("at", "2026-11-10T08:00:00Z");
        heap.addProperty("kind", "xmx");
        heap.addProperty("from", "10");
        heap.addProperty("to", "14");
        JsonObject mc = new JsonObject();
        mc.addProperty("at", "2026-11-12T06:00:00Z");
        mc.addProperty("kind", "minecraft");
        mc.addProperty("from", "1.21.1");
        mc.addProperty("to", "1.21.4");
        JsonArray d = days(build(cache(List.of(), events), List.of(),
                new WeeklyDigestBuilder.DayInputs(ZoneId.of("UTC"), List.of(), null, List.of(heap, mc))));
        JsonArray tenth = d.get(4).getAsJsonObject().getAsJsonArray("notes");
        List<String> t = new ArrayList<>();
        tenth.forEach(e -> t.add(e.getAsString()));
        assertEquals(3, t.size(), t.toString());
        assertTrue(t.contains("Heap limit raised from 10 GB to 14 GB"), t.toString());
        assertTrue(t.contains("Mod added: ftbchunks-2101.1.6"), t.toString());
        assertTrue(t.contains("Mod removed: oldmod-1.0"), t.toString());
        JsonArray eleventh = d.get(5).getAsJsonObject().getAsJsonArray("notes");
        assertEquals(1, eleventh.size());
        assertEquals("Mod updated: create-6.0", eleventh.get(0).getAsString());
        JsonArray twelfth = d.get(6).getAsJsonObject().getAsJsonArray("notes");
        assertEquals("Minecraft changed from 1.21.1 to 1.21.4", twelfth.get(0).getAsString());
        assertFalse(d.toString().contains("Steve"));
        assertFalse(d.toString().contains("create-common.toml"));
    }

    @Test
    void aBigPackUpdateIsCappedWithAMoreLine() {
        List<JsonObject> events = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            events.add(event("2026-11-11T09:00:" + String.format("%02d", i) + "Z", "mod_jar_updated", "mod" + i + "-1.0.jar"));
        }
        JsonArray notes = days(build(cache(List.of(), events), List.of(),
                new WeeklyDigestBuilder.DayInputs(ZoneId.of("UTC"), List.of(), null, List.of())))
                .get(5).getAsJsonObject().getAsJsonArray("notes");
        assertEquals(6, notes.size());
        assertEquals("and 5 more changes", notes.get(5).getAsString());
    }

    @Test
    void theOldBuildSignatureStillWorksAndAlsoCarriesDays() {
        JsonObject entry = WeeklyDigestBuilder.build(cache(List.of(), List.of()), new JsonObject(), List.of(), null, "auto",
                SETTINGS, NOW, limits());
        assertEquals(7, days(entry).size());
    }
}
