package dev.mcstatus.watchtower.core.collect.snapshot;

import dev.mcstatus.watchtower.core.fs.ProcessResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R50 final review M7 and D23: a journalctl read that hits the byte cap is reported once. */
class ExtrasJournalCapTest {

    private final List<String> logged = new ArrayList<>();
    private final Logger log = Logger.getLogger(ExtrasCollector.class.getName());
    private final Handler handler = new Handler() {
        @Override
        public void publish(LogRecord r) {
            logged.add(r.getLevel() + " " + r.getMessage());
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    @BeforeEach
    void attach() {
        ExtrasCollector.resetJournalCapNoteForTest();
        log.addHandler(handler);
    }

    @AfterEach
    void detach() {
        log.removeHandler(handler);
    }

    @Test
    void truncatedJournalLogsOnceThatTheCountMayBeLow() {
        ProcessResult cut = new ProcessResult(0, "x", "", true, false, false, false);
        ProcessResult whole = new ProcessResult(0, "x", "", false, false, false, false);

        ExtrasCollector.noteJournalCap(whole);
        assertEquals(0, logged.size(), "a whole read says nothing");

        ExtrasCollector.noteJournalCap(cut);
        ExtrasCollector.noteJournalCap(cut);
        assertEquals(1, logged.size(), "one line per JVM: " + logged);
        assertTrue(logged.get(0).startsWith(Level.INFO.toString()) || logged.get(0).startsWith(Level.WARNING.toString()));
        assertTrue(logged.get(0).contains("journal") && logged.get(0).contains("low"), logged.get(0));
    }
}
