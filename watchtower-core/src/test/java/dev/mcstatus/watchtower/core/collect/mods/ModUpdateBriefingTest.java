package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The briefing the Desk showed before sprint R64 task 8b, now sent by the server. */
class ModUpdateBriefingTest {

    @AfterEach
    void restore() {
        RulebookText.install(RulebookService.builtin().current());
    }

    private static JsonArray rows(String... verdicts) {
        JsonArray a = new JsonArray();
        for (String v : verdicts) {
            JsonObject o = new JsonObject();
            if (v != null) {
                o.addProperty("impact_verdict", v);
            }
            a.add(o);
        }
        return a;
    }

    private static JsonArray many(int n, String verdict) {
        JsonArray a = new JsonArray();
        for (int i = 0; i < n; i++) {
            a.addAll(rows(verdict));
        }
        return a;
    }

    @Test
    void briefingMatchesDesk() {
        assertEquals("No updates in this pack.", ModUpdateBriefing.build(new JsonArray()).get("lead").getAsString());
        assertEquals("No updates in this pack.", ModUpdateBriefing.build(null).get("lead").getAsString());

        JsonArray big = many(81, "safe");
        big.addAll(rows("breaking", "break", "breaking"));
        assertEquals("84 newer jars. 3 would break this pack — start there.",
                ModUpdateBriefing.build(big).get("lead").getAsString());

        JsonArray one = rows("breaking");
        assertEquals("1 newer jar. 1 would break this pack — start there.",
                ModUpdateBriefing.build(one).get("lead").getAsString());

        JsonArray caution = many(10, "safe");
        caution.addAll(rows("caution", "caution"));
        assertEquals("12 newer jars. Nothing looks like a hard break; 2 still need a closer look.",
                ModUpdateBriefing.build(caution).get("lead").getAsString());

        JsonArray unknown = many(3, "safe");
        unknown.addAll(rows((String) null));
        assertEquals("4 newer jars. WatchTower could not judge pack impact for 1 of them.",
                ModUpdateBriefing.build(unknown).get("lead").getAsString());

        assertEquals("12 newer jars. WatchTower did not find pack blockers.",
                ModUpdateBriefing.build(many(12, "safe")).get("lead").getAsString());

        JsonObject b = ModUpdateBriefing.build(big);
        JsonObject sections = b.getAsJsonObject("sections");
        assertEquals("Don't touch yet", sections.get("breaking").getAsString());
        assertEquals("Look before you swap", sections.get("caution").getAsString());
        assertEquals("No pack-impact data", sections.get("unknown").getAsString());
        assertEquals("No pack blockers", sections.get("safe").getAsString());
        JsonObject badges = b.getAsJsonObject("badges");
        assertEquals("Break", badges.get("breaking").getAsString());
        assertEquals("Caution", badges.get("caution").getAsString());
        assertEquals("Safe", badges.get("safe").getAsString());
        assertEquals("Unknown", badges.get("unknown").getAsString());
        assertEquals("breaking", ModUpdateBriefing.bandOf(rows("Break").get(0).getAsJsonObject()));
        assertEquals("unknown", ModUpdateBriefing.bandOf(rows("weird").get(0).getAsJsonObject()));
    }

    @Test
    void wordsComeFromTextKeys() {
        Map<String, String> text = new HashMap<>();
        for (String id : RulebookService.builtinBook().text().keySet()) {
            if (id.startsWith("text.mods.briefing.")) {
                text.put(id, "S:" + id);
            }
        }
        RulebookText.install(new Rulebook("t", "1", List.of(), Map.of(), Map.of(), text, Set.of()));
        JsonObject b = ModUpdateBriefing.build(rows("breaking"));
        assertEquals("S:text.mods.briefing.lead_breaking", b.get("lead").getAsString());
        assertEquals("S:text.mods.briefing.section_safe", b.getAsJsonObject("sections").get("safe").getAsString());
        assertEquals("S:text.mods.briefing.badge_unknown", b.getAsJsonObject("badges").get("unknown").getAsString());
        assertTrue(ModUpdateBriefing.build(new JsonArray()).get("lead").getAsString().startsWith("S:"));
    }

    @Test
    void scanBlockCarriesBriefing(@TempDir Path dir) throws Exception {
        JsonObject optional = new JsonObject();
        optional.add("modrinth_updates", rows("caution"));
        optional.add("update_briefing", ModUpdateBriefing.build(rows("caution")));
        JsonObject out = OpsCacheWriter.applyModrinthScan(new JsonOpsStore(dir.resolve("ops.json"), null), optional);
        JsonObject block = out.getAsJsonObject("modrinth_scan");
        assertEquals("1 newer jar. Nothing looks like a hard break; 1 still needs a closer look.",
                block.getAsJsonObject("update_briefing").get("lead").getAsString());
    }

    @Test
    void backupsLiveCarriesStaleHours(@TempDir Path dir) throws Exception {
        JsonObject withHours = OpsCacheWriter.applyBackupsLive(
                new JsonOpsStore(dir.resolve("a.json"), dir.resolve("as.json")), null, null, 48.0);
        assertEquals(48.0, withHours.getAsJsonObject("backups_live").get("stale_hours").getAsDouble());
        JsonObject without = OpsCacheWriter.applyBackupsLive(
                new JsonOpsStore(dir.resolve("b.json"), dir.resolve("bs.json")), null, null);
        assertFalse(without.getAsJsonObject("backups_live").has("stale_hours"));
    }

    @Test
    void catalogOnlyOutdatedRowsCountAsUnknown() {
        JsonArray updates = rows("safe");
        updates.get(0).getAsJsonObject().addProperty("mod_id", "alpha");
        JsonArray mods = new JsonArray();
        mods.add(catalogMod("alpha", true, "2.0"));
        mods.add(catalogMod("beta", true, "1.5"));
        mods.add(catalogMod("gamma", true, ""));
        mods.add(catalogMod("delta", false, "3.0"));
        JsonObject b = ModUpdateBriefing.build(updates, mods);
        assertEquals("2 newer jars. WatchTower could not judge pack impact for 1 of them.",
                b.get("lead").getAsString());
    }

    @Test
    void footerWordsComeFromTextKeys() {
        JsonObject footer = ModUpdateBriefing.build(rows("safe")).getAsJsonObject("footer");
        assertEquals("{count} break", footer.get("breaking").getAsString());
        assertEquals("{count} caution", footer.get("caution").getAsString());
        assertEquals("{count} unknown", footer.get("unknown").getAsString());
        assertEquals("{count} safe", footer.get("safe").getAsString());
        assertEquals("Swap selected jars", footer.get("swap_none").getAsString());
        assertEquals("Swap 1 selected jar", footer.get("swap_one").getAsString());
        assertEquals("Swap {count} selected jars", footer.get("swap_many").getAsString());
    }

    private static JsonObject catalogMod(String id, boolean outdated, String version) {
        JsonObject m = new JsonObject();
        m.addProperty("id", id);
        m.addProperty("modrinth_outdated", outdated);
        m.addProperty("modrinth_compatible_version_number", version);
        return m;
    }
}
