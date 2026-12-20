package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.collect.host.KernelOomProbe;
import dev.mcstatus.watchtower.core.collect.host.KernelOomProbeTestAccess;
import dev.mcstatus.watchtower.core.collect.log.HostEventScanner;
import dev.mcstatus.watchtower.core.collect.log.HostEventScannerTestAccess;
import dev.mcstatus.watchtower.core.fs.Launcher;
import dev.mcstatus.watchtower.core.fs.ProcessRunner;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Pins the stderr merge flag per caller, through the ProcessRunner call each one makes: Thermal merges, the other two do not. */
class ProcessStarterFlagTest {

    /** Records the merge flag it is asked for, then fails the start so nothing runs. */
    private static final class Recording implements Launcher {
        final List<Boolean> merge = new ArrayList<>();

        @Override
        public Process start(List<String> command, java.util.Map<String, String> env, boolean mergeErrors)
                throws IOException {
            merge.add(mergeErrors);
            throw new IOException("not started: test");
        }

        ProcessRunner runner() {
            return new ProcessRunner(null, this);
        }
    }

    @Test
    void thermalMergesErrorStream() {
        Recording rec = new Recording();
        ThermalCollector.runSensors(rec.runner());
        assertEquals(List.of(true), rec.merge);
        assertTrue(ThermalCollector.MERGE_ERRORS);
    }

    @Test
    void hostEventScannerKeepsErrorStreamSeparate() {
        Recording rec = new Recording();
        HostEventScanner.runJournalctl(List.of("journalctl"), rec.runner());
        assertEquals(List.of(false), rec.merge);
        assertFalse(HostEventScannerTestAccess.mergeErrors());
    }

    @Test
    void kernelOomProbeKeepsErrorStreamSeparate() {
        Recording rec = new Recording();
        KernelOomProbe.runProcess(List.of("dmesg"), rec.runner());
        assertEquals(List.of(false), rec.merge);
        assertFalse(KernelOomProbeTestAccess.mergeErrors());
    }
}
