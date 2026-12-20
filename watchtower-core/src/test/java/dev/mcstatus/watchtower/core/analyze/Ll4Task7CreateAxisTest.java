package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** LL4 task 7, patch 14: the Create null-axis collider crash has its own text. */
class Ll4Task7CreateAxisTest {

    private static final String AXIS_NPE = "java.lang.NullPointerException: Cannot invoke "
            + "\"com.simibubi.create.content.contraptions.ContraptionCollision.mf()\" because \"mf.axis\" is null\n"
            + "\tat TRANSFORMER/create@6.0.10/com.simibubi.create.content.contraptions.ContraptionCollision.tick(X.java:42)";
    private static final String OTHER_CONTRAPTION = "java.lang.IllegalStateException: stuck\n"
            + "\tat TRANSFORMER/create@6.0.10/com.simibubi.create.content.contraptions.ControlledContraptionEntity.tick(X.java:8)";

    private static CrashClassifier.ClassifyContext ctx(String createVersion) {
        JsonArray mods = new JsonArray();
        JsonObject m = new JsonObject();
        m.addProperty("id", "create");
        m.addProperty("version", createVersion);
        mods.add(m);
        return new CrashClassifier.ClassifyContext(mods, null, false);
    }

    private static JsonObject details(String scan) {
        return CrashClassifier.enrichModRuntimeDetailsForTest(scan, "create", null);
    }

    private static String hints(String scan, String version) {
        return CrashClassifier.hintsMod("create", "", details(scan), ctx(version), scan).toString();
    }

    @Test
    void nullAxisGetsItsOwnText() {
        String h = hints(AXIS_NPE, "6.0.10");
        assertTrue(h.contains("Create 6.0.10 can crash when a moving structure hits a block at its own centre. "
                + "There is no fixed Create for this yet."), h);
        assertTrue(h.contains("Back up the server first. Then either add the server-side mod Create OBB Collision "
                + "Crash Fix, or go back to Create 6.0.9 (world compatibility not checked)."), h);
        assertFalse(h.contains("break it to stop the stuck assembly"), h);
        assertFalse(h.contains("known contraption collision NPE"), h);
    }

    @Test
    void otherVersionDoesNotClaimTheFixIsMadeForIt() {
        String h = hints(AXIS_NPE, "6.0.11");
        assertTrue(h.contains("reported on Create 6.0.10"), h);
        assertFalse(h.contains("There is no fixed Create for this yet"), h);
        assertTrue(h.contains("Back up the server first."), h);
    }

    @Test
    void narrativeDoesNotTellOwnerToBreakTheAssembly() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", AXIS_NPE.substring(0, AXIS_NPE.indexOf('\n')));
        crash.addProperty("description", "Exception ticking world");
        crash.addProperty("primary_mod_id", "create");
        crash.addProperty("stack", AXIS_NPE.substring(AXIS_NPE.indexOf('\n') + 1));
        String plain = CrashNarrator.narrate(crash, new JsonArray()).plainEnglish();
        assertTrue(plain.contains("hit a block at its own centre"), plain);
        assertFalse(plain.contains("stuck assembly"), plain);
    }

    @Test
    void otherContraptionCrashKeepsTheOldSteps() {
        assertEquals(null, details(OTHER_CONTRAPTION).get("collider_null_axis"));
        String h = hints(OTHER_CONTRAPTION, "6.0.10");
        assertTrue(h.contains("Back up the world first. Then find the contraption controller or bearing and break it to stop the stuck assembly, so the world can load."), h);
        assertFalse(h.contains("Create OBB Collision Crash Fix"), h);
    }

    @Test
    void unknownVersionUsesTheOtherText() {
        String h = CrashClassifier.hintsMod("create", "", details(AXIS_NPE), CrashClassifier.ClassifyContext.empty(), AXIS_NPE).toString();
        assertTrue(h.contains("reported on Create 6.0.10"), h);
        assertFalse(h.contains("There is no fixed Create for this yet"), h);
        assertFalse(h.contains("made for 6.0.10"), h);
    }
}
