package dev.mcstatus.watchtower.cli;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.FindingsState;
import dev.mcstatus.watchtower.core.findings.FindingSet;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.rulebook.Text;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * G16 boot finding: after a clean stop the bundle's facts carry the server-down row, but the terminal Issues
 * list left it out. The terminal must list the server row the facts carry, and only one of the two stop rows.
 */
class CliServerRowPrintTest {

    private static final String DOWN_TEXT = "Minecraft Java process is not running but logs show activity";
    private static final String ABNORMAL_TEXT = "Logs stopped without a clean shutdown message.";

    @TempDir
    Path work;

    @BeforeEach
    void noHostReads() {
        HostLeakFixture.install();
        HostLeakFixture.isolate();
    }

    @AfterEach
    void hostReadsBack() {
        HostLeakFixture.restore();
    }

    @Test
    void cleanStopPrintsTheServerDownRowAndNotTheAbnormalStop() throws Exception {
        String printed = drOutput(true);
        // ef263f68 made the clean-stop "server down" rule a warning: the server was stopped on purpose, so it is not critical.
        assertTrue(printed.contains("[warning]"), printed);
        assertTrue(printed.contains(DOWN_TEXT), "server down row missing from the Issues list:\n" + printed);
        assertFalse(printed.contains(ABNORMAL_TEXT), printed);
        assertFalse(printed.contains("without a clean shutdown"), printed);
    }

    @Test
    void stopWithoutCleanShutdownPrintsAbnormalStopAndNotDown() throws Exception {
        String printed = drOutput(false);
        assertTrue(printed.contains(ABNORMAL_TEXT), "abnormal stop row missing from the Issues list:\n" + printed);
        assertFalse(printed.contains(DOWN_TEXT), printed);
    }

    @Test
    void checkedListHoldsEveryFactsRowOnceAndTheFactsRowWins() {
        Finding stale = new Finding("issue.log.stale", "issues", 100, Map.of("severity", "warning"),
                new Text("Server log looks stale", "The process may have stopped writing.", "", List.of()), Map.of(),
                Source.BUILTIN, "x", Map.of());
        Finding backup = new Finding("issue.backup.not-found", "issues", 100, Map.of("severity", "info"),
                new Text("No backup found", "live wording", "", List.of()), Map.of(), Source.BUILTIN, "x", Map.of());
        JsonObject facts = JsonParser.parseString(
                "{\"issues\":[{\"id\":\"issue.server.down\",\"severity\":\"critical\",\"message\":\"" + DOWN_TEXT + ".\"},"
                        + "{\"id\":\"issue.server.crash-loop\",\"severity\":\"critical\",\"message\":\"Three starts failed in an hour.\"},"
                        + "{\"id\":\"issue.backup.not-found\",\"severity\":\"warning\",\"message\":\"No external backup heartbeat received yet.\"}]}").getAsJsonObject();

        String text = print(new FindingSet(null, List.of(stale, backup), null, null, null, null), facts);

        assertTrue(text.contains("Issues (4):"), text);
        assertTrue(text.contains("  - [critical] " + DOWN_TEXT), text);
        assertTrue(text.contains("  - [critical] Three starts failed in an hour."), "non-server report row missing: " + text);
        assertTrue(text.contains("  - [warning] No external backup heartbeat received yet."), text);
        assertFalse(text.contains("live wording"), "the live row must give way to the facts row: " + text);
        assertEquals(1, text.split("No external backup", -1).length - 1, text);
    }

    @Test
    void notCheckedKeepsItsLineAndStillListsEveryFactsRow() {
        JsonObject facts = JsonParser.parseString(
                "{\"issues\":[{\"id\":\"issue.server.crash-loop\",\"severity\":\"critical\",\"message\":\"Three starts failed in an hour.\"}]}").getAsJsonObject();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CliFindings.print(new PrintStream(bytes, true, StandardCharsets.UTF_8), new FindingSet(null, null, null, null, null, null),
                FindingsState.ISSUES_NOT_CHECKED, facts);
        String text = bytes.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("Issues: not checked"), text);
        assertTrue(text.contains("  - [critical] Three starts failed in an hour."), text);
    }

    private static String print(FindingSet set, JsonObject facts) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CliFindings.print(new PrintStream(bytes, true, StandardCharsets.UTF_8), set, FindingsState.CHECKED, facts);
        return bytes.toString(StandardCharsets.UTF_8);
    }

    private String drOutput(boolean cleanStop) throws Exception {
        Path server = Files.createDirectories(work.resolve(cleanStop ? "clean" : "abnormal"));
        Path logs = Files.createDirectories(server.resolve("logs"));
        String t = ZonedDateTime.now().minusMinutes(5).format(DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss.SSS"));
        StringBuilder log = new StringBuilder();
        log.append("[").append(t).append("] [main/INFO]: Starting minecraft server version 1.21.1\n");
        log.append("[").append(t).append("] [Server thread/INFO]: Done (3.2s)! For help, type \"help\"\n");
        if (cleanStop) {
            log.append("[").append(t).append("] [Server thread/INFO]: Stopping server\n");
        }
        Files.writeString(logs.resolve("latest.log"), log.toString(), StandardCharsets.UTF_8);

        Path zip = work.resolve(server.getFileName() + ".zip");
        PrintStream oldOut = System.out;
        PrintStream oldErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        int exit;
        try {
            exit = DrCliMain.run(new String[] {"dr", "--server", server.toString(), "--out", zip.toString(),
                    "--minutes", "1440"}, p -> ServerLiveness.Liveness.STOPPED);
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
        assertEquals(0, exit, err.toString(StandardCharsets.UTF_8));
        return out.toString(StandardCharsets.UTF_8);
    }
}
