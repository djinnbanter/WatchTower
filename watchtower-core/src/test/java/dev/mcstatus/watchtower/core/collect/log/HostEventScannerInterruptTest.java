package dev.mcstatus.watchtower.core.collect.log;

import dev.mcstatus.watchtower.core.collect.FakeProcess;
import dev.mcstatus.watchtower.core.fs.ProcessRunner;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HostEventScannerInterruptTest {

    @Test
    void ioErrorKeepsFlagClear() {
        Thread.interrupted();
        try {
            List<String> out = HostEventScanner.runJournalctl(List.of("journalctl"), new ProcessRunner(null, (cmd, env, merge) -> {
                throw new IOException("missing");
            }));
            assertTrue(out.isEmpty());
            assertFalse(Thread.interrupted(), "IOException must not set the interrupt flag");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void interruptRestoresFlag() {
        Thread.interrupted();
        try {
            List<String> out = HostEventScanner.runJournalctl(List.of("journalctl"), new ProcessRunner(null, (cmd, env, merge) -> new FakeProcess()));
            assertTrue(out.isEmpty());
            assertTrue(Thread.interrupted(), "InterruptedException must restore the flag");
        } finally {
            Thread.interrupted();
        }
    }
}
