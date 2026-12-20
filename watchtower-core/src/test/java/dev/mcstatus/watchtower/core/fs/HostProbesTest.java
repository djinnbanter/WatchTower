package dev.mcstatus.watchtower.core.fs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.LongUnaryOperator;
import org.junit.jupiter.api.Test;

class HostProbesTest {

    @Test
    void sarColumnsByHeader() {
        String english = """
                Linux 6.1.0 (host) \t11/14/26 \t_x86_64_\t(4 CPU)

                10:00:01 AM     CPU     %user     %nice   %system   %iowait    %steal     %idle
                10:10:01 AM     all     10.00      0.00      5.00      0.00      0.00     85.00
                10:20:01 AM     all     20.00      0.00      5.00      0.00      0.00     75.00
                Average:        all     15.00      0.00      5.00      0.00      0.00     80.00
                """;
        assertEquals(20.0, HostProbes.sarCpuBusy(english));
        String german = """
                Linux 6.1.0 (host) \t14.11.2026 \t_x86_64_\t(4 CPU)

                10:00:01        CPU     %user     %nice   %system   %iowait    %steal    %inaktiv
                10:10:01        all     10,00      0,00      5,00      0,00      0,00     85,00
                10:20:01        all     30,00      0,00      5,00      0,00      0,00     65,00
                Durchschnitt:   all     20,00      0,00      5,00      0,00      0,00     75,00
                """;
        assertEquals(25.0, HostProbes.sarCpuBusy(german));
        assertNull(HostProbes.sarCpuBusy("Cannot open /var/log/sa/sa14\n"));
    }

    @Test
    void sarCommandHasNoEndArgumentAndParsesSysstat1261Output() {
        // sysstat 12.6.1 (Ubuntu 24.04) prints its usage and exits 1 for "-e now".
        assertEquals(List.of("sar", "-u", "-s", "10:00:00"), HostProbes.sarCommand("10:00:00"));
        String sysstat1261 = """
                Linux 6.8.0-45-generic (wt-ubuntu) \t12/13/2026 \t_x86_64_\t(4 CPU)

                10:00:01        CPU     %user     %nice   %system   %iowait    %steal     %idle
                10:10:01        all      3.50      0.00      1.50      0.20      0.00     94.80
                10:20:01        all      7.50      0.00      2.50      0.00      0.00     90.00
                Average:        all      5.50      0.00      2.00      0.10      0.00     92.40
                """;
        assertEquals(7.6, HostProbes.sarCpuBusy(sysstat1261));
        assertNull(HostProbes.sarCpuBusy("Usage: sar [ options ] [ <interval> [ <count> ] ]\n"));
    }

    @Test
    void findJavaPidIsSelfOrChild() {
        long self = 100;
        Map<Long, Long> parents = Map.of(100L, 1L, 200L, 100L, 300L, 1L, 400L, 1L);
        LongUnaryOperator parentOf = p -> parents.getOrDefault(p, 0L);
        // Another Java first in the list must not win.
        assertEquals(100, HostProbes.findJavaPid("300\n100\n", self, parentOf));
        assertEquals(200, HostProbes.findJavaPid("300\n200\n", self, parentOf));
        // D18: neither is self or a child, so the first PID wins (today's behaviour)
        assertEquals(300, HostProbes.findJavaPid("300\n400\n", self, parentOf));
        assertNull(HostProbes.findJavaPid("", self, parentOf));
        assertNull(HostProbes.findJavaPid("not a pid\n", self, parentOf));
        assertNotNull(HostProbes.findJavaPid(ProcessHandle.current().pid() + "\n"));
    }

    @Test
    void duParses() {
        assertEquals(1234567L, HostProbes.parseDuBytes("1234567\t/srv/world\n"));
        assertEquals(0L, HostProbes.parseDuBytes("0 /empty"));
        assertNull(HostProbes.parseDuBytes(""));
        assertNull(HostProbes.parseDuBytes("du: cannot access '/x': No such file or directory\n"));
        assertEquals(4096L,
                HostProbes.parseDuBytes("du: cannot access '/w/gone': No such file or directory\n4096\t/w\n"));
    }

    private static HostProbes probesRunning(String mode) {
        Launcher fake = (cmd, env, merge) -> {
            String javaBin = java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString();
            String cp;
            try {
                cp = java.nio.file.Path.of(FakeProbe.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                        .toString();
            } catch (java.net.URISyntaxException e) {
                throw new java.io.IOException(e);
            }
            return ProcessRunner.systemLauncher().start(List.of(javaBin, "-cp", cp, FakeProbe.class.getName(), mode),
                    env, merge);
        };
        return new HostProbes(new ProcessRunner(null, fake));
    }

    /** I3: du exits 1 when a file vanished mid-scan but still prints the total. */
    @Test
    void duToleratesNonZeroExitWhenAsked() {
        HostProbes p = probesRunning("du1");
        assertEquals(4096L, p.duBytes("/w", Duration.ofSeconds(30), false));
        assertNull(p.duBytes("/w", Duration.ofSeconds(30), true));
        assertNull(p.duBytes("/w", Duration.ofSeconds(30)), "two-argument form keeps the strict default");
    }

    @Test
    void dfToleratesNonZeroExitWhenAsked() {
        HostProbes p = probesRunning("df1");
        HostProbes.Df lenient = p.df("/", false);
        assertNotNull(lenient);
        assertEquals(50, lenient.usePct());
        assertNull(p.df("/", true));
    }

    @Test
    void dfParses() {
        String out = """
                Filesystem     1024-blocks      Used Available Capacity Mounted on
                /dev/sda1        104857600  52428800  52428800      50% /
                """;
        HostProbes.Df df = HostProbes.parseDf(out);
        assertNotNull(df);
        assertEquals(50, df.usePct());
        assertEquals(50.0, df.freeGb());
        assertEquals(100.0, df.totalGb());
        assertNull(HostProbes.parseDf("Filesystem 1024-blocks\n"));
        assertNull(HostProbes.parseDf(""));
    }
}
