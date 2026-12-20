package dev.mcstatus.watchtower.core.collect;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** LL4 task 7, patch 10: a vanilla or loader namespace is never shown as a missing mod. */
class Ll4Task7SilentFailTest {

    private static String line(String ns, String id) {
        return "[Worker-Main-1/ERROR] [net.minecraft.world.level.storage.loot.LootDataType/]: "
                + "Couldn't parse element ResourceKey[minecraft:root / minecraft:loot_table]:examplemod:blocks/x"
                + " - Unknown registry key in ResourceKey[minecraft:root / minecraft:block]: " + ns + ":" + id;
    }

    @Test
    void vanillaNamespacesAreNotMissingMods() {
        for (String ns : new String[] {"minecraft", "forge", "neoforge", "c"}) {
            SilentFailSignatures.Hit hit = SilentFailSignatures.match(line(ns, "grass"));
            assertNotNull(hit, ns);
            assertEquals("datapack_vanilla", hit.kind(), ns);
            assertFalse("datapack_registry".equals(hit.kind()), ns);
        }
    }

    @Test
    void vanillaTextDoesNotClaimTheRenameIsTheCause() {
        String all = String.join(" ", SilentFailSignatures.fixStepsFor("datapack_vanilla"));
        assertTrue(all.contains("`grass` became `short_grass` in 1.20.3"), all);
        assertTrue(all.contains("Back up the server first."), all);
        assertFalse(all.toLowerCase().contains("not on this server"), all);
    }

    @Test
    void realModNamespaceKeepsItsRow() {
        SilentFailSignatures.Hit hit = SilentFailSignatures.match(line("examplemod", "gear"));
        assertNotNull(hit);
        assertEquals("datapack_registry", hit.kind());
        assertEquals("examplemod", hit.path());
    }

    @Test
    void modIdThatStartsWithAVanillaWordKeepsItsRow() {
        SilentFailSignatures.Hit hit = SilentFailSignatures.match(line("minecraftplus", "gear"));
        assertNotNull(hit);
        assertEquals("datapack_registry", hit.kind());
        assertEquals("minecraftplus", hit.path());
    }

    @Test
    void resourceKeyPathIsExtractedNotLiteralResourceKey() {
        String placed = "[Worker-Main-1/ERROR] [net.minecraft.resources.RegistryDataLoader/]: "
                + "Couldn't parse element worldgen/placed_feature from "
                + "ResourceKey[minecraft:worldgen/placed_feature / mypack:cool_tree]";
        SilentFailSignatures.Hit hit = SilentFailSignatures.match(placed);
        assertNotNull(hit);
        assertEquals("datapack_json", hit.kind());
        assertEquals("info", hit.severity());
        assertEquals("mypack:cool_tree", hit.path());

        SilentFailSignatures.Hit nextHit = SilentFailSignatures.matchNext(
                placed, "com.google.gson.JsonSyntaxException: Expected object");
        assertNotNull(nextHit);
        assertEquals("datapack_json", nextHit.kind());
        assertEquals("warning", nextHit.severity());
        assertEquals("mypack:cool_tree", nextHit.path());

        String lootJson = "[Worker-Main-1/ERROR] [net.minecraft.world.level.storage.loot.LootDataType/]: "
                + "Couldn't parse element ResourceKey[minecraft:root / minecraft:loot_table]:examplemod:blocks/x"
                + " - com.google.gson.JsonSyntaxException: Expected ','";
        SilentFailSignatures.Hit lootHit = SilentFailSignatures.match(lootJson);
        assertNotNull(lootHit);
        assertEquals("datapack_json", lootHit.kind());
        assertEquals("warning", lootHit.severity());
        assertEquals("examplemod:blocks/x", lootHit.path());

        String directRk = "[Worker-Main-1/ERROR] [net.minecraft.resources.RegistryDataLoader/]: "
                + "Couldn't parse element ResourceKey[minecraft:worldgen/placed_feature / mypack:cool_tree]";
        SilentFailSignatures.Hit directHit = SilentFailSignatures.match(directRk);
        assertNotNull(directHit);
        assertEquals("datapack_json", directHit.kind());
        assertEquals("mypack:cool_tree", directHit.path());
    }

    // LL5 Patch 7: KubeJS plugin and recipe lines are known issues, script errors need a script, and path-less rows dedupe.

    private static java.util.List<String> knownIds(String... lines) {
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(java.util.Set.of());
        java.util.List<LogKnownIssues.Hit> hits = new java.util.ArrayList<>();
        for (String l : lines) {
            hits.addAll(scan.line(l));
        }
        hits.addAll(scan.finish());
        return hits.stream().map(LogKnownIssues.Hit::id).toList();
    }

