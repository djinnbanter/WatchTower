package dev.mcstatus.watchtower.cli;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrReportPageCliTest {

    @TempDir
    Path serverDir;

    @TempDir
    Path outDir;

    @BeforeAll
    static void warmDriver() throws Exception {
        SqliteTestFixture.warmDriver();
    }

    private void seed() throws Exception {
        String now = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss.SSS"));
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        Path crashes = Files.createDirectories(serverDir.resolve("crash-reports"));
        Files.writeString(logs.resolve("latest.log"), """
                [%s] [main/INFO]: Starting minecraft server version 1.21.1
                [%s] [main/FATAL]: Mod loading has failed
                """.formatted(now, now), StandardCharsets.UTF_8);
        Files.writeString(crashes.resolve("crash-test-server.txt"), """
                ---- Minecraft Crash Report ----
                Description: Mod loading error has occurred
                java.lang.RuntimeException: Mod loading has failed
                """, StandardCharsets.UTF_8);
    }

    private record Captured(int exit, String out, String err) {
    }

    private static Captured run(String... args) {
        PrintStream oldOut = System.out;
        PrintStream oldErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        int exit;
        try {
            exit = DrCliMain.run(args);
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
        return new Captured(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @Test
    void cliPrintsReportBeforeBundle() throws Exception {
        seed();
        Path zip = outDir.resolve("bundle.zip");
        Captured r = run("dr", "--server", serverDir.toString(), "--out", zip.toString(), "--minutes", "30");
        assertEquals(0, r.exit(), r.err());
        Path page = outDir.resolve("watchtower-dr-report.html");
        assertTrue(Files.isRegularFile(page));
        List<String> lines = r.out().lines().toList();
        int done = lines.indexOf("DR report completed.");
        assertTrue(done >= 0, r.out());
        assertEquals("Report: " + page.toAbsolutePath(), lines.get(done + 1).replace("\\\\", "\\"), r.out());
        assertEquals("  Open this file first. It names the cause and the next steps.", lines.get(done + 2));
        assertTrue(lines.get(done + 3).startsWith("Bundle: "), r.out());
        assertEquals("  Upload the zip to the WatchTower DR viewer for the full logs and mod tabs.", lines.get(done + 4));
        assertFalse(r.out().contains("Upload this zip"));
    }

    @Test
    void htmlFailureStillExitsOk() throws Exception {
        seed();
        // A non-empty folder where the report file goes makes the move fail.
        Path blocker = Files.createDirectories(outDir.resolve("watchtower-dr-report.html"));
        Files.writeString(blocker.resolve("x"), "x");
        Path zip = outDir.resolve("bundle.zip");
        Captured r = run("dr", "--server", serverDir.toString(), "--out", zip.toString(), "--minutes", "30");
        assertEquals(0, r.exit(), r.err());
        assertTrue(Files.isRegularFile(zip));
        long warnings = r.out().lines().filter(l -> l.startsWith("Warning: the HTML report")).count();
        assertEquals(1, warnings, r.out());
        assertFalse(r.out().contains("Report: "), r.out());
    }
}
