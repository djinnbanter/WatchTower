package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ModErrorCategory;
import dev.mcstatus.watchtower.core.collect.log.StartupProfileScanner;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * LL4 #2 at boot: a missing access transformer line is not blocking and says plainly that loading goes on.
 * Also pins that the version mismatch category comes only from that line.
 */
class StartupAccessTransformerQuietTest {

    private static final String AT_LINE = "[12:00:01] [main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]:"
            + " Access transformer file META-INF/accesstransformer.cfg provided by mod examplemod does not exist!";
    private static final String LOAD_FAILED = "[12:00:02] [main/ERROR] [net.neoforged.fml.loading.ModSorter/]:"
            + " Mod loading has failed: Mod (examplemod) requires othermod 2.0 or above";
    private static final String DONE = "[12:00:30] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]:"
            + " Done (20.0s)! For help, type \"help\"";
    private static final String START = "[12:00:00] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting: java version 21";

    private static JsonObject errorFor(List<String> lines, String kind) {
        JsonObject profile = StartupProfileScanner.scan(lines);
        JsonArray errors = profile.getAsJsonArray("errors");
        for (JsonElement el : errors) {
            if (kind.equals(el.getAsJsonObject().get("kind").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        return null;
    }

    @Test
    void lineAloneIsNotBlockingEvenBeforeDone() {
        JsonObject err = errorFor(List.of(START, AT_LINE), "mod_version_mismatch");
        assertNotNull(err);
        assertFalse(err.get("blocking").getAsBoolean(), err.toString());
    }

    @Test
    void lineAloneAfterDoneIsNotBlockingAndSaysItKeepsLoading() {
        JsonObject err = errorFor(List.of(START, AT_LINE, DONE), "mod_version_mismatch");
        assertNotNull(err);
        assertFalse(err.get("blocking").getAsBoolean());
        String text = err.get("title").getAsString() + " " + err.get("detail").getAsString();
        assertTrue(text.contains("access transformer"), text);
        assertTrue(text.contains("keeps loading"), text);
        assertFalse(text.contains("another version"), text);
        assertFalse(text.contains("—"), text);
    }

    @Test
    void lineWithALoadFailureFromTheSameModStaysBlocking() {
        for (List<String> lines : List.of(List.of(START, AT_LINE, LOAD_FAILED), List.of(START, LOAD_FAILED, AT_LINE))) {
            JsonObject profile = StartupProfileScanner.scan(lines);
            JsonArray errors = profile.getAsJsonArray("errors");
            assertEquals(1, errors.size(), errors.toString());
            JsonObject err = errors.get(0).getAsJsonObject();
            assertEquals("mod_load_failed", err.get("kind").getAsString());
            assertTrue(err.get("blocking").getAsBoolean(), err.toString());
        }
    }

    @Test
    void otherModsLoadFailureStaysBlockingBesideTheLine() {
        String other = LOAD_FAILED.replace("examplemod", "badmod");
        JsonObject err = errorFor(List.of(START, AT_LINE, other), "mod_load_failed");
        assertNotNull(err);
        assertTrue(err.get("blocking").getAsBoolean());
    }

    // ---- the category is set by the access transformer line and nothing else

    @Test
    void onlyTheAccessTransformerLineReachesVersionMismatch() {
        assertEquals(ModErrorCategory.MOD_VERSION_MISMATCH, ModErrorCategory.classify(AT_LINE).category());
        List<String> others = new ArrayList<>(List.of(
                "[12:00:00] [Server thread/ERROR] [net.neoforged.fml.loading.ModSorter/]: Mod examplemod requires othermod 2.0 or above",
                "[12:00:00] [main/ERROR] [net.neoforged.fml.loading.ModSorter/]: Mod loading has failed: Mod examplemod requires version 3.0 of neoforge",
                "[12:00:00] [Server thread/ERROR] [examplemod/]: java.lang.NoSuchMethodError: 'void other.Thing.run()'",
                "[12:00:00] [Server thread/ERROR] [examplemod/]: java.lang.NoClassDefFoundError: other/Thing",
                "[12:00:00] [Server thread/ERROR] [examplemod/]: java.lang.IncompatibleClassChangeError: other.Thing",
                "[12:00:00] [main/ERROR] [net.neoforged.fml.loading.ModSorter/]: Mod examplemod was built for another loader",
                "[12:00:00] [main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: Mod file provided by mod examplemod does not exist!",
                "[12:00:00] [main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: Access transformer file x provided by mod examplemod is corrupt"));
        for (String line : others) {
            ModErrorCategory.Hit hit = ModErrorCategory.classify(line);
            assertTrue(hit == null || hit.category() != ModErrorCategory.MOD_VERSION_MISMATCH, line);
        }
        assertNotEquals(null, ModErrorCategory.classify(others.get(1)));
    }
}
