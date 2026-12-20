package dev.mcstatus.watchtower.core.util;

import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestBuildTest {

    @AfterEach
    void clearFlags() {
        System.clearProperty("watchtower.testBuild");
        System.clearProperty("watchtower.fault.job");
        System.clearProperty("watchtower.fault.killDuringWrite");
    }

    @Test
    void offByDefault() {
        assertFalse(TestBuild.isOn());
        assertNull(TestBuild.faultValue("job"));
        assertFalse(TestBuild.faultsJob("ops-poll"));
        assertFalse(TestBuild.fault("killDuringWrite"));
        assertEquals(Optional.empty(), TestBuild.bootWarning());
    }

    @Test
    void faultFlagsNeedTheTestBuildFlag() {
        System.setProperty("watchtower.fault.job", "ops-poll");
        System.setProperty("watchtower.fault.killDuringWrite", "true");

        assertFalse(TestBuild.isOn());
        assertNull(TestBuild.faultValue("job"));
        assertFalse(TestBuild.faultsJob("ops-poll"));
        assertFalse(TestBuild.fault("killDuringWrite"));
    }

    @Test
    void bothFlagsTurnTheFaultOn() {
        System.setProperty("watchtower.testBuild", "true");
        System.setProperty("watchtower.fault.job", "ops-poll");
        System.setProperty("watchtower.fault.killDuringWrite", "true");

        assertTrue(TestBuild.isOn());
        assertEquals("ops-poll", TestBuild.faultValue("job"));
        assertTrue(TestBuild.faultsJob("ops-poll"));
        assertFalse(TestBuild.faultsJob("auth-sweep"));
        assertTrue(TestBuild.fault("killDuringWrite"));
        assertFalse(TestBuild.fault("job"), "fault(key) is for true/false switches");
    }

    @Test
    void onlyTrueTurnsTheTestBuildOn() {
        System.setProperty("watchtower.testBuild", "yes");
        assertFalse(TestBuild.isOn());
        System.setProperty("watchtower.testBuild", "TRUE");
        assertTrue(TestBuild.isOn());
        System.setProperty("watchtower.testBuild", " true ");
        assertTrue(TestBuild.isOn());
    }

    @Test
    void bootWarningWhenOn() {
        System.setProperty("watchtower.testBuild", "true");

        assertEquals(Optional.of(RulebookText.say("text.common.test_build_on", RulebookText.values())),
                TestBuild.bootWarning());
        assertFalse(TestBuild.bootWarning().orElseThrow().startsWith("text.common."), "the words come from the rulebook");
    }
}
