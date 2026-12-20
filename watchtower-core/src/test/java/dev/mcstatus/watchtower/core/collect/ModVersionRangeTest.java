package dev.mcstatus.watchtower.core.collect;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ModVersionRangeTest {

    @Test
    void openUpperBoundInclusiveLower() {
        ModVersionRange range = ModVersionRange.parse("[1.2.0,)");
        assertFalse(range.unparseable());
        assertEquals(ModVersionRange.Match.SATISFIED, range.contains("1.2.0"));
        assertEquals(ModVersionRange.Match.SATISFIED, range.contains("1.3.1"));
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, range.contains("1.1.9"));
    }

    @Test
    void exclusiveLowerInclusiveUpper() {
        ModVersionRange range = ModVersionRange.parse("(1.0,2.0]");
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, range.contains("1.0"));
        assertEquals(ModVersionRange.Match.SATISFIED, range.contains("1.5"));
        assertEquals(ModVersionRange.Match.SATISFIED, range.contains("2.0"));
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, range.contains("2.1"));
    }

    @Test
    void exactVersion() {
        ModVersionRange range = ModVersionRange.parse("6.0.1");
        assertEquals(ModVersionRange.Match.SATISFIED, range.contains("6.0.1"));
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, range.contains("6.0.0"));
    }

    @Test
    void unionOfRanges() {
        ModVersionRange range = ModVersionRange.parse("[1.0,1.5),[2.0,)");
        assertEquals(ModVersionRange.Match.SATISFIED, range.contains("1.2"));
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, range.contains("1.7"));
        assertEquals(ModVersionRange.Match.SATISFIED, range.contains("2.1"));
    }

    @Test
    void blankOrGarbageIsUnknown() {
        assertTrue(ModVersionRange.parse(null).unparseable());
        assertTrue(ModVersionRange.parse("").unparseable());
        assertTrue(ModVersionRange.parse("[___,)").unparseable());
        assertEquals(ModVersionRange.Match.UNKNOWN, ModVersionRange.parse("[1.0,)").contains("?"));
        assertEquals(ModVersionRange.Match.UNKNOWN, ModVersionRange.parse("[1.0,)").contains(null));
    }

    @Test
    void alphaBeforeRelease() {
        ModVersionRange atLeast = ModVersionRange.parse("[1.0.0,)");
        assertEquals(ModVersionRange.Match.SATISFIED, atLeast.contains("1.0.0"));
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, atLeast.contains("1.0.0-alpha.3"),
                "an alpha is older than its release, so it is below a 1.0.0 minimum");
        ModVersionRange below = ModVersionRange.parse("[0.5.0,1.0.0)");
        assertEquals(ModVersionRange.Match.SATISFIED, below.contains("1.0.0-alpha.3"),
                "an alpha of 1.0.0 is still below the exclusive 1.0.0 upper bound");
    }

    @Test
    void stage1RangeFormsAndWildcards() {
        ModVersionRange openMin = ModVersionRange.parse("[1.5.47,)");
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, openMin.contains("1.5.31"));
        assertEquals(ModVersionRange.Match.SATISFIED, openMin.contains("1.5.47"));
        assertEquals(ModVersionRange.Match.SATISFIED, openMin.contains("1.5.50"));

        ModVersionRange bounded = ModVersionRange.parse("[8.2.4,8.3)");
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, bounded.contains("8.2.0"));
        assertEquals(ModVersionRange.Match.SATISFIED, bounded.contains("8.2.4"));
        assertEquals(ModVersionRange.Match.SATISFIED, bounded.contains("8.2.9"));
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, bounded.contains("8.3"));
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, bounded.contains("8.3.0"));

        for (String any : new String[] {"*", "[*]", "(,)", "[,]"}) {
            ModVersionRange wildcard = ModVersionRange.parse(any);
            assertFalse(wildcard.unparseable(), any);
            assertEquals(ModVersionRange.Match.SATISFIED, wildcard.contains("1.0.0"), any);
            assertEquals(ModVersionRange.Match.SATISFIED, wildcard.contains("1.21.1-3.8.2"), any);
            assertEquals(ModVersionRange.Match.SATISFIED, wildcard.contains("?"), any);
            assertEquals(ModVersionRange.Match.UNKNOWN, wildcard.contains(null), any);
            assertEquals(ModVersionRange.Match.UNKNOWN, wildcard.contains("  "), any);
        }

        ModVersionRange bare = ModVersionRange.parse("1.2.3");
        assertEquals(ModVersionRange.Match.SATISFIED, bare.contains("1.2.3"));
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, bare.contains("1.2.4"));

        ModVersionRange bracketedExact = ModVersionRange.parse("[1.2.3]");
        assertFalse(bracketedExact.unparseable());
        assertEquals(ModVersionRange.Match.SATISFIED, bracketedExact.contains("1.2.3"));
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, bracketedExact.contains("1.2.4"));

        ModVersionRange mcPrefixed = ModVersionRange.parse("[1.21.1-3.9.0,)");
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, mcPrefixed.contains("1.21.1-3.8.2"));
        assertEquals(ModVersionRange.Match.SATISFIED, mcPrefixed.contains("1.21.1-3.9.0"));

        ModVersionRange mcPrefixed2 = ModVersionRange.parse("[1.21.1-3.8.7,)");
        assertEquals(ModVersionRange.Match.NOT_SATISFIED, mcPrefixed2.contains("1.21.1-3.8.2"));
        assertEquals(ModVersionRange.Match.SATISFIED, mcPrefixed2.contains("1.21.1-3.9.0"));
    }

    @Test
    void describePlainFormatsCommonRanges() {
        assertEquals("1.5.47 or newer", ModVersionRange.describePlain("[1.5.47,)"));
        assertEquals("newer than 1.5.47", ModVersionRange.describePlain("(1.5.47,)"));
        assertEquals("8.2.4 or newer (before 8.3)", ModVersionRange.describePlain("[8.2.4,8.3)"));
        assertEquals("1.0 to 2.0", ModVersionRange.describePlain("[1.0,2.0]"));
        assertEquals("older than 2.0", ModVersionRange.describePlain("(,2.0)"));
        assertEquals("2.0 or older", ModVersionRange.describePlain("(,2.0]"));
        assertEquals("1.2.3", ModVersionRange.describePlain("[1.2.3]"));
        assertEquals("1.2.3", ModVersionRange.describePlain("1.2.3"));
        assertEquals("any version", ModVersionRange.describePlain("*"));
    }
}
