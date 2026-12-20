package dev.mcstatus.watchtower.core.report.support;

import dev.mcstatus.watchtower.core.report.RedactionReport;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pins which text the word scan in {@link PlayerTokens} replaces. Redaction is a privacy path. */
class PlayerTokensTest {

    private static String hide(PlayerTokens t, String text) {
        return t.replaceNames(text, RedactionReport.Counter.NONE);
    }

    @Test
    void underscoreNameIsOneWord() {
        PlayerTokens t = PlayerTokens.hiding().addPlayer("Cool_Guy", null).addPlayer("Cool", null);
        // Cool_Guy is player-1, Cool is player-2. An underscore joins words, so "Cool" inside "Cool_Guy" stays whole.
        assertEquals("hello player-1!", hide(t, "hello Cool_Guy!"));
        assertEquals("hello player-2!", hide(t, "hello Cool!"));
        assertEquals("a Cool_Gu b", hide(t, "a Cool_Gu b"));
        assertEquals("x_Cool_Guy_y", hide(t, "x_Cool_Guy_y"));
    }

    @Test
    void nameMatchesInAnyCase() {
        PlayerTokens t = PlayerTokens.hiding().addPlayer("Cool_Guy", null);
        assertEquals("player-1 player-1 player-1", hide(t, "COOL_GUY cool_guy Cool_Guy"));
    }

    @Test
    void modsPrefixAndModidAreProtected() {
        PlayerTokens t = PlayerTokens.hiding().addPlayer("Alexa", null);
        assertEquals("see player-1 and mods/alexa.jar and modid=ALEXA", hide(t, "see Alexa and mods/alexa.jar and modid=ALEXA"));
        assertEquals("mods/Alexa/x", hide(t, "mods/Alexa/x"));
    }

    @Test
    void oddNamesMixWithWordNames() {
        PlayerTokens t = PlayerTokens.hiding().addPlayer("Alexa", null).addPlayer("x-y.z", null);
        assertEquals("player-2, player-1;player-1", hide(t, "x-y.z, Alexa;Alexa"));
        assertEquals("(player-1) [player-1] <player-1>", hide(t, "(Alexa) [Alexa] <Alexa>"));
    }

    @Test
    void wordInsideLongerWordStays() {
        PlayerTokens t = PlayerTokens.hiding().addPlayer("Alexa", null);
        assertEquals("Alexander Alexa1 1Alexa xAlexa", hide(t, "Alexander Alexa1 1Alexa xAlexa"));
    }

    @Test
    void unicodeCaseFoldLookalikesStay() {
        // The old regex folded the Kelvin sign to k and the long s to s. The word scan does not: text that only
        // looks like a name is left alone. This pins that on purpose.
        PlayerTokens t = PlayerTokens.hiding().addPlayer("kevin", null).addPlayer("ross", null);
        assertEquals("\u212Aevin ro\u017F\u017F", hide(t, "\u212Aevin ro\u017F\u017F"));
        assertEquals("player-1 player-2", hide(t, "KEVIN Ross"));
    }
}
