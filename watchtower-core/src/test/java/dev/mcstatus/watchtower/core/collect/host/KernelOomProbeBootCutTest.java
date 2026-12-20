package dev.mcstatus.watchtower.core.collect.host;

import com.google.gson.JsonArray;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** R53 T4b: an OOM line older than this boot is history on every source. Fixture: samples/collect/oom-boot-boundary. */
class KernelOomProbeBootCutTest {

    private static final Path FIX = Path.of("..", "samples", "collect", "oom-boot-boundary");
    private static final Instant NOW = Instant.parse("2026-11-16T12:00:00Z");
    private static final String BOOT = "2026-11-16T10:00:00Z";
    private static final String SINCE = "2026-11-16T09:50:00Z";

    private static List<String> lines(String file) {
        try {
            return Files.readAllLines(FIX.resolve(file));
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    /** One source returns the fixture file, the others nothing. */
    private static KernelOomProbe.Sources only(String which) {
        return new KernelOomProbe.Sources() {
            public List<String> journal(String since) {
                return which.equals("journal") ? lines("journal.txt") : List.of();
            }

            public List<String> hostLogs() {
                if (which.equals("kern")) {
                    return lines("kern.log");
                }
                return which.equals("syslog") ? lines("syslog") : List.of();
            }

            public List<String> dmesg() {
                return which.equals("dmesg") ? lines("dmesg.txt") : List.of();
            }
        };
    }

    private static String quotes(KernelOomProbe.Result r) {
        StringBuilder sb = new StringBuilder();
        r.evidence().forEach(e -> sb.append(e.getAsJsonObject().get("quote").getAsString()).append('\n'));
        return sb.toString();
    }

    private void assertCut(String source) {
        KernelOomProbe.Result r = KernelOomProbe.probe(SINCE, BOOT, only(source), ZoneOffset.UTC, NOW);
        assertTrue(r.readable(), source + " was readable");
        String q = quotes(r);
        assertFalse(q.contains("process 111"), source + ": a line before this boot is history\n" + q);
        assertFalse(q.contains("process 101"), source + ": yesterday is history\n" + q);
        assertFalse(q.contains("process 444"), source + ": a line with no time cannot be proven recent\n" + q);
        assertTrue(q.contains("process 222"), source + ": a line at the boot second is this boot\n" + q);
        assertTrue(q.contains("process 333"), source + ": a later line is this boot\n" + q);
        assertEquals(2, r.evidence().size(), source);
    }

    @Test
    void oldOomIsHistory_journal() {
        assertCut("journal");
    }

    @Test
    void oldOomIsHistory_kernLog() {
        assertCut("kern");
    }

    @Test
    void oldOomIsHistory_syslog() {
        assertCut("syslog");
    }

    @Test
    void oldOomIsHistory_dmesg() {
        assertCut("dmesg");
    }

    @Test
    void oomAtBootBoundaryIsThisBoot() {
        KernelOomProbe.Result at = KernelOomProbe.probe(SINCE, BOOT, only("kern"), ZoneOffset.UTC, NOW);
        assertTrue(quotes(at).contains("process 222"));
        // boot one second later: the boundary line is now before this boot
        KernelOomProbe.Result later = KernelOomProbe.probe(SINCE, "2026-11-16T10:00:01Z", only("kern"),
                ZoneOffset.UTC, NOW);
        assertFalse(quotes(later).contains("process 222"));
        assertTrue(quotes(later).contains("process 333"));
    }

    @Test
    void sinceLaterThanBootWins() {
        KernelOomProbe.Result r = KernelOomProbe.probe("2026-11-16T11:00:00Z", BOOT, only("syslog"),
                ZoneOffset.UTC, NOW);
        assertEquals(1, r.evidence().size());
        assertTrue(quotes(r).contains("process 333"));
    }

    @Test
    void noBootAtStillCutsBySince() {
        JsonArray ev = KernelOomProbe.probe(BOOT, null, only("dmesg"), ZoneOffset.UTC, NOW).evidence();
        assertEquals(2, ev.size());
    }

    @Test
    void lineTimeFormats() {
        assertEquals(Instant.parse("2026-11-16T09:00:00Z"),
                KernelOomProbe.lineTime("2026-11-16T10:00:00+0100 mc kernel: x", ZoneOffset.UTC, NOW));
        assertEquals(Instant.parse("2026-11-16T10:00:00Z"),
                KernelOomProbe.lineTime("Nov 16 10:00:00 mc kernel: x", ZoneOffset.UTC, NOW));
        assertEquals(Instant.parse("2025-12-31T23:00:00Z"),
                KernelOomProbe.lineTime("Dec 31 23:00:00 mc kernel: x", ZoneOffset.UTC,
                        Instant.parse("2026-01-01T00:30:00Z")),
                "a December line read in January is last year");
        assertNull(KernelOomProbe.lineTime("[no time] x", ZoneOffset.UTC, NOW));
    }
}
