package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class FactCatalogueTest {

    @Test
    void builtinHasAtLeast213Facts() {
        assertTrue(FactCatalogue.builtin().size() >= 213, "size " + FactCatalogue.builtin().size());
    }

    @Test
    void knownFactHasItsType() {
        FactCatalogue.FactDef d = FactCatalogue.builtin().get("crash.summary").orElseThrow();
        assertEquals(FactType.TEXT, d.type());
        assertEquals("crash.summary", d.name());
        assertTrue(d.drComputable());
    }

    @Test
    void crashTextCombinedIsText() {
        FactCatalogue.FactDef d = FactCatalogue.builtin().get("crash.text.combined").orElseThrow();
        assertEquals(FactType.TEXT, d.type());
    }

    @Test
    void unitAndDrFlagComeFromTheCatalogue() {
        FactCatalogue.FactDef d = FactCatalogue.builtin().get("crash.watchdog_tick_ms").orElseThrow();
        assertEquals(FactType.NUMBER, d.type());
        assertEquals("ms", d.unit());
        FactCatalogue.FactDef noUnit = FactCatalogue.builtin().get("crash.summary").orElseThrow();
        assertEquals("", noUnit.unit());
    }

    @Test
    void plannedAndDrComputableAreSeparateFlags() {
        FactCatalogue cat = FactCatalogue.builtin();
        // Produced by the crash pass: not planned.
        assertFalse(cat.get("crash.text.report").orElseThrow().planned());
        // Nobody produces it yet: planned, whatever the DR flag says.
        assertTrue(cat.get("mc.tps.overworld.mspt").orElseThrow().planned());
        assertTrue(cat.firstPlanned(java.util.List.of("crash.text.report", "mc.tps.overworld.mspt")).isPresent());
        assertTrue(cat.firstPlanned(java.util.List.of("crash.text.report")).isEmpty());
    }

    @Test
    void unknownFactIsEmpty() {
        assertTrue(FactCatalogue.builtin().get("nope").isEmpty());
    }

    @Test
    void builtinIsCached() {
        assertSame(FactCatalogue.builtin(), FactCatalogue.builtin());
    }

    @Test
    void unknownFactPrefixConstant() {
        assertEquals("unknown fact: ", FactCatalogue.UNKNOWN_FACT);
    }

    @Test
    void installedModIdsHasAUnit() {
        FactCatalogue.FactDef d = FactCatalogue.builtin().get("mods.installed_ids").orElseThrow();
        assertEquals(FactType.LIST, d.type());
        assertEquals("mod ids", d.unit());
    }

    @Test
    void bookCannotMarkAJarProducedFactPlanned() {
        FactCatalogue.FactDef jar = FactCatalogue.builtin().get("crash.text.report").orElseThrow();
        assertFalse(jar.planned());
        FactCatalogue book = FactCatalogue.of(java.util.List.of(
                new FactCatalogue.FactDef(jar.name(), jar.type(), jar.unit(), jar.drComputable(), true)));
        FactCatalogue merged = FactCatalogue.builtin().overlay(book);
        assertFalse(merged.get("crash.text.report").orElseThrow().planned());
        assertTrue(merged.firstPlanned(java.util.List.of("crash.text.report")).isEmpty());
    }

    @Test
    void bookCannotClearAJarPlannedFact() {
        FactCatalogue.FactDef jar = FactCatalogue.builtin().get("mc.tps.overworld.mspt").orElseThrow();
        assertTrue(jar.planned());
        FactCatalogue book = FactCatalogue.of(java.util.List.of(
                new FactCatalogue.FactDef(jar.name(), jar.type(), jar.unit(), jar.drComputable(), false)));
        assertTrue(FactCatalogue.builtin().overlay(book).get(jar.name()).orElseThrow().planned());
    }
}
