package dev.mcstatus.watchtower.core.intel;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntelligencePackCatalogTest {

    @Test
    void builtinPackHasIdAndVersionAndNoRules() {
        var packs = IntelligencePackCatalog.loadBuiltin();
        assertEquals(1, packs.size());
        assertEquals("watchtower-builtin", packs.get(0).packId());
        assertEquals("1", packs.get(0).version());
        assertTrue(packs.get(0).rules().isEmpty());
    }
}
