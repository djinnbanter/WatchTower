package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

/** Saved switches read in the spec shape {on, at, by} and in the older plain true or false. */
class SwitchesEntryShapeTest {

    @Test
    void objectEntryReadsAsOff() {
        JsonObject section = new JsonObject();
        section.add("a.rule", Switches.entry(false, "2026-11-01T10:00:00+00:00", "dana"));
        Switches s = Switches.fromJson(section);
        assertTrue(s.isOff("a.rule"));
        assertFalse(s.isOff("b.rule"));
    }

    @Test
    void plainBooleanSectionStillGivesOff() {
        JsonObject section = new JsonObject();
        section.addProperty("a.rule", false);
        section.addProperty("b.rule", true);
        Switches s = Switches.fromJson(section);
        assertTrue(s.isOff("a.rule"));
        assertFalse(s.isOff("b.rule"));
    }

    @Test
    void objectWithoutABooleanOnIsIgnored() {
        JsonObject section = new JsonObject();
        JsonObject bad = new JsonObject();
        bad.addProperty("on", "no");
        section.add("a.rule", bad);
        assertFalse(Switches.fromJson(section).isOff("a.rule"));
    }

    @Test
    void entryHoldsOnAtBy() {
        JsonObject e = Switches.entry(false, "2026-11-01T10:00:00+00:00", "dana");
        assertFalse(e.get("on").getAsBoolean());
        assertTrue(e.get("at").getAsString().startsWith("2026-11-01"));
        assertTrue(e.get("by").getAsString().equals("dana"));
    }
}
