package dev.mcstatus.watchtower.core.collect.log;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B12: each startup warning says which boot phase it came in, and each phase counts its warnings. */
class StartupProfileScannerPhaseWarningsTest {

    private static final String RECIPE = "Parsing error loading recipe create:crushing/gravel";
    private static final String MISSING = "Item minecraft:foo is not found from registry";
    private static final String POST = "Trying to mark a block for PostProcessing @ BlockPos{x=1, y=2, z=3}";

    private static String line(String time, String text) {
        return "[30Oct2026 " + time + "] [Server thread/WARN] [net.minecraft.world/]: " + text;
    }

    private static List<String> boot() {
        return List.of(
                "[30Oct2026 07:44:01.000] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting: java version 21",
                line("07:44:09.000", MISSING),
                "[30Oct2026 07:44:20.000] [main/INFO] [net.neoforged.fml/]: Freezing registries",
                line("07:44:25.000", MISSING),
                line("07:44:26.000", MISSING),
                "[30Oct2026 07:44:30.000] [main/INFO] [net.neoforged.fml/]: Common setup",
                line("07:45:10.000", POST),
                "[30Oct2026 07:47:12.000] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]: Done (190.1s)! For help, type \"help\"");
    }

    private static JsonObject phase(JsonObject profile, String id) {
        JsonArray phases = profile.getAsJsonArray("phases");
        for (int i = 0; i < phases.size(); i++) {
            if (id.equals(phases.get(i).getAsJsonObject().get("id").getAsString())) {
                return phases.get(i).getAsJsonObject();
            }
        }
        throw new AssertionError("no phase " + id + " in " + phases);
    }

    @Test
    void eachWarningSampleCarriesItsPhaseTimeAndLine() {
        JsonObject profile = StartupProfileScanner.scan(boot());
        JsonArray warnings = profile.getAsJsonArray("warnings");
        assertEquals(4, warnings.size());
        JsonObject first = warnings.get(0).getAsJsonObject();
        assertEquals("construct", first.get("phase_id").getAsString());
        assertEquals(2, first.get("line_no").getAsInt(), "1-based line in the scanned boot lines");
        assertTrue(first.get("at").getAsString().contains("2026-10-30"), first.toString());
        JsonObject third = warnings.get(2).getAsJsonObject();
        assertEquals("registry_freeze", third.get("phase_id").getAsString());
        assertEquals(5, third.get("line_no").getAsInt());
        JsonObject post = warnings.get(3).getAsJsonObject();
        assertEquals("common_setup", post.get("phase_id").getAsString());
        assertEquals(7, post.get("line_no").getAsInt());
    }

    @Test
    void aPhaseCountsItsOwnWarnings() {
        JsonObject profile = StartupProfileScanner.scan(boot());
        assertEquals(1, phase(profile, "construct").get("warnings").getAsInt());
        assertEquals(2, phase(profile, "registry_freeze").get("warnings").getAsInt());
        assertEquals(1, phase(profile, "common_setup").get("warnings").getAsInt());
    }

    @Test
    void aLineThatOpensAPhaseCountsInThatPhase() {
        // The recipe line is itself the datapack_load marker, so its warning belongs to datapack_load.
        List<String> lines = List.of(
                "[30Oct2026 07:44:01.000] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting: java version 21",
                line("07:44:40.000", RECIPE),
                "[30Oct2026 07:47:12.000] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]: Done (190.1s)! For help, type \"help\"");
        JsonObject profile = StartupProfileScanner.scan(lines);
        assertEquals("datapack_load", profile.getAsJsonArray("warnings").get(0).getAsJsonObject()
                .get("phase_id").getAsString());
        assertEquals(1, phase(profile, "datapack_load").get("warnings").getAsInt());
        assertEquals(0, phase(profile, "construct").get("warnings").getAsInt());
    }

    @Test
    void warningsBeforeAnyPhaseHaveNoPhaseId() {
        List<String> lines = List.of(
                line("07:44:00.000", MISSING),
                "[30Oct2026 07:44:01.000] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting: java version 21",
                "[30Oct2026 07:47:12.000] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]: Done (190.1s)! For help, type \"help\"");
        JsonObject first = StartupProfileScanner.scan(lines).getAsJsonArray("warnings").get(0).getAsJsonObject();
        assertFalse(first.has("phase_id"));
        assertEquals(1, first.get("line_no").getAsInt());
    }

    @Test
    void phaseCountsKeepCountingPastTheSampleCap() {
        java.util.ArrayList<String> lines = new java.util.ArrayList<>();
        lines.add("[30Oct2026 07:44:01.000] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting: java version 21");
        for (int i = 0; i < 40; i++) {
            lines.add(line("07:44:10.000", MISSING));
        }
        lines.add("[30Oct2026 07:47:12.000] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]: Done (190.1s)! For help, type \"help\"");
        JsonObject profile = StartupProfileScanner.scan(lines);
        assertEquals(24, profile.getAsJsonArray("warnings").size());
        assertEquals(40, phase(profile, "construct").get("warnings").getAsInt());
    }

    @Test
    void legacyCountRowsKeepWorkingWhenNoSampleWasCaptured() {
        JsonObject profile = StartupProfileScanner.scan(List.of(
                "[30Oct2026 07:47:12.000] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]: Done (190.1s)! For help, type \"help\""));
        assertEquals(0, profile.getAsJsonArray("warnings").size());
    }
}
