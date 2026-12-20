package dev.mcstatus.watchtower.core.collect;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class SilentFailSignaturesTest {

    /** AMP pack, 25 Nov 2026: railways items are not installed, so their loot tables point at nothing. */
    @Test
    void unknownRegistryKeyIsNotAJsonMistake() {
        String line = "[25Nov2026 23:48:40.400] [Worker-Main-1/ERROR] [net.minecraft.world.level.storage.loot.LootDataType/]: "
                + "Couldn't parse element ResourceKey[minecraft:root / minecraft:loot_table]:railways:blocks/track_tfc_birch_wide"
                + " - Unknown registry key in ResourceKey[minecraft:root / minecraft:item]: railways:track_tfc_birch_wide";
        SilentFailSignatures.Hit hit = SilentFailSignatures.match(line);
        assertNotNull(hit);
        assertEquals("datapack_registry", hit.kind());
        assertEquals("info", hit.severity());
        assertEquals("railways", hit.path());
        for (String step : SilentFailSignatures.fixStepsFor("datapack_registry")) {
            org.junit.jupiter.api.Assertions.assertFalse(step.toLowerCase().contains("trailing comma"), step);
        }
    }

    @Test
    void realJsonParseErrorKeepsTheJsonAdvice() {
        String line = "[Server thread/ERROR]: Couldn't parse data file create:recipes/x from create:recipes/x.json: "
                + "com.google.gson.JsonSyntaxException: Expected ',' at line 4";
        SilentFailSignatures.Hit hit = SilentFailSignatures.match(line);
        assertNotNull(hit);
        assertEquals("datapack_json", hit.kind());
        assertEquals("warning", hit.severity());
    }

    @Test
    void matchesKubejsWithPathAndLine() {
        String line = "[Server thread/ERROR] [KubeJS Server/]: Error running event handler "
                + "(kubejs/server_scripts/machines.js:42): thermal:machine_furnace is not a valid recipe";
        SilentFailSignatures.Hit hit = SilentFailSignatures.match(line);
        assertNotNull(hit);
        assertEquals("kubejs", hit.kind());
        assertEquals("warning", hit.severity());
        assertEquals("kubejs/server_scripts/machines.js", hit.path());
        assertEquals(42, hit.line());
    }

    @Test
    void matchesCrafttweakerWithPathAndLine() {
        String line = "[Server thread/ERROR] [CraftTweaker/CT-LOGGER]: Error(s) parsing "
                + "scripts/gear.zs line 15: unexpected token";
        SilentFailSignatures.Hit hit = SilentFailSignatures.match(line);
        assertNotNull(hit);
        assertEquals("crafttweaker", hit.kind());
        assertEquals("scripts/gear.zs", hit.path());
        assertEquals(15, hit.line());
    }

    @Test
    void matchesDatapackJsonWithPath() {
        String line = "[Server thread/ERROR] [minecraft/SimpleJsonResourceReloadListener]: "
                + "Couldn't parse data file 'create:machine_furnace' from data pack 'file/create'";
        SilentFailSignatures.Hit hit = SilentFailSignatures.match(line);
        assertNotNull(hit);
        assertEquals("datapack_json", hit.kind());
        assertEquals("create:machine_furnace", hit.path());
        assertNull(hit.line());
    }

    @Test
    void matchesReloadFailedWithoutPath() {
        String line = "[Server thread/ERROR]: Failed to execute reload";
        SilentFailSignatures.Hit hit = SilentFailSignatures.match(line);
        assertNotNull(hit);
        assertEquals("reload_failed", hit.kind());
        assertEquals("info", hit.severity());
        assertNull(hit.path());
    }

    @Test
    void ignoresUnrelatedReloadInfo() {
        String line = "[Server thread/INFO]: Reloading data packs...";
        assertNull(SilentFailSignatures.match(line));
    }

    // LL2 #3: only real KubeJS script errors raise; success summaries and recipe fallbacks do not.

    @Test
    void kubejsErrorLineWithNewLocationFormat() {
        SilentFailSignatures.Hit hit = SilentFailSignatures.match("[12:00:00] [Server thread/ERROR] [KubeJS Server/]: "
                + "server_scripts:recipes.js#12: Error in 'ServerEvents.recipes': TypeError: x is undefined");
        assertNotNull(hit);
        assertEquals("kubejs", hit.kind());
        assertEquals("server_scripts/recipes.js", hit.path());
        assertEquals(12, hit.line());
    }

    @Test
    void kubejsStartupErrorMatches() {
        SilentFailSignatures.Hit hit = SilentFailSignatures.match("[12:00:00] [main/ERROR] [KubeJS Startup/]: "
                + "startup_scripts:items.js#3: Error loading item");
        assertNotNull(hit);
        assertEquals("startup_scripts/items.js", hit.path());
    }

    @Test
    void kubejsZeroErrorsSummaryIgnored() {
        assertNull(SilentFailSignatures.match("[12:00:00] [Server thread/INFO] [KubeJS Server/]: "
                + "Loaded 4/4 KubeJS server scripts in 0.4 s with 0 errors and 0 warnings"));
    }

    @Test
    void kubejsNonZeroSummaryMatches() {
        SilentFailSignatures.Hit hit = SilentFailSignatures.match("[12:00:00] [Server thread/INFO] [KubeJS Server/]: "
                + "Loaded 3/4 KubeJS server scripts in 0.4 s with 2 errors and 0 warnings");
        assertNotNull(hit);
        assertEquals("kubejs", hit.kind());
    }

    @Test
    void kubejsZeroFailedRecipesIgnored() {
        assertNull(SilentFailSignatures.match("[12:00:00] [Server thread/INFO] [KubeJS Server/]: "
                + "Added 120 recipes, removed 4 recipes, modified 0 recipes, with 0 failed recipes"));
    }

    @Test
    void kubejsRecipeParseWarnIgnored() {
        assertNull(SilentFailSignatures.match("[12:00:00] [Server thread/WARN] [KubeJS Server/]: "
                + "Failed to parse recipe 'create:crushing/x'! Falling back to vanilla"));
    }
}
