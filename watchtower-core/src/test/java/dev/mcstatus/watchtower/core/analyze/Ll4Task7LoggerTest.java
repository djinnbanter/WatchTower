package dev.mcstatus.watchtower.core.analyze;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** LL4 task 7, patch 7: three loggers are tools, not mods. A mod whose id only resembles one keeps its row. */
class Ll4Task7LoggerTest {

    private static String err(String logger) {
        return "[12:00:00] [Server thread/ERROR] [" + logger + "/]: Something failed in the setup step";
    }

    @Test
    void threeLoggersAreNotMods() {
        for (String logger : new String[] {"mixin", "Embeddium-MixinTaintDetector", "CrashAssistantJarInJarHelper"}) {
            assertNull(ModErrorCategory.classify(err(logger)), logger);
        }
    }

    @Test
    void modIdsThatResembleALoggerKeepTheirRow() {
        for (String logger : new String[] {"mixinextras", "embeddium", "crashassistant"}) {
            ModErrorCategory.Hit hit = ModErrorCategory.classify(err(logger));
            assertNotNull(hit, logger);
            assertEquals(logger, hit.primaryMod(), logger);
        }
    }

    @Test
    void aMixinThatFailedNamesItsMod() {
        String line = "[12:00:00] [Worker-Main-1/ERROR] [mixin/]: Mixin apply for mod examplemod failed examplemod.mixins.json:ServerMixin"
                + " from mod examplemod -> net.minecraft.server.MinecraftServer: org.spongepowered.asm.mixin.throwables.MixinApplyError";
        ModErrorCategory.Hit hit = ModErrorCategory.classify(line);
        assertNotNull(hit);
        assertEquals(ModErrorCategory.LOGGER_ERROR, hit.category());
        assertEquals("examplemod", hit.primaryMod());
        ModErrorCategory.Hit prepare = ModErrorCategory.classify(
                "[12:00:00] [Worker-Main-1/ERROR] [mixin/]: Mixin prepare for mod othermod failed othermod.mixins.json:Foo");
        assertNotNull(prepare);
        assertEquals("othermod", prepare.primaryMod());
    }

    @Test
    void aMissingSuperClassGivesARow() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify(
                "[12:00:00] [Worker-Main-1/ERROR] [mixin/]: Super class 'com.example.examplemod.Base' of com.example.examplemod.mixin.FooMixin was not found");
        assertNotNull(hit);
        assertEquals(ModErrorCategory.LOGGER_ERROR, hit.category());
    }

    @Test
    void theHarmlessMixinLineStaysQuiet() {
        assertNull(ModErrorCategory.classify("[12:00:00] [Server thread/ERROR] [mixin/]: Mixin config examplemod.mixins.json does not specify a refmap"));
    }

    @Test
    void sharedNamespaceCheckKeepsVanillaNamespacesOutOfEveryPath() {
        for (String ns : new String[] {"minecraft", "c", "forge", "neoforge", "common"}) {
            assertEquals(true, ModErrorCategory.isVanillaNamespace(ns), ns);
        }
        assertEquals(false, ModErrorCategory.isVanillaNamespace("examplemod"));
        assertEquals(false, ModErrorCategory.isVanillaNamespace("commonplace"));
        for (String ns : new String[] {"minecraft", "c", "forge"}) {
            ModErrorCategory.Hit item = ModErrorCategory.classify(
                    "[12:00:00] [Worker-Main-1/ERROR] [net.minecraft.world/]: Unknown item '" + ns + ":steel_ingot' in recipe");
            assertNotNull(item, ns);
            assertEquals("unknown", item.primaryMod(), ns);
        }
        ModErrorCategory.Hit reg = ModErrorCategory.classify(
                "[12:00:00] [Server thread/ERROR]: minecraft:stone c:ingots forge:ores examplemod:gem is not found from registry");
        assertNotNull(reg);
        assertEquals("examplemod", reg.primaryMod());
        ModErrorCategory.Hit loot = ModErrorCategory.classify(
                "[12:00:00] [Server thread/ERROR]: Couldn't parse element ResourceKey[minecraft:loot_table / c:chests/x]:common:chests/x: missing");
        assertNotNull(loot);
        assertEquals("unknown", loot.primaryMod());
    }
}
