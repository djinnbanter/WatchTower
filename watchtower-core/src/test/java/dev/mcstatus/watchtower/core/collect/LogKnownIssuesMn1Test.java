package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** MN1 task 6: a known-issue row names a mod only when it is installed; a frame names the mod of a client-class line. */
class LogKnownIssuesMn1Test {

    private static final String CLIENT_LINE =
            "[12:00:00] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen"
                    + " for invalid dist DEDICATED_SERVER";
    private static final String DATED_CLIENT_LINE =
            "[29Nov2026 12:00:00.000] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen"
                    + " for invalid dist DEDICATED_SERVER";
    private static final String FRAMEWORK_FRAME = "\tat net.neoforged.fml.loading.Something.load(Something.java:1)";
    private static final String TRANSFORMER_FRAME =
            "\tat TRANSFORMER/examplemod@1.0/com.examplemod.client.Hud.<clinit>(Hud.java:3)";

    private static List<LogKnownIssues.Hit> run(Set<String> installed, List<String> lines) {
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(installed);
        List<LogKnownIssues.Hit> hits = new ArrayList<>();
        for (String l : lines) {
            hits.addAll(scan.line(l));
        }
        hits.addAll(scan.finish());
        return hits;
    }

    private static JsonObject rowOf(LogKnownIssues.Hit hit) {
        List<JsonObject> rows = new ArrayList<>();
        new LogKnownIssues.Rows(rows, new HashSet<>()).add(List.of(hit), null);
        return rows.get(0);
    }

    @Test
    void clientOnServerNamesModFromFrame() {
        List<LogKnownIssues.Hit> hits = run(Set.of("examplemod"), List.of(CLIENT_LINE, FRAMEWORK_FRAME,
                "\tat com.examplemod.client.Hud.<clinit>(Hud.java:3)"));
        assertEquals(1, hits.size());
        assertEquals("client-on-server", hits.get(0).id());
        assertEquals("examplemod", hits.get(0).mod());
        assertEquals("examplemod", rowOf(hits.get(0)).get("mod_id").getAsString());
    }

    // Fix round 1 item 4: a frame that points at no installed mod makes no row that did not exist before frames were read.
    @Test
    void frameModNotInstalledGivesNoRow() {
        List<LogKnownIssues.Hit> hits = run(Set.of("othermod"), List.of(CLIENT_LINE, FRAMEWORK_FRAME,
                "	at com.examplemod.client.Hud.<clinit>(Hud.java:3)"));
        assertEquals(0, hits.size());
    }

    // A frame that resolves to nothing keeps the wait open, so a later transformer id in the same record still names the mod.
    @Test
    void unresolvedFrameDoesNotBeatALaterTransformerId() {
        List<LogKnownIssues.Hit> hits = run(Set.of("examplemod", "othermod"), List.of(CLIENT_LINE,
                "	at com.unknownvendor.client.Hud.<clinit>(Hud.java:3)",
                "	at com.examplemod.othermod.Hud.<clinit>(Hud.java:3)",
                TRANSFORMER_FRAME));
        assertEquals(1, hits.size());
        assertEquals("examplemod", hits.get(0).mod());
    }

    // Fix round 1 item 2: the frame of a client line is read only inside the record that holds the line.
    @Test
    void frameOfALaterRecordNamesNoMod() {
        List<LogKnownIssues.Hit> hits = run(Set.of("othermod"), List.of(DATED_CLIENT_LINE,
                "[29Nov2026 12:00:01.000] [Server thread/ERROR]: something else broke",
                "	at com.othermod.client.Hud.<clinit>(Hud.java:3)"));
        assertTrue(hits.stream().noneMatch(h -> h.mod() != null), "no mod named: " + hits);
        assertEquals(0, hits.size());
    }

    @Test
    void frameInTheSameRecordStillNamesTheMod() {
        List<LogKnownIssues.Hit> hits = run(Set.of("othermod"), List.of(DATED_CLIENT_LINE,
                "	at com.othermod.client.Hud.<clinit>(Hud.java:3)"));
        assertEquals("othermod", hits.get(0).mod());
    }

    // The record that closes a wait is remembered across polls.
    @Test
    void closedRecordSurvivesAPollBoundary() {
        LogKnownIssues.Scan first = LogKnownIssues.builtin().newScan(Set.of("othermod"));
        first.line(DATED_CLIENT_LINE);
        first.line("[29Nov2026 12:00:01.000] [Server thread/ERROR]: something else broke");
        LogKnownIssues.Scan second = LogKnownIssues.resume(LogKnownIssues.builtin(), first.pendingState(), Set.of("othermod"));
        List<LogKnownIssues.Hit> hits = new ArrayList<>(second.line("	at com.othermod.client.Hud.<clinit>(Hud.java:3)"));
        hits.addAll(second.finish());
        assertEquals(0, hits.size());
    }

