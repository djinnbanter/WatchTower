package dev.mcstatus.watchtower.core.analyze;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CreateHintTest {

    @Test
    void contraptionSavedIsQuiet() {
        assertEquals(TechModLogClassifier.TechCategory.NONE,
                TechModLogClassifier.classify("Contraption saved").category());
        assertNull(ModErrorCategory.classify("Contraption saved"));
    }

    @Test
    void createErrorStillHints() {
        String line = "[ERROR] [create/]: Contraption collision failed";
        assertEquals(TechModLogClassifier.TechCategory.CREATE_CONTRAPTION,
                TechModLogClassifier.classify(line).category());
        ModErrorCategory.Hit hit = ModErrorCategory.classify(line);
        assertNotNull(hit);
        assertEquals(ModErrorCategory.CREATE_CONTRAPTION, hit.category());
    }

    @Test
    void kubeJsStillNeedsError() {
        assertEquals(TechModLogClassifier.TechCategory.NONE,
                TechModLogClassifier.classify("[KubeJS] loaded 12 scripts").category());
        assertEquals(TechModLogClassifier.TechCategory.KUBEJS_SCRIPT,
                TechModLogClassifier.classify("[KubeJS] error in startup script").category());
    }
}
