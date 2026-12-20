package dev.mcstatus.watchtower.core.collect.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.ModResolver;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Part 2 (#1): the mod id a log-only crash already carries. Names are made up (examplemod and friends).
 * The DR twin is web/dr-viewer/analyze/crashScanner.modBlame.test.mjs.
 */
class LogOnlyCrashModIdTest {

    private static final String FATAL = "[30Nov2026 10:00:02.000] [main/ERROR] [net.neoforged.fml.loading.ModLoader/]: Mod loading has failed";
    private static final String STOP = "[30Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server";

    private static String bullet(String name, String id) {
        return "\t- " + name + " (" + id + ") has failed to load correctly";
    }

    private static String frame(String id, String cls) {
        return "\tat TRANSFORMER/" + id + "@1.0/" + cls + ".run(A.java:1)";
    }

    private static String mod(List<String> body, Set<String> have) {
        List<String> lines = new ArrayList<>();
        lines.add(FATAL);
        lines.addAll(body);
        lines.add(STOP);
        JsonObject rec = LogFatalCrash.builtin().fromBootWindow(lines, false, false, have).orElseThrow();
        return rec.has("primary_mod_id") ? rec.get("primary_mod_id").getAsString() : null;
    }

    private static String mod(List<String> body) {
        return mod(body, Set.of());
    }

    @Test
    void oneBulletNamesTheMod() {
        assertEquals("examplemod", mod(List.of(bullet("Example Mod", "examplemod"))));
    }

    @Test
    void twoBulletsWithDifferentModsNameNone() {
        assertNull(mod(List.of(bullet("Example Mod", "examplemod"), bullet("Other Mod", "othermod"))));
    }

    @Test
    void twoBulletsForTheSameModNameIt() {
        assertEquals("examplemod", mod(List.of(bullet("Example Mod", "examplemod"), bullet("Example Mod", "examplemod"))));
    }

    @Test
    void aWeakBulletCountsOnlyWhenNoOtherBulletExists() {
        String weakLine = "\t\tjava.lang.IllegalStateException at ModConfigEvent$Unloading";
        // A strong bullet and a weak one: the strong one names.
        assertEquals("examplemod", mod(List.of(bullet("Example Mod", "examplemod"), bullet("Other Mod", "othermod"), weakLine)));
        // Only a weak bullet: it names.
        assertEquals("othermod", mod(List.of(bullet("Other Mod", "othermod"), weakLine)));
        // Two weak bullets with different mods: none.
        assertNull(mod(List.of(bullet("Example Mod", "examplemod"), weakLine, bullet("Other Mod", "othermod"),
                "\t\tModConfigEvent$Reloading")));
    }

    @Test
    void aLibraryTheLoaderNamesAsFailedIsStillNamed() {
        assertEquals("puzzleslib", mod(List.of(bullet("Puzzles Lib", "puzzleslib"))));
        assertEquals("lithium", mod(List.of(bullet("Lithium", "lithium"))));
    }

    @Test
    void theLoaderCannotBlameTheGameOrItself() {
        assertNull(mod(List.of(bullet("Minecraft", "minecraft"))));
        assertNull(mod(List.of(bullet("NeoForge", "neoforge"))));
    }

    @Test
    void failedToCreateModInstanceNamesTheMod() {
        assertEquals("examplemod", mod(List.of("Failed to create mod instance. ModID: examplemod, class com.example.mod.ExampleMod")));
        // Near miss: a different sentence with ModID in it names nothing.
        assertNull(mod(List.of("Registered ModID: examplemod")));
    }

    @Test
    void anExplicitTransformerIdNamesTheModWithNoModList() {
        assertEquals("examplemod", mod(List.of(frame("examplemod", "com.example.mod.A"))));
        assertEquals("examplemod", mod(List.of("\tat TRANSFORMER/examplemod@**.**.**/com.example.mod.A.run(A.java:1)")));
    }

    @Test
    void aGuessedWordNamesNothingWithNoModList() {
        // No TRANSFORMER prefix and no mod list: the package word is a guess, so no name.
        assertNull(mod(List.of("\tat com.example.mod.A.run(A.java:1)")));
        // A frame with no version after the id is not a mod frame.
        assertNull(mod(List.of("\tat TRANSFORMER/examplemod/com.example.mod.A.run(A.java:1)")));
    }

    @Test
    void theGameTheLoaderAndLibraryModulesNeverNameTheMod() {
        assertNull(mod(List.of(frame("minecraft", "net.minecraft.server.Main"))));
        assertNull(mod(List.of(frame("neoforge", "net.neoforged.fml.A"))));
        assertNull(mod(List.of(frame("fabric_screen_api_v1", "net.fabricmc.fabric.api.client.screen.v1.ScreenEvents"))));
        // The next real frame is still read.
        assertEquals("examplemod", mod(List.of(frame("minecraft", "net.minecraft.server.Main"), frame("examplemod", "com.example.mod.A"))));
    }

    @Test
    void eachFrameLibraryIsSkippedInFrames() {
        for (String id : List.of("sodium", "lithium", "zeta", "curios", "blueprint", "lithostitched", "libjf", "azurelib", "c2me_base")) {
            assertTrue(ModResolver.builtin().isLibrary(id), id);
            assertNull(mod(List.of(frame(id, "com.example.lib.Core"))), id);
            // The next mod frame names the mod, not the library.
            assertEquals("examplemod", mod(List.of(frame(id, "com.example.lib.Core"), frame("examplemod", "com.example.mod.A"))), id);
        }
        // Near miss: a mod that is not listed is named.
        assertEquals("othermod", mod(List.of(frame("othermod", "com.example.other.A"))));
    }

    @Test
    void aNamedModIsNeverOverridden() {
        String named = "[30Nov2026 10:00:02.100] [main/ERROR] [mixin/]: Mixin apply failed x.mixins.json:M from mod namedmod -> net.minecraft.Foo";
        List<String> lines = List.of(named, frame("examplemod", "com.example.mod.A"), bullet("Other Mod", "othermod"), STOP);
        JsonObject rec = LogFatalCrash.builtin().fromBootWindow(lines, false, false, Set.of()).orElseThrow();
        assertEquals("namedmod", rec.get("primary_mod_id").getAsString());
    }

    @Test
    void aLoadedIdCountsAsInstalledWhenTheListMissesIt() {
        String named = "[30Nov2026 10:00:02.100] [main/ERROR] [mixin/]: Mixin apply failed x.mixins.json:M from mod examplemod -> net.minecraft.Foo";
        List<String> lines = List.of(named, frame("examplemod", "com.example.mod.A"), STOP);
        // The mod list read from the log holds other mods only, but the frame proves examplemod is loaded.
        JsonObject rec = LogFatalCrash.builtin().fromBootWindow(lines, false, false, Set.of("othermod")).orElseThrow();
        assertEquals("examplemod", rec.get("primary_mod_id").getAsString());
        // Near miss: no frame, not in the list: not named.
        List<String> bare = List.of(named, STOP);
        JsonObject none = LogFatalCrash.builtin().fromBootWindow(bare, false, false, Set.of("othermod")).orElseThrow();
        assertTrue(!none.has("primary_mod_id"));
    }
}
