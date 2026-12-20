package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/** A built-in bundle that is missing or damaged must be reported, not swallowed. */
class RulebookServiceBuiltinTest {

    private static List<LogRecord> capture(Runnable body) {
        Logger log = Logger.getLogger(RulebookService.class.getName());
        List<LogRecord> seen = new ArrayList<>();
        Handler h = new Handler() {
            @Override public void publish(LogRecord r) { seen.add(r); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        log.addHandler(h);
        try {
            body.run();
        } finally {
            log.removeHandler(h);
        }
        return seen;
    }

    @Test
    void missingBundleGivesEmptyBookWarningAndProblem() {
        RulebookService[] out = new RulebookService[1];
        List<LogRecord> seen = capture(() -> out[0] = RulebookService.loadBuiltin(() -> null));
        assertTrue(out[0].current().rules().isEmpty());
        assertTrue(out[0].loadProblem().contains("missing"), out[0].loadProblem());
        assertTrue(seen.stream().anyMatch(r -> r.getLevel() == Level.WARNING
                && r.getMessage().contains("built-in rulebook could not be read")), seen.toString());
    }

    @Test
    void unreadableBundleGivesEmptyBookWarningAndProblem() {
        RulebookService[] out = new RulebookService[1];
        List<LogRecord> seen = capture(() -> out[0] = RulebookService.loadBuiltin(() -> {
            throw new IOException("disk gone");
        }));
        assertTrue(out[0].current().rules().isEmpty());
        assertTrue(out[0].loadProblem().contains("could not be read"), out[0].loadProblem());
        assertFalse(seen.isEmpty());
    }

    @Test
    void corruptBundleGivesEmptyBookWarningAndProblem() {
        RulebookService[] out = new RulebookService[1];
        List<LogRecord> seen = capture(() -> out[0] = RulebookService.loadBuiltin(
                () -> new ByteArrayInputStream("this is not a gzip file".getBytes(StandardCharsets.UTF_8))));
        assertTrue(out[0].current().rules().isEmpty());
        assertFalse(out[0].loadProblem().isEmpty());
        assertTrue(seen.stream().anyMatch(r -> r.getLevel() == Level.WARNING), seen.toString());
    }

    @Test
    void goodBundleHasNoProblem() {
        assertEquals("", RulebookService.builtin().loadProblem());
    }

    @Test
    void badBundleWarnsOncePerJvmEvenWhenTwoServicesLoadIt() {
        RulebookService.forgetBadBundleWarning();
        try {
            List<LogRecord> seen = capture(() -> {
                RulebookService.loadBuiltinOnce(() -> null);
                RulebookService.loadBuiltinOnce(() -> null);
            });
            long warnings = seen.stream().filter(r -> r.getLevel() == Level.WARNING
                    && r.getMessage().contains("built-in rulebook could not be read")).count();
            assertEquals(1, warnings, seen.toString());
        } finally {
            RulebookService.forgetBadBundleWarning();
        }
    }
}
