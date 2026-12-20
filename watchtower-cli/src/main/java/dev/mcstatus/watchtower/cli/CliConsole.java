package dev.mcstatus.watchtower.cli;

import java.io.PrintStream;
import java.util.Locale;

/**
 * Console output for the CLI. Windows consoles often use a code page with no em dash, so the dash in rulebook and
 * help text came out as a wrong glyph. Dashes are printed as plain ASCII instead; the rulebook text stays as signed.
 */
final class CliConsole {
    private CliConsole() {
    }

    static String plain(String text) {
        if (text == null) {
            return null;
        }
        return text.replace((char) 0x2014, (char) 0x2D).replace((char) 0x2013, (char) 0x2D)
                .replace((char) 0x00B7, (char) 0x7C);
    }

    /** Wraps a console stream so every string printed through it has its dashes made plain. */
    static PrintStream plainDashes(PrintStream target) {
        return new PlainDashStream(target);
    }

    /** Swaps System.out and System.err. Called once from main, not from run, so tests keep their own capture. */
    static void install() {
        System.setOut(plainDashes(System.out));
        System.setErr(plainDashes(System.err));
    }

    private static final class PlainDashStream extends PrintStream {
        private final PrintStream target;

        PlainDashStream(PrintStream target) {
            super(target, false);
            this.target = target;
        }

        @Override public void print(String s) { target.print(plain(s)); }
        @Override public void print(Object o) { target.print(plain(String.valueOf(o))); }
        @Override public void println(String s) { target.println(plain(s)); }
        @Override public void println(Object o) { target.println(plain(String.valueOf(o))); }
        @Override public PrintStream append(CharSequence csq) { target.print(plain(String.valueOf(csq))); return this; }
        @Override public PrintStream printf(String format, Object... args) { return format(format, args); }
        @Override public PrintStream printf(Locale l, String format, Object... args) { return format(l, format, args); }
        @Override public PrintStream format(String format, Object... args) {
            target.print(plain(String.format(Locale.ROOT, format, args)));
            return this;
        }
        @Override public PrintStream format(Locale l, String format, Object... args) {
            target.print(plain(String.format(Locale.ROOT, format, args)));
            return this;
        }
        @Override public void flush() { target.flush(); }
        @Override public void close() { target.close(); }
    }
}
