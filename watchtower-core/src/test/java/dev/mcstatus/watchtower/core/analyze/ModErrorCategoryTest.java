package dev.mcstatus.watchtower.core.analyze;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ModErrorCategoryTest {

    @Test
    void createContraptionRequiresErrorNotChat() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify(
                "[Server thread/ERROR] [create/]: Contraption collision failed at mf.axis");
        assertNotNull(hit);
        assertEquals(ModErrorCategory.CREATE_CONTRAPTION, hit.category());
        assertEquals("create", hit.primaryMod());

        assertNull(ModErrorCategory.classify(
                "[Server thread/INFO] [minecraft/]: <Player> create contraption looks cool"));
        // Round 1 (review M6): a hyphenated mod id that holds "create" is not Create.
        ModErrorCategory.Hit near = ModErrorCategory.classify(
                "[Server thread/ERROR] [ae2-create-compat/]: contraption collision failed");
        assertTrue(near == null || !ModErrorCategory.CREATE_CONTRAPTION.equals(near.category()));
        // Round 4: the verb "create" is not the Create mod.
        for (String verb : new String[] {
                "[Server thread/ERROR] [minecraft/]: Failed to create world: collision with existing save",
                "[Server thread/ERROR] [minecraft/]: Could not create directory for contraption cache"}) {
            ModErrorCategory.Hit h = ModErrorCategory.classify(verb);
            assertTrue(h == null || !ModErrorCategory.CREATE_CONTRAPTION.equals(h.category()), verb);
        }
    }

    @Test
    void kubejsScriptRequiresErrorNotInfoReload() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify(
                "[Server thread/ERROR] [KubeJS Server/]: Script error in server_scripts/foo.js");
        assertNotNull(hit);
        assertEquals(ModErrorCategory.KUBEJS_SCRIPT, hit.category());

        assertNull(ModErrorCategory.classify(
                "[Server thread/INFO] [KubeJS Server/]: Reloading server scripts / bindings"));
    }

    // LL3 task 9 (M2): a line only the swapped-in known-issue list takes is not classified as a mod error.
    @Test
    void classifyFollowsTheLiveKnownIssueList() {
        String line = "[Server thread/ERROR] [ae2/]: Grid channel network overflow zzswapcatzz";
        assertNotNull(ModErrorCategory.classify(line));
        var base = dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook();
        java.util.Map<String, java.util.List<String>> lists = new java.util.HashMap<>(base.lists());
        java.util.List<String> items = new java.util.ArrayList<>(
                lists.get(dev.mcstatus.watchtower.core.collect.LogKnownIssues.LIST));
        items.add("swap-cat info line=zzswapcatzz");
        lists.put(dev.mcstatus.watchtower.core.collect.LogKnownIssues.LIST, items);
        var next = new dev.mcstatus.watchtower.core.rulebook.Rulebook(base.id(), base.version(), base.rules(),
                base.limits(), lists, base.text(), base.factsRead(), base.minWatchtower(), base.maxWatchtower());
        dev.mcstatus.watchtower.core.rulebook.RulebookHolder.install(
                new dev.mcstatus.watchtower.core.rulebook.RulebookService(next));
        try {
            assertNull(ModErrorCategory.classify(line));
        } finally {
            dev.mcstatus.watchtower.core.rulebook.RulebookHolder.install(null);
        }
        assertNotNull(ModErrorCategory.classify(line));
    }

    @Test
    void ae2GridError() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify(
                "[Server thread/ERROR] [ae2/]: Grid channel network overflow");
        assertNotNull(hit);
        assertEquals(ModErrorCategory.AE2_GRID, hit.category());
        assertEquals("ae2", hit.primaryMod());
    }

    @Test
    void missingMigrationArrow() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify(
                "examplemod:old_block -> MISSING");
        assertNotNull(hit);
        assertEquals(ModErrorCategory.MOD_MISSING_MIGRATION, hit.category());
    }

    @Test
    void itemStackLoggerIsNotAMod() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify(
                "[29Jun2026 16:47:22.626] [Server thread/ERROR] [net.minecraft.world.item.ItemStack/]: "
                        + "Tried to load invalid item: 'Item must not be minecraft:air'");
        assertNull(hit, "vanilla ItemStack logger must not become a mod log error");
        assertNull(ModErrorCategory.resolveLoggerModId("net.minecraft.world.item.ItemStack"));
        assertNull(ModErrorCategory.resolveLoggerModId("ItemStack"));
        assertNull(ModErrorCategory.resolveLoggerModId("blockattachedentity"));
    }

    @Test
    void realModLoggerStillAttributed() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify(
                "[Server thread/ERROR] [someweirdmod/]: Something exploded");
        assertNotNull(hit);
        assertEquals("someweirdmod", hit.primaryMod());
    }

    /** LL2 #3: a KubeJS WARN line that mentions an exception is not a script error. */
    @Test
    void kubejsWarnWithExceptionIsNotAScriptError() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify("[12:00:00] [Server thread/WARN] [KubeJS Server/]: "
                + "Failed to parse recipe x! Falling back to vanilla: java.lang.IllegalStateException: bad");
        assertTrue(hit == null || hit.category() != ModErrorCategory.KUBEJS_SCRIPT);
    }

    @Test
    void kubejsErrorLineIsAScriptError() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify("[12:00:00] [Server thread/ERROR] [KubeJS Server/]: "
                + "server_scripts:recipes.js#12: Error in 'ServerEvents.recipes'");
        assertEquals(ModErrorCategory.KUBEJS_SCRIPT, hit.category());
    }

    // LL4 task 12 (audit #18): neoforge, forge and c are loader namespaces, never the mod behind a recipe format error.
    @Test
    void recipeFormatNamesAModNotALoaderNamespace() {
        for (String ns : new String[] {"neoforge", "forge", "c"}) {
            ModErrorCategory.Hit hit = ModErrorCategory.classify(
                    "[12:00:00] [Server thread/ERROR]: Parsing failed at ingredient_serializer]: " + ns);
            assertNotNull(hit, ns);
            assertEquals(ModErrorCategory.RECIPE_FORMAT, hit.category(), ns);
            assertEquals("unknown", hit.primaryMod(), ns);
        }
        ModErrorCategory.Hit mod = ModErrorCategory.classify(
                "[12:00:00] [Server thread/ERROR]: Parsing failed at ingredient_serializer]: examplemod");
        assertEquals("examplemod", mod.primaryMod());
    }

    // Beta.5 task 1.4: every kind has a plain title in the rulebook; the Problems row shows it.
    @Test
    void everyKindHasAPlainTitle() {
        dev.mcstatus.watchtower.core.rulebook.RulebookText.install(
                dev.mcstatus.watchtower.core.rulebook.RulebookService.builtin().current());
        for (ModErrorCategory c : ModErrorCategory.values()) {
            String title = c.title();
            assertNotNull(title, c.id());
            assertFalse(title.isBlank(), c.id());
            assertFalse(title.startsWith("text."), c.id() + " has no title text: " + title);
        }
        assertEquals("Broken loot tables", ModErrorCategory.LOOT_PARSE.title());
    }

    @Test
    void modLogRowCarriesTheTitleBesideTheShortLabel() {
        dev.mcstatus.watchtower.core.rulebook.RulebookText.install(
                dev.mcstatus.watchtower.core.rulebook.RulebookService.builtin().current());
        dev.mcstatus.watchtower.core.collect.ModLogAnalyzer analyzer =
                new dev.mcstatus.watchtower.core.collect.ModLogAnalyzer(java.util.Set.of("examplemod"));
        analyzer.processLine("[12:00:01] [Server thread/ERROR] [examplemod/]: boom");
        com.google.gson.JsonObject row = analyzer.toJsonArray().get(0).getAsJsonObject();
        ModErrorCategory lead = ModErrorCategory.valueOf(row.get("top_category").getAsString().toUpperCase());
        assertEquals(lead.title(), row.get("category_title").getAsString());
        assertEquals(lead.briefLabel(), row.get("category_label").getAsString());
    }
}
