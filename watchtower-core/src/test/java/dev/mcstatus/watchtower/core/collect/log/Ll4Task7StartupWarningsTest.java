package dev.mcstatus.watchtower.core.collect.log;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** LL4 task 7 fix round 2: a thread field is never read as a mod. */
class Ll4Task7StartupWarningsTest {

    @Test
    void aThreadNameIsNotAMod() {
        for (String thread : new String[] {"main", "Server thread", "pool_1", "Worker-Main-3"}) {
            assertNull(StartupWarnings.guessModId("[12:00:00] [" + thread + "/WARN]: Some warning here"), thread);
        }
    }

    @Test
    void theLoggerFieldStillNamesTheMod() {
        assertEquals("examplemod", StartupWarnings.guessModId("[12:00:00] [pool_1/WARN] [examplemod/]: Some warning here"));
    }

    @Test
    void aSharedLibraryNamespaceIsNotAMod() {
        assertNull(StartupWarnings.guessModId("[12:00:00] [main/WARN] [common/]: Some warning here"));
    }
}
