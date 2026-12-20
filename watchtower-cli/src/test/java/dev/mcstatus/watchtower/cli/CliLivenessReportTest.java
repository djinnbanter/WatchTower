package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.cli.ServerLiveness.Liveness;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R40 task 5: the report takes JAVA_RUNNING from the liveness probe. */
class CliLivenessReportTest {

    @TempDir
    Path server;

    @Test
    void unknownLivenessRaisesNoDownStateAndSaysSo() throws Exception {
        String facts = reportFacts(p -> Liveness.UNKNOWN);
        assertFalse(facts.contains("\"SERVER_DOWN\""), "SERVER_DOWN raised on unknown");
        assertFalse(facts.contains("\"ABNORMAL_STOP\""), "ABNORMAL_STOP raised on unknown");
        assertTrue(facts.contains("\"java_running_unknown\": true") || facts.contains("\"java_running_unknown\":true"),
                facts);
    }

    @Test
    void runningLivenessRaisesNoDownState() throws Exception {
        String facts = reportFacts(p -> Liveness.RUNNING);
        assertFalse(facts.contains("\"SERVER_DOWN\""));
        assertFalse(facts.contains("\"ABNORMAL_STOP\""));
    }

    @Test
    void stoppedLivenessStillRaisesDownState() throws Exception {
        String facts = reportFacts(p -> Liveness.STOPPED);
        // One row for one stop: the log has no clean shutdown here, so the abnormal-stop row is the one raised.
        assertTrue(facts.contains("issue.server.abnormal-stop"), "a known stop must still raise");
        assertFalse(facts.contains("issue.server.down"), "one row for one stop");
    }

    @Test
    void reportPrintsTheLivenessLine() throws Exception {
        writeLogs();
        String[] out = run(p -> Liveness.UNKNOWN);
        assertTrue(out[0].contains("Could not tell whether the server is running."), out[0]);
        String[] stopped = run(p -> Liveness.STOPPED);
        assertTrue(stopped[0].contains("Server running: no"), stopped[0]);
    }

    private String reportFacts(Function<Path, Liveness> probe) throws Exception {
        writeLogs();
        run(probe);
        Path cli = WatchtowerFiles.root(server).resolve("cli");
        try (Stream<Path> runs = Files.list(cli)) {
            Path dir = runs.findFirst().orElseThrow();
            try (Stream<Path> files = Files.list(dir)) {
                Path facts = files.filter(f -> f.getFileName().toString().startsWith(WatchtowerFiles.FACTS_PREFIX))
                        .findFirst().orElseThrow();
                return Files.readString(facts, StandardCharsets.UTF_8);
            }
        }
    }

    /** A log with activity and no clean stop: the SERVER_DOWN case, when the server is known to be stopped. */
    private void writeLogs() throws Exception {
        Path logs = Files.createDirectories(server.resolve("logs"));
        String now = java.time.ZonedDateTime.now().minusMinutes(5).format(
                java.time.format.DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss.SSS"));
        Files.writeString(logs.resolve("latest.log"), """
                [%s] [main/INFO]: Starting minecraft server version 1.21.1
                [%s] [main/INFO]: Done (3.2s)! For help, type "help"
                """.formatted(now, now), StandardCharsets.UTF_8);
    }

    /** Runs a quick report and returns {stdout, stderr}. */
    private String[] run(Function<Path, Liveness> probe) {
        PrintStream oldOut = System.out;
        PrintStream oldErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        int exit;
        try {
            exit = DrCliMain.run(new String[] {"report", "--server", server.toString(), "--preset", "quick"}, probe);
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
        assertEquals(0, exit, err.toString(StandardCharsets.UTF_8));
        return new String[] {out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8)};
    }
}
