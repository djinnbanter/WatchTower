package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Fix round 2: the "Currently, X is ..." line of a dependency message is read through the rulebook item. */
class DependencyStateLineTest {

    @Test
    void stateLineOnItsOwnLineGivesTheInstalledVersion() {
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(
                "Mod create requires flywheel 1.0.0 or above\nCurrently, flywheel is 0.11.3\nmore text", null);
        assertNotNull(c);
        assertEquals("0.11.3", c.details().get("installed_version").getAsString());
    }

    @Test
    void notInstalledGivesNoVersion() {
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(
                "Mod create requires flywheel 1.0.0 or above\nCurrently, flywheel is not installed", null);
        assertNotNull(c);
        assertTrue(c.details().get("installed_version").isJsonNull());
    }

    @Test
    void noStateLineLeavesTheVersionUnknown() {
        CrashClassifier.Classification c = CrashClassifier.classifyMissingDependency(
                "Mod create requires flywheel 1.0.0 or above", null);
        assertNotNull(c);
        assertTrue(!c.details().has("installed_version"));
    }

    @Test
    void continuationWordsComeFromTheRulebook() {
        ModErrorPatterns p = ModErrorPatterns.active();
        assertTrue(p.isDependencyContinuation("[x/ERROR] [create/]: Currently, flywheel is 0.11.3"));
        assertTrue(!p.isDependencyContinuation("[x/ERROR] [create/]: flywheel is 0.11.3"));
    }
}
