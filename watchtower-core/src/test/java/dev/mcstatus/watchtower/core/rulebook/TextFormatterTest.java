package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class TextFormatterTest {

    private static final FactCatalogue C = FactCatalogue.builtin();

    private static Facts facts(Object... pairs) {
        Facts.Builder b = Facts.builder(C);
        for (int i = 0; i < pairs.length; i += 2) {
            b.put((String) pairs[i], pairs[i + 1]);
        }
        return b.build();
    }

    private static String fmt(String t, Facts f) {
        return TextFormatter.format(t, f, Locale.US);
    }

    private static final String MSPT = "mc.tps.overworld.mspt";

    @Test
    void intRounds() {
        assertEquals("1235", fmt("{" + MSPT + ":int}", facts(MSPT, 1234.6)));
        assertEquals("1234", fmt("{" + MSPT + ":int}", facts(MSPT, 1234.4)));
    }

    @Test
    void oneAndTwoDecimals() {
        assertEquals("1234.6", fmt("{" + MSPT + ":1dp}", facts(MSPT, 1234.6)));
        assertEquals("1234.60", fmt("{" + MSPT + ":2dp}", facts(MSPT, 1234.6)));
        assertEquals("3.0", fmt("{" + MSPT + ":1dp}", facts(MSPT, 3)));
    }

    @Test
    void percent() {
        assertEquals("25%", fmt("{" + MSPT + ":pct}", facts(MSPT, 0.25)));
    }

    @Test
    void bytes() {
        String t = "{system.swap_used_mb:bytes}";
        assertEquals("1.5 KB", fmt(t, facts("system.swap_used_mb", 1536)));
        assertEquals("512 B", fmt(t, facts("system.swap_used_mb", 512)));
        assertEquals("1.0 MB", fmt(t, facts("system.swap_used_mb", 1048576)));
        assertEquals("2.0 GB", fmt(t, facts("system.swap_used_mb", 2L * 1024 * 1024 * 1024)));
        assertEquals("1.0 MB", fmt(t, facts("system.swap_used_mb", 1048575)));
    }

    @Test
    void duration() {
        String t = "{crash.watchdog_tick_ms:duration}";
        assertEquals("1m 30s", fmt(t, facts("crash.watchdog_tick_ms", 90_000)));
        assertEquals("1h", fmt(t, facts("crash.watchdog_tick_ms", 3_600_000)));
        assertEquals("1d 1h 1m 1s", fmt(t, facts("crash.watchdog_tick_ms", 90_061_000L)));
        assertEquals("850 ms", fmt(t, facts("crash.watchdog_tick_ms", 850)));
    }

    @Test
    void timeAndDateAreUtc() {
        // 2026-10-31 14:03:09 UTC
        long ms = 1793455389000L;
        assertEquals("14:03:09 UTC", fmt("{system.uptime_seconds:time}", facts("system.uptime_seconds", ms)));
        assertEquals("2026-10-31", fmt("{system.uptime_seconds:date}", facts("system.uptime_seconds", ms)));
    }

    @Test
    void plural() {
        String t = "{crash.group.count:plural:crash:crashes}";
        assertEquals("1 crash", fmt(t, facts("crash.group.count", 1)));
        assertEquals("3 crashes", fmt(t, facts("crash.group.count", 3)));
        assertEquals("0 crashes", fmt(t, facts("crash.group.count", 0)));
    }

    @Test
    void plainInsertAndLiteralBraces() {
        Facts f = facts("crash.group.label", "Create NPE", "crash.group.acknowledged", true);
        assertEquals("Create NPE seen: yes {not a fact} {A}", fmt(
                "{crash.group.label} seen: {crash.group.acknowledged} {not a fact} {A}", f));
    }

    @Test
    void missingFactIsUnknownWithOneDiagnostic() {
        List<Diagnostic> out = new ArrayList<>();
        String s = TextFormatter.format("Tick {" + MSPT + ":1dp} ms", facts(), Locale.US, out);
        assertEquals("Tick unknown ms", s);
        assertEquals(1, out.size());
        assertTrue(out.get(0).message().contains(MSPT), out.get(0).message());
        assertEquals(Diagnostic.Level.WARNING, out.get(0).level());
    }

    @Test
    void numberFormatOnTextIsUnknownWithDiagnostic() {
        List<Diagnostic> out = new ArrayList<>();
        assertEquals("unknown", TextFormatter.format("{crash.group.label:int}",
                facts("crash.group.label", "x"), Locale.US, out));
        assertEquals(1, out.size());
    }

    @Test
    void nullAndPlainTemplates() {
        assertEquals("", TextFormatter.format(null, facts(), Locale.US));
        assertEquals("no braces", TextFormatter.format("no braces", facts(), Locale.US));
    }

    @Test
    void doesNotDependOnJvmDefaultLocale() {
        Locale saved = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("de-DE"));
            Facts f = facts(MSPT, 1234.6, "system.swap_used_mb", 1536);
            assertEquals("1234.6", TextFormatter.format("{" + MSPT + ":1dp}", f, Locale.US));
            assertEquals("1.5 KB", TextFormatter.format("{system.swap_used_mb:bytes}", f, Locale.US));
            assertEquals("1234.60", TextFormatter.format("{" + MSPT + ":2dp}", f, Locale.US));
        } finally {
            Locale.setDefault(saved);
        }
    }

    @Test
    void namesListsEveryPlaceholderFact() {
        assertEquals(List.of("a.b", "c.d", "a.b"), TextFormatter.names("{a.b:int} x {c.d} {not one} {a.b}"));
        assertEquals(List.of(), TextFormatter.names(null));
    }

    @Test
    void problemsFindUnknownFormatsAndBadPlurals() {
        assertEquals(List.of(), TextFormatter.problems("{a.b:int} {a.b:plural:one:many} {a.b} text"));
        assertEquals(1, TextFormatter.problems("{a.b:percent}").size());
        assertTrue(TextFormatter.problems("{a.b:percent}").get(0).contains("percent"));
        assertEquals(1, TextFormatter.problems("{a.b:plural:one}").size());
        assertEquals(1, TextFormatter.problems("{a.b:}").size());
    }
}
