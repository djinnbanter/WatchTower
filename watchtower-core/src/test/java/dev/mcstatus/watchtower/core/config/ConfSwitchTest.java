package dev.mcstatus.watchtower.core.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** The on/off reading of watchtower.conf is pinned to the values the product has always accepted. */
class ConfSwitchTest {

    @Test
    void onValuesAreMissingBlankAndOneTrueYesInAnyCase() {
        assertEquals(true, ConfSwitch.on(null, ConfKeys.WORLD_PRESSURE_ENABLED));
        for (String v : new String[] {"", " ", "\t", "1", "true", "TRUE", "True", "yes", "YES", "Yes"}) {
            assertEquals(true, ConfSwitch.on(v, ConfKeys.WORLD_PRESSURE_ENABLED), "[" + v + "] reads on");
        }
    }

    @Test
    void everythingElseIsOff() {
        Map<String, Boolean> wrong = new TreeMap<>();
        for (String v : new String[] {"on", "ON", "enabled", "maybe", "false", "FALSE", "no", "NO", "off", "0",
                "y", "t", "2", "truee"}) {
            if (ConfSwitch.on(v, ConfKeys.WORLD_PRESSURE_ENABLED)) {
                wrong.put(v, true);
            }
        }
        assertEquals(Map.of(), wrong, "these must read off");
    }

    @Test
    void theDefaultOnlyAppliesToMissingAndBlank() {
        assertEquals(false, ConfSwitch.on(null, false));
        assertEquals(false, ConfSwitch.on("", false));
        assertEquals(false, ConfSwitch.on("  ", false));
        assertEquals(true, ConfSwitch.on("yes", false));
        assertEquals(false, ConfSwitch.on("no", true));
        assertEquals(true, ConfSwitch.on(null, true));
    }

    @Test
    void missingValueUsesKeyDefaultFalse() {
        assertEquals(false, ConfSwitch.on(null, ConfKeys.MOD_MUTATE_ENABLED));
        assertEquals(false, ConfSwitch.on("  ", ConfKeys.MOD_MUTATE_ENABLED));
    }

    @Test
    void missingValueUsesKeyDefaultTrue() {
        assertEquals(true, ConfSwitch.on(null, ConfKeys.WORLD_PRESSURE_ENABLED));
    }

    @Test
    void explicitValueWins() {
        assertEquals(false, ConfSwitch.on("false", ConfKeys.WORLD_PRESSURE_ENABLED));
        assertEquals(true, ConfSwitch.on("true", ConfKeys.MOD_MUTATE_ENABLED));
    }

    @Test
    void noOneArgumentOverloadLeft() {
        for (java.lang.reflect.Method m : ConfSwitch.class.getMethods()) {
            if (m.getName().equals("on")) {
                assertEquals(false, m.getParameterCount() == 1, "one-argument on(String) must be gone");
            }
        }
    }

    @Test
    void onNamedUsesKeyDefaultAndFallsBackToTrue() {
        assertEquals(false, ConfSwitch.onNamed(null, "MOD_MUTATE_ENABLED"));
        assertEquals(true, ConfSwitch.onNamed(null, "WORLD_PRESSURE_ENABLED"));
        assertEquals(false, ConfSwitch.onNamed("false", "WORLD_PRESSURE_ENABLED"));
        assertEquals(true, ConfSwitch.onNamed(null, "NOT_A_REAL_KEY"));
        assertEquals(false, ConfSwitch.onNamed("no", "NOT_A_REAL_KEY"));
    }
}
