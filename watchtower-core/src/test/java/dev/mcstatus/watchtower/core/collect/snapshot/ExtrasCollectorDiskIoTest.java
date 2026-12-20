package dev.mcstatus.watchtower.core.collect.snapshot;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtrasCollectorDiskIoTest {

    private static final List<String> NEW_FORMAT = List.of(
            "Linux 6.8.0 (host) \t11/22/2026 \t_x86_64_\t(8 CPU)",
            "",
            "Device            r/s     rkB/s   rrqm/s  %rrqm r_await rareq-sz     w/s     wkB/s   wrqm/s  %wrqm w_await wareq-sz     d/s     dkB/s   drqm/s  %drqm d_await dareq-sz     f/s f_await  aqu-sz  %util",
            "sda             12.00    480.00     1.00   7.69    0.90    40.00   30.00   2200.00     4.00  11.76    2.10    73.33    0.00      0.00     0.00   0.00    0.00     0.00    1.00    0.50    0.08   9.90",
            "",
            "Device            r/s     rkB/s   rrqm/s  %rrqm r_await rareq-sz     w/s     wkB/s   wrqm/s  %wrqm w_await wareq-sz     d/s     dkB/s   drqm/s  %drqm d_await dareq-sz     f/s f_await  aqu-sz  %util",
            "sda              1.00     16.00     0.00   0.00    0.40    16.00    5.00    120.00     1.00  16.67    7.50    24.00    0.00      0.00     0.00   0.00    0.00     0.00    0.00    0.00    0.04  35.20");

    private static final List<String> OLD_FORMAT = List.of(
            "Linux 3.10.0 (host) \t11/22/2026 \t_x86_64_\t(4 CPU)",
            "",
            "Device:         rrqm/s   wrqm/s     r/s     w/s    rkB/s    wkB/s avgrq-sz avgqu-sz   await  svctm  %util",
            "sda               0.10     2.00    5.00   10.00    40.00   200.00    32.00     0.05    3.30   0.90   1.50",
            "",
            "Device:         rrqm/s   wrqm/s     r/s     w/s    rkB/s    wkB/s avgrq-sz avgqu-sz   await  svctm  %util",
            "sda               0.00     1.00    2.00    8.00    16.00    100.00   23.20     0.09    6.25   0.70   42.50");

    @Test
    void newFormatUsesNamedColumns() {
        JsonObject io = ExtrasCollector.parseIostat(NEW_FORMAT, "sda");
        assertEquals(35.2, io.get("util_pct").getAsDouble(), 0.001);
        assertEquals(7.5, io.get("await_ms").getAsDouble(), 0.001);
        assertEquals("iostat", io.get("source").getAsString());
        assertEquals("sda", io.get("device").getAsString());
    }

    @Test
    void oldFormatUsesAwait() {
        JsonObject io = ExtrasCollector.parseIostat(OLD_FORMAT, "sda");
        assertEquals(42.5, io.get("util_pct").getAsDouble(), 0.001);
        assertEquals(6.25, io.get("await_ms").getAsDouble(), 0.001);
    }

    @Test
    void missingHeaderGivesNothing() {
        JsonObject io = ExtrasCollector.parseIostat(List.of(
                "sda 1.00 16.00 0.00 0.00 0.40 16.00 5.00 120.00 1.00 16.67 7.50 24.00 0.00 0.00 35.20"), "sda");
        assertTrue(io.entrySet().isEmpty());
        assertFalse(io.has("util_pct"));
    }

    @Test
    void tabAndMixedWhitespaceColumnsSplit() {
        List<String> lines = List.of(
                "Device		r/s  rkB/s 	 r_await  w_await	%util",
                "sda		1.00 16.00 	 0.40	 7.50 	 35.20");
        JsonObject io = ExtrasCollector.parseIostat(lines, "sda");
        assertEquals(35.2, io.get("util_pct").getAsDouble(), 0.001);
        assertEquals(7.5, io.get("await_ms").getAsDouble(), 0.001);
    }
}
