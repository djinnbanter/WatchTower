package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B18: which boot stage a failed boot reached, joined to the crash group when the times are close. */
class BootStageTest {

    private static final List<String> FAILED_BOOT = List.of(
            "[30Oct2026 07:40:01.000] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting: java version 21",
            "[30Oct2026 07:40:20.000] [main/INFO] [net.neoforged.fml/]: Freezing registries",
            "[30Oct2026 07:40:31.000] [main/ERROR] [net.neoforged.fml.ModLoader/]: Failed to load config create-server.toml at line 41",
            "[30Oct2026 07:40:32.000] [main/FATAL] [net.neoforged.fml/]: Mod loading has failed");

    private static BootStage.Window window() {
        return BootStage.fromLines(FAILED_BOOT).orElseThrow();
    }

    @Test
    void aBootThatStoppedAfterTheRegistryFreezeReachedTwoPhases() {
        BootStage.Window w = window();
        assertEquals(List.of("construct", "registry_freeze"), w.reached());
        assertEquals("registry_freeze", w.stoppedAt());
        assertTrue(w.detail().contains("create-server.toml"), w.detail());
    }

    @Test
    void aBootWithNoPhaseLineStillGivesAnEmptyReachedList() {
        BootStage.Window w = BootStage.fromLines(List.of(
                "[30Oct2026 07:40:01.000] [main/ERROR] [x/]: something broke before anything started")).orElseThrow();
        assertTrue(w.reached().isEmpty());
        assertNull(w.stoppedAt());
    }

    @Test
    void noLinesGiveNoWindow() {
        assertTrue(BootStage.fromLines(List.of()).isEmpty());
        assertTrue(BootStage.fromLines(null).isEmpty());
    }

    @Test
    void theDetailLineIsShortAndSingleLine() {
        String longLine = "[30Oct2026 07:40:31.000] [main/ERROR] [x/]: " + "boom ".repeat(200);
        BootStage.Window w = BootStage.fromLines(List.of(FAILED_BOOT.get(0), longLine)).orElseThrow();
        assertTrue(w.detail().length() <= 200);
        assertFalse(w.detail().contains("\n"));
    }

    private static JsonObject sectionWith(BootStage.Window w) {
        JsonObject s = new JsonObject();
        s.addProperty("v", 1);
        JsonArray arr = new JsonArray();
        arr.add(w.toJson());
        s.add("windows", arr);
        return s;
    }

    @Test
    void aCrashInsideTheWindowGetsTheStage() {
        BootStage.Window w = window();
        Instant mid = Instant.parse(w.startedAt()).plusSeconds(20);
        JsonObject stage = BootStage.forCrash(sectionWith(w), mid);
        assertEquals("registry_freeze", stage.get("stopped_at").getAsString());
        assertEquals(2, stage.getAsJsonArray("reached").size());
    }

    @Test
    void aCrashWithinTenMinutesAfterTheWindowStillJoins() {
        BootStage.Window w = window();
        assertTrue(BootStage.forCrash(sectionWith(w), Instant.parse(w.endedAt()).plusSeconds(9 * 60)) != null);
        assertNull(BootStage.forCrash(sectionWith(w), Instant.parse(w.endedAt()).plusSeconds(11 * 60)));
        assertNull(BootStage.forCrash(sectionWith(w), Instant.parse(w.startedAt()).minusSeconds(11 * 60)));
    }

    @Test
    void noStartupLogMeansNoStage() {
        assertNull(BootStage.forCrash(null, Instant.now()));
        assertNull(BootStage.forCrash(new JsonObject(), Instant.now()));
    }

    @Test
    void theClosestWindowWins() {
        BootStage.Window a = window();
        JsonObject s = sectionWith(a);
        JsonObject far = a.toJson();
        far.addProperty("started_at", Instant.parse(a.startedAt()).minusSeconds(300).toString());
        far.addProperty("ended_at", Instant.parse(a.endedAt()).minusSeconds(300).toString());
        far.add("reached", new JsonArray());
        s.getAsJsonArray("windows").add(far);
        JsonObject stage = BootStage.forCrash(s, Instant.parse(a.endedAt()));
        assertEquals(2, stage.getAsJsonArray("reached").size());
    }

    private static JsonObject group(String kind, String lastAt) {
        JsonObject g = new JsonObject();
        g.addProperty("failure_kind", kind);
        g.addProperty("last_at", lastAt);
        g.add("members", new JsonArray());
        return g;
    }

    @Test
    void onlyBootFailureGroupsGetAStage() {
        BootStage.Window w = window();
        String at = w.endedAt();
        JsonObject grouped = new JsonObject();
        JsonArray groups = new JsonArray();
        groups.add(group("mod_load_config", at));
        groups.add(group("mod_runtime", at));
        groups.add(group("host_resource", at));
        grouped.add("groups", groups);
        BootStage.applyToGroups(grouped, sectionWith(w));
        assertTrue(groups.get(0).getAsJsonObject().has("boot_stage"));
        assertFalse(groups.get(1).getAsJsonObject().has("boot_stage"));
        assertFalse(groups.get(2).getAsJsonObject().has("boot_stage"));
        assertEquals("registry_freeze", groups.get(0).getAsJsonObject().getAsJsonObject("boot_stage")
                .get("stopped_at").getAsString());
    }

    @Test
    void aGroupWithNoTimeIsLeftAlone() {
        JsonObject grouped = new JsonObject();
        JsonArray groups = new JsonArray();
        JsonObject g = new JsonObject();
        g.addProperty("failure_kind", "mod_load_failed");
        groups.add(g);
        grouped.add("groups", groups);
        BootStage.applyToGroups(grouped, sectionWith(window()));
        assertFalse(g.has("boot_stage"));
    }

    @Test
    void recordingKeepsFiveWindowsAndReplacesTheSameBoot(@TempDir Path dir) throws Exception {
        Path state = dir.resolve("state.json");
        BootStage.Window w = window();
        BootStage.record(state, w);
        BootStage.record(state, w);
        assertEquals(1, BootStage.read(state).getAsJsonArray("windows").size());
        for (int i = 1; i <= 7; i++) {
            BootStage.record(state, new BootStage.Window(Instant.parse(w.startedAt()).plusSeconds(i * 3600L).toString(),
                    Instant.parse(w.endedAt()).plusSeconds(i * 3600L).toString(), List.of("construct"), "construct", null));
        }
        JsonArray windows = BootStage.read(state).getAsJsonArray("windows");
        assertEquals(5, windows.size());
        assertEquals(Instant.parse(w.startedAt()).plusSeconds(7 * 3600L).toString(),
                windows.get(4).getAsJsonObject().get("started_at").getAsString());
        assertEquals("yes", StateManager.loadStateObject(state).has("boot_stages") ? "yes" : "no");
    }

    @Test
    void aMissingStateFileReadsAsNothing(@TempDir Path dir) {
        assertTrue(Optional.ofNullable(BootStage.read(dir.resolve("none.json"))).isEmpty());
    }
}
