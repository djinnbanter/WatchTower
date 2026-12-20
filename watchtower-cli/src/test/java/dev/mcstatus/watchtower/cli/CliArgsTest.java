package dev.mcstatus.watchtower.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CliArgsTest {

    @TempDir
    Path server;

    private static CliArgs spec() {
        return CliArgs.spec("report")
                .flag("--server", true, "Server folder")
                .flag("--lookback", true, "Hours")
                .flag("--incremental", false, "Force incremental")
                .positional("query")
                .build();
    }

    @Test
    void exitCodeConstantsMatchTheSpecTable() {
        assertEquals(0, CliExit.OK);
        assertEquals(1, CliExit.FAILED);
        assertEquals(2, CliExit.USAGE);
        assertEquals(3, CliExit.SERVER_STATE);
    }

    @Test
    void parsesFlagsValuesAndPositionals() {
        CliArgs.Parsed p = spec().parse(new String[] {"Foo", "--server", "/srv", "--incremental", "--lookback", "24"});
        assertEquals("/srv", p.value("--server"));
        assertTrue(p.has("--incremental"));
        assertEquals(24, p.integer("--lookback"));
        assertEquals(List.of("Foo"), p.positionals());
        assertFalse(p.help());
        assertNull(p.value("--missing-flag"));
    }

    @Test
    void helpIsRecognised() {
        assertTrue(spec().parse(new String[] {"--help"}).help());
        assertTrue(spec().parse(new String[] {"-h"}).help());
    }

    @Test
    void unknownFlagThrowsWithItsName() {
        CliUsageException e = assertThrows(CliUsageException.class,
                () -> spec().parse(new String[] {"--lookbak", "24"}));
        assertEquals("Unknown flag: --lookbak", e.getMessage());
    }

    @Test
    void missingValueThrows() {
        CliUsageException e = assertThrows(CliUsageException.class,
                () -> spec().parse(new String[] {"--server"}));
        assertTrue(e.getMessage().contains("--server"), e.getMessage());
    }

    @Test
    void badNumberAndRangeThrow() {
        CliArgs.Parsed p = spec().parse(new String[] {"--lookback", "abc"});
        assertTrue(assertThrows(CliUsageException.class, () -> p.integer("--lookback")).getMessage()
                .contains("--lookback"));
        CliArgs.Parsed low = spec().parse(new String[] {"--lookback", "0"});
        assertThrows(CliUsageException.class, () -> low.integer("--lookback", 1, 720));
    }

    @Test
    void extraPositionalWithoutSlotThrows() {
        CliArgs noPos = CliArgs.spec("x").flag("--server", true, "s").build();
        assertThrows(CliUsageException.class, () -> noPos.parse(new String[] {"stray"}));
    }

    // ---- through DrCliMain: the exit code and the message ----

    @Test
    void unknownFlagIsUsage() {
        Captured r = run("report", "--server", server.toString(), "--lookbak", "24");
        assertEquals(2, r.exit(), r.err());
        assertTrue(r.err().contains("Unknown flag: --lookbak"), r.err());

        Captured dr = run("dr", "--server", server.toString(), "--minutse", "5");
        assertEquals(2, dr.exit(), dr.err());
        assertTrue(dr.err().contains("Unknown flag: --minutse"), dr.err());

        Captured f = run("forensics", "find-class", "com.example.X", "--server", server.toString(), "--modee", "x");
        assertEquals(2, f.exit(), f.err());
        assertTrue(f.err().contains("Unknown flag: --modee"), f.err());
    }

    @Test
    void missingValueIsUsage() {
        assertEquals(2, run("report", "--server").exit());
        assertEquals(2, run("dr", "--out").exit());
        assertEquals(2, run("forensics", "find-class", "X", "--server").exit());
    }

    @Test
    void badNumberIsUsage() {
        assertEquals(2, run("report", "--server", server.toString(), "--lookback", "abc").exit());
        assertEquals(2, run("dr", "--server", server.toString(), "--minutes", "abc").exit());
        assertEquals(2, run("dr", "--server", server.toString(), "--minutes", "0").exit());
    }

    @Test
    void helpExitsZero() {
        for (String[] args : new String[][] {
                {"--help"}, {"-h"}, {"dr", "--help"}, {"dr", "-h"}, {"report", "--help"}, {"report", "-h"},
                {"forensics", "--help"}, {"forensics", "find-class", "--help"}}) {
            Captured r = run(args);
            assertEquals(0, r.exit(), String.join(" ", args) + " " + r.err());
            assertFalse(r.out().isBlank(), String.join(" ", args));
        }
    }

    @Test
    void theRulesCommandIsGone() {
        Captured r = run("rules", "list");
        assertEquals(1, r.exit());
        assertTrue(r.err().contains("Unknown command: rules"), r.err());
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
            exit = DrCliMain.run(args, p -> ServerLiveness.Liveness.UNKNOWN);
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
        return new Captured(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }
}
