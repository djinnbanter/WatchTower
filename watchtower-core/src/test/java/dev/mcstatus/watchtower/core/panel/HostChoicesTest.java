package dev.mcstatus.watchtower.core.panel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.config.ConfKeys;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class HostChoicesTest {

    private static PanelInfo detected(String id) {
        return new PanelInfo(id, null, false, false, false);
    }

    @Test
    void listIsInTheAgreedOrder() {
        List<String> ids = HostChoices.all().stream().map(HostChoices.Entry::id).toList();
        assertEquals(List.of(
                "amp", "crafty", "pterodactyl", "pelican", "pufferpanel", "mcsmanager", "mineos", "multicraft",
                "discopanel", "tcadmin", "wisp", "docker",
                "apex", "bisect", "bloom", "shockbyte", "pebblehost", "sparked", "mcprohosting", "ggservers", "akliz",
                "nodecraft", "serverminer", "berrybyte", "winternode", "godlike", "exaroton",
                "self", "other-host"), ids);
        assertEquals(new HashSet<>(ids).size(), ids.size(), "ids are unique");
    }

    @Test
    void kindsMatchTheGroups() {
        assertEquals("panel", HostChoices.byId("pterodactyl").kind());
        assertEquals("panel", HostChoices.byId("docker").kind());
        assertEquals("host", HostChoices.byId("shockbyte").kind());
        assertEquals("host", HostChoices.byId("exaroton").kind());
        assertEquals("none", HostChoices.byId("self").kind());
        assertEquals("host", HostChoices.byId("other-host").kind());
        assertEquals("CubeCoders AMP", HostChoices.byId("amp").name());
        assertEquals("Crafty Controller", HostChoices.byId("crafty").name());
        assertNull(HostChoices.byId("aternos"), "Aternos is left out on purpose");
    }

    @Test
    void validityIsTheListOnly() {
        assertTrue(HostChoices.isValid("amp"));
        assertTrue(HostChoices.isValid("other-host"));
        assertFalse(HostChoices.isValid("auto"));
        assertFalse(HostChoices.isValid("AMP"));
        assertFalse(HostChoices.isValid(""));
        assertFalse(HostChoices.isValid(null));
        assertFalse(HostChoices.isValid("aternos"));
    }

    @Test
    void everyDetectableIdFindsAHomeOrIsUnknown() {
        Set<String> detectable = Set.of("crafty", "pterodactyl", "pelican", "bloom", "pufferpanel", "mcsmanager",
                "amp", "multicraft", "mineos", "discopanel", "docker", "tcadmin", "wisp", "pebblehost");
        for (String id : detectable) {
            HostChoices.Resolved r = HostChoices.resolve("auto", detected(id));
            assertEquals(id, r.id(), id);
            assertEquals("detected", r.source());
        }
    }

    @Test
    void bloomAndPebblehostAreHostsOthersArePanels() {
        assertEquals("host", HostChoices.resolve("auto", detected("bloom")).kind());
        assertEquals("host", HostChoices.resolve("auto", detected("pebblehost")).kind());
        assertEquals("panel", HostChoices.resolve("auto", detected("pterodactyl")).kind());
        assertEquals("panel", HostChoices.resolve("auto", detected("docker")).kind());
    }

    @Test
    void noneIsSelfAndUnknownStaysUnknown() {
        HostChoices.Resolved self = HostChoices.resolve("auto", detected("none"));
        assertEquals("self", self.id());
        assertEquals("none", self.kind());
        assertEquals("detected", self.source());
        assertNull(HostChoices.resolve("auto", detected("unknown")));
        assertNull(HostChoices.resolve("auto", null));
        assertNull(HostChoices.resolve(null, detected("unknown")));
        assertNull(HostChoices.resolve("auto", detected("some-new-panel")));
    }

    @Test
    void theOwnersChoiceWinsOverDetection() {
        HostChoices.Resolved r = HostChoices.resolve("shockbyte", detected("pterodactyl"));
        assertEquals("shockbyte", r.id());
        assertEquals("host", r.kind());
        assertEquals("Shockbyte", r.name());
        assertEquals("owner", r.source());
        // The owner can name a setup even when nothing was detected.
        assertEquals("owner", HostChoices.resolve("amp", detected("unknown")).source());
        assertEquals("owner", HostChoices.resolve("self", null).source());
    }

    @Test
    void anInvalidChoiceReadsAsAuto() {
        assertEquals("pterodactyl", HostChoices.resolve("aternos", detected("pterodactyl")).id());
        assertEquals("detected", HostChoices.resolve("aternos", detected("pterodactyl")).source());
        assertEquals("self", HostChoices.resolve("", detected("none")).id());
        assertEquals("self", HostChoices.resolve("  ", detected("none")).id());
        assertNull(HostChoices.resolve("nonsense", detected("unknown")));
        assertEquals("amp", HostChoices.normalizeChoice(" AMP "));
        assertEquals("auto", HostChoices.normalizeChoice(null));
    }

    @Test
    void resolvingDoesNotChangeTheDetectedPanel() {
        PanelInfo p = new PanelInfo("pterodactyl", "/srv/wings", true, true, true);
        HostChoices.resolve("shockbyte", p);
        assertEquals("pterodactyl", p.panelId());
        assertTrue(p.hasPanelDaemon());
    }

    @Test
    void confKeyDefaultsToAuto() {
        assertEquals("HOST_CHOICE", ConfKeys.HOST_CHOICE.name());
        assertEquals("auto", ConfKeys.HOST_CHOICE.defaultValue());
    }
}
