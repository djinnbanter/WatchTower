package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import dev.mcstatus.watchtower.core.collect.mods.ModSideScorer;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** D10 (AMP evidence, 25 Nov 2026): a missing client-only dependency means remove the mod, not install it. */
class ClientOnlyDependencyTest {

    private static final String FLEROVIUM =
            "Mod flerovium requires sodium 0.6.9 or above\n\tCurrently, sodium is not installed";

    @Test
    void theRenderingModsAreOnTheClientOnlyList() {
        for (String id : new String[] {"sodium", "embeddium", "iris", "oculus", "flerovium", "sodiumextra",
                "reeses_sodium_options", "sodiumdynamiclights"}) {
            assertTrue(ModListGate.isBuiltinClientOnly(id), id);
        }
        assertFalse(ModListGate.isBuiltinClientOnly("create"));
    }

    @Test
    void aMissingClientOnlyDependencyTellsTheOwnerToRemoveTheMod() {
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(FLEROVIUM, null);
        assertNotNull(c);
        assertEquals("flerovium", c.primaryModId());
        assertEquals("dependency", c.details().get("client_only").getAsString());
        String hints = c.fixHints().toString();
        assertTrue(hints.contains("flerovium needs sodium, which is a client-only mod. Remove flerovium from the server's mods folder"), hints);
        assertFalse(hints.contains("Install"), hints);
    }

    @Test
    void aClientOnlyFailingModIsToldToLeaveTheServer() {
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(
                "Mod iris requires neoforge 21.1.0 or above\n\tCurrently, neoforge is 20.4.1", null);
        assertNotNull(c);
        assertEquals("mod", c.details().get("client_only").getAsString());
        assertTrue(c.fixHints().toString().contains("iris is a client-only mod and does not belong on a server"), c.fixHints().toString());
    }

    @Test
    void anOrdinaryMissingDependencyKeepsTheInstallAdvice() {
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(
                "Mod foo requires bar 1.0 or above\n\tCurrently, bar is not installed", null);
        assertNotNull(c);
        JsonObject d = c.details();
        assertFalse(d.has("client_only"));
        assertTrue(c.fixHints().toString().contains("Install bar 1.0 or newer"), c.fixHints().toString());
    }

    private static final String DECOR_NEEDS_LIB =
            "Mod decorblocks requires foolib 1.0 or above\n\tCurrently, foolib is not installed";

    /** Runs the real mod-side scorer on one mod, the way the scan does, and returns the scored mods array. */
    private static JsonArray scoredMods(String id, boolean clientWarnings) {
        JsonObject mod = new JsonObject();
        mod.addProperty("id", id);
        mod.addProperty("version", "1.0");
        mod.addProperty("display_name", "Decor Blocks");
        mod.addProperty("description", "Client rendering for decor");
        JsonArray mods = new JsonArray();
        mods.add(mod);
        JsonObject optional = new JsonObject();
        optional.add("mods", mods);
        if (clientWarnings) {
            JsonObject w = new JsonObject();
            w.addProperty("mod_id", id);
            w.addProperty("count", 10);
            JsonArray ws = new JsonArray();
            ws.add(w);
            optional.add("client_class_warnings_by_mod", ws);
        }
        ModSideScorer.apply(optional, ReportConfig.builder().build(), "",
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        return mods;
    }

    @Test
    void aFailingModTheScorerCallsClientOnlyIsToldToLeaveTheServer() {
        JsonArray mods = scoredMods("decorblocks", true);
        assertEquals("likely_removable", mods.get(0).getAsJsonObject().get("side_score").getAsString());
        assertFalse(ModListGate.isBuiltinClientOnly("decorblocks"));
        CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(mods, MixinConfigIndex.empty(), false);
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(DECOR_NEEDS_LIB, null, ctx);
        assertNotNull(c);
        assertEquals("mod", c.details().get("client_only").getAsString());
        String hints = c.fixHints().toString();
        assertTrue(hints.contains("decorblocks is a client-only mod and does not belong on a server"), hints);
        assertFalse(hints.contains("Install"), hints);
    }

    @Test
    void aFailingModTheScorerIsUnsureAboutKeepsTheInstallAdvice() {
        JsonArray mods = scoredMods("decorblocks", false);
        assertFalse("likely_removable".equals(mods.get(0).getAsJsonObject().has("side_score")
                ? mods.get(0).getAsJsonObject().get("side_score").getAsString() : ""));
        CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(mods, MixinConfigIndex.empty(), false);
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(DECOR_NEEDS_LIB, null, ctx);
        assertNotNull(c);
        assertFalse(c.details().has("client_only"));
        assertTrue(c.fixHints().toString().contains("Install foolib 1.0 or newer"), c.fixHints().toString());
    }
}