    private static final String PLUGIN_TWO_TOKENS = "[01May2026 04:57:24.557] [modloading-worker-0/ERROR] [KubeJS/]: Failed to"
            + " load plugin net.example.compat.KubeJS.KubeJSPlugin example_addon from source example_addon:"
            + " java.lang.ClassNotFoundException: net.example.compat.KubeJS.KubeJSPlugin";

    @Test
    void pluginLineWithTwoTokensIsAPluginNoticeNotAScriptError() {
        assertEquals(java.util.List.of("kubejs-plugin-notice"), knownIds(PLUGIN_TWO_TOKENS));
        assertTrue(LogKnownIssues.builtin().takesLine(PLUGIN_TWO_TOKENS));
        assertEquals(null, SilentFailSignatures.match(PLUGIN_TWO_TOKENS));
    }

    @Test
    void customRecipeJsonFailuresAreOneGroupedKnownRow() {
        String a = "[04:04:32] [Render thread/ERROR] [KubeJS Server/]: KubeRecipe.java#89: Failed to create custom recipe"
                + " from json {\"type\":\"examplemod:filling\",\"ingredients\":[{\"item\":\"examplemod:a\"}]}";
        String b = "[04:04:33] [Render thread/ERROR] [KubeJS Server/]: KubeRecipe.java#89: Failed to create custom recipe"
                + " from json {\"type\":\"othermod:press\",\"ingredients\":[{\"item\":\"othermod:b\"}]}";
        assertEquals(java.util.List.of("kubejs-recipe-json"), knownIds(a, b).stream().distinct().toList());
        assertTrue(LogKnownIssues.builtin().takesLine(a));
        assertEquals(null, SilentFailSignatures.match(a));
    }

    @Test
    void kubejsErrorWithoutAScriptIsNoScriptError() {
        assertEquals(null, SilentFailSignatures.match(
                "[19Oct2026 19:19:26.161] [Server thread/ERROR] [KubeJS Server/]:   at rhino.Context.reportRuntimeError(Context.java:94)"));
        SilentFailSignatures.Hit hit = SilentFailSignatures.match("[19Oct2026 19:19:26.159] [Server thread/ERROR] [KubeJS Server/]:"
                + " server_scripts:event_handlers/vault_handler.js#129: Error in 'BlockEvents.rightClicked'");
        assertNotNull(hit);
        assertEquals("kubejs", hit.kind());
        SilentFailSignatures.Hit count = SilentFailSignatures.match(
                "[10:00:00] [main/INFO] [KubeJS Server/]: Loaded 190/190 KubeJS server scripts in 0.807 s with 3 errors and 0 warnings");
        assertNotNull(count);
        assertEquals("kubejs", count.kind());
    }

    @Test
    void repeatedPathlessRowsDedupeButScriptsStaySeparate(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp)
            throws Exception {
        java.nio.file.Path logs = java.nio.file.Files.createDirectories(temp.resolve("srv").resolve("logs"));
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 23; i++) {
            body.append(String.format("[19Oct2026 16:%02d:%02d.%03d] [Server thread/INFO] [KubeJS Server/]: Loaded 190/190 KubeJS"
                    + " server scripts in 0.%03d s with %d errors and 0 warnings%n", i, i, i * 7, 800 + i, 3 + i % 2));
        }
        body.append("[19Oct2026 17:00:00.000] [Server thread/ERROR] [KubeJS Server/]: server_scripts:a.js#12: Error in 'X'\n");
        body.append("[19Oct2026 17:00:01.000] [Server thread/ERROR] [KubeJS Server/]: server_scripts:b.js#12: Error in 'X'\n");
        java.nio.file.Files.writeString(logs.resolve("latest.log"), body.toString());
        var tail = dev.mcstatus.watchtower.core.ops.OpsLogTailScanner.scanTail(temp.resolve("srv").toString(), 500, 0);
        java.util.List<com.google.gson.JsonObject> kubejs = tail.silentFails().stream()
                .filter(r -> "kubejs".equals(r.get("kind").getAsString())).toList();
        assertEquals(1, kubejs.stream().filter(r -> !r.has("path")).count(), kubejs.toString());
        assertEquals(java.util.Set.of("server_scripts/a.js", "server_scripts/b.js"), kubejs.stream()
                .filter(r -> r.has("path")).map(r -> r.get("path").getAsString()).collect(java.util.stream.Collectors.toSet()));
        // The same normalized token keys the row when it is merged into the cache, so the next scan keeps one row too.
        assertEquals(SilentFailSignatures.dedupeToken("[10:00:00] [x/INFO] [KubeJS Server/]: Loaded 1/1 scripts in 0.5 s with 3 errors"),
                SilentFailSignatures.dedupeToken("[11:30:09] [x/INFO] [KubeJS Server/]: Loaded 2/2 scripts in 0.9 s with 4 errors"));
    }
}
