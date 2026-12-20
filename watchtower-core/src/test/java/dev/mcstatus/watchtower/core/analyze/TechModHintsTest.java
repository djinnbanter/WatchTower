package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pins the three hint cards word for word (R8 task 13a moved the sentences to rulebook/text/advice.yaml). */
class TechModHintsTest {

    @Test
    void kubejsCard() {
        TechModHints.HintCard c = TechModHints.kubejsScript(limits());
        assertEquals("kubejs_script", c.id());
        assertEquals("KubeJS script error", c.title());
        assertEquals("KubeJS logged a script error — usually a syntax or missing-item problem in server_scripts.",
                c.summary());
        assertEquals(List.of(
                "Open `kubejs/server_scripts/` and check the file named in the log line.",
                "Fix syntax errors or wrong item IDs, then `/reload` or restart.",
                "Compare with a known-good pack if the script was added recently."), c.fixSteps());
        assertEquals("https://kubejs.com/wiki", c.docUrl());
    }

    @Test
    void createCard() {
        TechModHints.HintCard c = TechModHints.createContraption(limits());
        assertEquals("create_contraption", c.id());
        assertEquals("Create contraption issue", c.title());
        assertEquals("Create logged a contraption/collision error — often a stuck or oversized build.", c.summary());
        assertEquals(List.of(
                "Back up the world first. If the crash names ContraptionCollider, update Create or install a fix for your Create version.",
                "Reduce stress or split the contraption into smaller sections.",
                "Check for entities/items jamming glue or mechanical bearings."), c.fixSteps());
    }

    @Test
    void ae2Card() {
        TechModHints.HintCard c = TechModHints.ae2Grid(limits());
        assertEquals("ae2_grid", c.id());
        assertEquals("AE2 grid issue", c.title());
        assertEquals("Applied Energistics logged a channel, power, or grid error.", c.summary());
        assertEquals(List.of(
                "Ensure the ME controller has power and enough channels for connected devices.",
                "Check for subnetworks without a controller or overloaded dense cables.",
                "Update AE2 and companion mods to matching pack versions."), c.fixSteps());
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
