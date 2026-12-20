package dev.mcstatus.watchtower.core.panel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class HostMemoryStepsTest {

    private static HostChoices.Resolved of(String id) {
        HostChoices.Entry e = HostChoices.byId(id);
        return new HostChoices.Resolved(e.id(), e.kind(), e.name(), "owner");
    }

    @Test
    void everyEntryGivesRealSteps() {
        for (HostChoices.Entry e : HostChoices.all()) {
            List<String> steps = HostMemorySteps.forHost(of(e.id()));
            if ("self".equals(e.id())) {
                assertTrue(steps.isEmpty(), "self gets no lines");
                continue;
            }
            assertFalse(steps.isEmpty(), e.id());
            assertTrue(steps.size() <= HostMemorySteps.MAX_LINES, e.id());
            for (String s : steps) {
                assertFalse(s.matches("(?is).*\\b(raise|lower|increase|decrease|reduce)\\b.*"),
                        e.id() + " tells the reader which way to move a setting: " + s);
                assertFalse(s.isBlank(), e.id());
                assertFalse(s.startsWith("text.host."), e.id() + " read a missing text id: " + s);
                assertFalse(s.contains("{") || s.contains("}"), e.id() + " left a brace: " + s);
                assertFalse(s.contains("—") || s.contains("–"), e.id() + " has a dash: " + s);
                assertFalse(s.contains("Watchtower"), e.id() + " spells the name wrong: " + s);
            }
        }
        assertFalse(HostMemorySteps.forHost(null).isEmpty());
    }

    @Test
    void onlyCheckedSetupsHaveTheirOwnSteps() {
        for (String id : List.of("pterodactyl", "pelican", "amp", "docker", "multicraft", "crafty", "shockbyte",
                "exaroton", "winternode", "berrybyte")) {
            assertTrue(HostMemorySteps.hasOwnSteps(id), id);
        }
        for (String id : List.of("apex", "bisect", "sparked", "pufferpanel", "bloom", "other-host", "unknown", "self", "")) {
            assertFalse(HostMemorySteps.hasOwnSteps(id), id);
        }
    }

    @Test
    void aRentedHostSaysMemoryComesWithThePlanFirst() {
        // exaroton's memory page was not read, so its first line only points to support.
        assertTrue(HostMemorySteps.forHost(of("exaroton")).get(0).startsWith("Ask exaroton support"));
        for (String id : List.of("shockbyte", "winternode", "berrybyte")) {
            String first = HostMemorySteps.forHost(of(id)).get(0);
            assertTrue(first.startsWith("Memory comes with your "), id + ": " + first);
            assertTrue(first.contains("support"), id + ": " + first);
        }
        String generic = HostMemorySteps.forHost(of("apex")).get(0);
        assertEquals("Memory comes with your plan at Apex Hosting, so a bigger plan or Apex Hosting support is how to get more.", generic);
    }

    @Test
    void otherHostHasItsOwnWordsWithNoBrandSlot() {
        List<String> steps = HostMemorySteps.forHost(of("other-host"));
        assertEquals(2, steps.size());
        for (String s : steps) {
            assertFalse(s.contains("Another host"), s);
            assertFalse(s.contains("not listed"), s);
        }
        assertTrue(steps.get(0).startsWith("Memory comes with your hosting plan"), steps.get(0));
        assertTrue(steps.get(1).contains("your host's support"), steps.get(1));
    }

    @Test
    void panelsKeepTheirCaveats() {
        String amp = String.join(" ", HostMemorySteps.forHost(of("amp")));
        assertTrue(amp.contains("-Xms and -Xmx") && amp.contains("adds those itself"));
        String ptero = String.join(" ", HostMemorySteps.forHost(of("pterodactyl")));
        assertTrue(ptero.contains("Allocated Memory") && ptero.contains("If you use the stock Forge egg"));
        String docker = String.join(" ", HostMemorySteps.forHost(of("docker")));
        assertTrue(docker.contains("25 percent"));
        String pelican = String.join(" ", HostMemorySteps.forHost(of("pelican")));
        assertTrue(pelican.contains("overhead"));
        String multi = String.join(" ", HostMemorySteps.forHost(of("multicraft")));
        assertTrue(multi.contains("Owner set Server Memory"));
        String shock = String.join(" ", HostMemorySteps.forHost(of("shockbyte")));
        assertTrue(shock.contains("locks memory flags"));
    }

    @Test
    void panelWithoutCheckedPathsGetsGenericPanelSteps() {
        List<String> steps = HostMemorySteps.forHost(of("pufferpanel"));
        assertEquals(3, steps.size());
        assertTrue(steps.get(2).contains("has not confirmed that path"));
    }

    @Test
    void unknownSetupGetsUnknownSteps() {
        List<String> steps = HostMemorySteps.forHost(null);
        assertEquals(1, steps.size());
        assertTrue(steps.get(0).startsWith("WatchTower could not tell where this server runs"));
        assertEquals(String.join("\n", steps), HostMemorySteps.joined(null));
        assertEquals(String.join("\n", steps), HostMemorySteps.joined("", "", ""));
        assertEquals(String.join("\n", steps), HostMemorySteps.joined("not-a-setup", "host", "X"));
    }

    @Test
    void joinedFromReportMetaUsesTheNameAndEntry() {
        String s = HostMemorySteps.joined("apex", "host", "Apex Hosting");
        assertTrue(s.startsWith("Memory comes with your plan at Apex Hosting"));
        assertEquals(2, s.split("\n").length);
        assertEquals("", HostMemorySteps.joined("self", "none", ""));
    }

    @Test
    void appendDropsRepeatsOnNormalisedTextAndStopsAtThree() {
        List<String> base = List.of("Restart the server.", "Keep the heap below the limit");
        List<String> host = List.of("restart the SERVER", "Keep the heap  below the limit.", "One.", "Two.", "Three.", "Four.");
        List<String> out = HostMemorySteps.appendTo(base, host);
        assertEquals(List.of("Restart the server.", "Keep the heap below the limit", "One.", "Two.", "Three."), out);
        // The same line twice in the host lines counts once.
        assertEquals(List.of("A.", "B."), HostMemorySteps.appendTo(List.of(), List.of("A.", "a", "B.")));
        assertEquals(base, HostMemorySteps.appendTo(base, List.of()));
        assertEquals(base, HostMemorySteps.appendTo(base, null));
    }

    @Test
    void realHostLinesAreCappedAtThreeForEveryEntry() {
        for (HostChoices.Entry e : HostChoices.all()) {
            List<String> out = HostMemorySteps.appendTo(List.of("Own step."), HostMemorySteps.forHost(of(e.id())));
            assertTrue(out.size() - 1 <= HostMemorySteps.MAX_LINES, e.id());
        }
    }
}
