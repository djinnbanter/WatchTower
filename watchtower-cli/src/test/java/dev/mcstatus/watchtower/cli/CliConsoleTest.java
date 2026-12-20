package dev.mcstatus.watchtower.cli;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CliConsoleTest {
    private static final String NL = System.lineSeparator();
    private static final String EM = String.valueOf((char) 0x2014);
    private static final String EN = String.valueOf((char) 0x2013);

    private static String through(java.util.function.Consumer<PrintStream> action) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = CliConsole.plainDashes(new PrintStream(bytes, true, StandardCharsets.US_ASCII));
        action.accept(out);
        out.flush();
        return bytes.toString(StandardCharsets.US_ASCII);
    }

    @Test
    void emDashAndEnDashBecomeAsciiOnEveryPrintPath() {
        assertEquals("a - b" + NL, through(o -> o.println("a " + EM + " b")));
        assertEquals("a-b", through(o -> o.print("a" + EN + "b")));
        assertEquals("x - y" + NL, through(o -> o.println((Object) ("x " + EM + " y"))));
        assertEquals("n - 3" + NL, through(o -> o.printf("n " + EM + " %d%n", 3)));
        assertEquals("p - q", through(o -> o.append("p " + EM + " q")));
    }

    @Test
    void otherTextIsUntouched() {
        assertEquals("plain text" + NL, through(o -> o.println("plain text")));
    }
}
