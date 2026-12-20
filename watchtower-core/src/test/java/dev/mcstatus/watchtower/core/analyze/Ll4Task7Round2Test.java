package dev.mcstatus.watchtower.core.analyze;

import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** LL4 task 7 fix round 2: mixin owner against the installed set, shared vanilla check, installed ids at callers. */
class Ll4Task7Round2Test {

    private static final String MIXIN = "[12:00:00] [Worker-Main-1/ERROR] [mixin/]: Mixin apply for mod examplemod failed "
            + "examplemod.mixins.json:ThingMixin from mod examplemod -> net.minecraft.Thing";

    @Test
    void aMixinOwnerThatIsNotInstalledIsNotNamed() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify(MIXIN, Set.of("realmod"), null);
        assertEquals("unknown", hit.primaryMod());
    }

    @Test
    void aMixinOwnerThatIsInstalledIsNamed() {
        assertEquals("examplemod", ModErrorCategory.classify(MIXIN, Set.of("examplemod", "realmod"), null).primaryMod());
    }

    @Test
    void withNoInstalledListTheLogsOwnWordsStay() {
        assertEquals("examplemod", ModErrorCategory.classify(MIXIN, null, null).primaryMod());
        assertEquals("examplemod", ModErrorCategory.classify(MIXIN, Set.of(), null).primaryMod());
    }

    @Test
    void aSharedLibraryNamespaceIsNotAModInTheNeoForgeLoggerPath() {
        for (String logger : new String[] {"common", "c", "forge"}) {
            assertNull(ModErrorCategory.classify(
                    "[12:00:00] [Server thread/ERROR] [" + logger + "/]: Something failed in the setup step"), logger);
        }
    }

    @Test
    void anInstalledIdWithAnOddShapeKeepsBlameInTheServerConfigPath() {
        String scan = "net.neoforged.fml.config.ConfigLoadingException: Failed loading config file 2fast-server.toml of type SERVER for modid 2fast\n"
                + "com.electronwill.nightconfig.core.io.ParsingException: bad";
        assertNull(CrashClassifier.classifyServerConfig(scan, null, Set.of("examplemod")).suspectModId());
        assertEquals("2fast", CrashClassifier.classifyServerConfig(scan, null, Set.of("2fast")).suspectModId());
    }
}
