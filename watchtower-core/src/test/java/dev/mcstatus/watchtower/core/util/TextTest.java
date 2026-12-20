package dev.mcstatus.watchtower.core.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** R53 T2: text helpers that do not depend on the host locale. */
class TextTest {

    private final Locale saved = Locale.getDefault();

    @AfterEach
    void restoreLocale() {
        Locale.setDefault(saved);
    }

    @Test
    void turkishLocaleLower() {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        assertEquals("info", Text.lower("INFO"));
        assertEquals("fatal", Text.lower("FATAL"));
        assertEquals("INFO", Text.upper("info"));
        assertNull(Text.lower(null));
        assertNull(Text.upper(null));
    }

    @Test
    void fmt1Root() {
        Locale.setDefault(Locale.GERMANY);
        assertEquals("1.5", Text.fmt1(1.5));
        assertEquals("2", Text.fmt0(1.5));
        assertEquals("19.99", Text.fmt2(19.994));
        assertEquals("12.0", Text.fmt1(12));
        assertEquals("3.25", Text.format("%.2f", 3.25));
    }
}