    // Fix round 1 item 6: a frame past the 40-line window is too late.
    @Test
    void frameAfterTheWindowNamesNoMod() {
        List<String> lines = new ArrayList<>();
        lines.add(CLIENT_LINE);
        for (int i = 0; i < LogKnownIssues.NEAR_LINES; i++) {
            lines.add("	at java.base/java.lang.Thread.run(Thread.java:" + i + ")");
        }
        lines.add("	at com.examplemod.client.Hud.<clinit>(Hud.java:3)");
        assertEquals(0, run(Set.of("examplemod"), lines).size());
    }

    // Fix round 1 item 6: the frame is kept in the saved state even while an earlier item still blocks the row.
    @Test
    void nearFrameIsSavedAndRestoredWhileAnEarlierItemBlocks() {
        LogKnownIssues.Scan first = LogKnownIssues.builtin().newScan(Set.of("examplemod"));
        first.line(CLIENT_LINE);
        first.line("	at com.examplemod.client.Hud.<clinit>(Hud.java:3)");
        JsonObject state = first.pendingState();
        assertTrue(state.toString().contains("\"near_frame\""), state.toString());
        LogKnownIssues.Scan second = LogKnownIssues.resume(LogKnownIssues.builtin(),
                com.google.gson.JsonParser.parseString(state.toString()).getAsJsonObject(), Set.of("examplemod"));
        List<LogKnownIssues.Hit> hits = second.finish();
        assertEquals(1, hits.size());
        assertEquals("examplemod", hits.get(0).mod());
    }

    // Fix round 1 item 8: prose that says "at" before a word and a bracket is not a stack frame.
    @Test
    void proseWithAtIsNotAFrame() {
        LogKnownIssues.Near near = LogKnownIssues.builtin().nearOfItem("client-on-server",
                "[29Nov2026 12:00:02.000] [main/ERROR]: failed at com.examplemod.Thing.run( for reasons", Set.of("examplemod"));
        assertFalse(near.matched());
        assertTrue(LogKnownIssues.builtin().nearOfItem("client-on-server",
                "	at com.examplemod.Thing.run(Thing.java:1)", Set.of("examplemod")).matched());
    }

    @Test
    void capturedIdNotInstalledIsDropped() {
        List<LogKnownIssues.Hit> hits = run(Set.of("othermod"), List.of(CLIENT_LINE, TRANSFORMER_FRAME));
        assertEquals(1, hits.size());
        assertNull(hits.get(0).mod());
        assertFalse(rowOf(hits.get(0)).has("mod_id"));
    }

    @Test
    void capturedIdInstalledIsKept() {
        List<LogKnownIssues.Hit> hits = run(Set.of("examplemod"), List.of(CLIENT_LINE, TRANSFORMER_FRAME));
        assertEquals("examplemod", hits.get(0).mod());
    }

    // Review focus 2: no installed set known, so an explicit capture stays as it is today.
    @Test
    void capturedIdKeptWithNoInstalledSet() {
        assertEquals("examplemod", run(null, List.of(CLIENT_LINE, TRANSFORMER_FRAME)).get(0).mod());
        assertEquals("examplemod", run(Set.of(), List.of(CLIENT_LINE, TRANSFORMER_FRAME)).get(0).mod());
    }

    // With no set a plain frame names nothing and does not end the wait, so a later transformer id still counts.
    @Test
    void plainFrameIgnoredWithNoInstalledSet() {
        List<LogKnownIssues.Hit> hits = run(null, List.of(CLIENT_LINE,
                "\tat com.othermod.client.Hud.<clinit>(Hud.java:3)", TRANSFORMER_FRAME));
        assertEquals("examplemod", hits.get(0).mod());
    }

    @Test
    void frameWithTwoInstalledModsNamesNone() {
        LogKnownIssues.Near near = LogKnownIssues.builtin().nearOfItem("client-on-server",
                "	at com.examplemod.othermod.Hud.<clinit>(Hud.java:3)", Set.of("examplemod", "othermod"));
        assertFalse(near.matched(), "an ambiguous frame ends nothing");
        assertNull(near.mod());
    }

    @Test
    void pendingStateKeepsTheFrameForALaterPoll() {
        LogKnownIssues.Scan first = LogKnownIssues.builtin().newScan(Set.of("examplemod"));
        first.line(CLIENT_LINE);
        JsonObject state = first.pendingState();
        LogKnownIssues.Scan second = LogKnownIssues.resume(LogKnownIssues.builtin(), state, Set.of("examplemod"));
        List<LogKnownIssues.Hit> hits = new ArrayList<>(second.line("\tat com.examplemod.client.Hud.<clinit>(Hud.java:3)"));
        // The mysticalag item shares the client line and sits first, so the row settles when the window ends.
        hits.addAll(second.finish());
        assertEquals("examplemod", hits.get(0).mod());
    }
}
