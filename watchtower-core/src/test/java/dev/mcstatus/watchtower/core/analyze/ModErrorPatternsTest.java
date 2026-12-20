package dev.mcstatus.watchtower.core.analyze;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ModErrorPatternsTest {

    /** The namespace shape starts with a lower-case letter, as it did before the patterns moved to the rulebook. */
    @Test
    void upperCaseNamespaceDoesNotNameAMod() {
        ModErrorCategory.Hit hit = ModErrorCategory.classify("FOO:BAR is not found from registry");
        assertNotNull(hit);
        assertEquals(ModErrorCategory.REGISTRY_MISSING, hit.category());
        assertEquals("unknown", hit.primaryMod());
        assertEquals("mymod", ModErrorCategory.classify("mymod:thing is not found from registry").primaryMod());
    }

    @Test
    void nullLineIsNotACreateContraptionError() {
        assertFalse(ModErrorCategory.isCreateContraptionError(null));
    }
}
